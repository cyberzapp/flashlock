"""
Flashlock - FastAPI backend.

REST + `/ws/live/{session_id}` (Gemini 4 Live bridge) + `/ws/receiver` + `/desk` (1930 Nodal Freeze Desk).
Includes:
  * Unified EvidenceReconciler per session (exact decimal INR, multi-app dedup, status/refund handling, conflicts)
  * Conversational correction API (`POST /api/session/{id}/correct` + Gemini tool)
  * Strict docket deduplication & complete receiver purge on `DELETE /api/session/{id}`
  * Refusal to create blank/wrong PDFs before evidence arrives (HTTP 422)
  * Automatic RAM TTL session deletion (privacy-first temporary evidence storage)
"""
from __future__ import annotations

import asyncio
import json
import logging
import os
import time
import uuid
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path
from typing import Any, Dict, List, Optional, Set

from dotenv import load_dotenv

load_dotenv(Path(__file__).with_name(".env"))

from fastapi import FastAPI, HTTPException, WebSocket, WebSocketDisconnect  # noqa: E402
from fastapi.middleware.cors import CORSMiddleware  # noqa: E402
from fastapi.responses import HTMLResponse, Response  # noqa: E402
from pydantic import BaseModel, Field  # noqa: E402

from ai_pipeline import (  # noqa: E402
    _api_key,
    analyze_case_pipeline,
    extract_frame_pipeline,
    gemini_configured,
)
from live_voice import live_model_name, new_docket_id, run_live_voice_bridge  # noqa: E402
from pdf_builder import build_evidence_pdf  # noqa: E402
from reconciliation import (  # noqa: E402
    EvidenceReconciler,
    format_inr_exact,
    normalize_amount,
    normalize_utr,
    redact_sensitive_text,
)

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
log = logging.getLogger("flashlock.main")

IST = timezone(timedelta(hours=5, minutes=30))
SESSION_TTL_SECONDS = int(os.getenv("SESSION_TTL_SECONDS") or "1800")

# ---------------------------------------------------------------------------
# In-memory RAM-only state (wiped on DELETE /api/session/{id} or TTL expiry)
# ---------------------------------------------------------------------------
SESSIONS: Dict[str, Dict[str, Any]] = {}
PDF_CACHE: Dict[str, bytes] = {}
RECEIVER_PACKETS: Dict[str, Dict[str, Any]] = {}  # Keyed by docket_id -> ZERO duplicates!
RECEIVERS: Set[WebSocket] = set()

DEMO_DATASET = [
    {"payee": "CBI Safe Verification", "vpa": "legal.escrow9@okaxis", "amount": 84500.0,
     "utr": "635414079912", "minutes_ago": 3, "bank_name": "HDFC **** 4821", "app_source": "AD-HDFCBK"},
    {"payee": "Fast Settle Account", "vpa": "fast.settle22@ybl", "amount": 19500.0,
     "utr": "635414081144", "minutes_ago": 9, "bank_name": "HDFC **** 4821", "app_source": "AD-HDFCBK"},
    {"payee": "RBI Escrow Desk", "vpa": "rbi.verify.desk@okaxis", "amount": 24000.0,
     "utr": "635414085509", "minutes_ago": 14, "bank_name": "SBI **** 7710", "app_source": "VK-SBIBNK"},
    {"payee": "Kolkata Metro Rail", "vpa": "kmrc.ticket@okicici", "amount": 40.0,
     "utr": "635414072210", "minutes_ago": 21, "bank_name": "HDFC **** 4821", "app_source": "AD-HDFCBK"},
    {"payee": "Swiggy Instamart", "vpa": "swiggyupi@axisbank", "amount": 185.0,
     "utr": "635414068804", "minutes_ago": 46, "bank_name": "HDFC **** 4821", "app_source": "AD-HDFCBK"},
]
DEMO_TRANSCRIPT = (
    "user: আমাকে একজন CBI অফিসার ভিডিও কল করে বলল আমি digital arrest এ আছি, এখনই safe account এ টাকা পাঠাতে হবে। "
    "আমি FlowPay থেকে ₹84,500 পাঠিয়ে দিয়েছি। কী করব?\n"
    "ai: ভয় পাবেন না, আমি আপনার স্ক্রিন দেখতে পাচ্ছি। এখনই ফ্রিজ করে দিচ্ছি।"
)


def _now_ist() -> datetime:
    return datetime.now(IST)


def _touch_session(s: Dict[str, Any]) -> None:
    now = time.time()
    s["last_active_at"] = now
    s["expires_at"] = now + SESSION_TTL_SECONDS


def _new_session(session_id: Optional[str] = None) -> Dict[str, Any]:
    sid = session_id or uuid.uuid4().hex[:10]
    now = time.time()
    SESSIONS[sid] = {
        "session_id": sid,
        "created_at": now,
        "last_active_at": now,
        "expires_at": now + SESSION_TTL_SECONDS,
        "tracker": EvidenceReconciler(),
        "transcript": [],
        "coercion_clues": [],
        "images": [],
        "analysis": None,
        "dockets": [],
        "summary": "",
    }
    return SESSIONS[sid]


def _get_session(session_id: str, create: bool = False) -> Dict[str, Any]:
    s = SESSIONS.get(session_id)
    if s is None:
        if create:
            return _new_session(session_id)
        raise HTTPException(status_code=404, detail="session not found")
    _touch_session(s)
    return s


def _session_transactions(s: Dict[str, Any]) -> List[Dict[str, Any]]:
    return s["tracker"].resolved()


def _transcript_text(s: Dict[str, Any]) -> str:
    return "\n".join(s["transcript"])[-8000:]


async def _broadcast(payload: Dict[str, Any]) -> None:
    dead = []
    for ws in list(RECEIVERS):
        try:
            await ws.send_json(payload)
        except Exception:
            dead.append(ws)
    for ws in dead:
        RECEIVERS.discard(ws)


async def purge_session_memory(session_id: str) -> Optional[Dict[str, Any]]:
    """Completely wipe session, cached PDFs, and all associated receiver packets from RAM."""
    s = SESSIONS.pop(session_id, None)
    if s is None:
        return None
    wiped_pdfs = 0
    dockets = list(s.get("dockets", []))
    for docket in dockets:
        if PDF_CACHE.pop(docket, None) is not None:
            wiped_pdfs += 1

    # Purge ALL receiver packets belonging to this session or its dockets
    removed_dockets = [
        d for d, p in list(RECEIVER_PACKETS.items())
        if p.get("session_id") == session_id or d in dockets
    ]
    for d in removed_dockets:
        RECEIVER_PACKETS.pop(d, None)

    s["tracker"].reset()
    s.clear()
    if removed_dockets:
        await _broadcast({"type": "SESSION_WIPED", "session_id": session_id, "dockets": removed_dockets})
    return {
        "wiped": True,
        "session_id": session_id,
        "pdfs_wiped": wiped_pdfs,
        "receiver_packets_wiped": len(removed_dockets),
    }


async def _ttl_reaper_loop() -> None:
    """Automatically delete expired temporary sessions & evidence from RAM."""
    while True:
        try:
            await asyncio.sleep(60)
            now = time.time()
            expired = [sid for sid, s in list(SESSIONS.items()) if s.get("expires_at", now + 1) <= now]
            for sid in expired:
                await purge_session_memory(sid)
                log.info("Auto-purged expired session %s from RAM (TTL)", sid)
        except asyncio.CancelledError:
            break
        except Exception:
            log.exception("TTL reaper warning")


@asynccontextmanager
async def lifespan(_app: FastAPI):
    reaper = asyncio.create_task(_ttl_reaper_loop())
    try:
        yield
    finally:
        reaper.cancel()


app = FastAPI(title="Flashlock Backend", version="2.0.0", lifespan=lifespan)
app.add_middleware(CORSMiddleware, allow_origins=["*"], allow_methods=["*"], allow_headers=["*"])


async def freeze_session(session_id: str, summary: str = "", docket_id: Optional[str] = None) -> Dict[str, Any]:
    """
    Validate evidence -> analyze -> generate <5 MB Police PDF -> deduplicated receiver packet.
    NEVER generates an empty/wrong PDF when zero suspicious transactions exist!
    """
    s = _get_session(session_id, create=True)
    txs = _session_transactions(s)
    if not txs:
        raise HTTPException(
            status_code=422,
            detail="No verified transactions captured yet. Open your payment app or bank SMS before generating a freeze report.",
        )

    if s["analysis"] is None or summary:
        s["analysis"] = await analyze_case_pipeline(_transcript_text(s), txs, s["coercion_clues"])
    analysis = s["analysis"]
    flagged = analysis.get("flagged", [])
    if not flagged:
        raise HTTPException(
            status_code=422,
            detail="No suspicious transactions are currently selected for freezing. Include at least one transfer first.",
        )

    docket = docket_id or new_docket_id()
    packet = {
        "docket_id": docket,
        "session_id": session_id,
        "created_at": _now_ist().strftime("%d %b %Y, %I:%M:%S %p IST"),
        "summary": redact_sensitive_text(summary or analysis.get("summary") or s.get("summary") or ""),
        "flagged": flagged,
        "pruned": analysis.get("pruned", []),
        "total_amount": analysis.get("total_amount", 0.0),
        "total_amount_formatted": format_inr_exact(analysis.get("total_amount", 0.0)),
        "coercion_clues": analysis.get("coercion_clues", []),
        "legal_provisions": analysis.get("legal_provisions", []),
        "rbi_guidance": analysis.get("rbi_guidance", ""),
        "complaint_text": analysis.get("complaint_text", ""),
        "images": s["images"][-3:],
        "jurisdiction": "West Bengal / Kolkata",
    }
    pdf = await asyncio.to_thread(build_evidence_pdf, packet)
    PDF_CACHE[docket] = pdf
    if docket not in s["dockets"]:
        s["dockets"].append(docket)

    existing_status = RECEIVER_PACKETS.get(docket, {}).get("status", "FREEZE_REQUESTED")
    public = {k: v for k, v in packet.items() if k != "images"}
    public.update({
        "pdf_url": f"/api/download/{docket}.pdf",
        "pdf_bytes": len(pdf),
        "utrs": [t.get("utr") for t in flagged],
        "status": existing_status,
        "engine": analysis.get("engine"),
    })
    # Advice stays separate from the document and the confirmed totals.
    if analysis.get("review"):
        public["review"] = analysis["review"]
    # Keyed by docket_id: submitting the same docket twice updates in-place (ZERO duplicate packets!)
    RECEIVER_PACKETS[docket] = public
    await _broadcast({"type": "NEW_FREEZE_PACKET", "packet": public})
    log.info("Freeze packet %s built (%d bytes, %d flagged, total=%s)",
             docket, len(pdf), len(flagged), public["total_amount_formatted"])
    return public


# ---------------------------------------------------------------------------
# Request Models
# ---------------------------------------------------------------------------
class ScanFrameRequest(BaseModel):
    image_base64: str
    session_id: Optional[str] = None
    package_name: Optional[str] = None


class PhoneTransaction(BaseModel):
    utr: Optional[str] = None
    amount: Optional[float] = None
    payee: Optional[str] = None
    vpa: Optional[str] = None
    timestamp: Optional[str] = None
    bank_name: Optional[str] = None
    app_source: Optional[str] = None
    status: Optional[str] = None
    raw_text: Optional[str] = None
    selected_for_freeze: Optional[bool] = None


class SyncPhoneDemoRequest(BaseModel):
    transactions: List[PhoneTransaction] = Field(default_factory=list)
    transcript: Optional[str] = None
    coercion_clues: List[str] = Field(default_factory=list)
    summary: Optional[str] = None


class CorrectionRequest(BaseModel):
    action: str = Field(..., description="exclude | include | include_only | reset_auto")
    utr: Optional[str] = None
    amount: Optional[float] = None
    payee: Optional[str] = None
    ordinal: Optional[str] = None
    reason: Optional[str] = None


class FreezeRequest(BaseModel):
    summary: Optional[str] = None
    docket_id: Optional[str] = None


# ---------------------------------------------------------------------------
# REST Routes
# ---------------------------------------------------------------------------
def _health() -> Dict[str, Any]:
    return {
        "status": "ok",
        "version": "2.0.0",
        "gemini_configured": gemini_configured(),
        "active_sessions": len(SESSIONS),
        "session_ttl_seconds": SESSION_TTL_SECONDS,
        "live_model": live_model_name(),
        "unary_model": os.getenv("GEMINI_MODEL") or "gemini-3.8-flash",
    }


@app.get("/api/health")
async def api_health() -> Dict[str, Any]:
    return _health()


@app.get("/health")
async def health() -> Dict[str, Any]:
    return _health()


DESK_HTML = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>Flashlock - 1930 Nodal Freeze Desk (Simulation)</title>
<style>
  :root { --bg:#05070c; --card:#111520; --glass:#171d2c; --border:#263047; --cobalt:#2b59ff; --green:#10b981; --ink:#f5f7fa; --muted:#94a3b8; }
  * { box-sizing:border-box; margin:0; padding:0; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; }
  body { background:var(--bg); color:var(--ink); min-height:100vh; padding:24px; }
  .wrap { max-width:1040px; margin:0 auto; }
  header { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:14px; padding-bottom:18px; border-bottom:1px solid var(--border); margin-bottom:22px; }
  .brand { display:flex; align-items:center; gap:12px; }
  .logo { width:38px; height:38px; border-radius:11px; background:#0d1833; border:1px solid #263f7d; display:grid; place-items:center; }
  h1 { font-size:20px; font-weight:700; letter-spacing:-0.3px; }
  .sub { font-size:12.5px; color:var(--muted); margin-top:2px; }
  .pill { display:inline-flex; align-items:center; gap:8px; background:var(--glass); border:1px solid var(--border); border-radius:999px; padding:7px 14px; font-size:12.5px; font-weight:600; }
  .dot { width:8px; height:8px; border-radius:50%; background:var(--green); box-shadow:0 0 10px var(--green); }
  .empty { text-align:center; padding:64px 20px; background:var(--card); border:1px dashed var(--border); border-radius:18px; color:var(--muted); }
  .grid { display:grid; gap:16px; }
  .card { background:var(--card); border:1px solid var(--border); border-radius:18px; padding:20px; }
  .row { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:10px; margin-bottom:12px; }
  .docket { font-family:ui-monospace, SFMono-Regular, Menlo, monospace; font-size:15px; font-weight:700; color:#93c5fd; }
  .badge { font-size:11.5px; font-weight:700; padding:5px 11px; border-radius:999px; background:#1e293b; border:1px solid #334155; }
  .badge.lien { background:rgba(16,185,129,0.16); color:#34d399; border-color:rgba(16,185,129,0.45); }
  .amount { font-size:24px; font-weight:700; margin:6px 0 12px; }
  .utrs { display:flex; flex-wrap:wrap; gap:8px; margin-bottom:12px; }
  .utr { font-family:ui-monospace, SFMono-Regular, Menlo, monospace; font-size:13px; background:var(--glass); border:1px solid var(--border); padding:6px 10px; border-radius:10px; }
  .summary { font-size:13.5px; color:#cbd5e1; line-height:1.5; margin-bottom:14px; }
  .actions { display:flex; flex-wrap:wrap; gap:10px; }
  .btn { cursor:pointer; display:inline-flex; align-items:center; gap:8px; border-radius:12px; padding:10px 16px; font-size:13px; font-weight:600; text-decoration:none; border:1px solid var(--border); background:var(--glass); color:var(--ink); }
  .btn.primary { background:var(--cobalt); border-color:#4b74ff; color:#fff; }
  .btn:disabled { opacity:0.55; cursor:default; }
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div class="brand">
      <div class="logo">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="none">
          <path d="M12 2L4 5.5v6c0 5 3.4 9.6 8 10.8 4.6-1.2 8-5.8 8-10.8v-6L12 2z" fill="#2563EB"/>
          <path d="M13 6.5L8.5 13h3.2l-.7 5 4.5-6.5h-3.2l.7-5z" fill="#F8FAFC"/>
        </svg>
      </div>
      <div>
        <h1>Flashlock 1930 Nodal Freeze Desk</h1>
        <div class="sub">Real-time Layer-1 Lien Receiver &amp; Evidence Vault (Safe Hackathon Simulation)</div>
      </div>
    </div>
    <div class="pill"><span class="dot" id="dot"></span><span id="status">Connecting to /ws/receiver...</span></div>
  </header>
  <div id="feed" class="grid"><div class="empty">Waiting for incoming emergency freeze packets from Flashlock mobile...</div></div>
</div>
<script>
const packets = new Map();
(__INITIAL_PACKETS__).forEach(p => packets.set(p.docket_id, p));
function fmtInr(p){
  if (p.total_amount_formatted) return p.total_amount_formatted;
  return "INR " + Number(p.total_amount || 0).toLocaleString("en-IN", { maximumFractionDigits: 2 });
}
function esc(s){ return String(s || "").replace(/[&<>"]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c])); }
function render(){
  const feed = document.getElementById("feed");
  const list = Array.from(packets.values()).reverse();
  if(!list.length){ feed.innerHTML = '<div class="empty">Waiting for incoming emergency freeze packets from Flashlock mobile...</div>'; return; }
  feed.innerHTML = list.map(p => {
    const isLien = p.status === "LIEN_MARKED";
    const advice = (p.review?.suggestions || []).map(item =>
      '<li>UTR ' + esc(item.utr) + ' &middot; ' + esc(item.suggestion) + '</li>').join("");
    const utrs = (p.utrs || []).map(u => '<span class="utr">UTR ' + esc(u) + '</span>').join("");
    return '<div class="card">' +
      '<div class="row"><span class="docket">' + esc(p.docket_id) + '</span>' +
      '<span class="badge ' + (isLien ? 'lien' : '') + '">' + esc(p.status) + '</span></div>' +
      '<div class="amount">' + esc(fmtInr(p)) + '</div>' +
      '<div class="utrs">' + (utrs || '<span class="utr">No UTRs</span>') + '</div>' +
      '<div class="summary">' + esc(p.summary) + '</div>' +
      (advice ? '<details class="summary"><summary>Local model suggestions &middot; review required</summary>' +
        '<ul>' + advice + '</ul>These suggestions have no effect on the report or total.</details>' : '') +
      '<div class="actions">' +
      '<button class="btn primary" ' + (isLien ? 'disabled' : '') + ' data-docket="' + esc(p.docket_id) + '" onclick="markLien(this.dataset.docket)">' +
      (isLien ? 'Layer-1 Lien Marked' : 'Mark Layer-1 Lien') + '</button>' +
      '<a class="btn" href="' + esc(p.pdf_url) + '" target="_blank" rel="noopener">Download Police PDF (' + Math.round((p.pdf_bytes || 0)/1024) + ' KB)</a>' +
      '</div></div>';
  }).join("");
}
async function markLien(docket){
  await fetch("/api/receiver/packets/" + encodeURIComponent(docket) + "/lien", { method: "POST" });
}
async function loadInitial(){
  try {
    const r = await fetch("/api/receiver/packets");
    const d = await r.json();
    packets.clear();
    (d.packets || []).forEach(p => packets.set(p.docket_id, p));
    render();
  } catch(_) {}
}
function connect(){
  const proto = location.protocol === "https:" ? "wss:" : "ws:";
  const ws = new WebSocket(proto + "//" + location.host + "/ws/receiver");
  ws.onopen = () => { document.getElementById("status").textContent = "Live Receiver Connected"; };
  ws.onmessage = (ev) => {
    const msg = JSON.parse(ev.data);
    if(msg.type === "HELLO"){ packets.clear(); (msg.packets || []).forEach(p => packets.set(p.docket_id, p)); render(); }
    else if(msg.type === "SESSION_WIPED"){ (msg.dockets || []).forEach(d => packets.delete(d)); render(); }
    else if(msg.packet){ packets.set(msg.packet.docket_id, msg.packet); render(); }
  };
  ws.onclose = () => { document.getElementById("status").textContent = "Reconnecting..."; setTimeout(connect, 1500); };
}
render();
loadInitial();
connect();
</script>
</body>
</html>"""


@app.get("/desk", response_class=HTMLResponse)
async def nodal_desk() -> HTMLResponse:
    initial_json = json.dumps(list(RECEIVER_PACKETS.values())[-20:], ensure_ascii=False).replace("</", "<\\/")
    return HTMLResponse(content=DESK_HTML.replace("__INITIAL_PACKETS__", initial_json))


@app.post("/api/session/new")
async def session_new() -> Dict[str, Any]:
    s = _new_session()
    return {"session_id": s["session_id"], "created_at": s["created_at"], "expires_at": s["expires_at"]}


@app.delete("/api/session/{session_id}")
async def session_delete(session_id: str) -> Dict[str, Any]:
    result = await purge_session_memory(session_id)
    if result is None:
        raise HTTPException(status_code=404, detail="session not found")
    return result


@app.post("/api/scan-frame")
async def scan_frame(req: ScanFrameRequest) -> Dict[str, Any]:
    started = time.perf_counter()
    s = _get_session(req.session_id, create=True) if req.session_id else None
    result = await extract_frame_pipeline(req.image_base64)
    resolved: List[Dict[str, Any]] = []
    if s is not None:
        if result.get("transactions"):
            resolved = s["tracker"].ingest(result["transactions"], default_source=result.get("source") or "vision")
            s["images"] = (s["images"] + [req.image_base64])[-3:]
            s["analysis"] = None
        else:
            resolved = s["tracker"].resolved()
        for clue in result.get("coercion_clues") or []:
            if clue not in s["coercion_clues"]:
                s["coercion_clues"].append(clue)
    else:
        tracker = EvidenceReconciler()
        resolved = tracker.ingest(result.get("transactions") or [], default_source="vision")
    return {
        "ok": result.get("ok", False),
        "dropped": result.get("dropped", False),
        "reason": result.get("reason"),
        "source": result.get("source"),
        "sharpness": result.get("sharpness"),
        "transactions": resolved,
        "coercion_clues": result.get("coercion_clues", []),
        "latency_ms": int((time.perf_counter() - started) * 1000),
    }


@app.post("/api/session/demo-voice")
async def session_demo_voice() -> Dict[str, Any]:
    s = _new_session()
    now = _now_ist()
    frame = [{
        "utr": d["utr"], "amount": d["amount"], "payee": d["payee"], "vpa": d["vpa"],
        "timestamp": (now - timedelta(minutes=d["minutes_ago"])).strftime("%I:%M %p IST"),
        "bank_name": d["bank_name"], "app_source": d["app_source"], "raw_text": d["payee"],
    } for d in DEMO_DATASET]
    s["tracker"].ingest(frame, frame_id="demo-1", default_source="bank_sms")
    s["transcript"].extend(DEMO_TRANSCRIPT.split("\n"))
    return {"session_id": s["session_id"], "transactions": s["tracker"].resolved(), "transcript": DEMO_TRANSCRIPT}


@app.post("/api/session/{session_id}/sync-phone-demo")
async def sync_phone_demo(session_id: str, req: SyncPhoneDemoRequest) -> Dict[str, Any]:
    s = _get_session(session_id, create=True)
    incoming = []
    for t in req.transactions:
        utr = normalize_utr(t.utr)
        amt = normalize_amount(t.amount)
        if not utr and amt is None:
            continue
        incoming.append({
            "utr": utr,
            "amount": amt,
            "payee": t.payee or t.vpa or "",
            "vpa": t.vpa or "",
            "timestamp": t.timestamp or "",
            "bank_name": t.bank_name or "",
            "app_source": t.app_source or "phone",
            "status": t.status,
            "raw_text": t.raw_text or t.payee or "",
            "selected_for_freeze": t.selected_for_freeze,
        })
    if incoming:
        s["tracker"].ingest(incoming, frame_id=f"phone-sync-{int(time.time()*1000)}", default_source="phone")
    if req.transcript:
        s["transcript"].append(redact_sensitive_text(req.transcript))
    for clue in req.coercion_clues:
        if clue not in s["coercion_clues"]:
            s["coercion_clues"].append(clue)
    if req.summary:
        s["summary"] = redact_sensitive_text(req.summary)
    s["analysis"] = None
    return {"session_id": session_id, "transactions": _session_transactions(s)}


@app.post("/api/session/{session_id}/correct")
async def correct_selection(session_id: str, req: CorrectionRequest) -> Dict[str, Any]:
    """Conversational or programmatic transaction correction with immediate recalculation."""
    s = _get_session(session_id)
    res = s["tracker"].apply_user_correction(
        action=req.action,
        utr=req.utr,
        amount=req.amount,
        payee=req.payee,
        ordinal=req.ordinal,
        reason=req.reason or "",
    )
    s["analysis"] = None
    return {"session_id": session_id, **res}


@app.post("/api/analyze/{session_id}")
async def analyze(session_id: str) -> Dict[str, Any]:
    s = _get_session(session_id)
    s["analysis"] = await analyze_case_pipeline(_transcript_text(s), _session_transactions(s), s["coercion_clues"])
    return {"session_id": session_id, **s["analysis"]}


@app.post("/api/freeze/{session_id}")
async def freeze(session_id: str, req: Optional[FreezeRequest] = None) -> Dict[str, Any]:
    req = req or FreezeRequest()
    return await freeze_session(session_id, req.summary or "", req.docket_id)


@app.get("/api/download/{docket_id}.pdf")
async def download_pdf(docket_id: str) -> Response:
    pdf = PDF_CACHE.get(docket_id)
    if pdf is None:
        raise HTTPException(status_code=404, detail="PDF not found (wiped or never generated)")
    return Response(content=pdf, media_type="application/pdf",
                    headers={"Content-Disposition": f'inline; filename="{docket_id}.pdf"'})


@app.get("/api/receiver/packets")
async def receiver_packets() -> Dict[str, Any]:
    return {"packets": list(RECEIVER_PACKETS.values())[-100:]}


@app.post("/api/receiver/packets/{docket_id}/lien")
async def receiver_lien(docket_id: str) -> Dict[str, Any]:
    p = RECEIVER_PACKETS.get(docket_id)
    if p is None:
        raise HTTPException(status_code=404, detail="packet not found")
    p["status"] = "LIEN_MARKED"
    p["lien_marked_at"] = _now_ist().strftime("%d %b %Y, %I:%M:%S %p IST")
    await _broadcast({"type": "LIEN_MARKED", "docket_id": docket_id, "packet": p})
    return {"ok": True, "packet": p}


# ---------------------------------------------------------------------------
# WebSockets
# ---------------------------------------------------------------------------
@app.websocket("/ws/receiver")
async def ws_receiver(websocket: WebSocket) -> None:
    await websocket.accept()
    RECEIVERS.add(websocket)
    try:
        await websocket.send_json({"type": "HELLO", "packets": list(RECEIVER_PACKETS.values())[-20:]})
        while True:
            await websocket.receive_text()
    except WebSocketDisconnect:
        pass
    finally:
        RECEIVERS.discard(websocket)


@app.websocket("/ws/live/{session_id}")
async def ws_live(websocket: WebSocket, session_id: str) -> None:
    await websocket.accept()
    s = _get_session(session_id, create=True)

    def on_transcript(role: str, text: str) -> None:
        if s.get("transcript") is not None:
            s["transcript"].append(f"{role}: {redact_sensitive_text(text)}")
            s["transcript"][:] = s["transcript"][-400:]

    def on_correction(args: Dict[str, Any]) -> Dict[str, Any]:
        res = s["tracker"].apply_user_correction(
            action=str(args.get("action") or ""),
            utr=args.get("utr"),
            amount=args.get("amount"),
            payee=args.get("payee"),
            ordinal=args.get("ordinal"),
            reason=str(args.get("reason") or ""),
        )
        s["analysis"] = None
        return res

    def get_snapshot() -> Dict[str, Any]:
        txs = _session_transactions(s)
        flagged = [t for t in txs if t.get("selected_for_freeze")]
        total_dec = sum(
            (Decimal(str(t["amount"])) for t in flagged if t.get("amount") is not None),
            Decimal("0.00"),
        )
        total_float = float(total_dec.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP))
        primary_vpa = next((t.get("vpa") for t in flagged if t.get("vpa")), "")
        return {"flagged": flagged, "flagged_total": total_float, "primary_vpa": primary_vpa}

    async def on_freeze_tool(summary: str, docket_id: str) -> None:
        try:
            await freeze_session(session_id, summary, docket_id)
        except Exception as exc:
            log.warning("Background freeze skipped/failed for %s: %s", session_id, exc)

    await run_live_voice_bridge(
        websocket=websocket,
        session_id=session_id,
        api_key=_api_key(),
        on_freeze_tool=on_freeze_tool,
        on_transcript=on_transcript,
        on_correction=on_correction,
        get_session_snapshot=get_snapshot,
    )

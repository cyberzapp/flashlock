"""
Flashlock - FastAPI backend.

REST + `/ws/live/{session_id}` (Gemini 4 Live bridge) + `/ws/receiver` (bank / police desk feed).
Run:  ./.venv/bin/python -m uvicorn main:app --host 0.0.0.0 --port 8000
"""
from __future__ import annotations

import asyncio
import logging
import os
import time
import uuid
from datetime import datetime, timedelta, timezone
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
from utr_consensus import UTRConsensusTracker, format_utr_spaced, normalize_amount, normalize_utr  # noqa: E402

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
log = logging.getLogger("flashlock.main")

IST = timezone(timedelta(hours=5, minutes=30))

app = FastAPI(title="Flashlock Backend", version="1.0.0")
app.add_middleware(CORSMiddleware, allow_origins=["*"], allow_methods=["*"], allow_headers=["*"])

# ---------------------------------------------------------------------------
# In-memory state (RAM only - wiped on DELETE /api/session/{id})
# ---------------------------------------------------------------------------
SESSIONS: Dict[str, Dict[str, Any]] = {}
PDF_CACHE: Dict[str, bytes] = {}
RECEIVER_PACKETS: List[Dict[str, Any]] = []
RECEIVERS: Set[WebSocket] = set()

# Synced deterministic demo dataset (identical to FlowPay & Messages).
DEMO_DATASET = [
    {"payee": "CBI Safe Verification", "vpa": "legal.escrow9@okaxis", "amount": 84500,
     "utr": "635414079912", "minutes_ago": 3, "bank_name": "HDFC **** 4821", "app_source": "AD-HDFCBK"},
    {"payee": "Fast Settle Account", "vpa": "fast.settle22@ybl", "amount": 19500,
     "utr": "635414081144", "minutes_ago": 9, "bank_name": "HDFC **** 4821", "app_source": "AD-HDFCBK"},
    {"payee": "RBI Escrow Desk", "vpa": "rbi.verify.desk@okaxis", "amount": 24000,
     "utr": "635414085509", "minutes_ago": 14, "bank_name": "SBI **** 7710", "app_source": "VK-SBIBNK"},
    {"payee": "Kolkata Metro Rail", "vpa": "kmrc.ticket@okicici", "amount": 40,
     "utr": "635414072210", "minutes_ago": 21, "bank_name": "HDFC **** 4821", "app_source": "AD-HDFCBK"},
    {"payee": "Swiggy Instamart", "vpa": "swiggyupi@axisbank", "amount": 185,
     "utr": "635414068804", "minutes_ago": 46, "bank_name": "HDFC **** 4821", "app_source": "AD-HDFCBK"},
]
DEMO_TRANSCRIPT = (
    "user: আমাকে একজন CBI অফিসার ভিডিও কল করে বলল আমি digital arrest এ আছি, এখনই safe account এ টাকা পাঠাতে হবে। "
    "আমি FlowPay থেকে ₹84,500 পাঠিয়ে দিয়েছি। কী করব?\n"
    "ai: ভয় পাবেন না, আমি আপনার স্ক্রিন দেখতে পাচ্ছি। এখনই ফ্রিজ করে দিচ্ছি।"
)


def _now_ist() -> datetime:
    return datetime.now(IST)


def _new_session(session_id: Optional[str] = None) -> Dict[str, Any]:
    sid = session_id or uuid.uuid4().hex[:10]
    SESSIONS[sid] = {
        "session_id": sid,
        "created_at": time.time(),
        "tracker": UTRConsensusTracker(),
        "transcript": [],
        "coercion_clues": [],
        "images": [],
        "analysis": None,
        "dockets": [],
        "phone_transactions": [],
        "summary": "",
    }
    return SESSIONS[sid]


def _get_session(session_id: str, create: bool = False) -> Dict[str, Any]:
    s = SESSIONS.get(session_id)
    if s is None:
        if create:
            return _new_session(session_id)
        raise HTTPException(status_code=404, detail="session not found")
    return s


def _session_transactions(s: Dict[str, Any]) -> List[Dict[str, Any]]:
    """Merge consensus-tracked frames with phone-side transactions (phone flags win)."""
    resolved = {t["utr"]: dict(t) for t in s["tracker"].resolved()}
    for pt in s["phone_transactions"]:
        utr = pt.get("utr")
        if utr in resolved:
            if pt.get("selected_for_freeze") is not None:
                resolved[utr]["selected_for_freeze"] = pt["selected_for_freeze"]
        elif utr:
            resolved[utr] = dict(pt)
    return sorted(resolved.values(), key=lambda t: t.get("amount") or 0, reverse=True)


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


async def freeze_session(session_id: str, summary: str = "", docket_id: Optional[str] = None) -> Dict[str, Any]:
    """Analyse (if needed), build the < 5 MB evidence PDF and broadcast NEW_FREEZE_PACKET."""
    s = _get_session(session_id, create=True)
    txs = _session_transactions(s)
    if s["analysis"] is None or summary:
        s["analysis"] = await analyze_case_pipeline(_transcript_text(s), txs, s["coercion_clues"])
    analysis = s["analysis"]
    docket = docket_id or new_docket_id()
    packet = {
        "docket_id": docket,
        "session_id": session_id,
        "created_at": _now_ist().strftime("%d %b %Y, %I:%M:%S %p IST"),
        "summary": summary or analysis.get("summary") or s.get("summary") or "",
        "flagged": analysis.get("flagged", []),
        "pruned": analysis.get("pruned", []),
        "total_amount": analysis.get("total_amount", 0),
        "coercion_clues": analysis.get("coercion_clues", []),
        "legal_provisions": analysis.get("legal_provisions", []),
        "rbi_guidance": analysis.get("rbi_guidance", ""),
        "complaint_text": analysis.get("complaint_text", ""),
        "images": s["images"][-3:],
        "jurisdiction": "West Bengal / Kolkata",
    }
    pdf = await asyncio.to_thread(build_evidence_pdf, packet)
    PDF_CACHE[docket] = pdf
    s["dockets"].append(docket)
    public = {k: v for k, v in packet.items() if k != "images"}
    public.update({
        "pdf_url": f"/api/download/{docket}.pdf",
        "pdf_bytes": len(pdf),
        "utrs": [t.get("utr") for t in packet["flagged"]],
        "status": "FREEZE_REQUESTED",
        "engine": analysis.get("engine"),
    })
    RECEIVER_PACKETS.append(public)
    await _broadcast({"type": "NEW_FREEZE_PACKET", "packet": public})
    log.info("Freeze packet %s built (%d bytes, %d flagged)", docket, len(pdf), len(packet["flagged"]))
    return public


# ---------------------------------------------------------------------------
# Models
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
    raw_text: Optional[str] = None
    selected_for_freeze: Optional[bool] = None


class SyncPhoneDemoRequest(BaseModel):
    transactions: List[PhoneTransaction] = Field(default_factory=list)
    transcript: Optional[str] = None
    coercion_clues: List[str] = Field(default_factory=list)
    summary: Optional[str] = None


class FreezeRequest(BaseModel):
    summary: Optional[str] = None
    docket_id: Optional[str] = None


# ---------------------------------------------------------------------------
# REST routes
# ---------------------------------------------------------------------------
def _health() -> Dict[str, Any]:
    return {"status": "ok", "gemini_configured": gemini_configured(), "active_sessions": len(SESSIONS),
            "live_model": live_model_name(), "unary_model": os.getenv("GEMINI_MODEL") or "gemini-3.8-flash"}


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
function fmtInr(n){ return "INR " + Number(n || 0).toLocaleString("en-IN"); }
function esc(s){ return String(s || "").replace(/[&<>"]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c])); }
function render(){
  const feed = document.getElementById("feed");
  const list = Array.from(packets.values()).reverse();
  if(!list.length){ feed.innerHTML = '<div class="empty">Waiting for incoming emergency freeze packets from Flashlock mobile...</div>'; return; }
  feed.innerHTML = list.map(p => {
    const isLien = p.status === "LIEN_MARKED";
    const utrs = (p.utrs || []).map(u => '<span class="utr">UTR ' + esc(u) + '</span>').join("");
    return '<div class="card">' +
      '<div class="row"><span class="docket">' + esc(p.docket_id) + '</span>' +
      '<span class="badge ' + (isLien ? 'lien' : '') + '">' + esc(p.status) + '</span></div>' +
      '<div class="amount">' + fmtInr(p.total_amount) + '</div>' +
      '<div class="utrs">' + (utrs || '<span class="utr">No UTRs</span>') + '</div>' +
      '<div class="summary">' + esc(p.summary) + '</div>' +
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
function connect(){
  const proto = location.protocol === "https:" ? "wss:" : "ws:";
  const ws = new WebSocket(proto + "//" + location.host + "/ws/receiver");
  ws.onopen = () => { document.getElementById("status").textContent = "Live Receiver Connected"; };
  ws.onmessage = (ev) => {
    const msg = JSON.parse(ev.data);
    if(msg.type === "HELLO"){ (msg.packets || []).forEach(p => packets.set(p.docket_id, p)); render(); }
    else if(msg.packet){ packets.set(msg.packet.docket_id, msg.packet); render(); }
  };
  ws.onclose = () => { document.getElementById("status").textContent = "Reconnecting..."; setTimeout(connect, 1500); };
}
async function loadInitial(){
  try {
    const r = await fetch("/api/receiver/packets");
    const d = await r.json();
    (d.packets || []).forEach(p => packets.set(p.docket_id, p));
    render();
  } catch(_) {}
}
render();
loadInitial();
connect();
</script>
</body>
</html>"""


@app.get("/desk", response_class=HTMLResponse)
async def nodal_desk() -> HTMLResponse:
    import json
    initial_json = json.dumps(RECEIVER_PACKETS[-20:], ensure_ascii=False).replace("</", "<\\/")
    return HTMLResponse(content=DESK_HTML.replace("__INITIAL_PACKETS__", initial_json))


@app.post("/api/session/new")
async def session_new() -> Dict[str, Any]:
    s = _new_session()
    return {"session_id": s["session_id"], "created_at": s["created_at"]}


@app.delete("/api/session/{session_id}")
async def session_delete(session_id: str) -> Dict[str, Any]:
    s = SESSIONS.pop(session_id, None)
    if s is None:
        raise HTTPException(status_code=404, detail="session not found")
    wiped = 0
    for docket in s.get("dockets", []):
        if PDF_CACHE.pop(docket, None) is not None:
            wiped += 1
    s["tracker"].reset()
    s.clear()
    return {"wiped": True, "session_id": session_id, "pdfs_wiped": wiped}


@app.post("/api/scan-frame")
async def scan_frame(req: ScanFrameRequest) -> Dict[str, Any]:
    started = time.perf_counter()
    s = _get_session(req.session_id, create=True) if req.session_id else None
    result = await extract_frame_pipeline(req.image_base64)
    resolved: List[Dict[str, Any]] = []
    if s is not None:
        if result.get("transactions"):
            resolved = s["tracker"].ingest(result["transactions"])
            s["images"] = (s["images"] + [req.image_base64])[-3:]
            s["analysis"] = None
        else:
            resolved = s["tracker"].resolved()
        for clue in result.get("coercion_clues") or []:
            if clue not in s["coercion_clues"]:
                s["coercion_clues"].append(clue)
    else:
        tracker = UTRConsensusTracker()
        resolved = tracker.ingest(result.get("transactions") or [])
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
    """Create a session pre-seeded with the synced FlowPay/Messages demo dataset."""
    s = _new_session()
    now = _now_ist()
    frame = [{
        "utr": d["utr"], "amount": d["amount"], "payee": d["vpa"],
        "timestamp": (now - timedelta(minutes=d["minutes_ago"])).strftime("%I:%M %p IST"),
        "bank_name": d["bank_name"], "app_source": d["app_source"], "raw_text": d["payee"],
    } for d in DEMO_DATASET]
    s["tracker"].ingest(frame, frame_id="demo-1")
    s["transcript"].extend(DEMO_TRANSCRIPT.split("\n"))
    return {"session_id": s["session_id"], "transactions": s["tracker"].resolved(),
            "transcript": DEMO_TRANSCRIPT}


@app.post("/api/session/{session_id}/sync-phone-demo")
async def sync_phone_demo(session_id: str, req: SyncPhoneDemoRequest) -> Dict[str, Any]:
    s = _get_session(session_id, create=True)
    phone: List[Dict[str, Any]] = []
    for t in req.transactions:
        utr = normalize_utr(t.utr)
        if not utr:
            continue
        phone.append({
            "utr": utr, "utr_spaced": format_utr_spaced(utr), "amount": normalize_amount(t.amount),
            "payee": t.vpa or t.payee or "", "timestamp": t.timestamp or "", "bank_name": t.bank_name or "",
            "app_source": t.app_source or "", "raw_text": t.raw_text or t.payee or "",
            "selected_for_freeze": t.selected_for_freeze,
        })
    known = {p["utr"]: p for p in s["phone_transactions"]}
    for p in phone:
        known[p["utr"]] = p
    s["phone_transactions"] = list(known.values())
    if req.transcript:
        s["transcript"].append(req.transcript)
    for clue in req.coercion_clues:
        if clue not in s["coercion_clues"]:
            s["coercion_clues"].append(clue)
    if req.summary:
        s["summary"] = req.summary
    s["analysis"] = None
    return {"session_id": session_id, "transactions": _session_transactions(s)}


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
    return {"packets": RECEIVER_PACKETS[-100:]}


@app.post("/api/receiver/packets/{docket_id}/lien")
async def receiver_lien(docket_id: str) -> Dict[str, Any]:
    for p in RECEIVER_PACKETS:
        if p["docket_id"] == docket_id:
            p["status"] = "LIEN_MARKED"
            p["lien_marked_at"] = _now_ist().strftime("%d %b %Y, %I:%M:%S %p IST")
            await _broadcast({"type": "LIEN_MARKED", "docket_id": docket_id, "packet": p})
            return {"ok": True, "packet": p}
    raise HTTPException(status_code=404, detail="packet not found")


# ---------------------------------------------------------------------------
# WebSockets
# ---------------------------------------------------------------------------
@app.websocket("/ws/receiver")
async def ws_receiver(websocket: WebSocket) -> None:
    await websocket.accept()
    RECEIVERS.add(websocket)
    try:
        await websocket.send_json({"type": "HELLO", "packets": RECEIVER_PACKETS[-20:]})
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
            s["transcript"].append(f"{role}: {text}")
            s["transcript"][:] = s["transcript"][-400:]

    async def on_freeze_tool(summary: str, docket_id: str) -> None:
        try:
            await freeze_session(session_id, summary, docket_id)
        except Exception:
            log.exception("Background freeze failed for %s", session_id)

    await run_live_voice_bridge(websocket, session_id, _api_key(), on_freeze_tool, on_transcript)

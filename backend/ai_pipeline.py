"""
Flashlock - Non-blocking vision & case-analysis pipeline.

NON-BLOCKING INVARIANT: every Pillow computation and every synchronous
`client.models.generate_content(...)` call is executed through
`await asyncio.to_thread(...)` so the FastAPI asyncio event loop never blocks
the `/ws/live/{session_id}` full-duplex audio bridge.
"""
from __future__ import annotations

import asyncio
import base64
import io
import json
import logging
import os
import re
import time
from typing import Any, Dict, List, Optional

import httpx
from PIL import Image, ImageFilter, ImageStat

from utr_consensus import normalize_amount, normalize_utr

log = logging.getLogger("flashlock.ai")

SHARPNESS_MIN = 22.0
DEFAULT_MODEL = "gemini-3.8-flash"

BENIGN_KEYWORDS = (
    "metro", "swiggy", "zomato", "dairy", "milk", "chai", "tea", "auto", "uber", "ola",
    "blinkit", "zepto", "grocery", "instamart", "kmrc", "ticket",
)
SCAM_KEYWORDS = (
    "cbi", "rbi", "escrow", "verification", "verify", "legal", "settle", "police", "arrest",
    "customs", "court", "safe account", "desk",
)
COERCION_PATTERNS = {
    "digital_arrest": r"digital arrest|ডিজিটাল অ্যারেস্ট|डिजिटल अरेस्ट|arrest",
    "impersonating_cbi": r"\bcbi\b|সিবিআই|सीबीआई",
    "impersonating_rbi": r"\brbi\b|আরবিআই|आरबीआई",
    "impersonating_police": r"police|পুলিশ|पुलिस",
    "urgency_pressure": r"urgent|immediately|right now|এখনই|তাড়াতাড়ি|तुरंत|अभी",
    "safe_account_transfer": r"safe account|escrow|verification account|নিরাপদ অ্যাকাউন্ট|सेफ अकाउंट",
    "video_call_threat": r"video call|ভিডিও কল|वीडियो कॉल",
}

LEGAL_PROVISIONS = [
    {"section": "BNS Sec 319(2)", "description": "Cheating by personation - impersonating CBI / RBI / police officials."},
    {"section": "BNS Sec 318(4)", "description": "Cheating and dishonestly inducing delivery of property (funds transferred under deception)."},
    {"section": "IT Act Sec 66D", "description": "Cheating by personation using a computer resource / communication device."},
]
RBI_GUIDANCE = (
    "RBI Circular DBR.No.Leg.BC.78/09.07.005/2017-18 (Customer Protection - Limiting Liability in "
    "Unauthorised Electronic Banking Transactions): reported within 3 working days, the customer has "
    "zero liability for third-party fraud. Request immediate Layer-1 lien / debit freeze on the "
    "beneficiary accounts for the UTRs listed."
)

_client = None


def _api_key() -> str:
    key = (os.getenv("GEMINI_API_KEY") or "").strip()
    if not key or key.upper().startswith("PASTE") or key.startswith("<"):
        return ""
    return key


def gemini_configured() -> bool:
    return bool(_api_key())


def _unary_model() -> str:
    return os.getenv("GEMINI_MODEL") or DEFAULT_MODEL


def get_client():
    """Lazily build a google-genai client (AI Studio key; never vertexai=True)."""
    global _client
    if _client is None and gemini_configured():
        from google import genai
        _client = genai.Client(api_key=_api_key())
    return _client


def _strip_b64(image_base64: str) -> bytes:
    if "," in image_base64[:64]:
        image_base64 = image_base64.split(",", 1)[1]
    return base64.b64decode(image_base64)


# ---------------------------------------------------------------------------
# Sharpness gate (Pillow) - run via asyncio.to_thread
# ---------------------------------------------------------------------------
def compute_sharpness_pillow(image_base64: str) -> float:
    """Grayscale 640x640 + FIND_EDGES -> edge variance. < 22.0 means blurred."""
    raw = _strip_b64(image_base64)
    img = Image.open(io.BytesIO(raw)).convert("L").resize((640, 640))
    # Crop a 2px frame after filtering: FIND_EDGES fabricates edges on the image border.
    edges = img.filter(ImageFilter.FIND_EDGES).crop((2, 2, 638, 638))
    return float(ImageStat.Stat(edges).var[0])


def _parse_json(text: str) -> Dict[str, Any]:
    if not text:
        return {}
    text = text.strip()
    fence = re.search(r"```(?:json)?\s*(.*?)```", text, re.S)
    if fence:
        text = fence.group(1)
    try:
        return json.loads(text)
    except Exception:
        m = re.search(r"\{.*\}", text, re.S)
        if m:
            try:
                return json.loads(m.group(0))
            except Exception:
                return {}
    return {}


def _normalize_transactions(items: Any) -> List[Dict[str, Any]]:
    out: List[Dict[str, Any]] = []
    for t in items or []:
        if not isinstance(t, dict):
            continue
        utr = normalize_utr(t.get("utr"))
        amount = normalize_amount(t.get("amount"))
        if not utr and amount is None:
            continue
        out.append({
            "utr": utr,
            "amount": amount,
            "payee": str(t.get("payee") or "").strip(),
            "timestamp": str(t.get("timestamp") or "").strip(),
            "bank_name": str(t.get("bank_name") or "").strip(),
            "app_source": str(t.get("app_source") or "").strip(),
            "raw_text": str(t.get("raw_text") or "").strip()[:240],
        })
    return out


EXTRACT_PROMPT = """You are a forensic OCR engine for Indian UPI payment screens (FlowPay / GPay / PhonePe / Paytm / bank SMS).
Read the screenshot and return STRICT JSON only:
{
  "transactions": [
    {"utr": "12-digit UPI transaction / reference number, digits only",
     "amount": "number in INR, no symbol",
     "payee": "beneficiary name or VPA (UPI ID)",
     "timestamp": "time/date exactly as shown",
     "bank_name": "debited bank if shown",
     "app_source": "app or SMS sender shown",
     "raw_text": "the exact text line(s) you read for this transaction"}
  ],
  "coercion_clues": ["short phrases indicating digital-arrest / impersonation / urgency pressure, if any"]
}
Rules: never invent digits. If a UTR is partially unreadable, omit that transaction's utr field.
Return {"transactions": [], "coercion_clues": []} when nothing is visible."""


def _gemini_extract_sync(jpg: bytes) -> Dict[str, Any]:
    from google.genai import types
    client = get_client()
    resp = client.models.generate_content(
        model=_unary_model(),
        contents=[types.Part.from_bytes(data=jpg, mime_type="image/jpeg"), EXTRACT_PROMPT],
        config=types.GenerateContentConfig(response_mime_type="application/json", temperature=0.0),
    )
    return _parse_json(getattr(resp, "text", "") or "")


async def extract_frame_pipeline(image_base64: str) -> Dict[str, Any]:
    """A100 Colab `/extract-frame` primary -> gemini-3.8-flash JSON extraction fallback."""
    started = time.perf_counter()
    try:
        sharpness = await asyncio.to_thread(compute_sharpness_pillow, image_base64)
    except Exception as exc:
        return {"ok": False, "dropped": True, "reason": f"invalid image: {exc}", "transactions": [],
                "coercion_clues": [], "sharpness": 0.0}
    if sharpness < SHARPNESS_MIN:
        return {"ok": True, "dropped": True, "reason": "blurred", "sharpness": round(sharpness, 2),
                "transactions": [], "coercion_clues": [],
                "latency_ms": int((time.perf_counter() - started) * 1000)}

    a100 = (os.getenv("A100_BASE_URL") or "").strip().rstrip("/")
    if a100:
        try:
            async with httpx.AsyncClient(timeout=4.0) as hc:
                r = await hc.post(f"{a100}/extract-frame", json={"image_base64": image_base64})
                if r.status_code == 200:
                    data = r.json()
                    return {"ok": True, "dropped": False, "source": "a100", "sharpness": round(sharpness, 2),
                            "transactions": _normalize_transactions(data.get("transactions")),
                            "coercion_clues": list(data.get("coercion_clues") or []),
                            "latency_ms": int((time.perf_counter() - started) * 1000)}
        except Exception as exc:  # fall through to Gemini
            log.warning("A100 extract-frame failed: %s", exc)

    if not gemini_configured():
        return {"ok": False, "dropped": False, "source": "none", "reason": "GEMINI_API_KEY not configured",
                "sharpness": round(sharpness, 2), "transactions": [], "coercion_clues": [],
                "latency_ms": int((time.perf_counter() - started) * 1000)}
    try:
        jpg = _strip_b64(image_base64)
        data = await asyncio.to_thread(_gemini_extract_sync, jpg)
        return {"ok": True, "dropped": False, "source": _unary_model(), "sharpness": round(sharpness, 2),
                "transactions": _normalize_transactions(data.get("transactions")),
                "coercion_clues": [str(c) for c in (data.get("coercion_clues") or [])][:12],
                "latency_ms": int((time.perf_counter() - started) * 1000)}
    except Exception as exc:
        log.warning("Gemini extract failed: %s", exc)
        return {"ok": False, "dropped": False, "source": "error", "reason": str(exc)[:300],
                "sharpness": round(sharpness, 2), "transactions": [], "coercion_clues": [],
                "latency_ms": int((time.perf_counter() - started) * 1000)}


# ---------------------------------------------------------------------------
# Case analysis
# ---------------------------------------------------------------------------
def _is_benign(tx: Dict[str, Any]) -> bool:
    text = " ".join(str(tx.get(k) or "") for k in ("payee", "raw_text", "app_source")).lower()
    amount = tx.get("amount")
    if any(k in text for k in BENIGN_KEYWORDS):
        return True
    return amount is not None and int(amount) < 500


def detect_coercion(transcript: str) -> List[str]:
    found = []
    low = (transcript or "").lower()
    for label, pattern in COERCION_PATTERNS.items():
        if re.search(pattern, low, re.I):
            found.append(label)
    return found


def _complaint_text(flagged: List[Dict[str, Any]], clues: List[str], transcript: str) -> str:
    total = sum(int(t.get("amount") or 0) for t in flagged)
    lines = []
    for t in flagged:
        lines.append(
            f"- UTR {t.get('utr_spaced') or t.get('utr')} : INR {int(t.get('amount') or 0):,} to "
            f"{t.get('payee') or 'unknown beneficiary'} ({t.get('timestamp') or 'time as per bank record'})")
    clue_text = ", ".join(c.replace("_", " ") for c in clues) or "impersonation and urgency pressure"
    return (
        "To,\nThe Officer-in-Charge, Cyber Crime Police Station, Kolkata, West Bengal.\n"
        "Subject: Urgent request to freeze fraudulently transferred funds (Online Financial Fraud - UPI).\n"
        f"Sir/Madam, I am a victim of an online financial fraud. Callers posing as government officials used "
        f"{clue_text} to coerce me into transferring a total of INR {total:,} through UPI in the last few minutes. "
        "The fraudulent transfers are:\n" + "\n".join(lines) + "\n"
        "I request immediate Layer-1 lien / debit freeze on the beneficiary accounts under the 1930 golden-hour "
        "protocol, registration of an FIR under BNS Sec 319(2), BNS Sec 318(4) and IT Act Sec 66D, and "
        "restoration of the frozen amount as per RBI Circular DBR.No.Leg.BC.78. "
        "Benign daily spends visible on my statement are excluded from this request.\n"
        "Yours faithfully,\nThe Complainant (via Flashlock)"
    )


def _heuristic_analyze(transcript: str, transactions: List[Dict[str, Any]],
                       coercion_clues: Optional[List[str]] = None) -> Dict[str, Any]:
    flagged, pruned = [], []
    for tx in transactions or []:
        if tx.get("selected_for_freeze") is False or _is_benign(tx):
            pruned.append(tx)
        else:
            flagged.append(tx)
    clues = list(dict.fromkeys(list(coercion_clues or []) + detect_coercion(transcript)))
    total = sum(int(t.get("amount") or 0) for t in flagged)
    return {
        "engine": "heuristic",
        "flagged": flagged,
        "pruned": pruned,
        "total_amount": total,
        "coercion_clues": clues,
        "legal_provisions": LEGAL_PROVISIONS,
        "rbi_guidance": RBI_GUIDANCE,
        "summary": (f"{len(flagged)} suspicious UPI transfer(s) totalling INR {total:,} isolated; "
                    f"{len(pruned)} benign daily spend(s) excluded."),
        "complaint_text": _complaint_text(flagged, clues, transcript),
    }


ANALYZE_PROMPT = """You are an Indian cyber-crime case analyst. Given a victim transcript (may be Bengali/Hindi/English)
and transactions, return STRICT JSON:
{"flagged_utrs": ["12-digit UTRs that are scam transfers"],
 "pruned_utrs": ["12-digit UTRs that are benign daily spends (metro, swiggy, zomato, chai, groceries, < 500 INR)"],
 "coercion_clues": ["short labels"],
 "summary": "one-sentence English case summary",
 "complaint_text": "formal English complaint to Cyber Crime Police Station Kolkata citing BNS Sec 319(2), BNS Sec 318(4), IT Act Sec 66D and RBI Circular DBR.No.Leg.BC.78; list each flagged UTR with amount and beneficiary"}
"""


def _gemini_analyze_sync(transcript: str, transactions: List[Dict[str, Any]], clues: List[str]) -> Dict[str, Any]:
    from google.genai import types
    client = get_client()
    payload = json.dumps({"transcript": transcript[-6000:], "transactions": transactions,
                          "coercion_clues": clues}, ensure_ascii=False)
    resp = client.models.generate_content(
        model=_unary_model(),
        contents=[ANALYZE_PROMPT, payload],
        config=types.GenerateContentConfig(response_mime_type="application/json", temperature=0.2),
    )
    return _parse_json(getattr(resp, "text", "") or "")


async def analyze_case_pipeline(transcript: str, transactions: List[Dict[str, Any]],
                                coercion_clues: Optional[List[str]] = None) -> Dict[str, Any]:
    heuristic = _heuristic_analyze(transcript, transactions, coercion_clues)
    if not gemini_configured() or not transactions:
        return heuristic
    try:
        data = await asyncio.wait_for(
            asyncio.to_thread(_gemini_analyze_sync, transcript, transactions, list(coercion_clues or [])),
            timeout=20.0)
        flagged_set = {normalize_utr(u) for u in (data.get("flagged_utrs") or [])} - {None}
        if not flagged_set:
            return heuristic
        flagged = [t for t in transactions if t.get("utr") in flagged_set and t.get("selected_for_freeze") is not False]
        pruned = [t for t in transactions if t not in flagged]
        if not flagged:
            return heuristic
        clues = list(dict.fromkeys(list(coercion_clues or []) + [str(c) for c in (data.get("coercion_clues") or [])]
                                   + detect_coercion(transcript)))
        total = sum(int(t.get("amount") or 0) for t in flagged)
        return {
            "engine": _unary_model(),
            "flagged": flagged,
            "pruned": pruned,
            "total_amount": total,
            "coercion_clues": clues,
            "legal_provisions": LEGAL_PROVISIONS,
            "rbi_guidance": RBI_GUIDANCE,
            "summary": str(data.get("summary") or heuristic["summary"]),
            "complaint_text": str(data.get("complaint_text") or _complaint_text(flagged, clues, transcript)),
        }
    except Exception as exc:
        log.warning("Gemini analysis failed, using heuristic: %s", exc)
        return heuristic

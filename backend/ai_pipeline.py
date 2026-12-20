"""
Flashlock - Non-blocking vision & case-analysis pipeline.

NON-BLOCKING INVARIANT: every Pillow computation and every synchronous
`client.models.generate_content(...)` call runs through `await asyncio.to_thread(...)`
so FastAPI's asyncio event loop never stalls `/ws/live/{session_id}` audio streaming.

Regression invariants enforced:
  * Exact decimal INR amounts preserved (`499.75` stays `499.75`, never rounded to `500`).
  * Explicit user selection (`user_override=True` or `selected_for_freeze=True`) ALWAYS wins,
    even for small scams such as INR 99.
  * If the Gemini model explicitly returns `flagged_utrs: []`, that decision is honored
    instead of falling back to heuristics and falsely flagging INR 84,500.
  * Failed, pending, and refunded transactions are excluded unless explicitly overridden.
  * Sensitive fields (OTPs, PINs, PAN, Aadhaar, 16-digit cards) are redacted before LLM calls.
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
from decimal import Decimal, ROUND_HALF_UP
from typing import Any, Dict, List, Optional

import httpx
from PIL import Image, ImageFilter, ImageStat
from rank_fallback import add_review

from reconciliation import (
    detect_tx_status,
    format_inr_exact,
    is_benign_heuristic,
    normalize_amount,
    normalize_utr,
    redact_sensitive_text,
)

log = logging.getLogger("flashlock.ai")

SHARPNESS_MIN = 22.0
DEFAULT_MODEL = "gemini-3.8-flash"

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
    global _client
    if _client is None and gemini_configured():
        from google import genai
        _client = genai.Client(api_key=_api_key())
    return _client


def _strip_b64(image_base64: str) -> bytes:
    if "," in image_base64[:64]:
        image_base64 = image_base64.split(",", 1)[1]
    return base64.b64decode(image_base64)


def compute_sharpness_pillow(image_base64: str) -> float:
    """Grayscale 640x640 + FIND_EDGES -> edge variance (2px border cropped). < 22.0 means blurred."""
    raw = _strip_b64(image_base64)
    img = Image.open(io.BytesIO(raw)).convert("L").resize((640, 640))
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
        raw_text = redact_sensitive_text(str(t.get("raw_text") or "").strip())[:240]
        payee = redact_sensitive_text(str(t.get("payee") or "").strip())
        vpa = str(t.get("vpa") or "").strip()
        if not vpa and "@" in payee:
            vpa = payee
        out.append({
            "utr": utr,
            "amount": amount,
            "payee": payee,
            "vpa": vpa,
            "timestamp": str(t.get("timestamp") or "").strip(),
            "bank_name": str(t.get("bank_name") or "").strip(),
            "app_source": str(t.get("app_source") or "vision").strip(),
            "status": detect_tx_status(t.get("status"), f"{raw_text} {payee}"),
            "raw_text": raw_text,
        })
    return out


EXTRACT_PROMPT = """You are a forensic OCR engine for Indian UPI payment screens (FlowPay / GPay / PhonePe / Paytm / bank SMS).
Read the screenshot and return STRICT JSON only:
{
  "transactions": [
    {"utr": "12-digit UPI transaction / reference number, digits only",
     "amount": "exact decimal number in INR (e.g. 499.75 or 84500), no symbol",
     "payee": "beneficiary name",
     "vpa": "beneficiary UPI ID if shown",
     "timestamp": "time/date exactly as shown",
     "bank_name": "debited bank if shown",
     "app_source": "app or SMS sender shown",
     "status": "completed | pending | failed | refunded",
     "raw_text": "exact visible line(s) for this transaction (NEVER include OTPs, PINs, card numbers, PAN, or Aadhaar)"}
  ],
  "coercion_clues": ["short phrases indicating digital-arrest / impersonation / urgency pressure, if any"]
}
Rules: never invent digits or round decimal paise. Return {"transactions": [], "coercion_clues": []} when nothing is visible."""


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
        except Exception as exc:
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
                "coercion_clues": [redact_sensitive_text(str(c)) for c in (data.get("coercion_clues") or [])][:12],
                "latency_ms": int((time.perf_counter() - started) * 1000)}
    except Exception as exc:
        log.warning("Gemini extract failed: %s", exc)
        return {"ok": False, "dropped": False, "source": "error", "reason": str(exc)[:300],
                "sharpness": round(sharpness, 2), "transactions": [], "coercion_clues": [],
                "latency_ms": int((time.perf_counter() - started) * 1000)}


def detect_coercion(transcript: str) -> List[str]:
    found = []
    low = (transcript or "").lower()
    for label, pattern in COERCION_PATTERNS.items():
        if re.search(pattern, low, re.I):
            found.append(label)
    return found


def _sum_exact(txs: List[Dict[str, Any]]) -> float:
    total = Decimal("0.00")
    for t in txs:
        amt = normalize_amount(t.get("amount"))
        if amt is not None:
            total += Decimal(str(amt))
    return float(total.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP))


def _complaint_text(flagged: List[Dict[str, Any]], clues: List[str], transcript: str) -> str:
    if not flagged:
        return "No suspicious transactions have been confirmed for freezing yet."
    total = _sum_exact(flagged)
    lines = []
    for t in flagged:
        who = t.get("payee") or t.get("vpa") or "unknown beneficiary"
        if t.get("vpa") and t["vpa"] not in who:
            who = f"{who} ({t['vpa']})"
        lines.append(
            f"- UTR {t.get('utr_spaced') or t.get('utr')} : {format_inr_exact(t.get('amount'))} to "
            f"{who} ({t.get('timestamp') or 'time as per bank record'})")
    clue_text = ", ".join(c.replace("_", " ") for c in clues) or "impersonation and urgency pressure"
    return (
        "To,\nThe Officer-in-Charge, Cyber Crime Police Station, Kolkata, West Bengal.\n"
        "Subject: Urgent request to freeze fraudulently transferred funds (Online Financial Fraud - UPI).\n"
        f"Sir/Madam, I am a victim of an online financial fraud. Callers used "
        f"{clue_text} to coerce me into transferring a total of {format_inr_exact(total)} through UPI. "
        "The fraudulent transfers are:\n" + "\n".join(lines) + "\n"
        "I request immediate Layer-1 lien / debit freeze on the beneficiary accounts under the 1930 golden-hour "
        "protocol, registration of an FIR under BNS Sec 319(2), BNS Sec 318(4) and IT Act Sec 66D, and "
        "restoration of the frozen amount as per RBI Circular DBR.No.Leg.BC.78. "
        "Benign, failed, pending, refunded, and user-excluded transactions are omitted from this request.\n"
        "Yours faithfully,\nThe Complainant (via Flashlock)"
    )


def _should_flag_offline(tx: Dict[str, Any]) -> bool:
    """
    Offline classification with strict precedence:
      1. Explicit user override (`user_override` or explicit `selected_for_freeze`) ALWAYS wins
         (e.g. a user explicitly selecting a Rs 99 scam is ALWAYS flagged!).
      2. Failed / pending / refunded / linked-refund transfers are excluded automatically.
      3. Otherwise benign heuristic applies.
    """
    override = tx.get("user_override")
    if override is True:
        return True
    if override is False:
        return False

    explicit_sel = tx.get("selected_for_freeze")
    if explicit_sel is True:
        return True
    if explicit_sel is False:
        return False

    status = str(tx.get("status") or "completed").lower()
    if status in ("failed", "pending", "refunded", "reversed") or tx.get("linked_refund_utr"):
        return False

    return not is_benign_heuristic(
        str(tx.get("payee") or ""),
        str(tx.get("vpa") or ""),
        str(tx.get("raw_text") or ""),
        normalize_amount(tx.get("amount")),
    )


def _heuristic_analyze(transcript: str, transactions: List[Dict[str, Any]],
                       coercion_clues: Optional[List[str]] = None) -> Dict[str, Any]:
    flagged, pruned = [], []
    for tx in transactions or []:
        if _should_flag_offline(tx):
            flagged.append(tx)
        else:
            pruned.append(tx)
    clues = list(dict.fromkeys(list(coercion_clues or []) + detect_coercion(transcript)))
    total = _sum_exact(flagged)
    return {
        "engine": "heuristic",
        "flagged": flagged,
        "pruned": pruned,
        "total_amount": total,
        "total_amount_formatted": format_inr_exact(total),
        "coercion_clues": clues,
        "legal_provisions": LEGAL_PROVISIONS,
        "rbi_guidance": RBI_GUIDANCE,
        "summary": (
            f"{len(flagged)} suspicious UPI transfer(s) totalling {format_inr_exact(total)} isolated; "
            f"{len(pruned)} benign/non-actionable transfer(s) excluded."
            if flagged
            else "No suspicious transfers flagged for freezing."
        ),
        "complaint_text": _complaint_text(flagged, clues, transcript),
    }


ANALYZE_PROMPT = """You are an Indian cyber-crime case analyst. Given a victim transcript (may be Bengali/Hindi/English)
and reconciled transactions, return STRICT JSON:
{"flagged_utrs": ["12-digit UTRs that are confirmed/suspicious scam transfers; MAY BE EMPTY [] if none are suspicious"],
 "pruned_utrs": ["12-digit UTRs that are benign spends, failed/pending/refunded, or excluded by the user"],
 "coercion_clues": ["short labels"],
 "summary": "one-sentence English case summary with exact INR amounts (never round paise)",
 "complaint_text": "formal English complaint to Cyber Crime Police Station Kolkata citing BNS Sec 319(2), BNS Sec 318(4), IT Act Sec 66D and RBI Circular DBR.No.Leg.BC.78; list each flagged UTR with exact amount and beneficiary"}
Respect user_override=true (ALWAYS include) and user_override=false (ALWAYS exclude). Exclude failed/pending/refunded unless user_override=true.
If NO transactions are suspicious, return "flagged_utrs": [] explicitly."""


def _gemini_analyze_sync(transcript: str, transactions: List[Dict[str, Any]], clues: List[str]) -> Dict[str, Any]:
    from google.genai import types
    client = get_client()
    redacted_transcript = redact_sensitive_text(transcript[-6000:])
    payload = json.dumps({"transcript": redacted_transcript, "transactions": transactions,
                          "coercion_clues": clues}, ensure_ascii=False)
    resp = client.models.generate_content(
        model=_unary_model(),
        contents=[ANALYZE_PROMPT, payload],
        config=types.GenerateContentConfig(response_mime_type="application/json", temperature=0.1),
    )
    return _parse_json(getattr(resp, "text", "") or "")


async def analyze_case_pipeline(transcript: str, transactions: List[Dict[str, Any]],
                                coercion_clues: Optional[List[str]] = None) -> Dict[str, Any]:
    txs = list(transactions or [])
    heuristic = _heuristic_analyze(transcript, txs, coercion_clues)
    if not txs:
        return heuristic
    if not gemini_configured():
        return await add_review(heuristic, transcript, txs)

    try:
        data = await asyncio.wait_for(
            asyncio.to_thread(_gemini_analyze_sync, transcript, txs, list(coercion_clues or [])),
            timeout=20.0)
        # Honor an explicit `flagged_utrs` list from the model EVEN WHEN IT IS EMPTY `[]`!
        # Never fall back to heuristic and falsely flag INR 84,500 when the model explicitly found 0 scams.
        if not isinstance(data, dict) or not isinstance(data.get("flagged_utrs"), list):
            return await add_review(heuristic, transcript, txs)

        model_flagged_set = {normalize_utr(u) for u in data["flagged_utrs"]} - {None}
        flagged: List[Dict[str, Any]] = []
        pruned: List[Dict[str, Any]] = []
        for t in txs:
            override = t.get("user_override")
            status = str(t.get("status") or "completed").lower()
            if override is True:
                flagged.append(t)
            elif override is False:
                pruned.append(t)
            elif status in ("failed", "pending", "refunded", "reversed") or t.get("linked_refund_utr"):
                pruned.append(t)
            elif t.get("utr") in model_flagged_set:
                flagged.append(t)
            else:
                pruned.append(t)

        clues = list(dict.fromkeys(
            list(coercion_clues or [])
            + [redact_sensitive_text(str(c)) for c in (data.get("coercion_clues") or [])]
            + detect_coercion(transcript)
        ))
        total = _sum_exact(flagged)
        summary = (
            str(data.get("summary") or "").strip()
            or (
                f"{len(flagged)} suspicious UPI transfer(s) totalling {format_inr_exact(total)} isolated; "
                f"{len(pruned)} transfer(s) excluded."
                if flagged
                else "No suspicious transfers flagged for freezing."
            )
        )
        complaint = (
            str(data.get("complaint_text") or "").strip()
            if flagged
            else "No suspicious transactions have been confirmed for freezing."
        )
        if flagged and not complaint:
            complaint = _complaint_text(flagged, clues, transcript)

        return {
            "engine": _unary_model(),
            "flagged": flagged,
            "pruned": pruned,
            "total_amount": total,
            "total_amount_formatted": format_inr_exact(total),
            "coercion_clues": clues,
            "legal_provisions": LEGAL_PROVISIONS,
            "rbi_guidance": RBI_GUIDANCE,
            "summary": summary,
            "complaint_text": complaint,
        }
    except Exception as exc:
        log.warning("Gemini analysis failed (%s), using heuristic", type(exc).__name__)
        return await add_review(heuristic, transcript, txs)

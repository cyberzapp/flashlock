"""Optional advisory review. Never modifies selections, totals, or the evidence PDF."""
import asyncio
from decimal import Decimal
import logging
import os
import re

import httpx

from reconciliation import normalize_amount, redact_sensitive_text

MODEL = "flashlock-pilot-01"
TIMEOUT = 1.5
log = logging.getLogger("flashlock.rank")


async def _request(port, body):
    async with httpx.AsyncClient(trust_env=False, timeout=TIMEOUT) as client:
        response = await client.post(f"http://127.0.0.1:{port}/rank-transactions", json=body)
        response.raise_for_status()
        return response.json()


async def add_review(analysis, transcript, transactions):
    port = os.getenv("FLASHLOCK_RANKER_PORT", "").strip()
    if not port or not transcript:
        return analysis
    try:
        # Only speaker-tagged user turns if dialogue is present. Phone sync also
        # accepts a plain user transcript. Keep transaction metadata local.
        turns = re.findall(r"(?im)^user:[ \t]*([^\n]*)", transcript)
        text = " ".join(turns) if turns else transcript
        if not turns and re.search(r"(?im)^(ai|assistant):", transcript):
            return analysis
        text = redact_sensitive_text(text).strip()
        text = re.sub(r"\S+@\S+|\b\d{10,}\b", "[redacted]", text)
        if not text or len(text) > 4000 or len(transactions) > 100:
            return analysis
        rows, refs = [], {}
        for tx in transactions:
            amount = normalize_amount(tx.get("amount"))
            if not tx.get("utr") or not amount or tx.get("linked_refund_utr"):
                continue
            if str(tx.get("status") or "completed").lower() != "completed":
                continue
            paise = int(Decimal(str(amount)) * 100)
            if 0 < paise < 10**13:
                key = str(len(rows))
                rows.append({"id": key, "amount_paise": paise})
                refs[key] = tx["utr"]
        if not rows:
            return analysis
        data = await asyncio.wait_for(_request(int(port), {"text": text, "rows": rows}), TIMEOUT)
        if data["model"] != MODEL or not isinstance(data["candidates"], list):
            return analysis
        suggestions = []
        for item in data["candidates"]:
            label = item["suggestion"]
            if label not in ("disputed", "excluded", "unclear") or item["review_required"] is not True:
                return analysis
            suggestions.append({"utr": refs.pop(item["id"]), "suggestion": label})
        if refs:
            return analysis
        return {**analysis, "review": {"model": MODEL, "review_required": True,
                                      "suggestions": suggestions}}
    except Exception as exc:
        log.warning("Local review skipped (%s)", type(exc).__name__)
        return analysis

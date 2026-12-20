"""
Flashlock - Intelligent Evidence Reconciliation & Privacy Redaction Engine.

Handles:
  * Exact decimal INR precision (e.g. 499.75 never rounded to 500 or truncated to 499)
  * Duplicate transaction merging across apps (FlowPay + Bank SMS + Vision OCR)
  * Weighted per-digit OCR consensus (higher trust for Bank SMS & Accessibility than Vision OCR)
  * Preserving multiple genuine payments to the same beneficiary (distinct UTR or distinct amount/time)
  * Transaction status tracking: completed, pending, failed, refunded, reversed (+ refund linking)
  * Conflict detection across sources (amount/status/payee mismatch)
  * Field-level confidence & source provenance
  * Conversational user corrections (include / exclude by UTR, amount, payee, or ordinal)
  * Privacy-first sensitive data redaction (Aadhaar, PAN, 16-digit cards, OTP, CVV, PIN)
"""
from __future__ import annotations

import re
import threading
import time
from collections import Counter
from dataclasses import dataclass, field
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from typing import Any, Dict, Iterable, List, Optional, Tuple

UTR_LEN = 12
_DIGITS = re.compile(r"\D+")

# Privacy redaction patterns (never redact valid 12-digit UPI UTRs!)
_OTP_RE = re.compile(r"(?i)\b(otp|one[\s-]*time[\s-]*password|verification\s*code|passcode|mpin|upi\s*pin|pin|cvv)\s*[:=\-#]?\s*(\d{3,8})\b")
_PAN_RE = re.compile(r"\b([A-Z]{5}\d{4}[A-Z])\b")
_AADHAAR_RE = re.compile(r"(?i)(aadhaar|aadhar|uidai|uid)\s*[:=\-#]?\s*(\d{4}[\s-]?\d{4}[\s-]?\d{4})")
_CARD16_RE = re.compile(r"\b(\d{4})[\s-]?(\d{4})[\s-]?(\d{4})[\s-]?(\d{4})\b")

SOURCE_TRUST = {
    "bank_sms": 3.0,
    "notif": 3.0,
    "messages": 2.8,
    "accessibility": 2.5,
    "phone": 2.5,
    "flowpay": 2.5,
    "user": 3.5,
    "vision": 1.2,
    "a100": 1.5,
    "unknown": 1.0,
}

BENIGN_KEYWORDS = (
    "metro", "swiggy", "zomato", "dairy", "milk", "chai", "tea", "auto", "uber", "ola",
    "blinkit", "zepto", "grocery", "instamart", "kmrc", "ticket",
)

STATUS_KEYWORDS = (
    ("refunded", re.compile(r"\b(refunded|refund\s+credited|reversed|reversal|credited\s+back|chargeback)\b", re.I)),
    ("failed", re.compile(r"\b(failed|declined|unsuccessful|could\s+not\s+be\s+processed|payment\s+failed)\b", re.I)),
    ("pending", re.compile(r"\b(pending|processing|awaiting|in\s+progress|under\s+process)\b", re.I)),
    ("completed", re.compile(r"\b(completed|paid|debited|sent|successful|success)\b", re.I)),
)


def redact_sensitive_text(text: str) -> str:
    """Redact OTPs, PINs, CVVs, PANs, Aadhaar numbers, and 16-digit card numbers (preserving 12-digit UTRs)."""
    if not text:
        return ""
    out = _OTP_RE.sub(lambda m: f"{m.group(1)}: [REDACTED]", text)
    out = _PAN_RE.sub("[REDACTED-PAN]", out)
    out = _AADHAAR_RE.sub(lambda m: f"{m.group(1)}: [REDACTED-AADHAAR]", out)
    out = _CARD16_RE.sub(lambda m: f"XXXX-XXXX-XXXX-{m.group(4)}", out)
    return out


def normalize_utr(raw: Any) -> Optional[str]:
    if raw is None:
        return None
    text = str(raw).strip().upper()
    text = (
        text.replace("O", "0")
        .replace("D", "0")
        .replace("I", "1")
        .replace("L", "1")
        .replace("S", "5")
        .replace("B", "8")
        .replace("Z", "2")
    )
    digits = _DIGITS.sub("", text)
    return digits if len(digits) == UTR_LEN else None


def normalize_amount(raw: Any) -> Optional[float]:
    """Parse exact INR amount keeping paise precision (e.g. 499.75 -> 499.75, NEVER rounded to 500!)."""
    if raw is None or isinstance(raw, bool):
        return None
    try:
        if isinstance(raw, Decimal):
            val = raw
        elif isinstance(raw, (int, float)):
            val = Decimal(str(raw))
        else:
            text = str(raw).replace(",", "").replace("INR", "").replace("Rs.", "").replace("Rs", "")
            text = text.replace("\u20b9", "").strip()
            m = re.search(r"\d+(?:\.\d{1,2})?", text)
            if not m:
                return None
            val = Decimal(m.group(0))
        quantized = val.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
        return float(quantized)
    except (InvalidOperation, ValueError):
        return None


def format_inr_exact(amount: Any) -> str:
    """Format exact INR with Indian grouping and paise only when non-zero (499.75 -> 'INR 499.75', 104000 -> 'INR 1,04,000')."""
    val = normalize_amount(amount)
    if val is None:
        return "INR -"
    dec = Decimal(str(val)).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
    whole_str, frac_str = f"{dec:.2f}".split(".")
    if len(whole_str) > 3:
        last3 = whole_str[-3:]
        rest = whole_str[:-3]
        parts = []
        while len(rest) > 2:
            parts.append(rest[-2:])
            rest = rest[:-2]
        if rest:
            parts.append(rest)
        parts.reverse()
        grouped = ",".join(parts) + "," + last3
    else:
        grouped = whole_str
    return f"INR {grouped}.{frac_str}" if frac_str != "00" else f"INR {grouped}"


def normalize_payee(raw: Any) -> str:
    return re.sub(r"\s+", " ", str(raw or "")).strip().lower()


def hamming(a: str, b: str) -> int:
    if len(a) != len(b):
        return max(len(a), len(b))
    return sum(1 for x, y in zip(a, b) if x != y)


def validate_npci_julian(utr: str) -> Dict[str, Any]:
    if not utr or len(utr) != UTR_LEN or not utr.isdigit():
        return {"valid": False, "year_digit": None, "julian_day": None}
    year_digit = int(utr[0])
    julian_day = int(utr[1:4])
    return {"valid": 1 <= julian_day <= 366, "year_digit": year_digit, "julian_day": julian_day}


def format_utr_spaced(utr: str) -> str:
    return f"{utr[0:4]} {utr[4:8]} {utr[8:12]}" if utr and len(utr) == UTR_LEN else (utr or "")


def source_weight(source_label: str) -> float:
    low = (source_label or "").lower()
    if low.startswith("notif.") or "hdfc" in low or "sbi" in low or "sms" in low or "messages" in low:
        return SOURCE_TRUST["bank_sms"]
    if "flowpay" in low:
        return SOURCE_TRUST["flowpay"]
    if "user" in low:
        return SOURCE_TRUST["user"]
    if "a100" in low:
        return SOURCE_TRUST["a100"]
    if "vision" in low or "gemini" in low:
        return SOURCE_TRUST["vision"]
    if low:
        return SOURCE_TRUST["accessibility"]
    return SOURCE_TRUST["unknown"]


def detect_tx_status(raw_status: Optional[str], raw_text: str) -> str:
    if raw_status:
        st = raw_status.strip().lower()
        if st in ("completed", "pending", "failed", "refunded", "reversed"):
            return "refunded" if st == "reversed" else st
    for label, rx in STATUS_KEYWORDS:
        if rx.search(raw_text or ""):
            return label
    return "completed"


def is_benign_heuristic(payee: str, vpa: str, raw_text: str, amount: Optional[float]) -> bool:
    combined = f"{payee} {vpa} {raw_text}".lower()
    if any(k in combined for k in BENIGN_KEYWORDS):
        return True
    # Only auto-prune strictly < 500 when no explicit user selection exists
    return amount is not None and amount < 500.0


@dataclass
class _WeightedReading:
    value: Any
    source: str
    weight: float


@dataclass
class _ReconciledCluster:
    utr_readings: List[_WeightedReading] = field(default_factory=list)
    amount_readings: List[_WeightedReading] = field(default_factory=list)
    payee_readings: List[_WeightedReading] = field(default_factory=list)
    vpa_readings: List[_WeightedReading] = field(default_factory=list)
    timestamp_readings: List[_WeightedReading] = field(default_factory=list)
    bank_readings: List[_WeightedReading] = field(default_factory=list)
    status_readings: List[_WeightedReading] = field(default_factory=list)
    raw_texts: List[str] = field(default_factory=list)
    sources: set = field(default_factory=set)
    frames: set = field(default_factory=set)
    first_seen: float = field(default_factory=time.time)
    last_seen: float = field(default_factory=time.time)
    # Explicit user conversational/UI override: True = force include, False = force exclude, None = automatic
    user_override: Optional[bool] = None
    override_reason: str = ""
    linked_refund_utr: Optional[str] = None

    def consensus_utr(self) -> Optional[str]:
        full = [r for r in self.utr_readings if isinstance(r.value, str) and len(r.value) == UTR_LEN]
        if not full:
            return None
        chars = []
        for pos in range(UTR_LEN):
            weights: Dict[str, float] = {}
            for r in full:
                ch = r.value[pos]
                weights[ch] = weights.get(ch, 0.0) + r.weight
            chars.append(max(weights.items(), key=lambda kv: kv[1])[0])
        return "".join(chars)

    def _weighted_top(self, readings: List[_WeightedReading]) -> Tuple[Any, float, List[str], List[Any]]:
        if not readings:
            return None, 0.0, [], []
        buckets: Dict[Any, float] = {}
        display_map: Dict[Any, Any] = {}
        src_map: Dict[Any, set] = {}
        total_w = 0.0
        for r in readings:
            if r.value is None or r.value == "":
                continue
            key = r.value.lower().strip() if isinstance(r.value, str) else r.value
            buckets[key] = buckets.get(key, 0.0) + r.weight
            display_map.setdefault(key, r.value)
            src_map.setdefault(key, set()).add(r.source)
            total_w += r.weight
        if not buckets:
            return None, 0.0, [], []
        ranked = sorted(buckets.items(), key=lambda kv: kv[1], reverse=True)
        best_key, best_w = ranked[0]
        conf = round(best_w / max(total_w, 1e-6), 3)
        distinct_vals = [display_map[k] for k, _ in ranked]
        return display_map[best_key], conf, sorted(src_map[best_key]), distinct_vals

    def matches(self, utr: Optional[str], amount: Optional[float], payee_norm: str, vpa_norm: str,
                timestamp: str, source: str, status: str = "completed") -> bool:
        """
        Decide if an incoming reading belongs to this same transaction:
        - Identical UTR or OCR Hamming <= 2 -> SAME transaction (even across different apps!)
        - Never merge a refunded reversal with a different UTR into an original debit cluster
        - Two DIFFERENT UTRs with Hamming > 2 -> NEVER the same transaction (preserves multiple payments to same beneficiary!)
        - If UTR missing on incoming reading: match only if exact amount + same payee/vpa AND compatible timestamp
        """
        cur_utr = self.consensus_utr()
        cur_status, _, _, _ = self._weighted_top(self.status_readings)
        if utr and cur_utr:
            if utr == cur_utr:
                return True
            if (status == "refunded") != (cur_status == "refunded"):
                return False
            if hamming(utr, cur_utr) <= 2:
                # Merge <=2 Hamming OCR variants when amount matches OR same beneficiary (records amount conflict cleanly!)
                cur_amt, _, _, _ = self._weighted_top(self.amount_readings)
                cur_vpa, _, _, _ = self._weighted_top(self.vpa_readings)
                cur_payee, _, _, _ = self._weighted_top(self.payee_readings)
                same_who = (
                    (vpa_norm and cur_vpa and vpa_norm == normalize_payee(cur_vpa))
                    or (payee_norm and cur_payee and payee_norm == normalize_payee(cur_payee))
                )
                if cur_amt is None or amount is None or abs(cur_amt - amount) < 1.0 or same_who:
                    return True
            return False

        if utr and any(hamming(utr, r.value) <= 2 for r in self.utr_readings if isinstance(r.value, str)):
            return True

        # Only merge UTR-less sightings when amount & beneficiary match AND timestamps don't conflict
        if not utr and amount is not None:
            cur_amt, _, _, _ = self._weighted_top(self.amount_readings)
            cur_vpa, _, _, _ = self._weighted_top(self.vpa_readings)
            cur_payee, _, _, _ = self._weighted_top(self.payee_readings)
            same_amt = cur_amt is not None and abs(cur_amt - amount) < 0.01
            same_who = (
                (vpa_norm and cur_vpa and vpa_norm == normalize_payee(cur_vpa))
                or (payee_norm and cur_payee and payee_norm == normalize_payee(cur_payee))
            )
            if same_amt and same_who:
                cur_ts, _, _, _ = self._weighted_top(self.timestamp_readings)
                if not timestamp or not cur_ts or timestamp.strip().lower() == str(cur_ts).strip().lower():
                    return True
        return False


class EvidenceReconciler:
    """Thread-safe multi-source transaction reconciliation & conversational correction engine."""

    def __init__(self) -> None:
        self._clusters: List[_ReconciledCluster] = []
        self._lock = threading.Lock()
        self.frames_ingested = 0
        self.correction_history: List[Dict[str, Any]] = []

    def ingest(self, transactions: Iterable[Dict[str, Any]], frame_id: Optional[str] = None,
               default_source: str = "vision") -> List[Dict[str, Any]]:
        frame_key = frame_id or f"frame-{self.frames_ingested + 1}"
        with self._lock:
            self.frames_ingested += 1
            for tx in transactions or []:
                utr = normalize_utr(tx.get("utr"))
                amount = normalize_amount(tx.get("amount"))
                payee_raw = str(tx.get("payee") or "").strip()
                vpa_raw = str(tx.get("vpa") or "").strip()
                if not vpa_raw and "@" in payee_raw:
                    vpa_raw = payee_raw
                if not payee_raw and vpa_raw:
                    payee_raw = vpa_raw
                payee_norm = normalize_payee(payee_raw)
                vpa_norm = normalize_payee(vpa_raw)
                if not utr and (amount is None or (not payee_norm and not vpa_norm)):
                    continue

                src = str(tx.get("app_source") or tx.get("source") or default_source).strip() or default_source
                w = source_weight(src)
                ts = str(tx.get("timestamp") or "").strip()
                raw_txt = redact_sensitive_text(str(tx.get("raw_text") or "").strip())
                status = detect_tx_status(tx.get("status"), f"{raw_txt} {payee_raw}")

                cluster = next(
                    (c for c in self._clusters if c.matches(utr, amount, payee_norm, vpa_norm, ts, src, status)),
                    None,
                )
                if cluster is None:
                    cluster = _ReconciledCluster()
                    self._clusters.append(cluster)

                if utr:
                    cluster.utr_readings.append(_WeightedReading(utr, src, w))
                if amount is not None:
                    cluster.amount_readings.append(_WeightedReading(amount, src, w))
                if payee_raw:
                    cluster.payee_readings.append(_WeightedReading(payee_raw, src, w))
                if vpa_raw:
                    cluster.vpa_readings.append(_WeightedReading(vpa_raw, src, w))
                if ts:
                    cluster.timestamp_readings.append(_WeightedReading(ts, src, w))
                bank = str(tx.get("bank_name") or "").strip()
                if bank:
                    cluster.bank_readings.append(_WeightedReading(bank, src, w))
                cluster.status_readings.append(_WeightedReading(status, src, w))
                if raw_txt:
                    cluster.raw_texts.append(raw_txt[:240])
                cluster.sources.add(src)
                cluster.frames.add(frame_key)
                cluster.last_seen = time.time()

                # Respect explicit user override if supplied (True or False)
                if tx.get("selected_for_freeze") is True:
                    cluster.user_override = True
                    cluster.override_reason = tx.get("override_reason") or "Explicitly selected by user"
                elif tx.get("selected_for_freeze") is False and cluster.user_override is None:
                    # Only record explicit False if explicitly passed by phone/user
                    cluster.user_override = False
                    cluster.override_reason = tx.get("override_reason") or "Excluded by user"

            self._link_refunds_locked()
        return self.resolved()

    def _link_refunds_locked(self) -> None:
        """If a refunded/reversed credit matches an earlier debit's amount + beneficiary, link them."""
        refunds = []
        debits = []
        for c in self._clusters:
            st, _, _, _ = c._weighted_top(c.status_readings)
            if st == "refunded":
                refunds.append(c)
            else:
                debits.append(c)
        for rf in refunds:
            rf_amt, _, _, _ = rf._weighted_top(rf.amount_readings)
            rf_vpa, _, _, _ = rf._weighted_top(rf.vpa_readings)
            rf_utr = rf.consensus_utr()
            for db in debits:
                db_amt, _, _, _ = db._weighted_top(db.amount_readings)
                db_vpa, _, _, _ = db._weighted_top(db.vpa_readings)
                if rf_amt is not None and db_amt is not None and abs(rf_amt - db_amt) < 0.01:
                    if not rf_vpa or not db_vpa or normalize_payee(rf_vpa) == normalize_payee(db_vpa):
                        db.linked_refund_utr = rf_utr or "REFUND_MATCHED"
                        if db.user_override is None:
                            db.override_reason = "Matched refund/reversal detected"

    def apply_user_correction(
        self,
        action: str,
        utr: Optional[str] = None,
        amount: Optional[float] = None,
        payee: Optional[str] = None,
        ordinal: Optional[str] = None,
        reason: str = "",
    ) -> Dict[str, Any]:
        """Apply conversational correction (e.g. 'exclude the last 24,000 payment' or 'include the Rs 99 scam')."""
        norm_action = (action or "").strip().lower()
        target_utr = normalize_utr(utr)
        target_amt = normalize_amount(amount)
        target_payee = normalize_payee(payee)
        ord_key = (ordinal or "").strip().lower()

        with self._lock:
            ordered = self._resolved_locked()
            matched_utrs: List[str] = []

            if norm_action == "reset_auto":
                for c in self._clusters:
                    c.user_override = None
                    c.override_reason = ""
                updated = self._resolved_locked()
                return self._correction_summary(norm_action, [], updated, "Reset all selections to automatic.")

            # Find candidate transactions in order
            candidates = list(ordered)
            if target_utr:
                candidates = [t for t in candidates if t["utr"] == target_utr]
            if target_amt is not None:
                amt_hits = [t for t in candidates if t["amount"] is not None and abs(t["amount"] - target_amt) < 0.5]
                if amt_hits:
                    candidates = amt_hits
            if target_payee:
                p_hits = [
                    t for t in candidates
                    if target_payee in normalize_payee(t.get("payee")) or target_payee in normalize_payee(t.get("vpa"))
                ]
                if p_hits:
                    candidates = p_hits

            # Apply ordinal filter if requested (e.g. 'last', 'first', 'second', 'third')
            if ord_key and candidates:
                idx_map = {"first": 0, "1st": 0, "1": 0, "second": 1, "2nd": 1, "2": 1, "third": 2, "3rd": 2, "3": 2}
                if ord_key in ("last", "final", "latest", "শেষের", "आखिरी"):
                    candidates = [candidates[-1]]
                elif ord_key in idx_map and idx_map[ord_key] < len(candidates):
                    candidates = [candidates[idx_map[ord_key]]]

            matched_utrs = [t["utr"] for t in candidates if t.get("utr")]
            if not matched_utrs:
                return self._correction_summary(
                    norm_action, [], ordered,
                    "No matching transaction found for that correction. Ask the user to clarify the amount or beneficiary.",
                )

            for c in self._clusters:
                c_utr = c.consensus_utr()
                if norm_action == "exclude" and c_utr in matched_utrs:
                    c.user_override = False
                    c.override_reason = reason or "Excluded by user voice instruction"
                elif norm_action == "include" and c_utr in matched_utrs:
                    c.user_override = True
                    c.override_reason = reason or "Included by user voice instruction"
                elif norm_action == "include_only":
                    if c_utr in matched_utrs:
                        c.user_override = True
                        c.override_reason = reason or "Selected exclusively by user"
                    else:
                        c.user_override = False
                        c.override_reason = "Excluded by user include_only instruction"

            entry = {
                "timestamp": time.time(),
                "action": norm_action,
                "matched_utrs": matched_utrs,
                "reason": reason,
            }
            self.correction_history.append(entry)
            updated = self._resolved_locked()
            return self._correction_summary(norm_action, matched_utrs, updated, "Updated transaction selection.")

    def _correction_summary(self, action: str, matched_utrs: List[str], txs: List[Dict[str, Any]],
                            note: str) -> Dict[str, Any]:
        flagged = [t for t in txs if t["selected_for_freeze"]]
        excluded = [t for t in txs if not t["selected_for_freeze"]]
        total_dec = sum((Decimal(str(t["amount"])) for t in flagged if t.get("amount") is not None), Decimal("0.00"))
        total_float = float(total_dec.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP))
        return {
            "ok": bool(matched_utrs) or action == "reset_auto",
            "action": action,
            "matched_utrs": matched_utrs,
            "note": note,
            "flagged_count": len(flagged),
            "excluded_count": len(excluded),
            "flagged_total": total_float,
            "flagged_total_formatted": format_inr_exact(total_float),
            "flagged_transactions": [
                {"utr": t["utr"], "amount": t["amount"], "payee": t["payee"], "vpa": t["vpa"], "status": t["status"]}
                for t in flagged
            ],
            "excluded_transactions": [
                {"utr": t["utr"], "amount": t["amount"], "payee": t["payee"], "reason": t.get("override_reason") or t["status"]}
                for t in excluded
            ],
            "all_transactions": txs,
        }

    def _resolved_locked(self) -> List[Dict[str, Any]]:
        out: List[Dict[str, Any]] = []
        for c in self._clusters:
            utr = c.consensus_utr()
            if not utr:
                continue
            julian = validate_npci_julian(utr)
            utr_agree_w = sum(r.weight for r in c.utr_readings if r.value == utr)
            utr_total_w = sum(r.weight for r in c.utr_readings) or 1.0
            utr_conf = round(utr_agree_w / utr_total_w, 3)

            amt, amt_conf, amt_srcs, amt_vals = c._weighted_top(c.amount_readings)
            payee, payee_conf, payee_srcs, payee_vals = c._weighted_top(c.payee_readings)
            vpa, vpa_conf, vpa_srcs, _ = c._weighted_top(c.vpa_readings)
            ts, ts_conf, ts_srcs, _ = c._weighted_top(c.timestamp_readings)
            bank, _, _, _ = c._weighted_top(c.bank_readings)
            status, st_conf, st_srcs, st_vals = c._weighted_top(c.status_readings)
            status = status or "completed"

            # Conflict detection across sources
            conflicts: List[str] = []
            if len(amt_vals) > 1:
                conflicts.append(f"amount_mismatch: {amt_vals}")
            if len({str(s) for s in st_vals}) > 1:
                conflicts.append(f"status_mismatch: {st_vals}")
            if len({r.value for r in c.utr_readings}) > 1:
                conflicts.append(f"ocr_utr_corrected: {len(c.utr_readings)} readings -> {utr}")

            # Selection decision: explicit user override ALWAYS wins (even for Rs 99 scams!)
            non_actionable = status in ("failed", "pending", "refunded") or bool(c.linked_refund_utr)
            if c.user_override is True:
                selected = True
            elif c.user_override is False:
                selected = False
            elif non_actionable:
                selected = False
            else:
                selected = not is_benign_heuristic(str(payee or ""), str(vpa or ""), " ".join(c.raw_texts), amt)

            out.append({
                "utr": utr,
                "utr_spaced": format_utr_spaced(utr),
                "amount": amt,
                "amount_formatted": format_inr_exact(amt),
                "payee": payee or vpa or "",
                "vpa": vpa or "",
                "timestamp": ts,
                "bank_name": bank,
                "app_source": ", ".join(sorted(c.sources)),
                "sources": sorted(c.sources),
                "status": status,
                "linked_refund_utr": c.linked_refund_utr,
                "raw_text": c.raw_texts[-1] if c.raw_texts else "",
                "votes": len(c.utr_readings),
                "frames": len(c.frames),
                "confidence": utr_conf,
                "julian_valid": julian["valid"],
                "julian_day": julian["julian_day"],
                "year_digit": julian["year_digit"],
                "selected_for_freeze": selected,
                "user_override": c.user_override,
                "override_reason": c.override_reason,
                "conflicts": conflicts,
                "field_provenance": {
                    "utr": {"value": utr, "confidence": utr_conf, "sources": sorted({r.source for r in c.utr_readings})},
                    "amount": {"value": amt, "confidence": amt_conf, "sources": amt_srcs},
                    "payee": {"value": payee or "", "confidence": payee_conf, "sources": payee_srcs},
                    "vpa": {"value": vpa or "", "confidence": vpa_conf, "sources": vpa_srcs},
                    "timestamp": {"value": ts or "", "confidence": ts_conf, "sources": ts_srcs},
                    "status": {"value": status, "confidence": st_conf, "sources": st_srcs},
                },
                "first_seen": c.first_seen,
            })
        # Preserve chronological discovery order (stable for 'first' / 'last' conversational references)
        out.sort(key=lambda t: t["first_seen"])
        return out

    def resolved(self) -> List[Dict[str, Any]]:
        with self._lock:
            return self._resolved_locked()

    def reset(self) -> None:
        with self._lock:
            self._clusters.clear()
            self.frames_ingested = 0
            self.correction_history.clear()

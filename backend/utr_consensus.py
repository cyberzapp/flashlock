"""
Flashlock - Multi-frame UTR consensus engine.

Every live frame (1 FPS) produces noisy OCR readings of the same UPI receipts.
`UTRConsensusTracker` clusters readings that belong to the same real
transaction and resolves each 12-digit UTR by a per-digit majority vote, then
validates the NPCI `YDDD` Julian-date prefix:

    Y   = last digit of the transaction year
    DDD = Julian day of year (001..366)

e.g. `635414079912` -> Y=6 (2026), DDD=354 (20 Dec) -> valid.
"""
from __future__ import annotations

import re
import threading
import time
from collections import Counter
from dataclasses import dataclass, field
from typing import Any, Dict, Iterable, List, Optional

UTR_LEN = 12
_DIGITS = re.compile(r"\D+")


def normalize_utr(raw: Any) -> Optional[str]:
    """Strip spaces/dashes and common OCR confusions; return 12 digits or None."""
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


def normalize_amount(raw: Any) -> Optional[int]:
    if raw is None:
        return None
    if isinstance(raw, (int, float)):
        return int(round(float(raw)))
    text = str(raw).replace(",", "").replace("INR", "").replace("Rs.", "").replace("Rs", "")
    text = text.replace("\u20b9", "").strip()
    m = re.search(r"\d+(?:\.\d{1,2})?", text)
    return int(round(float(m.group(0)))) if m else None


def normalize_payee(raw: Any) -> str:
    return re.sub(r"\s+", " ", str(raw or "")).strip().lower()


def hamming(a: str, b: str) -> int:
    if len(a) != len(b):
        return max(len(a), len(b))
    return sum(1 for x, y in zip(a, b) if x != y)


def validate_npci_julian(utr: str) -> Dict[str, Any]:
    """Validate NPCI YDDD prefix: 1 <= julian_day <= 366."""
    if not utr or len(utr) != UTR_LEN or not utr.isdigit():
        return {"valid": False, "year_digit": None, "julian_day": None}
    year_digit = int(utr[0])
    julian_day = int(utr[1:4])
    return {
        "valid": 1 <= julian_day <= 366,
        "year_digit": year_digit,
        "julian_day": julian_day,
    }


def format_utr_spaced(utr: str) -> str:
    return f"{utr[0:4]} {utr[4:8]} {utr[8:12]}" if utr and len(utr) == UTR_LEN else (utr or "")


@dataclass
class _Cluster:
    readings: List[str] = field(default_factory=list)
    amounts: List[int] = field(default_factory=list)
    payees: List[str] = field(default_factory=list)
    payee_display: List[str] = field(default_factory=list)
    timestamps: List[str] = field(default_factory=list)
    banks: List[str] = field(default_factory=list)
    sources: List[str] = field(default_factory=list)
    raw_texts: List[str] = field(default_factory=list)
    frames: set = field(default_factory=set)
    first_seen: float = field(default_factory=time.time)
    last_seen: float = field(default_factory=time.time)

    def consensus_utr(self) -> Optional[str]:
        """Per-digit majority vote across all 12 positions."""
        full = [r for r in self.readings if r and len(r) == UTR_LEN]
        if not full:
            return None
        out = []
        for pos in range(UTR_LEN):
            votes = Counter(r[pos] for r in full)
            out.append(votes.most_common(1)[0][0])
        return "".join(out)

    def matches(self, utr: Optional[str], amount: Optional[int], payee: str) -> bool:
        consensus = self.consensus_utr()
        if utr and consensus and hamming(utr, consensus) <= 2:
            return True
        if utr and any(hamming(utr, r) <= 2 for r in self.readings):
            return True
        if amount is not None and payee and self.amounts and self.payees:
            top_amount = Counter(self.amounts).most_common(1)[0][0]
            top_payee = Counter(self.payees).most_common(1)[0][0]
            if amount == top_amount and payee == top_payee:
                return True
        return False


class UTRConsensusTracker:
    """Thread-safe multi-frame UTR consensus tracker."""

    def __init__(self) -> None:
        self._clusters: List[_Cluster] = []
        self._lock = threading.Lock()
        self.frames_ingested = 0

    def ingest(self, transactions: Iterable[Dict[str, Any]], frame_id: Optional[str] = None) -> List[Dict[str, Any]]:
        frame_key = frame_id or f"frame-{self.frames_ingested + 1}"
        with self._lock:
            self.frames_ingested += 1
            for tx in transactions or []:
                utr = normalize_utr(tx.get("utr"))
                amount = normalize_amount(tx.get("amount"))
                payee_raw = tx.get("payee") or tx.get("vpa") or ""
                payee = normalize_payee(payee_raw)
                if not utr and (amount is None or not payee):
                    continue
                cluster = next((c for c in self._clusters if c.matches(utr, amount, payee)), None)
                if cluster is None:
                    cluster = _Cluster()
                    self._clusters.append(cluster)
                if utr:
                    cluster.readings.append(utr)
                if amount is not None:
                    cluster.amounts.append(amount)
                if payee:
                    cluster.payees.append(payee)
                    cluster.payee_display.append(str(payee_raw).strip())
                for attr, key in (("timestamps", "timestamp"), ("banks", "bank_name"),
                                  ("sources", "app_source"), ("raw_texts", "raw_text")):
                    val = tx.get(key)
                    if val:
                        getattr(cluster, attr).append(str(val))
                cluster.frames.add(frame_key)
                cluster.last_seen = time.time()
        return self.resolved()

    def resolved(self) -> List[Dict[str, Any]]:
        with self._lock:
            out: List[Dict[str, Any]] = []
            for c in self._clusters:
                utr = c.consensus_utr()
                if not utr:
                    continue
                julian = validate_npci_julian(utr)
                agree = sum(1 for r in c.readings if r == utr)
                confidence = round(agree / max(1, len(c.readings)), 3)

                def top(values: List[Any]) -> Any:
                    return Counter(values).most_common(1)[0][0] if values else None

                payee_display = top(c.payee_display) or ""
                out.append({
                    "utr": utr,
                    "utr_spaced": format_utr_spaced(utr),
                    "amount": top(c.amounts),
                    "payee": payee_display,
                    "timestamp": top(c.timestamps),
                    "bank_name": top(c.banks),
                    "app_source": top(c.sources),
                    "raw_text": top(c.raw_texts),
                    "votes": len(c.readings),
                    "frames": len(c.frames),
                    "confidence": confidence,
                    "julian_valid": julian["valid"],
                    "julian_day": julian["julian_day"],
                    "year_digit": julian["year_digit"],
                })
            out.sort(key=lambda t: (t["amount"] or 0), reverse=True)
            return out

    def reset(self) -> None:
        with self._lock:
            self._clusters.clear()
            self.frames_ingested = 0

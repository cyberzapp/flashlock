"""
Flashlock - Multi-frame UTR consensus & reconciliation facade.

Re-exports exact decimal normalization, NPCI YDDD Julian validation, and
`UTRConsensusTracker` backed by `EvidenceReconciler` for multi-app
reconciliation, conflict detection, and weighted per-digit majority voting.
"""
from __future__ import annotations

from reconciliation import (
    EvidenceReconciler,
    UTR_LEN,
    format_inr_exact,
    format_utr_spaced,
    hamming,
    normalize_amount,
    normalize_payee,
    normalize_utr,
    redact_sensitive_text,
    validate_npci_julian,
)

UTRConsensusTracker = EvidenceReconciler

__all__ = [
    "EvidenceReconciler",
    "UTRConsensusTracker",
    "UTR_LEN",
    "format_inr_exact",
    "format_utr_spaced",
    "hamming",
    "normalize_amount",
    "normalize_payee",
    "normalize_utr",
    "redact_sensitive_text",
    "validate_npci_julian",
]

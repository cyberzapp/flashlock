"""
Flashlock - Comprehensive Backend Smoke & Regression Suite (25 checks).

    python test_smoke.py

Covers every regression gap and v2.0 capability:
  * Multi-app deduplication, weighted OCR consensus, NPCI YDDD check
  * Multiple genuine payments to the same beneficiary
  * Refunds, pending, failed transfer exclusion & refund linking
  * Cross-source conflict detection & field-level provenance
  * Privacy redaction (OTP, PIN, PAN, Aadhaar, 16-digit card) while keeping 12-digit UTRs
  * Exact decimal INR precision (499.75 stays 499.75, NEVER rounded to 500)
  * Explicit Rs 99 scam user selection honored offline (never auto-pruned)
  * Explicit empty model `flagged_utrs: []` honored (never fallback-flags Rs 84,500)
  * Report requested before evidence arrives rejected (HTTP 422, no blank PDF)
  * Duplicate docket submission deduplicated in receiver packets
  * Session deletion purges receiver packets AND cached PDFs
  * Conversational Bengali 3-payment -> exclude last 24,000 -> Rs 1,04,000 recalculation
"""
from __future__ import annotations

import asyncio
import base64
import io
import re
import sys
import time
from unittest.mock import patch

from fastapi.testclient import TestClient
from PIL import Image, ImageDraw

import ai_pipeline
import main
from live_voice import verbal_freeze_confirmed
from pdf_builder import build_evidence_pdf
from reconciliation import (
    EvidenceReconciler,
    format_inr_exact,
    normalize_amount,
    redact_sensitive_text,
    validate_npci_julian,
)

PASSED: list = []


def check(name: str, cond: bool, detail: str = "") -> None:
    status = "PASS" if cond else "FAIL"
    print(f"[{status}] {name}{(' - ' + detail) if detail else ''}")
    if not cond:
        print("\nREGRESSION SUITE FAILED")
        sys.exit(1)
    PASSED.append(name)


def test_reconciliation_and_privacy() -> None:
    # 1. Exact decimal precision (Regression: 499.75 must NEVER round to 500)
    check("Exact paise normalization", normalize_amount("Rs. 499.75") == 499.75 and format_inr_exact(499.75) == "INR 499.75",
          f"parsed={normalize_amount('Rs. 499.75')} fmt={format_inr_exact(499.75)}")

    # 2. Multi-app duplicate merge + OCR error correction + Conflict detection
    rec = EvidenceReconciler()
    rec.ingest([{"utr": "635414O79972", "amount": 84000, "payee": "CBI Safe Verification",
                 "vpa": "legal.escrow9@okaxis", "app_source": "vision"}], frame_id="v1", default_source="vision")
    rec.ingest([{"utr": "635414079912", "amount": 84500, "payee": "CBI Safe Verification",
                 "vpa": "legal.escrow9@okaxis", "app_source": "notif.AD-HDFCBK"}], frame_id="sms1", default_source="bank_sms")
    rec.ingest([{"utr": "635414079912", "amount": 84500, "payee": "CBI Safe Verification",
                 "vpa": "legal.escrow9@okaxis", "app_source": "flowpay"}], frame_id="fp1", default_source="flowpay")

    resolved = rec.resolved()
    check("Multi-app duplicate merge", len(resolved) == 1, f"merged into {len(resolved)} canonical record")
    t0 = resolved[0]
    check("Weighted OCR consensus", t0["utr"] == "635414079912" and t0["amount"] == 84500.0,
          f"utr={t0['utr']} amount={t0['amount']} sources={t0['sources']}")
    check("Conflict detection & provenance",
          any("amount_mismatch" in c for c in t0["conflicts"]) and "amount" in t0["field_provenance"],
          f"conflicts={t0['conflicts']}")
    check("NPCI YDDD Julian check",
          t0["julian_valid"] and validate_npci_julian("635414079912")["julian_day"] == 354
          and not validate_npci_julian("639994079912")["valid"])

    # 3. Multiple genuine payments to the SAME beneficiary preserved
    rec.ingest([{"utr": "635414089955", "amount": 15000.50, "payee": "CBI Safe Verification",
                 "vpa": "legal.escrow9@okaxis", "app_source": "flowpay"}], frame_id="fp2")
    resolved = rec.resolved()
    check("Multiple payments to same beneficiary", len(resolved) == 2 and resolved[1]["amount"] == 15000.5,
          f"count={len(resolved)} second_amt={resolved[1]['amount']}")

    # 4. Failed, pending, and refunded exclusion + refund linking
    rec.ingest([
        {"utr": "635414091111", "amount": 5000, "payee": "Test Pending", "status": "pending", "app_source": "flowpay"},
        {"utr": "635414092222", "amount": 7500, "payee": "Test Failed", "status": "failed", "app_source": "flowpay"},
        {"utr": "635414093333", "amount": 12000, "payee": "Merchant X", "vpa": "mx@okaxis", "status": "completed", "app_source": "flowpay"},
        {"utr": "635414093399", "amount": 12000, "payee": "Merchant X", "vpa": "mx@okaxis", "status": "refunded", "app_source": "notif.AD-HDFCBK"},
    ], frame_id="st1")
    by_utr = {t["utr"]: t for t in rec.resolved()}
    check("Failed/Pending/Refunded auto-excluded",
          not by_utr["635414091111"]["selected_for_freeze"]
          and not by_utr["635414092222"]["selected_for_freeze"]
          and not by_utr["635414093399"]["selected_for_freeze"]
          and not by_utr["635414093333"]["selected_for_freeze"]
          and by_utr["635414093333"]["linked_refund_utr"] == "635414093399",
          "pending, failed, refunded & matched original debit excluded")

    # 5. Privacy redaction preserves 12-digit UTRs while redacting OTP/PAN/Aadhaar/Card16
    raw = "OTP: 482910 PAN ABCDE1234F Aadhaar 1234 5678 9012 Card 4111-2222-3333-4444 UTR 635414079912"
    red = redact_sensitive_text(raw)
    check("Privacy redaction",
          "482910" not in red and "ABCDE1234F" not in red and "1234 5678 9012" not in red
          and "4111-2222-3333" not in red and "635414079912" in red,
          red)

    # 6. Verbal freeze safety net
    check("Verbal freeze safety net (EN/BN/HI)",
          verbal_freeze_confirmed("Okay, I'm freezing those transfers right now.")
          and verbal_freeze_confirmed("চিন্তা করবেন না, আমি এখনই ফ্রিজ করে দিচ্ছি।")
          and verbal_freeze_confirmed("मैं अभी फ्रीज कर रही हूँ।")
          and not verbal_freeze_confirmed("Shall I freeze these transfers?"))


def test_offline_regressions() -> None:
    # Regression #1: Explicit Rs 99 scam selected by user MUST NOT be pruned offline
    tx_99 = {"utr": "635414077777", "amount": 99.0, "payee": "Fake Recharge", "vpa": "scam99@ybl",
             "selected_for_freeze": True, "user_override": True, "status": "completed"}
    res_99 = ai_pipeline._heuristic_analyze("I was scammed for Rs 99", [tx_99])
    check("Regression: Explicit Rs 99 scam kept",
          len(res_99["flagged"]) == 1 and res_99["total_amount"] == 99.0,
          f"flagged={len(res_99['flagged'])} total={res_99['total_amount']}")

    # Regression #2: Model returns explicit empty flagged_utrs: [] -> MUST NOT fallback-flag Rs 84,500
    tx_84k = {"utr": "635414079912", "amount": 84500.0, "payee": "Tuition Fee", "vpa": "college@okaxis",
              "status": "completed", "user_override": None}
    with patch.object(ai_pipeline, "gemini_configured", return_value=True), \
         patch.object(ai_pipeline, "_gemini_analyze_sync", return_value={"flagged_utrs": [], "pruned_utrs": ["635414079912"]}):
        res_empty = asyncio.run(ai_pipeline.analyze_case_pipeline("All payments were legitimate", [tx_84k]))
    check("Regression: Model empty flagged_utrs honored",
          len(res_empty["flagged"]) == 0 and res_empty["total_amount"] == 0.0,
          f"flagged={len(res_empty['flagged'])} engine={res_empty['engine']}")

    # Regression #3: PDF builder refuses empty flagged packet
    pdf_refused = False
    try:
        build_evidence_pdf({"docket_id": "FL-WB-2026-000001", "flagged": []})
    except ValueError:
        pdf_refused = True
    check("Regression: PDF builder refuses empty evidence", pdf_refused)


def _blurred_jpeg_b64() -> str:
    img = Image.new("RGB", (480, 960), (40, 60, 120))
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=70)
    return base64.b64encode(buf.getvalue()).decode()


def _evidence_jpeg_b64() -> str:
    img = Image.new("RGB", (1080, 2400), (255, 255, 255))
    d = ImageDraw.Draw(img)
    for i in range(40):
        d.text((40, 40 + i * 58), f"UPI Ref 6354140799{i:02d}  Rs 84,500  legal.escrow9@okaxis", fill=(0, 0, 0))
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=90)
    return base64.b64encode(buf.getvalue()).decode()


def test_api_and_conversational_correction() -> None:
    client = TestClient(main.app)

    r = client.get("/api/health")
    check("Health", r.status_code == 200 and r.json()["status"] == "ok", f"v={r.json().get('version')}")

    r_desk = client.get("/desk")
    check("Nodal Desk UI", r_desk.status_code == 200 and "Flashlock 1930 Nodal Freeze Desk" in r_desk.text)

    sid = client.post("/api/session/new").json()["session_id"]
    check("Session create", bool(re.fullmatch(r"[0-9a-f]{10}", sid)), f"session_id={sid}")

    # Regression #3 (API): Freeze requested before any evidence arrives -> HTTP 422
    r_empty_freeze = client.post(f"/api/freeze/{sid}", json={})
    check("Regression: Empty freeze rejected (HTTP 422)", r_empty_freeze.status_code == 422,
          r_empty_freeze.json().get("detail", "")[:70])

    # Sync 3 scam payments (84500 + 19500 + 24000 = 128000) + 1 benign + 1 decimal 499.75 scam
    txs = [
        {"utr": "635414079912", "amount": 84500, "payee": "CBI Safe Verification", "vpa": "legal.escrow9@okaxis", "app_source": "flowpay"},
        {"utr": "635414081144", "amount": 19500, "payee": "Fast Settle Account", "vpa": "fast.settle22@ybl", "app_source": "flowpay"},
        {"utr": "635414085509", "amount": 24000, "payee": "RBI Escrow Desk", "vpa": "rbi.verify.desk@okaxis", "app_source": "flowpay"},
        {"utr": "635414072210", "amount": 40, "payee": "Kolkata Metro Rail", "vpa": "kmrc.ticket@okicici", "app_source": "flowpay"},
    ]
    r = client.post(f"/api/session/{sid}/sync-phone-demo", json={
        "transactions": txs,
        "transcript": "user: আমার তিনটে পেমেন্ট হয়েছে।",
        "coercion_clues": ["digital_arrest"],
    })
    check("Sync 3 scam + 1 benign transfers", r.status_code == 200 and len(r.json()["transactions"]) == 4)

    # Feature B: Conversational correction -> exclude last 24,000 -> total becomes exact 1,04,000!
    r_corr = client.post(f"/api/session/{sid}/correct", json={
        "action": "exclude",
        "amount": 24000,
        "ordinal": "last",
        "reason": "User paid Rs 24,000 themselves",
    })
    corr = r_corr.json()
    check("Conversational correction (exclude last 24k -> 1,04,000)",
          r_corr.status_code == 200 and corr["flagged_count"] == 2 and corr["flagged_total"] == 104000.0,
          f"flagged={corr['flagged_count']} total={corr['flagged_total_formatted']}")

    # Add an explicit Rs 499.75 scam to verify exact decimal survival through analysis & PDF!
    client.post(f"/api/session/{sid}/sync-phone-demo", json={
        "transactions": [
            {"utr": "635414099499", "amount": 499.75, "payee": "Fake KYC Fee", "vpa": "kyc.fee@ybl",
             "selected_for_freeze": True, "app_source": "flowpay"},
        ]
    })
    main.SESSIONS[sid]["images"].append(_evidence_jpeg_b64())

    t0 = time.perf_counter()
    analysis = client.post(f"/api/analyze/{sid}").json()
    check("Case analysis preserves exact 104499.75 & excludes 24k",
          len(analysis["flagged"]) == 3 and analysis["total_amount"] == 104499.75,
          f"Flagged={len(analysis['flagged'])} total={analysis['total_amount_formatted']} ({(time.perf_counter()-t0)*1000:.0f}ms)")

    # Freeze same docket TWICE -> Regression #4: MUST create only ONE receiver packet!
    docket_fixed = "FL-WB-2026-888999"
    p1 = client.post(f"/api/freeze/{sid}", json={"docket_id": docket_fixed}).json()
    p2 = client.post(f"/api/freeze/{sid}", json={"docket_id": docket_fixed}).json()
    pk = client.get("/api/receiver/packets").json()["packets"]
    matches = [p for p in pk if p["docket_id"] == docket_fixed]
    check("Regression: Duplicate docket deduplicated", len(matches) == 1 and p1["docket_id"] == p2["docket_id"],
          f"receiver matches for {docket_fixed}={len(matches)}")

    r_pdf = client.get(f"/api/download/{docket_fixed}.pdf")
    size = len(r_pdf.content)
    check("PDF < 5 MB & non-empty", r_pdf.status_code == 200 and r_pdf.content[:4] == b"%PDF" and size < 5 * 1024 * 1024,
          f"{size / 1024:.1f} KB")

    r_lien = client.post(f"/api/receiver/packets/{docket_fixed}/lien")
    check("Lien marking", r_lien.status_code == 200 and r_lien.json()["packet"]["status"] == "LIEN_MARKED")

    r_blur = client.post("/api/scan-frame", json={"session_id": sid, "image_base64": _blurred_jpeg_b64()})
    check("Scan-frame sharpness gate", r_blur.status_code == 200 and r_blur.json()["dropped"] is True)

    # Regression #5: Session deleted -> MUST purge BOTH PDF AND receiver packets!
    r_del = client.delete(f"/api/session/{sid}")
    pk_after = client.get("/api/receiver/packets").json()["packets"]
    still_in_receiver = any(p["docket_id"] == docket_fixed for p in pk_after)
    gone_pdf = client.get(f"/api/download/{docket_fixed}.pdf").status_code == 404
    check("Regression: Session wipe purges PDF + receiver packets",
          r_del.status_code == 200 and gone_pdf and not still_in_receiver and sid not in main.SESSIONS,
          f"receiver_packets_wiped={r_del.json().get('receiver_packets_wiped')}")


if __name__ == "__main__":
    print("=== Flashlock v2.0 Regression & Smoke Suite ===")
    test_reconciliation_and_privacy()
    test_offline_regressions()
    test_api_and_conversational_correction()
    print(f"\nALL {len(PASSED)} CHECKS PASSED")

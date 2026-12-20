"""
Flashlock - end-to-end backend smoke test.

    python test_smoke.py

Checks:
  1. UTR consensus (per-digit majority vote over noisy frames) -> 635414079912 + NPCI YDDD valid
  2. Health endpoint
  3. Session -> sync phone demo -> analyze (Flagged > 0, Pruned > 0)
  4. Freeze -> docket FL-WB-YYYY-XXXXXX -> PDF < 5 MB
  5. Scan-frame sharpness gate (blurred frame dropped, non-blocking)
  6. Session wipe (session + cached PDF removed from RAM)
"""
from __future__ import annotations

import base64
import io
import re
import sys
import time

from fastapi.testclient import TestClient
from PIL import Image, ImageDraw

import main
from live_voice import build_live_config
from voice_welcome import voice_name, welcome_pcm
from utr_consensus import UTRConsensusTracker, validate_npci_julian

PASSED: list = []


def check(name: str, cond: bool, detail: str = "") -> None:
    status = "PASS" if cond else "FAIL"
    print(f"[{status}] {name}{(' - ' + detail) if detail else ''}")
    if not cond:
        print("\nSMOKE TEST FAILED")
        sys.exit(1)
    PASSED.append(name)


def test_consensus() -> None:
    tracker = UTRConsensusTracker()
    noisy_frames = [
        [{"utr": "635414079912", "amount": "84,500", "payee": "legal.escrow9@okaxis"}],
        [{"utr": "635414O79972", "amount": 84500, "payee": "legal.escrow9@okaxis"}],   # OCR O->0, 1->7
        [{"utr": "6354 1407 8912", "amount": "Rs 84500", "payee": "legal.escrow9@okaxis"}],
        [{"utr": "635414079912", "amount": 84500, "payee": "legal.escrow9@okaxis"}],
        [{"utr": "635414081144", "amount": 19500, "payee": "fast.settle22@ybl"}],
    ]
    resolved = []
    for i, frame in enumerate(noisy_frames):
        resolved = tracker.ingest(frame, frame_id=f"f{i}")
    top = resolved[0]
    check("UTR Consensus", top["utr"] == "635414079912",
          f"UTR Consensus={top['utr']} spaced='{top['utr_spaced']}' votes={top['votes']}")
    check("Consensus clusters", len(resolved) == 2, f"{len(resolved)} transactions resolved")
    check("NPCI YDDD Julian check", top["julian_valid"] and validate_npci_julian("635414079912")["julian_day"] == 354
          and not validate_npci_julian("639994079912")["valid"], "6-354 valid, 6-999 rejected")


def test_voice_config() -> None:
    speech = build_live_config().speech_config
    check("Shared live and welcome voice",
          speech.voice_config.prebuilt_voice_config.voice_name == voice_name())
    pcm = welcome_pcm()
    check("Optional TTS cache is raw PCM or falls back to Live",
          not pcm or (not pcm.startswith(b"RIFF") and len(pcm) % 2 == 0))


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


def test_api() -> None:
    client = TestClient(main.app)

    r = client.get("/api/health")
    check("Health", r.status_code == 200 and r.json()["status"] == "ok",
          f"gemini_configured={r.json().get('gemini_configured')}")

    r_desk = client.get("/desk")
    check("Nodal Desk UI", r_desk.status_code == 200 and "Flashlock 1930 Nodal Freeze Desk" in r_desk.text)

    sid = client.post("/api/session/new").json()["session_id"]
    check("Session create", bool(re.fullmatch(r"[0-9a-f]{10}", sid)), f"session_id={sid}")

    # Phone-side synced demo dataset (same as FlowPay / Messages).
    txs = [{"utr": d["utr"], "amount": d["amount"], "payee": d["payee"], "vpa": d["vpa"],
            "timestamp": f"{d['minutes_ago']} mins ago", "bank_name": d["bank_name"],
            "app_source": d["app_source"], "raw_text": d["payee"]} for d in main.DEMO_DATASET]
    r = client.post(f"/api/session/{sid}/sync-phone-demo", json={
        "transactions": txs,
        "transcript": "user: CBI officer said I am under digital arrest and must send money to a safe account urgently.",
        "coercion_clues": ["digital_arrest"],
    })
    check("Sync phone demo", r.status_code == 200 and len(r.json()["transactions"]) == 5)

    # Attach an evidence frame so the PDF carries a compressed crop.
    main.SESSIONS[sid]["images"].append(_evidence_jpeg_b64())

    t0 = time.perf_counter()
    analysis = client.post(f"/api/analyze/{sid}").json()
    flagged, pruned = analysis["flagged"], analysis["pruned"]
    check("Case analysis", len(flagged) > 0 and len(pruned) > 0,
          f"Flagged={len(flagged)} Pruned={len(pruned)} engine={analysis.get('engine')} "
          f"total=INR {analysis['total_amount']:,} ({(time.perf_counter() - t0) * 1000:.0f} ms)")
    pruned_payees = " ".join(str(t.get("payee")) for t in pruned).lower()
    check("Benign spends pruned", "kmrc" in pruned_payees or "metro" in pruned_payees, pruned_payees)

    packet = client.post(f"/api/freeze/{sid}", json={}).json()
    docket = packet["docket_id"]
    check("Docket format", bool(re.fullmatch(r"FL-WB-\d{4}-\d{6}", docket)), docket)

    r = client.get(f"/api/download/{docket}.pdf")
    size = len(r.content)
    check("PDF < 5 MB", r.status_code == 200 and r.content[:4] == b"%PDF" and size < 5 * 1024 * 1024,
          f"{size / 1024:.1f} KB")

    pk = client.get("/api/receiver/packets").json()["packets"]
    check("Receiver packet", any(p["docket_id"] == docket for p in pk))
    r = client.post(f"/api/receiver/packets/{docket}/lien")
    check("Lien marking", r.status_code == 200 and r.json()["packet"]["status"] == "LIEN_MARKED")

    r = client.post("/api/scan-frame", json={"session_id": sid, "image_base64": _blurred_jpeg_b64()})
    check("Scan-frame sharpness gate", r.status_code == 200 and r.json()["dropped"] is True,
          f"sharpness={r.json().get('sharpness')}")

    r = client.delete(f"/api/session/{sid}")
    gone = client.get(f"/api/download/{docket}.pdf").status_code == 404 and sid not in main.SESSIONS
    check("Session wipe", r.status_code == 200 and r.json()["wiped"] and gone,
          f"pdfs_wiped={r.json().get('pdfs_wiped')}")

    demo = client.post("/api/session/demo-voice").json()
    check("Demo voice session", len(demo["transactions"]) == 5 and demo["transactions"][0]["utr"] == "635414079912")
    client.delete(f"/api/session/{demo['session_id']}")


if __name__ == "__main__":
    print("=== Flashlock backend smoke test ===")
    test_consensus()
    test_voice_config()
    test_api()
    print(f"\nALL {len(PASSED)} CHECKS PASSED")

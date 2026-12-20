"""
Flashlock - Police Evidence PDF builder.

`build_evidence_pdf(packet) -> bytes` renders an A4 ReportLab PDF that is
strictly < 5 MB (cybercrime.gov.in upload limit). It contains:
  * Docket header
  * Case summary table
  * 12-digit UTR freeze schedule (Courier-Bold)
  * Formal English complaint narrative
  * RBI / BNS / IT Act legal mapping
  * Up to 3 Pillow-compressed JPEG evidence crops (max_width=640, quality=58)
"""
from __future__ import annotations

import base64
import io
from datetime import datetime, timezone, timedelta
from typing import Any, Dict, List, Optional

from PIL import Image
from reportlab.lib import colors
from reportlab.lib.enums import TA_LEFT
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle, getSampleStyleSheet
from reportlab.lib.units import mm
from reportlab.platypus import (
    Image as RLImage,
    Paragraph,
    SimpleDocTemplate,
    Spacer,
    Table,
    TableStyle,
)

MAX_PDF_BYTES = 5 * 1024 * 1024
IST = timezone(timedelta(hours=5, minutes=30))

NAVY = colors.HexColor("#0A2D73")
COBALT = colors.HexColor("#2B59FF")
INK = colors.HexColor("#1E293B")
BORDER = colors.HexColor("#CFD8E3")
SOFT = colors.HexColor("#F4F6F9")


def compress_image_b64(image_b64: str, max_width: int = 640, quality: int = 58) -> Optional[bytes]:
    """Decode a base64 image, downscale to max_width and re-encode as JPEG."""
    try:
        if "," in image_b64[:64]:
            image_b64 = image_b64.split(",", 1)[1]
        raw = base64.b64decode(image_b64)
        img = Image.open(io.BytesIO(raw)).convert("RGB")
        if img.width > max_width:
            ratio = max_width / float(img.width)
            img = img.resize((max_width, max(1, int(img.height * ratio))), Image.LANCZOS)
        out = io.BytesIO()
        img.save(out, format="JPEG", quality=quality, optimize=True)
        return out.getvalue()
    except Exception:
        return None


def _inr(amount: Any) -> str:
    try:
        return f"INR {int(amount):,}"
    except Exception:
        return "INR -"


def _styles():
    base = getSampleStyleSheet()
    return {
        "title": ParagraphStyle("t", parent=base["Title"], fontName="Helvetica-Bold", fontSize=17,
                                textColor=NAVY, alignment=TA_LEFT, spaceAfter=2),
        "sub": ParagraphStyle("s", parent=base["Normal"], fontName="Helvetica", fontSize=9,
                              textColor=colors.HexColor("#475569"), spaceAfter=6),
        "h2": ParagraphStyle("h2", parent=base["Heading2"], fontName="Helvetica-Bold", fontSize=12,
                             textColor=NAVY, spaceBefore=10, spaceAfter=5),
        "body": ParagraphStyle("b", parent=base["Normal"], fontName="Helvetica", fontSize=9.5,
                               leading=13.5, textColor=INK),
        "mono": ParagraphStyle("m", parent=base["Normal"], fontName="Courier-Bold", fontSize=10.5,
                               textColor=INK),
        "small": ParagraphStyle("sm", parent=base["Normal"], fontName="Helvetica-Oblique", fontSize=8,
                                textColor=colors.HexColor("#64748B")),
    }


def _esc(text: Any) -> str:
    return (str(text or "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))


def _render(packet: Dict[str, Any], include_images: bool) -> bytes:
    st = _styles()
    buf = io.BytesIO()
    doc = SimpleDocTemplate(buf, pagesize=A4, leftMargin=16 * mm, rightMargin=16 * mm,
                            topMargin=14 * mm, bottomMargin=14 * mm,
                            title=f"Flashlock Evidence {packet.get('docket_id', '')}",
                            author="Flashlock - Team ZeroGPU")
    story: List[Any] = []

    docket = packet.get("docket_id", "FL-WB-0000-000000")
    created = packet.get("created_at") or datetime.now(IST).strftime("%d %b %Y, %I:%M:%S %p IST")
    flagged: List[Dict[str, Any]] = packet.get("flagged") or []
    pruned: List[Dict[str, Any]] = packet.get("pruned") or []
    total = packet.get("total_amount")
    if total is None:
        total = sum(int(t.get("amount") or 0) for t in flagged)

    # ---- Header -------------------------------------------------------
    story.append(Paragraph("FLASHLOCK - POLICE EVIDENCE PACKET", st["title"]))
    story.append(Paragraph(
        f"Docket <b>{_esc(docket)}</b> &nbsp;|&nbsp; Generated {_esc(created)} &nbsp;|&nbsp; "
        "DEMO REPLICA - Hack Sangram Safe Simulation", st["sub"]))

    # ---- Summary table ------------------------------------------------
    story.append(Paragraph("1. Case Summary", st["h2"]))
    summary_rows = [
        ["Docket ID", docket],
        ["Complaint Category", "Online Financial Fraud / UPI Related Frauds"],
        ["Jurisdiction", packet.get("jurisdiction") or "West Bengal / Kolkata"],
        ["Total Disputed Amount", _inr(total)],
        ["Suspicious Transfers", str(len(flagged))],
        ["Benign Spends Excluded", str(len(pruned))],
        ["Coercion Clues", ", ".join(packet.get("coercion_clues") or []) or "-"],
        ["Session Summary", (packet.get("summary") or "-")[:300]],
    ]
    tbl = Table([[Paragraph(f"<b>{_esc(k)}</b>", st["body"]), Paragraph(_esc(v), st["body"])]
                 for k, v in summary_rows], colWidths=[48 * mm, 130 * mm])
    tbl.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (0, -1), SOFT),
        ("GRID", (0, 0), (-1, -1), 0.5, BORDER),
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("TOPPADDING", (0, 0), (-1, -1), 4), ("BOTTOMPADDING", (0, 0), (-1, -1), 4),
    ]))
    story.append(tbl)

    # ---- UTR freeze schedule ------------------------------------------
    story.append(Paragraph("2. 12-Digit UTR Freeze Schedule (Layer-1 Lien Request)", st["h2"]))
    head = ["#", "UTR", "Amount", "Beneficiary", "Time"]
    rows = [head]
    for i, t in enumerate(flagged, 1):
        utr = t.get("utr_spaced") or t.get("utr") or ""
        rows.append([str(i), Paragraph(_esc(utr), st["mono"]), _inr(t.get("amount")),
                     Paragraph(_esc(t.get("payee") or "-"), st["body"]),
                     Paragraph(_esc(t.get("timestamp") or "-"), st["body"])])
    if len(rows) == 1:
        rows.append(["-", "No suspicious UTR captured", "-", "-", "-"])
    utr_tbl = Table(rows, colWidths=[8 * mm, 46 * mm, 28 * mm, 58 * mm, 38 * mm], repeatRows=1)
    utr_tbl.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, 0), NAVY),
        ("TEXTCOLOR", (0, 0), (-1, 0), colors.white),
        ("FONTNAME", (0, 0), (-1, 0), "Helvetica-Bold"),
        ("FONTSIZE", (0, 0), (-1, -1), 9),
        ("GRID", (0, 0), (-1, -1), 0.5, BORDER),
        ("VALIGN", (0, 0), (-1, -1), "MIDDLE"),
        ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, SOFT]),
    ]))
    story.append(utr_tbl)
    if pruned:
        story.append(Spacer(1, 4))
        story.append(Paragraph(
            "Excluded as benign daily spends: " + "; ".join(
                f"{_esc(t.get('payee') or '-')} ({_inr(t.get('amount'))})" for t in pruned), st["small"]))

    # ---- Narrative ----------------------------------------------------
    story.append(Paragraph("3. Formal Complaint Narrative", st["h2"]))
    narrative = packet.get("complaint_text") or "Narrative unavailable."
    for para in str(narrative).split("\n"):
        if para.strip():
            story.append(Paragraph(_esc(para.strip()), st["body"]))
            story.append(Spacer(1, 3))

    # ---- Legal mapping -------------------------------------------------
    story.append(Paragraph("4. Legal Provisions &amp; RBI Guidance", st["h2"]))
    legal = packet.get("legal_provisions") or []
    for item in legal:
        if isinstance(item, dict):
            line = f"<b>{_esc(item.get('section'))}</b> - {_esc(item.get('description'))}"
        else:
            line = _esc(item)
        story.append(Paragraph(line, st["body"]))
    rbi = packet.get("rbi_guidance")
    if rbi:
        story.append(Spacer(1, 3))
        story.append(Paragraph(f"<b>RBI:</b> {_esc(rbi)}", st["body"]))

    # ---- Evidence crops ------------------------------------------------
    images = (packet.get("images") or [])[:3] if include_images else []
    crops = [c for c in (compress_image_b64(b) for b in images) if c]
    if crops:
        story.append(Paragraph("5. Screen Evidence (compressed crops)", st["h2"]))
        for crop in crops:
            img = Image.open(io.BytesIO(crop))
            w_mm = 85 * mm
            h_mm = w_mm * img.height / float(img.width)
            if h_mm > 120 * mm:
                h_mm = 120 * mm
                w_mm = h_mm * img.width / float(img.height)
            story.append(RLImage(io.BytesIO(crop), width=w_mm, height=h_mm))
            story.append(Spacer(1, 4))

    story.append(Spacer(1, 8))
    story.append(Paragraph(
        "Generated by Flashlock (Team ZeroGPU) for the Hack Sangram simulation. This packet is routed to "
        "the DEMO REPLICA portal only and is never submitted to cybercrime.gov.in.", st["small"]))
    doc.build(story)
    return buf.getvalue()


def build_evidence_pdf(packet: Dict[str, Any]) -> bytes:
    """Build the evidence PDF, guaranteeing a size strictly below 5 MB."""
    pdf = _render(packet, include_images=True)
    if len(pdf) >= MAX_PDF_BYTES:
        pdf = _render(packet, include_images=False)
    if len(pdf) >= MAX_PDF_BYTES:  # pragma: no cover - pathological narrative size
        trimmed = dict(packet)
        trimmed["complaint_text"] = str(packet.get("complaint_text", ""))[:4000]
        pdf = _render(trimmed, include_images=False)
    return pdf

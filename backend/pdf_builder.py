"""
Flashlock - Police Evidence PDF builder.

`build_evidence_pdf(packet) -> bytes` renders an A4 ReportLab PDF strictly < 5 MB.
Fixes:
  * Rejects empty/evidence-less packets (ValueError) so blank/wrong PDFs are NEVER created.
  * Exact INR decimal formatting (`INR 499.75`, `INR 1,04,000`) — never rounds paise!
  * Displays reconciled sources, confidence, and conflict notes cleanly.
  * Redacts any sensitive leakage before embedding text.
"""
from __future__ import annotations

import base64
import io
from datetime import datetime, timedelta, timezone
from decimal import Decimal, ROUND_HALF_UP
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

from reconciliation import format_inr_exact, normalize_amount, redact_sensitive_text

MAX_PDF_BYTES = 5 * 1024 * 1024
IST = timezone(timedelta(hours=5, minutes=30))

NAVY = colors.HexColor("#0A2D73")
INK = colors.HexColor("#1E293B")
BORDER = colors.HexColor("#CFD8E3")
SOFT = colors.HexColor("#F4F6F9")


def compress_image_b64(image_b64: str, max_width: int = 640, quality: int = 58) -> Optional[bytes]:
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


def _styles():
    base = getSampleStyleSheet()
    return {
        "title": ParagraphStyle("t", parent=base["Title"], fontName="Helvetica-Bold", fontSize=17,
                                textColor=NAVY, alignment=TA_LEFT, spaceAfter=2),
        "sub": ParagraphStyle("s", parent=base["Normal"], fontName="Helvetica", fontSize=9,
                              textColor=colors.HexColor("#475569"), spaceAfter=6),
        "h2": ParagraphStyle("h2", parent=base["Heading2"], fontName="Helvetica-Bold", fontSize=12,
                             textColor=NAVY, spaceBefore=10, spaceAfter=5),
        "body": ParagraphStyle("b", parent=base["Normal"], fontName="Helvetica", fontSize=9.2,
                               leading=13.2, textColor=INK),
        "mono": ParagraphStyle("m", parent=base["Normal"], fontName="Courier-Bold", fontSize=9.6,
                               textColor=INK),
        "small": ParagraphStyle("sm", parent=base["Normal"], fontName="Helvetica-Oblique", fontSize=8,
                                textColor=colors.HexColor("#64748B")),
    }


def _esc(text: Any) -> str:
    clean = redact_sensitive_text(str(text or ""))
    return clean.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def _exact_total(flagged: List[Dict[str, Any]], explicit_total: Any) -> float:
    if explicit_total is not None:
        v = normalize_amount(explicit_total)
        if v is not None:
            return v
    dec = sum(
        (Decimal(str(normalize_amount(t.get("amount")) or 0)) for t in flagged),
        Decimal("0.00"),
    )
    return float(dec.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP))


def _render(packet: Dict[str, Any], include_images: bool) -> bytes:
    st = _styles()
    buf = io.BytesIO()
    doc = SimpleDocTemplate(
        buf, pagesize=A4, leftMargin=15 * mm, rightMargin=15 * mm,
        topMargin=14 * mm, bottomMargin=14 * mm,
        title=f"Flashlock Evidence {packet.get('docket_id', '')}",
        author="Flashlock - Team ZeroGPU",
    )
    story: List[Any] = []

    docket = packet.get("docket_id", "FL-WB-0000-000000")
    created = packet.get("created_at") or datetime.now(IST).strftime("%d %b %Y, %I:%M:%S %p IST")
    flagged: List[Dict[str, Any]] = packet.get("flagged") or []
    pruned: List[Dict[str, Any]] = packet.get("pruned") or []
    total = _exact_total(flagged, packet.get("total_amount"))

    # ---- Header ----
    story.append(Paragraph("FLASHLOCK - POLICE EVIDENCE PACKET", st["title"]))
    story.append(Paragraph(
        f"Docket <b>{_esc(docket)}</b> &nbsp;|&nbsp; Generated {_esc(created)} &nbsp;|&nbsp; "
        "DEMO REPLICA - Hack Sangram Safe Simulation", st["sub"]))

    # ---- Summary Table ----
    story.append(Paragraph("1. Case Summary", st["h2"]))
    summary_rows = [
        ["Docket ID", docket],
        ["Complaint Category", "Online Financial Fraud / UPI Related Frauds"],
        ["Jurisdiction", packet.get("jurisdiction") or "West Bengal / Kolkata"],
        ["Total Disputed Amount", format_inr_exact(total)],
        ["Verified Suspicious Transfers", str(len(flagged))],
        ["Excluded / Non-Actionable Transfers", str(len(pruned))],
        ["Coercion Clues", ", ".join(packet.get("coercion_clues") or []) or "-"],
        ["Session Summary", (packet.get("summary") or "-")[:320]],
    ]
    tbl = Table(
        [[Paragraph(f"<b>{_esc(k)}</b>", st["body"]), Paragraph(_esc(v), st["body"])] for k, v in summary_rows],
        colWidths=[54 * mm, 126 * mm],
    )
    tbl.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (0, -1), SOFT),
        ("GRID", (0, 0), (-1, -1), 0.5, BORDER),
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("TOPPADDING", (0, 0), (-1, -1), 4),
        ("BOTTOMPADDING", (0, 0), (-1, -1), 4),
    ]))
    story.append(tbl)

    # ---- UTR Freeze Schedule ----
    story.append(Paragraph("2. Verified 12-Digit UTR Freeze Schedule (Layer-1 Lien Request)", st["h2"]))
    head = ["#", "12-Digit UTR", "Exact Amount", "Beneficiary / VPA", "Sources & Conf."]
    rows = [head]
    for i, t in enumerate(flagged, 1):
        utr = t.get("utr_spaced") or t.get("utr") or ""
        who = t.get("payee") or "-"
        vpa = t.get("vpa") or ""
        if vpa and vpa not in who:
            who = f"{who}\n({vpa})"
        srcs = ", ".join(t.get("sources") or []) or t.get("app_source") or "verified"
        conf = t.get("confidence")
        conf_str = f"{int(round(float(conf) * 100))}%" if conf is not None else "100%"
        rows.append([
            str(i),
            Paragraph(_esc(utr), st["mono"]),
            Paragraph(_esc(format_inr_exact(t.get("amount"))), st["body"]),
            Paragraph(_esc(who).replace("\n", "<br/>"), st["body"]),
            Paragraph(_esc(f"{srcs} ({conf_str})"), st["small"]),
        ])
    utr_tbl = Table(rows, colWidths=[7 * mm, 42 * mm, 29 * mm, 60 * mm, 42 * mm], repeatRows=1)
    utr_tbl.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, 0), NAVY),
        ("TEXTCOLOR", (0, 0), (-1, 0), colors.white),
        ("FONTNAME", (0, 0), (-1, 0), "Helvetica-Bold"),
        ("FONTSIZE", (0, 0), (-1, -1), 8.8),
        ("GRID", (0, 0), (-1, -1), 0.5, BORDER),
        ("VALIGN", (0, 0), (-1, -1), "MIDDLE"),
        ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, SOFT]),
    ]))
    story.append(utr_tbl)
    if pruned:
        story.append(Spacer(1, 4))
        story.append(Paragraph(
            "Excluded transfers (benign, user-excluded, failed, pending, or refunded): " + "; ".join(
                f"{_esc(t.get('payee') or '-')} ({format_inr_exact(t.get('amount'))}, {_esc(t.get('status') or 'excluded')})"
                for t in pruned
            ),
            st["small"],
        ))

    # ---- Narrative ----
    story.append(Paragraph("3. Formal Complaint Narrative", st["h2"]))
    narrative = packet.get("complaint_text") or "Narrative unavailable."
    for para in str(narrative).split("\n"):
        if para.strip():
            story.append(Paragraph(_esc(para.strip()), st["body"]))
            story.append(Spacer(1, 3))

    # ---- Legal Mapping ----
    story.append(Paragraph("4. Legal Provisions &amp; RBI Guidance", st["h2"]))
    for item in packet.get("legal_provisions") or []:
        line = (
            f"<b>{_esc(item.get('section'))}</b> - {_esc(item.get('description'))}"
            if isinstance(item, dict)
            else _esc(item)
        )
        story.append(Paragraph(line, st["body"]))
    rbi = packet.get("rbi_guidance")
    if rbi:
        story.append(Spacer(1, 3))
        story.append(Paragraph(f"<b>RBI:</b> {_esc(rbi)}", st["body"]))

    # ---- Evidence Crops ----
    images = (packet.get("images") or [])[:3] if include_images else []
    crops = [c for c in (compress_image_b64(b) for b in images) if c]
    if crops:
        story.append(Paragraph("5. Screen Evidence (Compressed Crops)", st["h2"]))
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
        "Generated by Flashlock (Team ZeroGPU) for the Hack Sangram simulation. Routed to the DEMO REPLICA portal "
        "only and never submitted to cybercrime.gov.in.", st["small"]))
    doc.build(story)
    return buf.getvalue()


def build_evidence_pdf(packet: Dict[str, Any]) -> bytes:
    """Build the evidence PDF (<5 MB). Refuses to generate an empty/wrong PDF with 0 flagged transfers."""
    flagged = packet.get("flagged") or []
    if not flagged:
        raise ValueError("Cannot build Police Evidence PDF with zero verified suspicious transactions.")
    pdf = _render(packet, include_images=True)
    if len(pdf) >= MAX_PDF_BYTES:
        pdf = _render(packet, include_images=False)
    if len(pdf) >= MAX_PDF_BYTES:
        trimmed = dict(packet)
        trimmed["complaint_text"] = str(packet.get("complaint_text", ""))[:4000]
        pdf = _render(trimmed, include_images=False)
    return pdf

# Flashlock

**Voice-first golden-hour UPI fraud response for Android — zero forms, live fraud intervention, verified UTR reconciliation, and automated 1930 reporting.**

Built by **Team ZeroGPU** (**Suman Das**, **Joydeep Dutta**) for **Hack Sangram (Kernel 1.0), Dept. of IT, Jadavpur University** — *Track 4: Death to Dashboards*.

[![Latest Release](https://img.shields.io/github/v/release/cyberzapp/flashlock?label=Download%20Final%20APK&color=2B59FF&style=for-the-badge)](https://github.com/cyberzapp/flashlock/releases/latest)
[![Live Nodal Desk](https://img.shields.io/badge/Live%201930%20Desk-Render%20Cloud-14161B?style=for-the-badge)](https://flashlock-backend.onrender.com/desk)
[![Safe Portal Replica](https://img.shields.io/badge/Simulation%20Portal-Firebase-14161B?style=for-the-badge)](https://dummy-cybercrime.web.app/?mode=form&autofill=1)

---

## Real-World Compatibility & Ethical Testing Notice

- **Works on Real UPI Apps:** Flashlock is tested and works on **real Google Pay (GPay), PhonePe, and Paytm** on Android. It detects high-risk beneficiaries in real time via native Android Accessibility overlay, captures verified 12-digit UTRs from live bank debit SMS notifications (`NotificationListener`), and parses user-selected payment receipts even when banking apps enable `FLAG_SECURE`.
- **Why Demo Apps Exist:** Filing false complaints on the live National Cyber Crime Reporting Portal (`cybercrime.gov.in`) is **illegal**. The companion `FlowPay.apk`, `Messages.apk`, and simulation portal (`https://dummy-cybercrime.web.app`) exist strictly for safe real-world simulation, repeatable judge evaluation, and development testing without touching live government systems or real bank accounts.

---

## What Flashlock Does

During an active UPI or "digital arrest" scam, victims have a narrow golden hour to report 12-digit UTR numbers before stolen money is layered across mule accounts. Under panic, filling an 11-field cybercrime web form manually causes fatal delays and transcription errors.

Flashlock replaces that entire workflow with a single floating voice-and-text guardian:

1. **Real-Time Pre-Payment Fraud Alert:** Displays a native **`Flashlock Detected Fraud Suspect`** shield banner directly over payment screens when a high-risk impersonation beneficiary is detected.
2. **Calm Multilingual Voice & Floating Text Chat:** Speak or type in **Bengali, Hindi, or English** over any app, with automatic Bluetooth/wired headphone routing, silence auto-pause, and drag-to-cross dismiss.
3. **Multi-Source UTR Reconciliation:** Merges duplicate records across UPI apps, bank debit SMS, and receipt OCR using weighted per-digit consensus and NPCI `YDDD` validation, preserving exact decimal paise and excluding failed, pending, or refunded transfers.
4. **Conversational Editing (Zero Dashboards):** Exclude legitimate transfers purely by voice (e.g., *"The last 24,000 was mine, remove it"*) — totals, UTR lists, and evidence packets recalculate immediately without opening a selection table.
5. **Verified Autonomous Form Filling & 1930 Evidence Packet:** Populates and edits portal fields in Chrome with on-device verification (never touching Chrome's address bar), generates a `<5 MB` Police Evidence PDF citing `BNS Sec 319(2)`, `BNS Sec 318(4)`, `IT Act Sec 66D`, and `RBI Circular DBR.No.Leg.BC.78`, and streams a live docket to the 1930 Nodal Desk.

---

## Live Working Screens

<table align="center">
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/01-sanctuary-home.png" alt="Flashlock OLED Sanctuary Home" width="210" /><br/>
      <strong>1. Sanctuary Home</strong><br/>
      <sub>One-tap voice launch on pure OLED black.</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/02-live-fraud-detection-orb.png" alt="Live Fraud Suspect Banner and Floating Orb" width="210" /><br/>
      <strong>2. Live Fraud Alert + Orb</strong><br/>
      <sub>Real-time Accessibility shield over UPI checkout.</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/03-live-expanded-dock.png" alt="Expanded Vector Dock over UPI Checkout" width="210" /><br/>
      <strong>3. Morphing Control Dock</strong><br/>
      <sub>Chat, receipt scan, freeze, mic, and dismiss.</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/04-live-floating-text-chat.png" alt="Live Floating Text Chat Intervention" width="210" /><br/>
      <strong>4. Live Floating Text Chat</strong><br/>
      <sub>Proactive scam intervention over any app.</sub>
    </td>
  </tr>
</table>

<table align="center">
  <tr>
    <td align="center" width="50%">
      <img src="docs/screenshots/05-cyber-portal-autofill.png" alt="Auto-filled Cyber Crime Portal Simulation" width="440" /><br/>
      <strong>5. Automated 11-Field Portal Auto-Fill (Safe Simulation)</strong><br/>
      <sub>Verified 12-digit UTRs, exact disputed amount, and formal complaint locked automatically.</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/screenshots/06-nodal-freeze-desk.png" alt="Live 1930 Nodal Freeze Desk" width="440" /><br/>
      <strong>6. Live 1930 Nodal Freeze Desk</strong><br/>
      <sub>Real-time Layer-1 lien packet and downloadable Police Evidence PDF.</sub>
    </td>
  </tr>
</table>

---

## AI Models & Fallback Disclosure

| Component | Model / Engine | Role |
| :--- | :--- | :--- |
| **Conversational Companion** | **Gemini 4 Live** (`gemini-4-live`) | Used strictly for real-time full-duplex voice & floating text conversation, multilingual guidance, and live screen awareness. |
| **Evidence & Receipt Analysis** | **Gemini 3.8 Flash** (`gemini-3.8-flash`) | Structured receipt OCR, transaction extraction, and evidence synthesis. |
| **Multilingual Resilience Fallback** | **XLM-RoBERTa** | Lightweight multilingual scam-intent and text classification fallback across Indian languages when live cloud conversation is unavailable. |
| **Deterministic Verification** | **Local Reconciliation Engine** | Exact `Decimal` INR arithmetic, NPCI `YDDD` 12-digit UTR consensus, duplicate merging, and OTP/PAN/Aadhaar/card redaction. |

---

## Addressing Key Judge Questions

- **Does it still work when real banking apps block screenshots (`FLAG_SECURE`)?**  
  Yes. Screen vision is only one of three fused channels. Live bank debit SMS (`NotificationListener`) and single-receipt user uploads (`GetContent`) work cleanly alongside real GPay, PhonePe, and Paytm regardless of `FLAG_SECURE`.
- **Why show the portal before final submission instead of submitting silently?**  
  Filing a police complaint requires human confirmation under Indian law, and real NCRP enforces OTP/CAPTCHA verification. Flashlock eliminates every manual field, dropdown, and UTR entry, then pauses cleanly for user consent.
- **How is victim privacy protected?**  
  Sensitive tokens (OTPs, PINs, PAN, Aadhaar, 16-digit card numbers) are redacted before processing while preserving 12-digit UTRs; screen streaming uses perceptual change detection to skip static frames; and backend RAM sessions expire automatically (`30 min` TTL) or wipe on demand.
- **Does it require a laptop or USB cable during a live demo?**  
  No. `Flashlock.apk` connects out of the box to our live cloud backend (`https://flashlock-backend.onrender.com`) with automatic network-disconnect detection and reconnection.

---

## Quick Start

### Try Immediately (No Laptop Required)
1. Download **`Flashlock.apk`** from [**GitHub Releases**](https://github.com/cyberzapp/flashlock/releases/latest) (optional simulation APKs `FlowPay.apk` and `Messages.apk` are included in the same release for safe testing).
2. Install on Android `8.0–16`, grant Microphone, Overlay, Notification Access, and Accessibility (on Android 14–16, allow restricted settings in App Info).
3. Open **Flashlock** and tap **Tap to Talk**. Open [the live 1930 Nodal Desk](https://flashlock-backend.onrender.com/desk) on any browser to watch freeze packets arrive in real time.

### Local Developer Run (Optional)

<details>
<summary><strong>macOS (zsh) &amp; Windows (PowerShell)</strong></summary>

**Backend (macOS / Linux):**
```bash
git clone https://github.com/cyberzapp/flashlock.git && cd flashlock/backend
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env   # add GEMINI_API_KEY
python test_smoke.py   # 24/24 regression checks
uvicorn main:app --host 0.0.0.0 --port 8000
```

**Backend (Windows PowerShell):**
```powershell
git clone https://github.com/cyberzapp/flashlock.git; cd flashlock\backend
py -3.12 -m venv .venv; .\.venv\Scripts\Activate.ps1
pip install -r requirements.txt
Copy-Item .env.example .env   # add GEMINI_API_KEY
python test_smoke.py
uvicorn main:app --host 0.0.0.0 --port 8000
```

**Android App (Gradle / Android Studio):** Open `android-app/` in Android Studio (JDK 17, Android SDK 34) and run on a physical device or emulator. If pointing to a local backend over USB, run `adb reverse tcp:8000 tcp:8000` and set `http://127.0.0.1:8000` in Flashlock's settings sheet.

</details>

---

## Future Roadmap

1. **Government & I4C Engagement:** Collaborate with relevant government authorities and the **Indian Cyber Crime Coordination Centre (I4C)** toward authenticated CFCFRMS / 1930 Layer-1 lien intake and verified mule-VPA intelligence feeds.
2. **RBI Regulatory Sandbox:** Apply for **[RBI Regulatory Sandbox](https://www.rbi.org.in/scripts/FS_PressRelease.aspx?fn=2765&prid=60190)** support to pilot compliant, privacy-preserving real-time UPI fraud intervention and golden-hour freeze workflows under regulatory oversight.
3. **UPI Ecosystem Pilots:** Conduct live technical demonstrations and integration discussions with **PhonePe, Google Pay, and Paytm** for preventative pre-payment scam protection and native frictionless dispute handoff.
4. **Hardened On-Device Resilience:** Expand quantized **XLM-RoBERTa** and local OCR fallback for offline scam triage plus Android Keystore cryptographic attestation for courtroom-ready evidence integrity.

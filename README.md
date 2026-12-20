# Flashlock

**Stolen money frozen in seconds — zero forms, real-time Gemini 4 Live voice, continuous 1 FPS screen vision, and autonomous Android screen control.**

Built by **Team ZeroGPU** (**Suman Das** — Lead Systems Engineer, **Joydeep Dutta** — Demo & Stage Operations) for **Hack Sangram (Kernel 1.0), Dept. of IT, Jadavpur University** — *Problem Statement #4: Death to Dashboards*.

[![Latest Release](https://img.shields.io/github/v/release/cyberzapp/flashlock?label=Download%20Flashlock%20v2.0%20APKs&color=2B59FF&style=for-the-badge)](https://github.com/cyberzapp/flashlock/releases/latest)
[![Android Min SDK](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--34)-14161B?style=for-the-badge)](https://github.com/cyberzapp/flashlock/releases/latest)
[![Gemini 4 Live](https://img.shields.io/badge/Gemini%204%20Live-v1beta%20Full--Duplex-2B59FF?style=for-the-badge)](#system-architecture)

> **Direct APK Downloads:** Grab all 3 standalone Android APKs from [**GitHub Releases (`v2.0.0`)**](https://github.com/cyberzapp/flashlock/releases/latest) — `Flashlock.apk`, `FlowPay.apk` (custom judge-selectable amounts & dummy UPIs), and `Messages.apk` (live synced bank SMS).
>
> **Ethical Simulation Boundary:** Flashlock never submits test complaints to live `cybercrime.gov.in`. All demo runs route strictly to the Firebase-hosted **National Cyber Crime Reporting Portal Replica** (`https://dummy-cybercrime.web.app/?mode=form&autofill=1`), visibly labeled `DEMO REPLICA - Hack Sangram Safe Simulation`.

---

## Why Flashlock?

During an active UPI or "digital arrest" scam, victims have a narrow **golden hour** to report 12-digit UTRs before stolen funds are layered across mule accounts. Traditional cybercrime portals force panicking victims through 11+ form fields, dropdowns, and manual UTR transcription.

**Flashlock kills the dashboard entirely:**
- **Calm Voice-First Sanctuary & Smart Audio Routing:** One tap launches a full-duplex **Gemini 4 Live** voice companion in **Kolkata Bengali (বাংলা)**, **Hindi**, or **Indian English**. Automatically routes to connected **Bluetooth / wired / USB headphones** (with live hot-plug switching) and falls back to loudspeaker only when no headset is connected.
- **Intelligent Evidence Reconciliation (`reconciliation.py`):** Merges duplicate transactions across FlowPay, Bank SMS, and Vision OCR via source-weighted per-digit consensus + NPCI `YDDD` Julian checks; preserves exact decimal paise (`INR 499.75`); preserves multiple distinct payments to the same beneficiary; excludes failed, pending, and refunded transfers (linking refunds to original debits); detects cross-source conflicts; and tracks field-level confidence & provenance.
- **Conversational Memory & Correction (Zero Dashboards):** Correct any transaction purely by voice (e.g., *"না, শেষের চব্বিশ হাজারটা আমি নিজে দিয়েছি"* -> excludes `INR 24,000` and recalculates `INR 1,04,000` immediately; or explicitly include a `INR 99` scam transfer).
- **Verified Autonomous Screen Control & Real-Time Chrome Form Editing:** Opens any website in Chrome (`open_url`), fills or edits ANY blank or already-filled form input box in real time (`fill_field`, strictly excluding Chrome's address bar), taps buttons (`click_on_screen`), and scrolls (`scroll_screen`) — waiting for real on-device `action_result` verification before reporting success to Gemini.
- **Privacy-First Processing & Network Resilience:** Perceptual `16x16` screen-change detection cuts static frame traffic, on-device + backend redaction scrubs OTPs/PINs/PAN/Aadhaar/16-digit cards while preserving 12-digit UTRs, single-receipt image picker avoids blanket gallery scans, automatic RAM TTL deletes expired sessions, and live `ConnectivityManager` banners detect internet drops and auto-reconnect cleanly.
- **Police Evidence PDF & Live 1930 Nodal Desk:** Refuses empty/unverified reports (`HTTP 422`), deduplicates dockets, purges receiver packets on session wipe, generates `<5 MB` ReportLab A4 evidence packets citing `BNS Sec 319(2)`, `BNS Sec 318(4)`, `IT Act Sec 66D`, and `RBI Circular DBR.No.Leg.BC.78`, and streams live updates to `/desk`.

---

## Product Demo & Screenshots

### 1. OLED Sanctuary UI & Readiness Controls

<table align="center">
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/01-sanctuary-home.png" alt="Flashlock OLED Sanctuary Home Screen" width="260" /><br/>
      <strong>Sanctuary Home</strong><br/>
      <sub>Pure OLED #000000 canvas, 5-cloud Pure Blue Silk Mist Orb, zero forms, single cobalt Tap to Talk CTA.</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/02-permissions-sheet.png" alt="Guardian Readiness Permissions Sheet" width="260" /><br/>
      <strong>Guardian Readiness</strong><br/>
      <sub>One-tap runtime permissions, overlay, notification listener, accessibility, and Android 14-16 restricted settings shortcut.</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/03-endpoints-sheet.png" alt="Endpoints and Case Controls Sheet" width="260" /><br/>
      <strong>Endpoints &amp; Case Vault</strong><br/>
      <sub>Configure backend/portal URLs, 1-tap latest screenshot OCR scan, open generated Police PDF, or wipe RAM session.</sub>
    </td>
  </tr>
</table>

### 2. Floating Blue Silk Orb & Morphing 5-Button Vector Dock (Over Live Payment Apps)

Right after `MediaProjection` approval, Flashlock automatically minimizes to the Home Screen (`moveTaskToBack(true)`), leaving only the draggable `72dp` **Pure Blue Silk Mist Orb**. Tapping the orb spring-morphs it into the 5-button crisp Vector Drawable dock (auto-collapsing after `4.5s`). Once suspicious UTRs are captured, the Shield-Lock button illuminates cobalt.

<table align="center">
  <tr>
    <td align="center" width="50%">
      <img src="docs/screenshots/04-floating-orb-flowpay.png" alt="Floating Blue Silk Orb over FlowPay" width="280" /><br/>
      <strong>Collapsed Floating Blue Silk Orb</strong><br/>
      <sub>Continuous 1 FPS screen vision + live translucent voice caption over FlowPay without blocking the screen.</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/screenshots/05-expanded-dock-flowpay.png" alt="Expanded 5-Button Vector Dock over FlowPay" width="280" /><br/>
      <strong>Expanded 5-Button Gemini-Live Dock</strong><br/>
      <sub>Crisp white Android Vector Drawables (zero emojis), cobalt-lit Shield Freeze button, and 116x56dp Blue Silk Pill Orb.</sub>
    </td>
  </tr>
</table>

### 3. Instant 11-Field Portal Auto-Fill & Live 1930 Nodal Freeze Desk

When the user says **"Freeze it"** (or **"এখনই ফ্রিজ করো"** / **"अभी फ्रीज करो"**), Flashlock dispatches `freeze_executed` in under `5 ms`, launches Chrome straight into the pre-filled portal with verified 12-digit UTRs (without touching Chrome's address bar), and streams the docket + `<5 MB` Police Evidence PDF to the live `/desk` nodal monitor.

<p align="center">
  <img src="docs/screenshots/06-cyber-portal-autofill.png" alt="Auto-filled National Cyber Crime Reporting Portal Replica" width="760" /><br/>
  <strong>11-Field URL-Driven Auto-Fill on the Safe Simulation Portal</strong><br/>
  <sub>All required fields, INR 1,04,000 disputed amount, verified 12-digit UTRs, suspect VPA, and formal RBI/BNS complaint locked in one shot.</sub>
</p>

<p align="center">
  <img src="docs/screenshots/07-nodal-freeze-desk.png" alt="Flashlock 1930 Nodal Freeze Desk" width="760" /><br/>
  <strong>Live 1930 Nodal Freeze Desk (<code>http://127.0.0.1:8000/desk</code>)</strong><br/>
  <sub>Real-time WebSocket receiver for bank/police nodal officers with one-click Layer-1 Lien marking and Police Evidence PDF download.</sub>
</p>

---

## System Architecture

```mermaid
flowchart LR
    subgraph Android["Android Phone (com.zerogpu.flashlock)"]
        UI["OLED Sanctuary + 5-Cloud Blue Silk Orb"]
        AUD["AudioRecord 16kHz + Hardware AEC\nAudioTrack 24kHz Channel(512) Worker"]
        VIS["MediaProjection 1 FPS Vision\n(Continuous across FlowPay, SMS, Chrome)"]
        A11Y["AccessibilityService + NotificationListener\n(click_on_screen, scroll_screen, Chrome URL-bar Guard)"]
    end

    subgraph Backend["FastAPI Backend (:8000 via adb reverse)"]
        WS["/ws/live/{sid}\nFull-Duplex Async Bridge"]
        UTR["UTRConsensusTracker\nPer-Digit Majority Vote + NPCI YDDD"]
        AI["ai_pipeline.py\nasyncio.to_thread(gemini-3.8-flash)"]
        PDF["pdf_builder.py\nReportLab A4 Evidence PDF (<5 MB)"]
        DESK["/desk & /ws/receiver\n1930 Nodal Freeze Feed"]
    end

    subgraph Cloud["Google AI + Simulation Portal"]
        LIVE["Gemini 4 Live (v1beta)\nVoice: Kore | minimal thinking | proactive_video"]
        PORTAL["Cyber Crime Portal Replica\nhttps://dummy-cybercrime.web.app"]
    end

    AUD <-->|"16kHz / 24kHz PCM Base64"| WS
    VIS -->|"1 FPS JPEG Base64"| WS
    A11Y -->|"Non-interrupting [LIVE SCREEN CONTEXT]"| WS
    WS <-->|"Live API (v1beta) + 4 NON_BLOCKING Tools"| LIVE
    WS -->|"Instant <5ms freeze_executed"| UI
    WS -.->|"Background task"| AI
    VIS --> UTR --> AI --> PDF --> DESK
    UI -->|"URL 11-Field Auto-Fill"| PORTAL
    A11Y -->|"Hands-Free Next / Submit Tap"| PORTAL
```

### Key Engineering Standards
- **Zero Unicode Emojis Anywhere:** All UI icons use Material Icons (`Icons.Rounded.*`), custom Android Vector Drawables (`ic_dock_add`, `ic_dock_freeze`, `ic_dock_mic`, `ic_dock_mic_off`, `ic_dock_close`), and inline SVGs.
- **Pure Blue Silk Mist Voice Orb Only:** 5 softly-feathered Lissajous-orbiting blue/cobalt/azure/periwinkle radial clouds clipped to a circle or horizontal capsule — never flashes red, green, or amber.
- **Zero Audio Stall & Zero Echo Loops:** Dedicated `Channel<ByteArray>(512)` playback worker, `MODE_IN_COMMUNICATION` + `TYPE_BUILTIN_SPEAKER` + hardware `AcousticEchoCanceler` / `NoiseSuppressor`, exact non-drifting `isPlayingAudio + 180ms` tail echo gate, and bounded exponential-backoff WebSocket auto-reconnect.
- **Android 14–16 Compliance:** Registers `MediaProjection.Callback` before `createVirtualDisplay`, uses `START_NOT_STICKY` with `MICROPHONE`-only foreground fallback, keeps continuous 1 FPS live vision across Chrome even after freezing, and strictly excludes Chrome `url_bar`/`omnibox`/`location_bar`/`search_box`/`toolbar` from Accessibility interaction.

---

## Repository Structure

```text
flashlock/
├── .gitignore                        # Ignores .env, *firebase-adminsdk*.json, *.apk, build/, .venv/
├── README.md                         # Product showcase, screenshots, macOS & Windows setup guides
├── docs/screenshots/                 # Live captured Android & Nodal Desk product screenshots
├── backend/                          # FastAPI + Gemini 4 Live (v1beta) + Gemini 3.8 Flash + ReportLab PDF
│   ├── .env.example                  # Environment variable template (copy to local .env)
│   ├── requirements.txt
│   ├── main.py                       # REST API + /ws/live/{session_id} + /ws/receiver + /desk UI
│   ├── live_voice.py                 # Full-duplex Gemini 4 Live bridge + 4 NON_BLOCKING action tools
│   ├── ai_pipeline.py                # Non-blocking asyncio.to_thread vision OCR & case analysis
│   ├── utr_consensus.py              # Multi-frame per-digit majority voting + NPCI YDDD check
│   ├── pdf_builder.py                # Guaranteed <5 MB ReportLab Police Evidence PDF builder
│   └── test_smoke.py                 # End-to-end backend smoke test suite (18 assertions)
└── android-app/                      # Native Kotlin + Jetpack Compose Android App (com.zerogpu.flashlock)
    ├── build.gradle.kts              # AGP 8.5.2, Kotlin 2.0.21, Compose plugin 2.0.21
    ├── settings.gradle.kts
    ├── gradle.properties
    └── app/src/main/
        ├── AndroidManifest.xml
        ├── res/                      # Adaptive shield-bolt icon, 5 white dock Vector Drawables, A11y config
        └── java/com/zerogpu/flashlock/
            ├── MainActivity.kt
            ├── data/FlashlockStateStore.kt
            ├── network/FlashlockApiClient.kt
            ├── network/LiveVoiceClient.kt
            └── service/
                ├── FlashlockOverlayService.kt
                ├── FlashlockNotificationListener.kt
                ├── FlashlockAccessibilityService.kt
                └── ScreenCaptureManager.kt
```

---

## Setup Guide A — macOS (`zsh` — Apple Silicon & Intel)

### Prerequisites
- **macOS 13+** with `git`, **Python 3.11 or 3.12** (`brew install python@3.12`)
- **Android Studio** (provides Android SDK `34`, `platform-tools`/`adb`, and bundled JDK 17)
- A **Google AI Studio API key** with access to `gemini-4-live` and `gemini-3.8-flash`
- An Android phone (Android 8.0–16) with **USB Debugging** enabled, connected via a data USB-C cable

### 1. Clone & Start the FastAPI + Gemini 4 Live Backend
```bash
git clone https://github.com/cyberzapp/flashlock.git
cd flashlock/backend

python3 -m venv .venv
source .venv/bin/activate
pip install --upgrade pip
pip install -r requirements.txt

# Configure your local API key (never committed to git)
cp .env.example .env
nano .env   # Set GEMINI_API_KEY=<your_google_ai_studio_key>

# Run the 18-point backend smoke test
python test_smoke.py

# Start the live server on port 8000
./.venv/bin/python -m uvicorn main:app --host 0.0.0.0 --port 8000
```
Verify in a second terminal:
```bash
curl -s http://127.0.0.1:8000/api/health
# Expected: {"status":"ok","gemini_configured":true,...}
```
Open the live 1930 Nodal Freeze Desk in your browser: **`http://127.0.0.1:8000/desk`**

### 2. Install `Flashlock.apk` (Fast Path via GitHub Release OR Build via Gradle / Android Studio)

**Option 1 — Fast Install from GitHub Releases:**
```bash
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$PATH"

curl -L -o Flashlock.apk https://github.com/cyberzapp/flashlock/releases/download/v2.0.0/Flashlock.apk
curl -L -o FlowPay.apk https://github.com/cyberzapp/flashlock/releases/download/v2.0.0/FlowPay.apk
curl -L -o Messages.apk https://github.com/cyberzapp/flashlock/releases/download/v2.0.0/Messages.apk
adb devices
adb reverse tcp:8000 tcp:8000
adb install -r Flashlock.apk
adb install -r FlowPay.apk
adb install -r Messages.apk
```

**Option 2 — Build from Source on macOS CLI:**
```bash
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
if [ -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]; then
  export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
else
  export JAVA_HOME="$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home"
fi

cd android-app
echo "sdk.dir=$ANDROID_HOME" > local.properties
chmod +x gradlew
./gradlew assembleDebug

mkdir -p ../final-apks
cp app/build/outputs/apk/debug/app-debug.apk ../final-apks/Flashlock.apk

adb devices
adb reverse tcp:8000 tcp:8000
adb install -r ../final-apks/Flashlock.apk
```

**Option 3 — Run Directly from Android Studio (macOS):**
1. Open **Android Studio** -> **Open** -> select `flashlock/android-app`.
2. Wait for Gradle Sync (Gradle `8.10.2`, JDK `17` JBR).
3. Select your connected USB phone (or a Pixel AVD) in the top device picker and click **Run (`^R`)**.
4. In Terminal, run `adb reverse tcp:8000 tcp:8000` so the phone's `127.0.0.1:8000` bridges to your Mac backend.

*(Optional Projector Mirroring on macOS: `brew install scrcpy && scrcpy --stay-awake --window-title "Flashlock Live"`)*

---

## Setup Guide B — Windows (`PowerShell` — Windows 10 / 11)

### Prerequisites
- **Git for Windows**, **Python 3.11 or 3.12** (`winget install Python.Python.3.12`)
- **Android Studio** (provides Android SDK `34` at `%LOCALAPPDATA%\Android\Sdk`, `adb.exe`, and bundled JDK 17)
- Phone OEM USB driver (if `adb devices` doesn't immediately list your device) and **USB Debugging** enabled on the phone

### 1. Clone & Start the FastAPI + Gemini 4 Live Backend
```powershell
git clone https://github.com/cyberzapp/flashlock.git
cd flashlock\backend

py -3.12 -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install --upgrade pip
pip install -r requirements.txt

# Configure your local API key (never committed to git)
Copy-Item .env.example .env
notepad .env   # Set GEMINI_API_KEY=<your_google_ai_studio_key>

# Run the 18-point backend smoke test
python test_smoke.py

# Start the live server on port 8000
.\.venv\Scripts\python.exe -m uvicorn main:app --host 0.0.0.0 --port 8000
```
Verify in a second PowerShell window:
```powershell
Invoke-RestMethod http://127.0.0.1:8000/api/health
```
Open the live 1930 Nodal Freeze Desk in your browser: **`http://127.0.0.1:8000/desk`**

### 2. Install `Flashlock.apk` (Fast Path via GitHub Release OR Build via Gradle / Android Studio)

**Option 1 — Fast Install from GitHub Releases:**
```powershell
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:Path = "$env:ANDROID_HOME\platform-tools;$env:Path"

Invoke-WebRequest -Uri "https://github.com/cyberzapp/flashlock/releases/download/v2.0.0/Flashlock.apk" -OutFile "Flashlock.apk"
Invoke-WebRequest -Uri "https://github.com/cyberzapp/flashlock/releases/download/v2.0.0/FlowPay.apk" -OutFile "FlowPay.apk"
Invoke-WebRequest -Uri "https://github.com/cyberzapp/flashlock/releases/download/v2.0.0/Messages.apk" -OutFile "Messages.apk"
adb devices
adb reverse tcp:8000 tcp:8000
adb install -r Flashlock.apk
adb install -r FlowPay.apk
adb install -r Messages.apk
```

**Option 2 — Build from Source on Windows PowerShell:**
```powershell
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:Path = "$env:ANDROID_HOME\platform-tools;$env:Path"
if (Test-Path "C:\Program Files\Android\Android Studio\jbr") {
    $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
}

cd android-app
$sdkEscaped = $env:ANDROID_HOME.Replace("\", "\\")
Set-Content -Path local.properties -Value "sdk.dir=$sdkEscaped"
.\gradlew.bat assembleDebug

New-Item -ItemType Directory -Force -Path ..\final-apks | Out-Null
Copy-Item app\build\outputs\apk\debug\app-debug.apk ..\final-apks\Flashlock.apk

adb devices
adb reverse tcp:8000 tcp:8000
adb install -r ..\final-apks\Flashlock.apk
```

**Option 3 — Run Directly from Android Studio (Windows):**
1. Open **Android Studio** -> **Open** -> select `flashlock\android-app`.
2. Let Gradle Sync finish using the bundled JDK 17 JBR.
3. Choose your connected USB phone (or Pixel AVD) and click **Run (`Shift+F10`)**.
4. In PowerShell, run `adb reverse tcp:8000 tcp:8000`.

> **Cross-OS Debug Keystore Tip:** If switching between a Windows laptop and a Mac produces `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, run `adb uninstall com.zerogpu.flashlock` once before `adb install Flashlock.apk`. On Android 14–16, grant Accessibility and Notification Access via **Settings -> Apps -> Flashlock -> (top-right menu) -> Allow restricted settings**.

---

## 2-Minute Live Demo Flow

1. **Pre-Stage Check:** Ensure `uvicorn` is running (`gemini_configured: true`), `adb reverse tcp:8000 tcp:8000` is active, speaker volume is `100%`, and Flashlock shows **`Ready`** in the top-right shield pill.
2. **Launch Guardian:** Tap **`Tap to Talk`** -> tap **`Start now`** on Android's screen-cast dialog. Flashlock drops to the Home Screen automatically, leaving only the floating **Blue Silk Orb**, and greets you calmly on speakerphone within `<1s`.
3. **Speak Naturally (Bengali / Hindi / English):** Open your UPI app (or say *"Open FlowPay"*) and ask:
   > *"আমার FlowPay থেকে ₹84,500 টাকা কেটে নিয়েছে, কী করব?"*
4. **Instant Emergency Freeze:** Say *"এখনই ফ্রিজ করো"* or *"Freeze it now!"*. Within `<1s`, Flashlock fires `execute_emergency_freeze`, launches Chrome to the 11-field auto-filled Cyber Crime Portal Replica (never touching the URL bar), and streams the docket + Police PDF to `http://127.0.0.1:8000/desk`.
5. **Hands-Free Submission:** Say *"Click Next"* -> *"Click Preview and Continue"* -> *"Click Confirm and Submit"* -> Flashlock reads back the generated `NCRP-WB-2026-XXXXXX` acknowledgement docket aloud.

---

## Free Cloud Backend Hosting Guide (Full `wss://` WebSocket Support)

You do NOT need a paid server to run Flashlock without a USB cable. Because Flashlock streams full-duplex voice over WebSockets (`/ws/live/{session_id}`), use any of these **4 free hosting options** (all pre-configured in this repo via [render.yaml](render.yaml) and [backend/Dockerfile](backend/Dockerfile)):

| Option | Free Tier | WebSockets (`wss://`) | Best For |
| :--- | :--- | :---: | :--- |
| **1. Render (Blueprint)** | 750 free hrs/mo | Yes | Fastest 1-click permanent HTTPS URL from GitHub (`render.yaml` ready) |
| **2. Google Cloud Run** | 2M req/mo + 180k vCPU-sec/mo | Yes (`asia-south1` Mumbai!) | Lowest latency in India + zero USB cable during live demos |
| **3. Cloudflare Quick Tunnel** | 100% Free (zero signup) | Yes | Instant 3-second `https://*.trycloudflare.com` URL straight to your laptop |
| **4. Hugging Face Spaces (Docker)** | Free 2 vCPU / 16 GB RAM | Yes | Always-warm Docker container using `backend/Dockerfile` |

### Option 1 — Render (1-Click Free Deploy via `render.yaml`)
1. Go to [dashboard.render.com](https://dashboard.render.com) -> **New +** -> **Blueprint** -> connect `cyberzapp/flashlock`.
2. Render automatically detects `render.yaml` (`rootDir: backend`, `plan: free`).
3. Add your `GEMINI_API_KEY` secret in Render's Environment tab and click **Apply**.
4. Copy your live URL (`https://flashlock-backend.onrender.com`), open **Flashlock -> Settings (top-right Tune icon)**, paste it into **Backend URL**, and tap **Save Endpoints**.

### Option 2 — Google Cloud Run (Free Tier, Mumbai `asia-south1` Region)
```bash
cd backend
gcloud run deploy flashlock-backend \
  --source . \
  --region asia-south1 \
  --allow-unauthenticated \
  --timeout 3600 \
  --set-env-vars "GEMINI_MODEL=gemini-3.8-flash,GEMINI_LIVE_MODEL=gemini-4-live,SESSION_TTL_SECONDS=1800" \
  --set-env-vars "GEMINI_API_KEY=<YOUR_GEMINI_API_KEY>"
```
Paste the printed `https://flashlock-backend-xxxx-el.a.run.app` URL into Flashlock's **Backend URL** setting!

### Option 3 — Cloudflare Quick Tunnel (Zero Signup, Instant 5G Demo Without USB Cable)
```bash
# macOS: brew install cloudflared   |   Windows: winget install Cloudflare.cloudflared
cloudflared tunnel --url http://127.0.0.1:8000
```
Cloudflare prints a live `https://<random>.trycloudflare.com` HTTPS/WSS URL in 3 seconds — paste it into Flashlock's **Backend URL** and unplug the USB cable!

---

## Development Scopes & Production Roadmap

### Delivered in `v2.0.0`
- **Intelligent Evidence Reconciliation (`reconciliation.py`):** Multi-app dedup, weighted OCR consensus, exact paise precision (`499.75`), multiple payments to same beneficiary, failed/pending/refunded handling + refund linking, conflict detection, and field-level provenance.
- **Conversational Memory & Voice Correction:** Natural Bengali/Hindi/English `update_transaction_selection` recalculation without opening any dashboard.
- **Verified Autonomous Screen Control & Real-Time Web Form Editing:** `fill_field` + `open_url` + `click_on_screen` + `scroll_screen` with real Android `action_result` verification and strict Chrome URL-bar protection.
- **Bluetooth & Wired Headset Smart Audio Routing:** Respects connected Bluetooth/wired headphones with live `AudioDeviceCallback` hot-plug switching.
- **Privacy-First Processing & Network Resilience:** `16x16` perceptual screen-change detection, OTP/PAN/Aadhaar/Card redaction, single-receipt image picker, automatic RAM TTL deletion, and live `ConnectivityManager` offline/online banners + auto-reconnect.
- **Judge-Proof `FlowPay.apk` & `Messages.apk`:** Enter any custom amount (including decimals), pick from 6 dummy UPI presets or any custom UPI ID, choose `Completed`/`Pending`/`Failed`/`Refunded`, and watch live push notifications + synced bank SMS in `Messages`.
- **24-Point Automated Regression Suite (`backend/test_smoke.py`)** + Free Cloud Hosting configs (`render.yaml`, `backend/Dockerfile`).

### Next-Phase Production Scopes
1. **Direct I4C CFCFRMS & NPCI UDIR API Integration:** Replace the safe simulation portal endpoint with authenticated bank/NPCI Layer-1 lien webhooks under RBI regulatory sandbox approval.
2. **On-Device Offline Emergency Fallback:** Package quantized on-device UTR OCR + local Hindi/Bengali TTS fallback so Flashlock still isolates UTRs and dials `1930` when cellular data drops completely.
3. **Play Integrity & Hardware Keystore Attestation:** Cryptographically sign captured screen evidence frames + timestamps with Android Keystore (`StrongBox`) for Section 63 BSA (formerly Section 65B) courtroom admissibility.
4. **Regional Language Expansion:** Add Tamil, Telugu, Marathi, Gujarati, Kannada, and Odia verbal-freeze safety nets alongside Bengali, Hindi, and English.
5. **Cloud Backend Deployment (`wss://`):** Deploy the FastAPI bridge to Cloud Run with TLS WebSockets so victims never need a USB cable or local laptop.

# Flashlock

**Stolen money frozen in seconds — zero forms, real-time Gemini 4 Live voice, continuous 1 FPS screen vision, and autonomous Android screen control.**

- **Event:** Hack Sangram (Kernel 1.0), Dept. of IT, Jadavpur University — Problem Statement #4: *Death to Dashboards*
- **Team:** ZeroGPU (**Suman Das** — Lead Systems Engineer, **Joydeep Dutta** — Demo & Stage Operations)
- **Ethical Boundary:** Flashlock NEVER submits test complaints to real `cybercrime.gov.in`. Every demo run routes strictly to the Firebase-hosted **National Cyber Crime Reporting Portal Replica** (`https://dummy-cybercrime.web.app/?mode=form&autofill=1`), visibly labeled `DEMO REPLICA - Hack Sangram Safe Simulation`.

---

## 1. Repository Architecture

```text
flashlock/
├── .gitignore                        # Strictly ignores .env, *firebase-adminsdk*.json, *.apk, build/, .venv/
├── README.md                         # Setup guide + UI & Voice Agent Standards
├── backend/                          # FastAPI + Gemini 4 Live (v1beta) + Gemini 3.8 Flash + ReportLab PDF
│   ├── .env.example                  # Environment template (copy to local .env)
│   ├── requirements.txt
│   ├── main.py                       # REST + /ws/live/{session_id} + /ws/receiver
│   ├── live_voice.py                 # Full-duplex Gemini 4 Live audio + 1 FPS vision + 4 NON_BLOCKING tools
│   ├── ai_pipeline.py                # Non-blocking asyncio.to_thread vision & case analysis
│   ├── utr_consensus.py              # Multi-frame per-digit majority voting + NPCI YDDD Julian check
│   ├── pdf_builder.py                # Guaranteed <5 MB ReportLab Police Evidence PDF
│   └── test_smoke.py                 # End-to-end backend smoke test
├── android-app/                      # Core Native Android App (com.zerogpu.flashlock)
│   └── app/src/main/                 # OLED Sanctuary UI, 5-cloud Pure Blue Silk Orb, Overlay Dock, A11y & Vision
└── final-apks/                       # Local gitignored output folder (Flashlock.apk)
```

---

## 2. Mandatory Zero-Emoji & Real-Time Voice Agent Standards

1. **Zero Unicode Emojis Anywhere:**
   - Never use Unicode emojis as UI icons in Android XML, Kotlin/Compose, notifications, or HTML.
   - Use Android Vector Drawables (`ic_dock_add.xml`, `ic_dock_freeze.xml`, `ic_dock_mic.xml`, `ic_dock_mic_off.xml`, `ic_dock_close.xml`), Material Icons (`Icons.Rounded.*`), and inline `<svg>` vector paths only.
2. **Pure Blue Silk Mist Voice Orb Only:**
   - 5 softly-feathered Lissajous-orbiting blue/cobalt/azure/periwinkle radial clouds (`#CC5B6CFF`, `#CC4DB8FF`, `#B82553FA`, `#99A6E1FF`, `#66E0F4FF`) inside a clipped circle or capsule with a soft outer periwinkle bloom (`#664F8BFF`). Never flash red, green, or amber.
3. **Zero Tape-Recorder / Zero Audio Stall:**
   - Uses `gemini-4-live` (`v1beta`), `Kore` voice, `thinking_level="minimal"`, `proactivity=ProactivityConfig(proactive_video=True)`, `while True:` multi-turn receive loop, non-interrupting `send_client_content(..., turn_complete=False)` for background screen updates, `await asyncio.to_thread(...)` for all sync SDK/Pillow work, `<5 ms` `freeze_executed` dispatch, and an English/Bengali/Hindi verbal-freeze safety net.
4. **Android 14-16 Native Rigor:**
   - Registers `MediaProjection.Callback` BEFORE `createVirtualDisplay`; uses `START_NOT_STICKY` + `MICROPHONE`-only fallback; streams continuous **1 FPS live vision** across all apps including Chrome; routes audio via `MODE_IN_COMMUNICATION` + `TYPE_BUILTIN_SPEAKER` + hardware AEC + exact `isPlayingAudio + 180ms` tail echo gate + `Channel<ByteArray>(512)` dedicated playback worker.
5. **Autonomous Control & Chrome URL-Bar Guard:**
   - Implements `execute_emergency_freeze`, `open_app`, `click_on_screen`, and `scroll_screen` (`NON_BLOCKING`). Explicitly excludes `url_bar`, `omnibox`, `location_bar`, `search_box`, and `toolbar` from Accessibility interaction.

---

## 3. Quick Start on macOS (`zsh`)

### Step 1 — Start FastAPI + Gemini 4 Live Backend
```bash
cd backend
python3 -m venv .venv
source .venv/bin/activate
pip install --upgrade pip
pip install -r requirements.txt

# Configure local backend/.env (gitignored - never commit!)
cp .env.example .env
# Edit backend/.env and paste your real GEMINI_API_KEY

python test_smoke.py
./.venv/bin/python -m uvicorn main:app --host 0.0.0.0 --port 8000
```

### Step 2 — Build & Install `Flashlock.apk` via USB (`adb`)
```bash
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
if [ -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]; then
  export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
fi

cd android-app
echo "sdk.dir=$ANDROID_HOME" > local.properties
chmod +x gradlew
./gradlew assembleDebug
mkdir -p ../final-apks
cp app/build/outputs/apk/debug/app-debug.apk ../final-apks/Flashlock.apk

# Bridge phone 127.0.0.1:8000 -> Mac :8000 over USB and install
adb devices
adb reverse tcp:8000 tcp:8000
adb install -r ../final-apks/Flashlock.apk
```
*(Note: If switching machines produces `INSTALL_FAILED_UPDATE_INCOMPATIBLE` due to a different `~/.android/debug.keystore`, run `adb uninstall com.zerogpu.flashlock && adb install ../final-apks/Flashlock.apk` once.)*

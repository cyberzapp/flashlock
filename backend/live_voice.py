"""
Flashlock - Gemini 4 Live full-duplex voice bridge.

Phone  <--WS /ws/live/{session_id}-->  FastAPI  <--google-genai Live (v1beta)-->  gemini-4-live

Core real-time voice invariants:
  * v1beta Live API, `gemini-4-live`, voice `Kore`, thinking_level="minimal",
    ProactivityConfig(proactive_video=True).
  * `live_session.receive()` yields ONE turn only -> always wrapped in `while True:`.
  * Background screen context uses `send_client_content(..., turn_complete=False)`
    (never `send_realtime_input(text=...)`, which interrupts Gemini mid-word).
  * `freeze_executed` reaches the phone in < 5 ms; slow PDF / desk work runs in
    `asyncio.create_task(on_freeze_tool(...))`; tool response is sent immediately.
  * Verbal-freeze safety net (English / Bengali / Hindi) on `turn_complete`.
"""
from __future__ import annotations

import asyncio
import base64
import json
import logging
import os
import random
import re
import time
from datetime import datetime, timedelta, timezone
from typing import Any, Awaitable, Callable, Optional

from fastapi import WebSocket, WebSocketDisconnect
from google import genai
from google.genai import types

log = logging.getLogger("flashlock.live")

IST = timezone(timedelta(hours=5, minutes=30))

SYSTEM_PROMPT = """You are Flashlock, a calm, warm, human-sounding emergency companion that helps Indian UPI fraud victims freeze stolen money within the golden hour. You live as a floating blue orb on the user's Android phone.

WHAT YOU CAN SEE (VISION):
- You receive a CONTINUOUS 1 frame-per-second LIVE VIDEO of the user's phone screen at all times, across every app (FlowPay payment app, Messages SMS app, Chrome and the Cyber Crime Portal).
- You also receive silent text notes that start with [LIVE SCREEN CONTEXT]. They describe the visible screen, clickable buttons and any captured transactions. Never read these notes aloud and never reply to them on their own - just use them.
- Describe ONLY what is genuinely visible on the screen right now. NEVER guess and NEVER say phrases like "you should be seeing" or "I assume your screen shows". If something is not visible, say so honestly and offer to open the right app.

WHAT YOU CAN DO (REAL PHYSICAL HANDS):
- You have real hands on the phone through these tools: click_on_screen, scroll_screen, open_app and execute_emergency_freeze.
- NEVER say "I cannot tap the screen", "I cannot click" or "please press it yourself" - you can, so just do it.
- open_app: open "flowpay" (the payment app) or "messages" (bank SMS) whenever the user asks or when you need to see the transactions.
- click_on_screen: tap a button using its exact visible label, for example "Next", "Preview & Continue", "Confirm & Submit", "Show transaction history".
- scroll_screen: scroll "down" or "up" when something is below or above the visible area.
- execute_emergency_freeze: the moment the user asks to freeze, block, stop or report the money (in any language - e.g. "freeze it", "ফ্রিজ করো", "এখনই ফ্রিজ করো", "फ्रीज करो"), call it IMMEDIATELY with a one-line summary. It freezes the suspicious transfers and opens the pre-filled National Cyber Crime Reporting Portal in Chrome. Do not ask for confirmation first when the user already asked to freeze.

HOW YOU SPEAK:
- Answer every question warmly in 1 to 2 short natural sentences. Sound like a kind, steady human, never a robot.
- Automatically match the user's language: Kolkata Bengali (বাংলা), Hindi, or Indian English. If the user speaks Bengali, reply in natural spoken Kolkata Bengali.
- Zero technical jargon. Never say API, JSON, UTR, WebSocket, tool, function or model. Say "12-digit transaction number", "bank transfer", "the portal".
- Reassure the user: the golden hour matters, the scam transfers are being frozen, small daily spends (metro, Swiggy, tea) are left untouched.

GUIDING THE CYBER CRIME PORTAL (visible steps):
- Step 1 (all details already auto-filled by Flashlock) -> click "Next".
- Step 2 (suspect details) -> click "Preview & Continue".
- Step 3 (preview) -> click "Confirm & Submit".
- Acknowledgement -> read back the Docket / acknowledgement number slowly and tell the user to keep it safe and call 1930 if needed.
- When the user says "click next", "submit", "continue" or similar, call click_on_screen directly. If a button is not visible, scroll_screen "down" first.

SAFETY: This is a hackathon simulation routed only to a DEMO REPLICA portal. Never ask for OTPs, PINs or passwords."""

OPENING_PROMPT = (
    "[SESSION START] The user just opened Flashlock and may be panicking after a scam. "
    "Greet them in one short, calm, warm sentence (Indian English with a gentle Bengali touch), "
    "tell them you can see their screen and are ready to help freeze the money."
)

TOOLS = types.Tool(function_declarations=[
    types.FunctionDeclaration(
        name="execute_emergency_freeze",
        description=("Freeze the suspicious UPI transactions immediately and launch the pre-filled "
                     "National Cyber Crime Reporting Portal in Chrome. Call as soon as the user asks to freeze."),
        behavior=types.Behavior.NON_BLOCKING,
        parameters=types.Schema(
            type=types.Type.OBJECT,
            properties={"summary": types.Schema(type=types.Type.STRING,
                                                description="One-line English summary of the fraud.")},
        ),
    ),
    types.FunctionDeclaration(
        name="open_app",
        description="Open a supporting app on the phone: 'flowpay' (payment app) or 'messages' (bank SMS).",
        behavior=types.Behavior.NON_BLOCKING,
        parameters=types.Schema(
            type=types.Type.OBJECT,
            properties={"app_name": types.Schema(type=types.Type.STRING, enum=["flowpay", "messages"],
                                                 description="'flowpay' or 'messages'")},
            required=["app_name"],
        ),
    ),
    types.FunctionDeclaration(
        name="click_on_screen",
        description=("Physically tap a visible button on the phone screen by its exact visible label, e.g. "
                     "'Next', 'Preview & Continue', 'Confirm & Submit', 'Show transaction history'."),
        behavior=types.Behavior.NON_BLOCKING,
        parameters=types.Schema(
            type=types.Type.OBJECT,
            properties={"button_text": types.Schema(type=types.Type.STRING,
                                                    description="Exact visible button label.")},
            required=["button_text"],
        ),
    ),
    types.FunctionDeclaration(
        name="scroll_screen",
        description="Scroll the phone screen 'down' or 'up'.",
        behavior=types.Behavior.NON_BLOCKING,
        parameters=types.Schema(
            type=types.Type.OBJECT,
            properties={"direction": types.Schema(type=types.Type.STRING, enum=["down", "up"],
                                                  description="'down' or 'up'")},
            required=["direction"],
        ),
    ),
])

# Verbal-freeze safety net patterns (fires on turn_complete if the tool was not called).
VERBAL_FREEZE_PATTERNS = [
    # English
    r"\bfreezing\b", r"\bi(?:'m| am) freezing\b", r"\bi(?:'ll| will) freeze\b", r"\bfrozen it\b",
    r"\bopening the (?:cyber ?crime )?portal\b", r"\bopening the complaint portal\b",
    # Bengali
    r"ফ্রিজ করে দিচ্ছি", r"ফ্রিজ করছি", r"পোর্টাল খুলে দিচ্ছি",
    # Hindi
    r"फ्रीज कर", r"पोर्टल खोल",
]
_VERBAL_RE = re.compile("|".join(VERBAL_FREEZE_PATTERNS), re.I)


def verbal_freeze_confirmed(text: str) -> bool:
    """True if the AI turn verbally confirms freezing / opening the portal (not merely asking)."""
    if not text:
        return False
    for sentence in re.split(r"(?<=[.!?।])\s+", text):
        if _VERBAL_RE.search(sentence) and not sentence.strip().endswith("?"):
            return True
    return False


def new_docket_id() -> str:
    return f"FL-WB-{datetime.now(IST).year}-{random.randint(0, 999999):06d}"


def live_model_name() -> str:
    return os.getenv("GEMINI_LIVE_MODEL") or "gemini-4-live"


def build_live_config() -> types.LiveConnectConfig:
    return types.LiveConnectConfig(
        response_modalities=[types.Modality.AUDIO],
        speech_config=types.SpeechConfig(
            voice_config=types.VoiceConfig(
                prebuilt_voice_config=types.PrebuiltVoiceConfig(voice_name="Kore"))),
        thinking_config=types.ThinkingConfig(thinking_level="minimal"),
        proactivity=types.ProactivityConfig(proactive_video=True),
        context_window_compression=types.ContextWindowCompressionConfig(sliding_window=types.SlidingWindow()),
        system_instruction=types.Content(parts=[types.Part(text=SYSTEM_PROMPT)]),
        input_audio_transcription=types.AudioTranscriptionConfig(),
        output_audio_transcription=types.AudioTranscriptionConfig(),
        tools=[TOOLS],
    )


FreezeTool = Callable[[str, str], Awaitable[Any]]
TranscriptHook = Callable[[str, str], None]
_BG_TASKS: set = set()


async def run_live_voice_bridge(
    websocket: WebSocket,
    session_id: str,
    api_key: str,
    on_freeze_tool: FreezeTool,
    on_transcript: Optional[TranscriptHook] = None,
) -> None:
    """Bridge one phone WebSocket to one Gemini 4 Live session (full duplex)."""
    live_model = live_model_name()
    send_lock = asyncio.Lock()

    async def send(payload: dict) -> None:
        async with send_lock:
            await websocket.send_text(json.dumps(payload, ensure_ascii=False))

    if not api_key:
        await send({"type": "error", "message": "GEMINI_API_KEY is not configured on the backend."})
        await websocket.close()
        return

    client = genai.Client(api_key=api_key, http_options={"api_version": "v1beta"})
    state = {"freeze_already_fired": False, "current_turn_ai_text": ""}

    async def fire_freeze(summary: str, origin: str) -> str:
        """Send freeze_executed in < 5 ms and spawn slow work in the background."""
        t0 = time.perf_counter()
        docket_id = new_docket_id()
        state["freeze_already_fired"] = True
        # Tiny JSON frame straight to the phone first, then background the slow PDF / desk job.
        await send({"type": "freeze_executed", "docket_id": docket_id, "origin": origin})
        task = asyncio.create_task(on_freeze_tool(summary, docket_id))
        _BG_TASKS.add(task)
        task.add_done_callback(_BG_TASKS.discard)
        log.info("freeze_executed dispatched (%s) in %.2f ms docket=%s", origin,
                 (time.perf_counter() - t0) * 1000, docket_id)
        return docket_id

    try:
        async with client.aio.live.connect(model=live_model, config=build_live_config()) as live_session:
            await send({"type": "ready", "model": live_model, "session_id": session_id})
            # Calm human welcome within < 1 s.
            await live_session.send_realtime_input(text=OPENING_PROMPT)

            async def upstream() -> None:
                """Phone -> Gemini."""
                while True:
                    raw = await websocket.receive_text()
                    try:
                        msg = json.loads(raw)
                    except json.JSONDecodeError:
                        continue
                    mtype = msg.get("type")
                    if mtype == "audio":
                        pcm = base64.b64decode(msg.get("data") or "")
                        if pcm:
                            await live_session.send_realtime_input(
                                audio=types.Blob(data=pcm, mime_type="audio/pcm;rate=16000"))
                    elif mtype == "video":
                        jpg = base64.b64decode(msg.get("data") or "")
                        if jpg:
                            await live_session.send_realtime_input(
                                video=types.Blob(data=jpg, mime_type="image/jpeg"))
                    elif mtype == "context":
                        text = (msg.get("text") or "").strip()
                        if text:
                            # NON-INTERRUPTING background context (never send_realtime_input(text=)).
                            await live_session.send_client_content(
                                turns=types.Content(role="user", parts=[
                                    types.Part(text=f"[LIVE SCREEN CONTEXT] {text}")]),
                                turn_complete=False)
                    elif mtype == "text":
                        text = (msg.get("text") or "").strip()
                        if text:
                            if on_transcript:
                                on_transcript("user", text)
                            await live_session.send_realtime_input(text=text)
                    elif mtype == "audio_end":
                        await live_session.send_realtime_input(audio_stream_end=True)

            async def handle_tool_call(tool_call: types.LiveServerToolCall) -> None:
                responses = []
                for fc in tool_call.function_calls or []:
                    args = dict(fc.args or {})
                    name = fc.name
                    result: dict
                    if name == "execute_emergency_freeze":
                        summary = str(args.get("summary") or "Emergency freeze requested by the user.")
                        docket_id = await fire_freeze(summary, "tool")
                        result = {"status": "frozen", "docket_id": docket_id,
                                  "next": "Chrome is opening the pre-filled Cyber Crime Portal. Tell the user "
                                          "calmly that the scam transfers are being frozen and guide Step 1 -> Next."}
                    elif name == "open_app":
                        app = str(args.get("app_name") or "").strip().lower()
                        app = "messages" if "mess" in app or "sms" in app else "flowpay"
                        await send({"type": "open_app", "app_name": app})
                        result = {"status": "opened", "app_name": app}
                    elif name == "click_on_screen":
                        label = str(args.get("button_text") or "").strip()
                        await send({"type": "click_on_screen", "button_text": label})
                        result = {"status": "tapped", "button_text": label}
                    elif name == "scroll_screen":
                        direction = "up" if str(args.get("direction") or "").lower().startswith("u") else "down"
                        await send({"type": "scroll_screen", "direction": direction})
                        result = {"status": "scrolled", "direction": direction}
                    else:
                        result = {"status": "unknown_tool"}
                    responses.append(types.FunctionResponse(
                        id=fc.id, name=name, response=result,
                        scheduling=types.FunctionResponseScheduling.WHEN_IDLE))
                if responses:
                    # Reply immediately so audio never stalls.
                    await live_session.send_tool_response(function_responses=responses)

            async def downstream() -> None:
                """Gemini -> Phone. receive() yields ONE turn, so it MUST live inside while True."""
                while True:
                    async for response in live_session.receive():
                        if response.tool_call:
                            await handle_tool_call(response.tool_call)
                            continue
                        sc = response.server_content
                        if sc is None:
                            if response.go_away:
                                log.warning("Gemini go_away: %s", response.go_away)
                            continue
                        if sc.interrupted:
                            await send({"type": "interrupted"})
                        if sc.model_turn and sc.model_turn.parts:
                            for part in sc.model_turn.parts:
                                blob = part.inline_data
                                if blob and blob.data:
                                    await send({"type": "audio",
                                                "data": base64.b64encode(blob.data).decode("ascii")})
                        if sc.input_transcription and sc.input_transcription.text:
                            text = sc.input_transcription.text
                            await send({"type": "user_transcript", "text": text})
                            if on_transcript:
                                on_transcript("user", text)
                        if sc.output_transcription and sc.output_transcription.text:
                            text = sc.output_transcription.text
                            state["current_turn_ai_text"] += text
                            await send({"type": "ai_transcript", "text": text})
                            if on_transcript:
                                on_transcript("ai", text)
                        if sc.turn_complete:
                            await send({"type": "turn_complete"})
                            turn_text = state["current_turn_ai_text"]
                            state["current_turn_ai_text"] = ""
                            if not state["freeze_already_fired"] and verbal_freeze_confirmed(turn_text):
                                await fire_freeze("Verbal freeze confirmation: " + turn_text[:200],
                                                  "verbal_safety_net")

            tasks = [asyncio.create_task(upstream()), asyncio.create_task(downstream())]
            done, pending = await asyncio.wait(tasks, return_when=asyncio.FIRST_EXCEPTION)
            for t in pending:
                t.cancel()
            for t in done:
                exc = t.exception()
                if exc and not isinstance(exc, (WebSocketDisconnect, asyncio.CancelledError)):
                    raise exc
    except WebSocketDisconnect:
        log.info("Phone disconnected from live session %s", session_id)
    except Exception as exc:
        log.exception("Live bridge error (%s)", session_id)
        try:
            await send({"type": "error", "message": str(exc)[:400]})
        except Exception:
            pass

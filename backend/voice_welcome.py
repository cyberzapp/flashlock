"""Generate the fixed Gemini TTS greeting once with python voice_welcome.py."""
import base64
import os
import wave
from pathlib import Path

from dotenv import load_dotenv
from google import genai

ROOT = Path(__file__).resolve().parent
WELCOME = "I'm here. Tell me what happened."


def voice_name():
    return os.getenv("GEMINI_VOICE") or "Sulafat"


def tts_model():
    return os.getenv("GEMINI_TTS_MODEL") or "gemini-3.8-flash-tts"


def welcome_path():
    import hashlib
    tag = hashlib.sha256(f"{tts_model()}|{voice_name()}|{WELCOME}".encode()).hexdigest()[:12]
    return ROOT / f"welcome-{tag}.wav"


def welcome_pcm():
    try:
        with wave.open(str(welcome_path()), "rb") as audio:
            if (audio.getframerate(), audio.getnchannels(), audio.getsampwidth()) != (24000, 1, 2):
                return b""
            if not 0 < audio.getnframes() <= 24000 * 8:
                return b""
            pcm = audio.readframes(audio.getnframes())
            return pcm if len(pcm) == audio.getnframes() * 2 else b""
    except (OSError, EOFError, wave.Error):
        return b""


def generate_welcome():
    import io
    with genai.Client(api_key=os.environ["GEMINI_API_KEY"],
                      http_options={"api_version": "v1beta", "timeout": 30000}) as client:
        result = client.interactions.create(
            model=tts_model(),
            input=[{"type": "user_input", "content": [{
                "type": "text", "text": WELCOME,
                "annotations": [{"type": "speech_metadata",
                                 "style": "Warm, grounded Indian English. A small pause after the first sentence. Speak gently to one person, at a natural conversational pace."}],
            }]}],
            response_format={"type": "audio"},
            generation_config={"speech_config": [{"voice": voice_name()}]},
        )
        raw = base64.b64decode(result.output_audio.data)
    with wave.open(io.BytesIO(raw), "rb") as audio:
        if (audio.getframerate(), audio.getnchannels(), audio.getsampwidth()) != (24000, 1, 2):
            raise ValueError("Expected 24 kHz mono PCM16")
    welcome_path().write_bytes(raw)
    if not welcome_pcm():
        raise ValueError("Invalid greeting duration or incomplete data")
    print(welcome_path().name, round(len(welcome_pcm()) / 48000, 2), "seconds")


if __name__ == "__main__":
    load_dotenv(ROOT / ".env")
    try:
        generate_welcome()
    except Exception as exc:
        raise SystemExit(f"TTS generation failed ({type(exc).__name__}, {getattr(exc, 'code', '')})") from None

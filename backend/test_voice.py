"""Offline checks for the Gemini voice bridge. No credentials or phone needed."""
import asyncio
import json
import struct
from contextlib import asynccontextmanager
from types import SimpleNamespace
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock, patch

from fastapi import WebSocketDisconnect
from google.genai import types

import live_voice as voice


class VoiceTests(IsolatedAsyncioTestCase):
    def test_pcm_headroom(self):
        pcm = struct.pack("<hhh", -32768, 0, 32767)
        self.assertEqual(struct.unpack("<hhh", voice.playback_pcm(pcm)), (-26214, 0, 26214))

    async def test_barge_in_and_no_action_from_assistant_speech(self):
        started = asyncio.Event()
        complete = asyncio.Event()
        sent = []
        freeze = AsyncMock()

        async def send_text(raw):
            event = json.loads(raw)
            sent.append(event["type"])
            if event["type"] == "audio":
                started.set()
            if event["type"] == "turn_complete":
                complete.set()

        async def receive_text():
            await complete.wait()
            raise WebSocketDisconnect()

        async def receive():
            await started.wait()
            yield types.LiveServerMessage(server_content=types.LiveServerContent(
                output_transcription=types.Transcription(text="I'm not freezing anything."),
                turn_complete=True))
            await asyncio.Event().wait()

        @asynccontextmanager
        async def connect(**kwargs):
            yield SimpleNamespace(receive=receive)

        phone = SimpleNamespace(send_text=send_text, receive_text=receive_text)
        with patch.object(voice.genai, "Client") as client, patch.object(
            voice, "welcome_pcm", return_value=bytes(96000)
        ):
            client.return_value.aio.live.connect = connect
            await asyncio.wait_for(voice.run_live_voice_bridge(phone, "demo", "fake", freeze), 2)
        self.assertEqual(sent, ["ready", "ai_transcript", "audio", "interrupted",
                                "ai_transcript", "turn_complete"])
        freeze.assert_not_called()

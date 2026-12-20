package com.zerogpu.flashlock.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.zerogpu.flashlock.data.FlashlockStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

class LiveVoiceClient(
    private val context: Context,
    private val onFreezeExecuted: (String) -> Unit,
    private val onOpenAppRequested: (String) -> Unit,
    private val onClickOnScreenRequested: (String) -> Unit,
    private val onScrollScreenRequested: (String) -> Unit,
) {
    companion object {
        private const val TAG = "LiveVoiceClient"
        private const val INPUT_SAMPLE_RATE = 16000
        private const val OUTPUT_SAMPLE_RATE = 24000
        private const val MIC_CHUNK_BYTES = 2560 // 80 ms @ 16kHz PCM16 mono
        private const val ECHO_TAIL_MS = 180L
        private const val BARGE_IN_RMS_THRESHOLD = 0.085f
        private const val MAX_RECONNECT_ATTEMPTS = 4
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val wsClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var isRunning = false

    @Volatile
    private var isPlayingAudio = false

    @Volatile
    private var lastPlaybackFinishedMs = 0L

    @Volatile
    private var resetNextAiTranscript = true

    @Volatile
    private var reconnectAttempts = 0

    private var playbackChannel = Channel<ByteArray>(capacity = 512)
    private var playbackJob: Job? = null
    private var micJob: Job? = null
    private var reconnectJob: Job? = null

    private var audioTrack: AudioTrack? = null
    private val trackLock = Any()

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    fun start() {
        if (isRunning) return
        isRunning = true
        reconnectAttempts = 0
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        playbackChannel = Channel(capacity = 512)

        configureLoudspeakerCommunicationAudio()
        startPlaybackWorker()
        connectWebSocket()
    }

    private fun connectWebSocket() {
        if (!isRunning) return
        scope.launch {
            val baseUrl = FlashlockStateStore.state.value.backendBaseUrl
            val sid = FlashlockApiClient.ensureSessionSync(baseUrl)
            val wsUrl = toWebSocketBase(baseUrl) + "/ws/live/$sid"
            Log.i(TAG, "Connecting Gemini 4 Live WebSocket: $wsUrl")
            FlashlockStateStore.setLiveStatus(
                if (reconnectAttempts > 0) "Reconnecting ($reconnectAttempts/$MAX_RECONNECT_ATTEMPTS)..." else "Connecting...",
            )

            val req = Request.Builder().url(wsUrl).build()
            webSocket = wsClient.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.i(TAG, "Live WebSocket opened")
                    reconnectAttempts = 0
                    FlashlockStateStore.setLiveVoiceConnected(true, "Connected")
                    startMicCapture()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleInboundJson(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.e(TAG, "Live WebSocket failure: ${t.message}")
                    FlashlockStateStore.setLiveVoiceConnected(false, "Reconnecting...")
                    scheduleAutoReconnect()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    Log.i(TAG, "Live WebSocket closed ($code): $reason")
                    FlashlockStateStore.setLiveVoiceConnected(false, "Disconnected")
                    if (isRunning && code != 1000) {
                        scheduleAutoReconnect()
                    }
                }
            })
        }
    }

    private fun scheduleAutoReconnect() {
        if (!isRunning) return
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            FlashlockStateStore.setLiveStatus("Backend offline (check adb reverse)")
            return
        }
        reconnectAttempts += 1
        val attempt = reconnectAttempts
        val backoffMs = 1200L * (1L shl (attempt - 1)).coerceAtMost(8L)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            Log.i(TAG, "Scheduling Live WebSocket auto-reconnect #$attempt in ${backoffMs}ms")
            delay(backoffMs)
            if (isActive && isRunning) {
                connectWebSocket()
            }
        }
    }

    fun stop() {
        if (!isRunning) return
        isRunning = false

        reconnectJob?.cancel()
        reconnectJob = null

        try {
            webSocket?.close(1000, "Session ended")
        } catch (_: Exception) {
        }
        webSocket = null

        micJob?.cancel()
        micJob = null
        playbackJob?.cancel()
        playbackJob = null
        playbackChannel.close()

        releaseMicHardware()
        releaseAudioTrack()
        restoreNormalAudioRouting()

        FlashlockStateStore.setAudioLevels(0f, 0f)
        FlashlockStateStore.setLiveVoiceConnected(false, "Idle")
        scope.cancel()
    }

    fun sendVideoFrame(jpegBase64: String) {
        val ws = webSocket ?: return
        if (!isRunning || jpegBase64.isBlank()) return
        val msg = JSONObject()
            .put("type", "video")
            .put("data", jpegBase64)
            .toString()
        ws.send(msg)
    }

    fun sendSilentContext(message: String) {
        val ws = webSocket ?: return
        val clean = message.trim()
        if (!isRunning || clean.isEmpty()) return
        val msg = JSONObject()
            .put("type", "context")
            .put("text", clean)
            .toString()
        ws.send(msg)
    }

    fun sendUserText(text: String) {
        val ws = webSocket ?: return
        val clean = text.trim()
        if (!isRunning || clean.isEmpty()) return
        val msg = JSONObject()
            .put("type", "text")
            .put("text", clean)
            .toString()
        ws.send(msg)
    }

    private fun configureLoudspeakerCommunicationAudio() {
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val speaker = audioManager.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
                if (speaker != null) {
                    audioManager.setCommunicationDevice(speaker)
                }
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Loudspeaker routing warning: ${e.message}")
        }
    }

    private fun restoreNormalAudioRouting() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun startPlaybackWorker() {
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4800)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OUTPUT_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(minBuf * 4)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        track.setVolume(AudioTrack.getMaxVolume())
        track.play()
        synchronized(trackLock) {
            audioTrack = track
        }

        val ch = playbackChannel
        playbackJob = scope.launch {
            for (pcm in ch) {
                if (!isActive || !isRunning) break
                val aiRms = computePcm16Rms(pcm, pcm.size)
                FlashlockStateStore.setAudioLevels(aiLevel = (aiRms * 3.8f).coerceIn(0.06f, 1f))
                isPlayingAudio = true
                try {
                    synchronized(trackLock) {
                        audioTrack?.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "AudioTrack write warning: ${e.message}")
                }
                lastPlaybackFinishedMs = System.currentTimeMillis()
                if (ch.isEmpty) {
                    isPlayingAudio = false
                    FlashlockStateStore.setAudioLevels(aiLevel = 0f)
                }
            }
            isPlayingAudio = false
            FlashlockStateStore.setAudioLevels(aiLevel = 0f)
        }
    }

    private fun handleInterruption() {
        while (playbackChannel.tryReceive().isSuccess) {
            // Drain queued PCM immediately without blocking OkHttp reader thread
        }
        isPlayingAudio = false
        FlashlockStateStore.setAudioLevels(aiLevel = 0f)
        synchronized(trackLock) {
            try {
                audioTrack?.let { t ->
                    t.pause()
                    t.flush()
                    t.play()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun startMicCapture() {
        if (micJob?.isActive == true) return
        val hasMicPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMicPerm) {
            FlashlockStateStore.setLiveStatus("Microphone permission needed")
            return
        }

        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(MIC_CHUNK_BYTES * 2)

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2,
            )
        } catch (se: SecurityException) {
            Log.e(TAG, "AudioRecord SecurityException: ${se.message}")
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord failed to initialize")
            record.release()
            return
        }

        try {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(record.audioSessionId)?.apply {
                    enabled = true
                }
            }
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(record.audioSessionId)?.apply {
                    enabled = true
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Hardware AEC/NS attach warning: ${e.message}")
        }

        audioRecord = record
        record.startRecording()

        micJob = scope.launch {
            val buffer = ByteArray(MIC_CHUNK_BYTES)
            val silenceChunk = ByteArray(MIC_CHUNK_BYTES)

            while (isActive && isRunning) {
                val readBytes = try {
                    record.read(buffer, 0, buffer.size)
                } catch (_: Exception) {
                    -1
                }
                if (readBytes <= 0) continue

                val muted = FlashlockStateStore.state.value.isMicMuted
                if (muted) {
                    FlashlockStateStore.setAudioLevels(userLevel = 0f)
                    continue
                }

                val rms = computePcm16Rms(buffer, readBytes)
                FlashlockStateStore.setAudioLevels(userLevel = (rms * 4.5f).coerceIn(0f, 1f))

                // Exact non-drifting echo gate: active ONLY during AudioTrack.write + fixed 180ms tail.
                val now = System.currentTimeMillis()
                val speakerActive = isPlayingAudio || (now - lastPlaybackFinishedMs < ECHO_TAIL_MS)
                val outBytes = if (speakerActive && rms < BARGE_IN_RMS_THRESHOLD) {
                    if (readBytes == silenceChunk.size) silenceChunk else ByteArray(readBytes)
                } else {
                    if (readBytes == buffer.size) buffer else buffer.copyOf(readBytes)
                }

                val b64 = Base64.encodeToString(outBytes, Base64.NO_WRAP)
                webSocket?.send("{\"type\":\"audio\",\"data\":\"$b64\"}")
            }
        }
    }

    private fun handleInboundJson(raw: String) {
        try {
            val obj = JSONObject(raw)
            when (obj.optString("type")) {
                "ready" -> {
                    resetNextAiTranscript = true
                    FlashlockStateStore.setLiveVoiceConnected(true, "Listening")
                }

                "audio" -> {
                    val dataB64 = obj.optString("data", "")
                    if (dataB64.isNotEmpty()) {
                        val pcm = Base64.decode(dataB64, Base64.DEFAULT)
                        if (pcm.isNotEmpty()) {
                            playbackChannel.trySend(pcm)
                        }
                    }
                }

                "interrupted" -> {
                    resetNextAiTranscript = true
                    handleInterruption()
                }

                "turn_complete" -> {
                    resetNextAiTranscript = true
                }

                "user_transcript" -> {
                    val txt = obj.optString("text", "")
                    if (txt.isNotBlank()) {
                        FlashlockStateStore.setUserTranscript(txt)
                    }
                }

                "ai_transcript" -> {
                    val txt = obj.optString("text", "")
                    if (txt.isNotEmpty()) {
                        val shouldReset = resetNextAiTranscript
                        resetNextAiTranscript = false
                        FlashlockStateStore.appendAiTranscript(txt, reset = shouldReset)
                    }
                }

                "freeze_executed" -> {
                    val docketId = obj.optString("docket_id", "")
                    if (docketId.isNotBlank()) {
                        FlashlockStateStore.setLastDocketId(docketId)
                    }
                    mainHandler.post { onFreezeExecuted(docketId) }
                }

                "open_app" -> {
                    val appName = obj.optString("app_name", "flowpay")
                    mainHandler.post { onOpenAppRequested(appName) }
                }

                "click_on_screen" -> {
                    val btnText = obj.optString("button_text", "")
                    if (btnText.isNotBlank()) {
                        mainHandler.post { onClickOnScreenRequested(btnText) }
                    }
                }

                "scroll_screen" -> {
                    val dir = obj.optString("direction", "down")
                    mainHandler.post { onScrollScreenRequested(dir) }
                }

                "error" -> {
                    val err = obj.optString("message", "Live voice error")
                    Log.e(TAG, "Server error: $err")
                    FlashlockStateStore.setLiveStatus(err.take(80))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "JSON parse warning: ${e.message}")
        }
    }

    private fun computePcm16Rms(bytes: ByteArray, length: Int): Float {
        val samples = length / 2
        if (samples <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until samples) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toInt()
            val norm = sample / 32768.0
            sumSq += norm * norm
        }
        return sqrt(sumSq / samples).toFloat()
    }

    private fun releaseMicHardware() {
        try {
            echoCanceler?.release()
        } catch (_: Exception) {
        }
        echoCanceler = null

        try {
            noiseSuppressor?.release()
        } catch (_: Exception) {
        }
        noiseSuppressor = null

        try {
            audioRecord?.let { r ->
                if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    r.stop()
                }
                r.release()
            }
        } catch (_: Exception) {
        }
        audioRecord = null
    }

    private fun releaseAudioTrack() {
        synchronized(trackLock) {
            try {
                audioTrack?.let { t ->
                    t.pause()
                    t.flush()
                    t.release()
                }
            } catch (_: Exception) {
            }
            audioTrack = null
        }
    }

    private fun toWebSocketBase(httpBase: String): String {
        val trimmed = httpBase.trim().trimEnd('/')
        return when {
            trimmed.startsWith("https://", ignoreCase = true) -> "wss://" + trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> "ws://" + trimmed.substring(7)
            trimmed.startsWith("ws://", ignoreCase = true) || trimmed.startsWith("wss://", ignoreCase = true) -> trimmed
            else -> "ws://$trimmed"
        }
    }
}

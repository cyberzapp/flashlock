package com.zerogpu.flashlock.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.zerogpu.flashlock.data.FlashlockStateStore
import com.zerogpu.flashlock.data.PrivacyRedactor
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
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

class LiveVoiceClient(
    private val context: Context,
    private val onFreezeExecuted: (docketId: String) -> Unit,
    private val onOpenAppRequested: (actionId: String, appName: String) -> Unit,
    private val onOpenUrlRequested: (actionId: String, url: String) -> Unit,
    private val onFillFieldRequested: (actionId: String, fieldLabel: String, value: String) -> Unit,
    private val onClickOnScreenRequested: (actionId: String, buttonText: String) -> Unit,
    private val onScrollScreenRequested: (actionId: String, direction: String) -> Unit,
) {
    companion object {
        private const val TAG = "LiveVoiceClient"
        private const val INPUT_SAMPLE_RATE = 16000
        private const val OUTPUT_SAMPLE_RATE = 24000
        private const val MIC_CHUNK_BYTES = 2560 // 80 ms @ 16kHz PCM16 mono
        private const val ECHO_TAIL_MS = 180L
        private const val BARGE_IN_RMS_THRESHOLD = 0.085f
        private const val SPEECH_START_RMS_THRESHOLD = 0.032f
        private const val END_OF_SPEECH_SILENCE_MS = 2000L // Commit turn after 2.0s post-speech silence
        private const val IDLE_AUTO_STOP_MS = 7500L        // Auto-stop hearing after 7.5s idle silence
        private const val MAX_RECONNECT_ATTEMPTS = 6
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val wsClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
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
    private var lastListeningResumeMs = 0L

    @Volatile
    private var resetNextAiTranscript = true

    @Volatile
    private var reconnectAttempts = 0

    @Volatile
    private var networkAvailable = true

    private var playbackChannel = Channel<ByteArray>(capacity = 512)
    private var playbackJob: Job? = null
    private var micJob: Job? = null
    private var reconnectJob: Job? = null

    private var audioTrack: AudioTrack? = null
    private val trackLock = Any()

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    // Hot-plug Bluetooth / wired headphone routing listener
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (isRunning) applySmartAudioRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (isRunning) applySmartAudioRoute()
        }
    }

    // Real-time network connect/disconnect monitor
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val wasOffline = !networkAvailable
            networkAvailable = true
            if (wasOffline) {
                Log.i(TAG, "Internet connection restored - reconnecting live voice")
                FlashlockStateStore.setNetworkState(true, "Internet restored - reconnecting...")
                reconnectAttempts = 0
                if (isRunning && !FlashlockStateStore.state.value.liveVoiceConnected) {
                    connectWebSocket()
                }
            } else {
                FlashlockStateStore.setNetworkState(true, "")
            }
        }

        override fun onLost(network: Network) {
            val stillOnline = hasValidatedInternet()
            if (!stillOnline) {
                networkAvailable = false
                Log.w(TAG, "Internet connection lost")
                FlashlockStateStore.setNetworkState(false, "No internet connection - waiting to reconnect...")
                FlashlockStateStore.setLiveVoiceConnected(false, "No internet connection")
                reconnectJob?.cancel()
            }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val ok = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (ok && !networkAvailable) {
                networkAvailable = true
                FlashlockStateStore.setNetworkState(true, "Internet restored - reconnecting...")
                reconnectAttempts = 0
                if (isRunning && !FlashlockStateStore.state.value.liveVoiceConnected) {
                    connectWebSocket()
                }
            }
        }
    }

    fun start() {
        if (isRunning) return
        isRunning = true
        reconnectAttempts = 0
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        playbackChannel = Channel(capacity = 512)

        registerNetworkMonitor()
        configureSmartCommunicationAudio()
        startPlaybackWorker()
        connectWebSocket()
    }

    private fun registerNetworkMonitor() {
        networkAvailable = hasValidatedInternet()
        if (!networkAvailable) {
            FlashlockStateStore.setNetworkState(false, "No internet connection - waiting to reconnect...")
        } else {
            FlashlockStateStore.setNetworkState(true, "")
        }
        try {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager.registerNetworkCallback(req, networkCallback)
        } catch (e: Exception) {
            Log.w(TAG, "NetworkCallback register warning: ${e.message}")
        }
    }

    private fun hasValidatedInternet(): Boolean {
        return try {
            val active = connectivityManager.activeNetwork ?: return false
            val caps = connectivityManager.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun connectWebSocket() {
        if (!isRunning) return
        val baseUrl = FlashlockStateStore.state.value.backendBaseUrl
        val isLocalTunnel = baseUrl.contains("127.0.0.1") || baseUrl.contains("localhost")
        if (!networkAvailable && !isLocalTunnel) {
            FlashlockStateStore.setLiveStatus("No internet connection")
            return
        }

        scope.launch {
            try {
                webSocket?.cancel()
            } catch (_: Exception) {
            }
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
                    FlashlockStateStore.setNetworkState(true, "")
                    FlashlockStateStore.setLiveVoiceConnected(true, "Connected")
                    startMicCapture()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleInboundJson(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.e(TAG, "Live WebSocket failure: ${t.message}")
                    val offline = !hasValidatedInternet()
                    if (offline) {
                        networkAvailable = false
                        FlashlockStateStore.setNetworkState(false, "No internet connection - waiting to reconnect...")
                        FlashlockStateStore.setLiveVoiceConnected(false, "No internet connection")
                    } else {
                        FlashlockStateStore.setLiveVoiceConnected(false, "Reconnecting...")
                        scheduleAutoReconnect()
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    Log.i(TAG, "Live WebSocket closed ($code): $reason")
                    FlashlockStateStore.setLiveVoiceConnected(false, "Disconnected")
                    if (isRunning && code != 1000 && networkAvailable) {
                        scheduleAutoReconnect()
                    }
                }
            })
        }
    }

    private fun scheduleAutoReconnect() {
        if (!isRunning || !networkAvailable) return
        if (reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) {
            FlashlockStateStore.setLiveStatus("Backend unreachable - check server or network")
            return
        }
        reconnectAttempts += 1
        val attempt = reconnectAttempts
        val backoffMs = 1200L * (1L shl (attempt - 1)).coerceAtMost(8L)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            Log.i(TAG, "Scheduling Live WebSocket auto-reconnect #$attempt in ${backoffMs}ms")
            delay(backoffMs)
            if (isActive && isRunning && networkAvailable) {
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
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
        try {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (_: Exception) {
        }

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
        FlashlockStateStore.setNetworkState(hasValidatedInternet(), "")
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
        val clean = PrivacyRedactor.redact(message.trim())
        if (!isRunning || clean.isEmpty()) return
        val msg = JSONObject()
            .put("type", "context")
            .put("text", clean)
            .toString()
        ws.send(msg)
    }

    fun sendUserText(text: String) {
        val ws = webSocket ?: return
        val clean = PrivacyRedactor.redact(text.trim())
        if (!isRunning || clean.isEmpty()) return
        FlashlockStateStore.addUserTextMessage(clean)
        FlashlockStateStore.setLiveStatus("Thinking...")
        val msg = JSONObject()
            .put("type", "text")
            .put("text", clean)
            .toString()
        ws.send(msg)
    }

    fun resumeListening() {
        lastListeningResumeMs = System.currentTimeMillis()
        FlashlockStateStore.setMicMuted(false)
        FlashlockStateStore.setLiveStatus("Listening")
    }

    fun sendActionResult(
        actionId: String,
        action: String,
        success: Boolean,
        reason: String,
        verifiedValue: String? = null,
        screenAfter: String? = null,
    ) {
        val ws = webSocket ?: return
        if (!isRunning || actionId.isBlank()) return
        val obj = JSONObject()
            .put("type", "action_result")
            .put("action_id", actionId)
            .put("action", action)
            .put("success", success)
            .put("reason", reason)
        if (verifiedValue != null) obj.put("verified_value", verifiedValue)
        if (!screenAfter.isNullOrBlank()) obj.put("screen_after", PrivacyRedactor.redact(screenAfter).take(450))
        ws.send(obj.toString())
    }

    /**
     * Smart Audio Routing (Bluetooth & Wired Headphone Friendly!):
     * - If Bluetooth headphones (SCO / BLE / A2DP) or wired/USB headset are connected, routes
     *   audio to the connected headset instead of forcing loudspeaker!
     * - Only routes to TYPE_BUILTIN_SPEAKER when NO headphones/Bluetooth audio are connected.
     */
    private fun configureSmartCommunicationAudio() {
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            applySmartAudioRoute()
        } catch (e: Exception) {
            Log.w(TAG, "Smart audio routing warning: ${e.message}")
        }
    }

    private fun applySmartAudioRoute() {
        try {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val hasBluetoothA2dpOrSco = outputs.any { d ->
                d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
            val hasWiredOrUsb = outputs.any { d ->
                d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    d.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    d.type == AudioDeviceInfo.TYPE_USB_DEVICE
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val commDevices = audioManager.availableCommunicationDevices
                val preferredHeadset = commDevices.firstOrNull { d ->
                    d.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        d.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                when {
                    preferredHeadset != null -> {
                        audioManager.setCommunicationDevice(preferredHeadset)
                        Log.i(TAG, "Audio routed to connected headset/Bluetooth: type=${preferredHeadset.type}")
                    }
                    hasBluetoothA2dpOrSco || hasWiredOrUsb -> {
                        // Respect OS default Bluetooth A2DP / wired headphone route (do NOT force loudspeaker!)
                        audioManager.clearCommunicationDevice()
                        Log.i(TAG, "Audio following system default Bluetooth/wired headphone route")
                    }
                    else -> {
                        val speaker = commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                        if (speaker != null) {
                            audioManager.setCommunicationDevice(speaker)
                            Log.i(TAG, "No headset connected - audio routed to built-in speaker")
                        }
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                if (hasBluetoothA2dpOrSco) {
                    audioManager.isSpeakerphoneOn = false
                    if (audioManager.isBluetoothScoAvailableOffCall) {
                        audioManager.startBluetoothSco()
                        audioManager.isBluetoothScoOn = true
                    }
                } else if (hasWiredOrUsb) {
                    audioManager.isSpeakerphoneOn = false
                } else {
                    audioManager.isSpeakerphoneOn = true
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "applySmartAudioRoute warning: ${e.message}")
        }
    }

    private fun restoreNormalAudioRouting() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                run {
                    if (audioManager.isBluetoothScoOn) {
                        audioManager.isBluetoothScoOn = false
                        audioManager.stopBluetoothSco()
                    }
                    audioManager.isSpeakerphoneOn = false
                }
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
                echoCanceler = AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Hardware AEC/NS attach warning: ${e.message}")
        }

        audioRecord = record
        record.startRecording()

        micJob = scope.launch {
            val buffer = ByteArray(MIC_CHUNK_BYTES)
            val silenceChunk = ByteArray(MIC_CHUNK_BYTES)
            var userSpokeInTurn = false
            var lastSpeechMs = System.currentTimeMillis()
            lastListeningResumeMs = System.currentTimeMillis()

            while (isActive && isRunning) {
                val readBytes = try {
                    record.read(buffer, 0, buffer.size)
                } catch (_: Exception) {
                    -1
                }
                if (readBytes <= 0) continue

                val muted = FlashlockStateStore.state.value.isMicMuted
                if (muted) {
                    userSpokeInTurn = false
                    FlashlockStateStore.setAudioLevels(userLevel = 0f)
                    continue
                }

                val rms = computePcm16Rms(buffer, readBytes)
                FlashlockStateStore.setAudioLevels(userLevel = (rms * 4.5f).coerceIn(0f, 1f))

                val now = System.currentTimeMillis()
                val speakerActive = isPlayingAudio || (now - lastPlaybackFinishedMs < ECHO_TAIL_MS)
                val outBytes = if (speakerActive && rms < BARGE_IN_RMS_THRESHOLD) {
                    if (readBytes == silenceChunk.size) silenceChunk else ByteArray(readBytes)
                } else {
                    if (readBytes == buffer.size) buffer else buffer.copyOf(readBytes)
                }

                if (speakerActive) {
                    // While AI is speaking, refresh idle window unless user barges in loudly
                    if (rms >= BARGE_IN_RMS_THRESHOLD) {
                        userSpokeInTurn = true
                        lastSpeechMs = now
                    } else {
                        lastListeningResumeMs = now
                    }
                } else if (rms >= SPEECH_START_RMS_THRESHOLD) {
                    userSpokeInTurn = true
                    lastSpeechMs = now
                } else {
                    // Case 1: User finished speaking -> commit turn cleanly after 2.0s silence so Gemini responds fast!
                    if (userSpokeInTurn && (now - lastSpeechMs >= END_OF_SPEECH_SILENCE_MS)) {
                        userSpokeInTurn = false
                        webSocket?.send("{\"type\":\"audio_end\"}")
                        FlashlockStateStore.setLiveStatus("Thinking...")
                        lastListeningResumeMs = now
                        continue
                    }
                    // Case 2: Nobody spoke for 7.5s -> automatically stop hearing so the mic doesn't wait forever!
                    val lastActivity = maxOf(lastSpeechMs, lastPlaybackFinishedMs, lastListeningResumeMs)
                    if (!userSpokeInTurn && (now - lastActivity >= IDLE_AUTO_STOP_MS)) {
                        webSocket?.send("{\"type\":\"audio_end\"}")
                        FlashlockStateStore.setMicMuted(true)
                        FlashlockStateStore.setLiveStatus("Listening paused - tap Orb or Mic to speak")
                        continue
                    }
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
                        if (pcm.isNotEmpty()) playbackChannel.trySend(pcm)
                    }
                }

                "interrupted" -> {
                    resetNextAiTranscript = true
                    handleInterruption()
                }

                "turn_complete" -> {
                    resetNextAiTranscript = true
                    lastListeningResumeMs = System.currentTimeMillis()
                    if (!FlashlockStateStore.state.value.isMicMuted) {
                        FlashlockStateStore.setLiveStatus("Listening")
                    }
                }

                "user_transcript" -> {
                    val txt = obj.optString("text", "")
                    if (txt.isNotBlank()) FlashlockStateStore.setUserTranscript(txt)
                }

                "ai_transcript" -> {
                    val txt = obj.optString("text", "")
                    if (txt.isNotEmpty()) {
                        val shouldReset = resetNextAiTranscript
                        resetNextAiTranscript = false
                        FlashlockStateStore.appendAiTranscript(txt, reset = shouldReset)
                    }
                }

                "state_synced" -> {
                    val arr = obj.optJSONArray("transactions") ?: JSONArray()
                    val synced = FlashlockApiClient.parseTransactionJsonArray(arr)
                    if (synced.isNotEmpty()) {
                        FlashlockStateStore.applyServerSyncedTransactions(synced)
                    }
                }

                "freeze_executed" -> {
                    val docketId = obj.optString("docket_id", "")
                    if (docketId.isNotBlank()) FlashlockStateStore.setLastDocketId(docketId)
                    mainHandler.post { onFreezeExecuted(docketId) }
                }

                "open_app" -> {
                    val aid = obj.optString("action_id", "")
                    val appName = obj.optString("app_name", "flowpay")
                    mainHandler.post { onOpenAppRequested(aid, appName) }
                }

                "open_url" -> {
                    val aid = obj.optString("action_id", "")
                    val url = obj.optString("url", "")
                    mainHandler.post { onOpenUrlRequested(aid, url) }
                }

                "fill_field" -> {
                    val aid = obj.optString("action_id", "")
                    val fieldLabel = obj.optString("field_label", "")
                    val value = obj.optString("value", "")
                    mainHandler.post { onFillFieldRequested(aid, fieldLabel, value) }
                }

                "click_on_screen" -> {
                    val aid = obj.optString("action_id", "")
                    val btnText = obj.optString("button_text", "")
                    mainHandler.post { onClickOnScreenRequested(aid, btnText) }
                }

                "scroll_screen" -> {
                    val aid = obj.optString("action_id", "")
                    val dir = obj.optString("direction", "down")
                    mainHandler.post { onScrollScreenRequested(aid, dir) }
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
        try { echoCanceler?.release() } catch (_: Exception) {}
        echoCanceler = null
        try { noiseSuppressor?.release() } catch (_: Exception) {}
        noiseSuppressor = null
        try {
            audioRecord?.let { r ->
                if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) r.stop()
                r.release()
            }
        } catch (_: Exception) {}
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
            } catch (_: Exception) {}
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

package com.zerogpu.flashlock.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.zerogpu.flashlock.MainActivity
import com.zerogpu.flashlock.R
import com.zerogpu.flashlock.data.FlashlockStateStore
import com.zerogpu.flashlock.network.FlashlockApiClient
import com.zerogpu.flashlock.network.LiveVoiceClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class FlashlockOverlayService : Service() {

    companion object {
        private const val TAG = "FlashlockOverlay"
        private const val CHANNEL_ID = "flashlock_guardian_channel"
        private const val NOTIF_ID = 4109

        const val ACTION_START = "com.zerogpu.flashlock.ACTION_START"
        const val ACTION_STOP = "com.zerogpu.flashlock.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_mp_result_code"
        const val EXTRA_RESULT_DATA = "extra_mp_result_data"

        private const val AUTO_COLLAPSE_MS = 4500L
        private const val CAPTION_FADE_MS = 3800L
        private const val CONTEXT_THROTTLE_MS = 2200L

        fun startWithProjection(context: Context, resultCode: Int, resultData: Intent) {
            val intent = Intent(context, FlashlockOverlayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startMicOnly(context: Context) {
            val intent = Intent(context, FlashlockOverlayService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopService(context: Context) {
            val intent = Intent(context, FlashlockOverlayService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateObserverJob: Job? = null

    private var liveVoiceClient: LiveVoiceClient? = null
    private var screenCaptureManager: ScreenCaptureManager? = null

    // 3 TYPE_APPLICATION_OVERLAY windows
    private var orbRoot: FrameLayout? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var orbSilkView: SilkBlueOrbView? = null

    private var captionRoot: FrameLayout? = null
    private var captionParams: WindowManager.LayoutParams? = null
    private var collapsedCaptionText: TextView? = null

    private var dockRoot: LinearLayout? = null
    private var dockParams: WindowManager.LayoutParams? = null
    private var dockCaptionCard: FrameLayout? = null
    private var dockCaptionText: TextView? = null
    private var dockSilkPillView: SilkBlueOrbView? = null
    private var dockFreezeBtnContainer: FrameLayout? = null
    private var dockMicIconView: ImageView? = null
    private var dockMicBtnContainer: FrameLayout? = null

    private var isDockExpanded = false
    private var lastShownAiTranscript = ""
    private var lastSentFraudAlert = ""
    private var lastSentUtrSignature = ""
    private var lastSentScreenSummary = ""
    private var lastContextSentMs = 0L
    private var lastPortalLaunchMs = 0L

    private val autoCollapseRunnable = Runnable {
        collapseToOrb()
    }

    private val hideCollapsedCaptionRunnable = Runnable {
        captionRoot?.let { root ->
            root.animate()
                .alpha(0f)
                .setDuration(260L)
                .withEndAction { root.visibility = View.GONE }
                .start()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val hasProjectionExtra = intent?.hasExtra(EXTRA_RESULT_DATA) == true
        val notif = buildForegroundNotification()

        // MANDATORY Android 14-16 foreground service startup with MICROPHONE-only fallback
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val desiredTypes = if (hasProjectionExtra && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            try {
                startForeground(NOTIF_ID, notif, desiredTypes)
            } catch (se: SecurityException) {
                Log.w(TAG, "Falling back to MICROPHONE foreground service type: ${se.message}")
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                    } else {
                        startForeground(NOTIF_ID, notif)
                    }
                } catch (inner: Exception) {
                    Log.e(TAG, "Foreground service fallback failed: ${inner.message}")
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        } else {
            startForeground(NOTIF_ID, notif)
        }

        // Reset frozen lock on every fresh ACTION_START
        FlashlockStateStore.setFrozenLocked(false)
        FlashlockStateStore.setAutofillArmed(false)
        FlashlockStateStore.setGuardianActive(true)
        lastSentUtrSignature = ""
        lastSentScreenSummary = ""

        ensureOverlayWindows()
        ensureLiveEngineStarted()

        if (hasProjectionExtra) {
            val nonNullIntent = intent!!
            val resultCode = nonNullIntent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                nonNullIntent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                nonNullIntent.getParcelableExtra(EXTRA_RESULT_DATA)
            }
            if (resultCode == Activity.RESULT_OK && resultData != null) {
                startLiveScreenVision(resultCode, resultData)
            }
        }

        if (stateObserverJob?.isActive != true) {
            observeState()
        }

        return START_NOT_STICKY
    }

    private fun ensureLiveEngineStarted() {
        if (liveVoiceClient != null) return
        liveVoiceClient = LiveVoiceClient(
            context = applicationContext,
            onFreezeExecuted = { docketId ->
                triggerFreezeAndOpenPortal(
                    summary = "Gemini 4 Live emergency freeze ($docketId)",
                    docketOverride = docketId,
                )
            },
            onOpenAppRequested = { actionId, appName ->
                val ok = openSupportingApp(appName)
                liveVoiceClient?.sendActionResult(
                    actionId = actionId,
                    action = "open_app",
                    success = ok,
                    reason = if (ok) "Opened $appName" else "App $appName is not installed on this device",
                )
            },
            onOpenUrlRequested = { actionId, url ->
                val ok = openUrlInChrome(url)
                liveVoiceClient?.sendActionResult(
                    actionId = actionId,
                    action = "open_url",
                    success = ok,
                    reason = if (ok) "Opened $url in Chrome" else "Could not open $url in browser",
                )
            },
            onFillFieldRequested = { actionId, fieldLabel, value ->
                FlashlockAccessibilityService.fillFieldVerified(fieldLabel, value) { outcome ->
                    Log.i(TAG, "fill_field('$fieldLabel', '$value') -> ${outcome.success}: ${outcome.reason}")
                    liveVoiceClient?.sendActionResult(
                        actionId = actionId,
                        action = "fill_field",
                        success = outcome.success,
                        reason = outcome.reason,
                        verifiedValue = outcome.verifiedValue,
                        screenAfter = outcome.screenAfter,
                    )
                }
            },
            onClickOnScreenRequested = { actionId, buttonText ->
                FlashlockAccessibilityService.clickOnScreenVerified(buttonText) { outcome ->
                    Log.i(TAG, "click_on_screen('$buttonText') -> ${outcome.success}: ${outcome.reason}")
                    liveVoiceClient?.sendActionResult(
                        actionId = actionId,
                        action = "click_on_screen",
                        success = outcome.success,
                        reason = outcome.reason,
                        screenAfter = outcome.screenAfter,
                    )
                }
            },
            onScrollScreenRequested = { actionId, direction ->
                FlashlockAccessibilityService.scrollScreenVerified(direction) { outcome ->
                    Log.i(TAG, "scroll_screen('$direction') -> ${outcome.success}: ${outcome.reason}")
                    liveVoiceClient?.sendActionResult(
                        actionId = actionId,
                        action = "scroll_screen",
                        success = outcome.success,
                        reason = outcome.reason,
                        screenAfter = outcome.screenAfter,
                    )
                }
            },
        ).also { it.start() }
    }

    private fun startLiveScreenVision(resultCode: Int, resultData: Intent) {
        screenCaptureManager?.stop()
        screenCaptureManager = ScreenCaptureManager(
            context = applicationContext,
            onLiveFrame = { jpegBase64 ->
                // Continuous 1 FPS live vision across FlowPay, Messages, AND Chrome!
                liveVoiceClient?.sendVideoFrame(jpegBase64)
            },
        ).also { it.start(resultCode, resultData) }
    }

    private fun ensureOverlayWindows() {
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Draw-over-apps permission not granted yet; running voice-only until granted")
            return
        }
        if (orbRoot != null) return

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        // 1. Collapsed Window: Pure 72dp circular draggable Blue Silk Orb (inside 84dp bloom box)
        val orbBoxSize = dp(84)
        val orbCoreSize = dp(72)
        val silkCircle = SilkBlueOrbView(this, isPillMode = false)
        orbSilkView = silkCircle

        val orbContainer = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(
                silkCircle,
                FrameLayout.LayoutParams(orbCoreSize, orbCoreSize, Gravity.CENTER),
            )
        }

        val initialOrbX = (screenW - dp(88)).coerceAtLeast(0)
        val initialOrbY = (screenH * 0.56f).toInt()

        val oParams = WindowManager.LayoutParams(
            orbBoxSize,
            orbBoxSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialOrbX
            y = initialOrbY
        }

        orbContainer.setOnTouchListener(object : View.OnTouchListener {
            private var downRawX = 0f
            private var downRawY = 0f
            private var startX = 0
            private var startY = 0
            private var dragged = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val p = orbParams ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startX = p.x
                        startY = p.y
                        dragged = false
                        v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90L).start()
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (!dragged && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                            dragged = true
                        }
                        if (dragged) {
                            p.x = (startX + dx.toInt()).coerceIn(-dp(10), screenW - dp(74))
                            p.y = (startY + dy.toInt()).coerceIn(dp(36), screenH - dp(120))
                            safeUpdateViewLayout(orbContainer, p)
                        }
                        return true
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                        if (!dragged && event.actionMasked == MotionEvent.ACTION_UP) {
                            expandToDock()
                        } else {
                            // Snap gently to nearest screen edge so content stays unobstructed
                            val targetX = if (p.x + orbBoxSize / 2 < screenW / 2) dp(4) else (screenW - dp(88))
                            p.x = targetX
                            safeUpdateViewLayout(orbContainer, p)
                        }
                        return true
                    }
                }
                return false
            }
        })

        // 2. Collapsed Non-Touchable Translucent Caption Card (#E616171B, 20dp radius, 3.8s fade)
        val cText = TextView(this).apply {
            setTextColor(Color.parseColor("#F5F7FA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(dp(2).toFloat(), 1.05f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        collapsedCaptionText = cText

        val cCard = FrameLayout(this).apply {
            background = roundedRectDrawable(
                fillColor = Color.parseColor("#E616171B"),
                cornerRadiusPx = dp(20).toFloat(),
                strokeWidthPx = dp(1),
                strokeColor = Color.parseColor("#2E3A52"),
            )
            setPadding(dp(16), dp(11), dp(16), dp(11))
            addView(
                cText,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            visibility = View.GONE
            alpha = 0f
        }

        val cParams = WindowManager.LayoutParams(
            (screenW - dp(40)).coerceAtMost(dp(360)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(92)
        }

        // 3. Expanded Bottom 5-Element Gemini-Live Floating Dock
        val dCaptionText = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTypeface(typeface, Typeface.ITALIC)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
        }
        dockCaptionText = dCaptionText

        val dCaptionCard = FrameLayout(this).apply {
            background = roundedRectDrawable(
                fillColor = Color.parseColor("#E616171B"),
                cornerRadiusPx = dp(20).toFloat(),
                strokeWidthPx = dp(1),
                strokeColor = Color.parseColor("#283044"),
            )
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addView(
                dCaptionText,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                ),
            )
            visibility = View.GONE
        }
        dockCaptionCard = dCaptionCard

        val barRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRectDrawable(
                fillColor = Color.parseColor("#F214161B"),
                cornerRadiusPx = dp(999).toFloat(),
                strokeWidthPx = dp(1),
                strokeColor = Color.parseColor("#283044"),
            )
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        // Button 1: [ + ] (ic_dock_add) -> Opens MainActivity
        val (addBtn, _) = createDockVectorButton(R.drawable.ic_dock_add, "Open Flashlock") {
            scheduleAutoCollapse()
            val launch = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(launch)
            collapseToOrb()
        }

        // Button 2: [ Shield-Lock ] (ic_dock_freeze) -> Emergency Freeze & Portal Auto-Fill
        val (freezeBtn, _) = createDockVectorButton(R.drawable.ic_dock_freeze, "Emergency Freeze") {
            scheduleAutoCollapse()
            triggerFreezeAndOpenPortal("Manual shield freeze tapped from floating dock")
        }
        dockFreezeBtnContainer = freezeBtn

        // Element 3: [ 116x56dp Horizontal Blue Silk Pill Orb ] -> Tapping collapses back to orb
        val silkPill = SilkBlueOrbView(this, isPillMode = true).apply {
            contentDescription = "Collapse voice dock"
            setOnClickListener {
                collapseToOrb()
            }
        }
        dockSilkPillView = silkPill

        // Button 4: [ Mic ] (ic_dock_mic / ic_dock_mic_off) -> Toggle Mute
        val (micBtn, micIcon) = createDockVectorButton(R.drawable.ic_dock_mic, "Toggle Microphone") {
            scheduleAutoCollapse()
            val nextMuted = !FlashlockStateStore.state.value.isMicMuted
            FlashlockStateStore.setMicMuted(nextMuted)
        }
        dockMicBtnContainer = micBtn
        dockMicIconView = micIcon

        // Button 5: [ Close ] (ic_dock_close) -> Stop Guardian Session
        val (closeBtn, _) = createDockVectorButton(R.drawable.ic_dock_close, "End Session") {
            stopSelf()
        }

        val btnSize = dp(44)
        val gap = dp(8)
        barRow.addView(addBtn, LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = gap })
        barRow.addView(freezeBtn, LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = gap })
        barRow.addView(silkPill, LinearLayout.LayoutParams(dp(116), dp(56)).apply { marginEnd = gap })
        barRow.addView(micBtn, LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = gap })
        barRow.addView(closeBtn, LinearLayout.LayoutParams(btnSize, btnSize))

        val dRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            addView(
                dCaptionCard,
                LinearLayout.LayoutParams(
                    (screenW - dp(36)).coerceAtMost(dp(360)),
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10) },
            )
            addView(
                barRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        val dParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(26)
        }

        try {
            windowManager.addView(cCard, cParams)
            windowManager.addView(orbContainer, oParams)
            windowManager.addView(dRoot, dParams)

            captionRoot = cCard
            captionParams = cParams
            orbRoot = orbContainer
            orbParams = oParams
            dockRoot = dRoot
            dockParams = dParams
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach overlay windows: ${e.message}")
        }
    }

    private fun createDockVectorButton(
        drawableRes: Int,
        description: String,
        onClick: () -> Unit,
    ): Pair<FrameLayout, ImageView> {
        val icon = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@FlashlockOverlayService, drawableRes))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        val circle = FrameLayout(this).apply {
            contentDescription = description
            background = roundedRectDrawable(
                fillColor = Color.parseColor("#1F2430"),
                cornerRadiusPx = dp(999).toFloat(),
                strokeWidthPx = dp(1),
                strokeColor = Color.parseColor("#2E374B"),
            )
            isClickable = true
            isFocusable = false
            addView(
                icon,
                FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER),
            )
            setOnClickListener { onClick() }
        }
        return circle to icon
    }

    private fun expandToDock() {
        if (isDockExpanded) {
            scheduleAutoCollapse()
            return
        }
        val orb = orbRoot ?: return
        val dock = dockRoot ?: return

        isDockExpanded = true
        mainHandler.removeCallbacks(hideCollapsedCaptionRunnable)
        captionRoot?.visibility = View.GONE
        orb.visibility = View.GONE

        dock.visibility = View.VISIBLE
        dock.alpha = 0f
        dock.scaleX = 0.72f
        dock.scaleY = 0.72f
        dock.translationY = dp(24).toFloat()
        dock.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(250L)
            .setInterpolator(OvershootInterpolator(1.18f))
            .start()

        scheduleAutoCollapse()
    }

    private fun collapseToOrb() {
        mainHandler.removeCallbacks(autoCollapseRunnable)
        if (!isDockExpanded) return
        val orb = orbRoot ?: return
        val dock = dockRoot ?: return

        isDockExpanded = false
        dock.animate()
            .alpha(0f)
            .scaleX(0.76f)
            .scaleY(0.76f)
            .translationY(dp(20).toFloat())
            .setDuration(180L)
            .withEndAction {
                dock.visibility = View.GONE
                orb.visibility = View.VISIBLE
                orb.alpha = 0f
                orb.scaleX = 0.65f
                orb.scaleY = 0.65f
                orb.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(230L)
                    .setInterpolator(OvershootInterpolator(1.25f))
                    .start()
            }
            .start()
    }

    private fun scheduleAutoCollapse() {
        mainHandler.removeCallbacks(autoCollapseRunnable)
        mainHandler.postDelayed(autoCollapseRunnable, AUTO_COLLAPSE_MS)
    }

    /**
     * Locks UTR extraction, syncs evidence packet to backend asynchronously, builds the
     * 11-field auto-fill portal URL using ONLY real verified captured transactions (NEVER
     * fabricating hardcoded demo numbers!), and launches Chrome cleanly.
     */
    fun triggerFreezeAndOpenPortal(summary: String, docketOverride: String = "") {
        val now = System.currentTimeMillis()
        if (now - lastPortalLaunchMs < 2000L) return

        val capturedUtrs = FlashlockStateStore.buildUtrCsv()
        val capturedAmount = FlashlockStateStore.buildTotalDisputedAmount()
        val capturedVpa = FlashlockStateStore.buildPrimaryVpa()
        val complaintText = FlashlockStateStore.buildFormalComplaint()

        if (capturedUtrs.isBlank() || capturedAmount <= 0.0) {
            Log.w(TAG, "Freeze requested before any verified transactions were captured - refusing fake fallback")
            FlashlockStateStore.appendAiTranscript(
                "No suspicious transfer captured yet. Open FlowPay or Messages first so I can read the 12-digit transaction number.",
                reset = true,
            )
            return
        }

        lastPortalLaunchMs = now
        if (docketOverride.isNotBlank()) {
            FlashlockStateStore.setLastDocketId(docketOverride)
        }
        FlashlockStateStore.setFrozenLocked(true)
        FlashlockStateStore.setAutofillArmed(false, "Portal auto-fill launched via URL")

        serviceScope.launch(Dispatchers.IO) {
            FlashlockApiClient.pushFreezePacketToBackend(summary)
        }

        val rawPortalBase = FlashlockStateStore.state.value.targetPortalUrl
        val baseUri = Uri.parse(rawPortalBase)
        val builder = baseUri.buildUpon()
        if (baseUri.getQueryParameter("mode") == null) builder.appendQueryParameter("mode", "form")
        if (baseUri.getQueryParameter("autofill") == null) builder.appendQueryParameter("autofill", "1")
        builder.appendQueryParameter("utrs", capturedUtrs)
        builder.appendQueryParameter("amount", FlashlockStateStore.formatAmountPlain(capturedAmount))
        if (capturedVpa.isNotBlank()) builder.appendQueryParameter("vpa", capturedVpa)
        builder.appendQueryParameter("summary", complaintText)
        val docket = FlashlockStateStore.state.value.lastDocketId
        if (docket.isNotBlank()) builder.appendQueryParameter("docket", docket)

        val finalUri = builder.build()
        Log.i(TAG, "Launching Cyber Crime Portal Replica: $finalUri")
        openUrlInChrome(finalUri.toString())
    }

    private fun openUrlInChrome(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return false
        val uri = Uri.parse(if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://$trimmed")
        collapseToOrb()

        val chromeIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.android.chrome")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return try {
            startActivity(chromeIntent)
            true
        } catch (_: Exception) {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    },
                )
                true
            } catch (e: Exception) {
                Log.e(TAG, "No browser available to open $uri: ${e.message}")
                false
            }
        }
    }

    private fun openSupportingApp(appName: String): Boolean {
        val norm = appName.trim().lowercase()
        val targetPkg = if (norm.contains("mess") || norm.contains("sms")) {
            "com.zerogpu.flashlock.messages"
        } else {
            "com.zerogpu.flowpay"
        }

        collapseToOrb()

        val launchIntent = packageManager.getLaunchIntentForPackage(targetPkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return if (launchIntent != null) {
            try {
                startActivity(launchIntent)
                Log.i(TAG, "Launched supporting app: $targetPkg")
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed launching $targetPkg: ${e.message}")
                false
            }
        } else {
            Log.w(TAG, "Package $targetPkg not installed on device")
            false
        }
    }

    /**
     * Uses non-cancelling `.collect` (NEVER `collectLatest`!) so rapid audio-level updates
     * never cancel silent screen-context transmissions to Gemini 4 Live.
     */
    private fun observeState() {
        stateObserverJob?.cancel()
        stateObserverJob = serviceScope.launch {
            FlashlockStateStore.state.collect { st ->
                val energy = max(st.userAudioLevel, st.aiAudioLevel)
                orbSilkView?.setAudioEnergy(energy)
                dockSilkPillView?.setAudioEnergy(energy)

                // Update Shield-Lock button highlight: Cobalt (#E62563EB) once fraud UTRs captured
                val hasFraudUtrs = st.transactions.any { it.selectedForFreeze }
                dockFreezeBtnContainer?.background = roundedRectDrawable(
                    fillColor = if (hasFraudUtrs) Color.parseColor("#E62563EB") else Color.parseColor("#1F2430"),
                    cornerRadiusPx = dp(999).toFloat(),
                    strokeWidthPx = dp(1),
                    strokeColor = if (hasFraudUtrs) Color.parseColor("#60A5FA") else Color.parseColor("#2E374B"),
                )

                // Update Mic button icon & tint
                val micRes = if (st.isMicMuted) R.drawable.ic_dock_mic_off else R.drawable.ic_dock_mic
                dockMicIconView?.setImageDrawable(
                    ContextCompat.getDrawable(this@FlashlockOverlayService, micRes),
                )
                dockMicBtnContainer?.background = roundedRectDrawable(
                    fillColor = if (st.isMicMuted) Color.parseColor("#2A3348") else Color.parseColor("#1F2430"),
                    cornerRadiusPx = dp(999).toFloat(),
                    strokeWidthPx = dp(1),
                    strokeColor = Color.parseColor("#2E374B"),
                )

                // Show immediate fraud suspect warning or network notice in floating caption card
                val displayCaption = when {
                    st.fraudAlertBanner.isNotBlank() -> st.fraudAlertBanner
                    !st.isNetworkAvailable || st.networkStatusText.isNotBlank() ->
                        st.networkStatusText.ifBlank { "No internet connection - waiting to reconnect..." }
                    else -> st.aiTranscript.trim()
                }
                if (st.fraudAlertBanner.isNotBlank()) {
                    captionRoot?.background = roundedRectDrawable(
                        fillColor = Color.parseColor("#F02A0F14"),
                        cornerRadiusPx = dp(20).toFloat(),
                        strokeWidthPx = dp(2),
                        strokeColor = Color.parseColor("#EF4444"),
                    )
                    if (st.liveVoiceConnected && st.fraudAlertBanner != lastSentFraudAlert) {
                        lastSentFraudAlert = st.fraudAlertBanner
                        liveVoiceClient?.sendSilentContext("[FRAUD SUSPECT DETECTED ON PAYMENT SCREEN] ${st.fraudAlertBanner}")
                    }
                } else {
                    lastSentFraudAlert = ""
                    captionRoot?.background = roundedRectDrawable(
                        fillColor = Color.parseColor("#E616171B"),
                        cornerRadiusPx = dp(20).toFloat(),
                        strokeWidthPx = dp(1),
                        strokeColor = Color.parseColor("#2E3A52"),
                    )
                }
                if (displayCaption.isNotEmpty() && displayCaption != lastShownAiTranscript) {
                    lastShownAiTranscript = displayCaption
                    dockCaptionText?.text = displayCaption
                    dockCaptionCard?.visibility = View.VISIBLE

                    if (!isDockExpanded) {
                        collapsedCaptionText?.text = displayCaption
                        captionRoot?.let { card ->
                            if (card.visibility != View.VISIBLE) {
                                card.visibility = View.VISIBLE
                                card.alpha = 0f
                            }
                            card.animate().alpha(1f).setDuration(180L).start()
                        }
                        mainHandler.removeCallbacks(hideCollapsedCaptionRunnable)
                        if (st.isNetworkAvailable && st.fraudAlertBanner.isBlank()) {
                            mainHandler.postDelayed(hideCollapsedCaptionRunnable, CAPTION_FADE_MS)
                        }
                    }
                } else if (displayCaption.isEmpty()) {
                    dockCaptionCard?.visibility = View.GONE
                }

                // Non-interrupting silent context updates + backend transaction sync for conversational memory
                if (st.liveVoiceConnected) {
                    val allTxs = st.transactions
                    val utrSig = allTxs.joinToString(",") { "${it.utr}:${it.amount}:${it.selectedForFreeze}:${it.status}" }
                    val now = System.currentTimeMillis()

                    if (utrSig.isNotEmpty() && utrSig != lastSentUtrSignature) {
                        lastSentUtrSignature = utrSig
                        lastContextSentMs = now
                        // Sync captured transfers to backend EvidenceReconciler so voice corrections work instantly!
                        serviceScope.launch(Dispatchers.IO) {
                            FlashlockApiClient.syncLocalTransactionsToBackend()
                        }
                        val selected = allTxs.filter { it.selectedForFreeze }
                        val txDesc = selected.joinToString("; ") {
                            "12-digit Tx ${it.utr} = ${FlashlockStateStore.formatInrExact(it.amount)} to ${it.payee} (${it.vpa}) [${it.timestamp}, ${it.status}]"
                        }
                        val excludedCount = allTxs.count { !it.selectedForFreeze }
                        val totalFmt = FlashlockStateStore.formatInrExact(FlashlockStateStore.buildTotalDisputedAmount())
                        liveVoiceClient?.sendSilentContext(
                            "Reconciled suspicious transfers (${selected.size}, total $totalFmt): $txDesc " +
                                "(Excluded $excludedCount benign/non-actionable transfers). Screen: ${st.visibleScreenSummary.take(400)}",
                        )
                    } else if (st.visibleScreenSummary.isNotBlank() &&
                        st.visibleScreenSummary != lastSentScreenSummary &&
                        (now - lastContextSentMs >= CONTEXT_THROTTLE_MS)
                    ) {
                        lastSentScreenSummary = st.visibleScreenSummary
                        lastContextSentMs = now
                        liveVoiceClient?.sendSilentContext(st.visibleScreenSummary)
                    }
                }
            }
        }
    }

    private fun safeUpdateViewLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.updateViewLayout(view, params)
            }
        } catch (_: Exception) {
        }
    }

    private fun removeOverlayWindows() {
        mainHandler.removeCallbacks(autoCollapseRunnable)
        mainHandler.removeCallbacks(hideCollapsedCaptionRunnable)
        listOf(orbRoot, captionRoot, dockRoot).forEach { v ->
            if (v != null) {
                try {
                    windowManager.removeView(v)
                } catch (_: Exception) {
                }
            }
        }
        orbRoot = null
        captionRoot = null
        dockRoot = null
        orbSilkView = null
        dockSilkPillView = null
        isDockExpanded = false
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPi = PendingIntent.getActivity(
            this,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, FlashlockOverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            102,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setSmallIcon(R.drawable.ic_dock_freeze)
            .setContentTitle("Flashlock Guardian Active")
            .setContentText("Live voice and screen protection running")
            .setContentIntent(contentPi)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Stop",
                    stopPi,
                ).build(),
            )
            .build()
    }

    private fun roundedRectDrawable(
        fillColor: Int,
        cornerRadiusPx: Float,
        strokeWidthPx: Int = 0,
        strokeColor: Int = Color.TRANSPARENT,
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
            setColor(fillColor)
            if (strokeWidthPx > 0) {
                setStroke(strokeWidthPx, strokeColor)
            }
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    override fun onDestroy() {
        stateObserverJob?.cancel()
        screenCaptureManager?.stop()
        screenCaptureManager = null
        liveVoiceClient?.stop()
        liveVoiceClient = null
        removeOverlayWindows()
        FlashlockStateStore.setGuardianActive(false)
        serviceScope.cancel()
        super.onDestroy()
    }
}

/**
 * Pure Blue Silk Mist Voice Orb View (Canvas View for Overlay Windows).
 *
 * STRICTLY BLUE ONLY - NEVER flashes red, green, or amber, and NEVER draws flat stripes.
 * Renders a soft outer periwinkle bloom (#664F8BFF -> Transparent), a clipped circle/pill
 * linear blue base, and 5 softly-feathered Lissajous-orbiting RadialGradient mist clouds
 * whose orbit speed and radius breathe smoothly with live user/AI audio energy.
 */
class SilkBlueOrbView(
    context: Context,
    private val isPillMode: Boolean,
) : View(context) {

    private val bloomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#38A8D8FF")
    }

    private val clipPath = Path()
    private val shapeRect = RectF()

    private val cloudColors = intArrayOf(
        Color.parseColor("#CC5B6CFF"),
        Color.parseColor("#CC4DB8FF"),
        Color.parseColor("#B82553FA"),
        Color.parseColor("#99A6E1FF"),
        Color.parseColor("#66E0F4FF"),
    )
    private val freqX = floatArrayOf(1.13f, 0.87f, 1.41f, 0.73f, 1.29f)
    private val freqY = floatArrayOf(0.91f, 1.27f, 0.79f, 1.37f, 1.03f)
    private val phaseShift = floatArrayOf(0.0f, 1.3f, 2.6f, 3.9f, 5.1f)
    private val radiusScale = floatArrayOf(0.76f, 0.70f, 0.82f, 0.64f, 0.54f)

    private var phase = 0f
    private var targetEnergy = 0f
    private var smoothEnergy = 0f
    private var lastFrameNs = 0L

    fun setAudioEnergy(level: Float) {
        targetEnergy = level.coerceIn(0f, 1f)
        if (visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 2f || h <= 2f) return

        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
        lastFrameNs = nowNs

        smoothEnergy += (targetEnergy - smoothEnergy) * min(1f, dt * 11f)
        phase += dt * (0.95f + smoothEnergy * 2.55f)

        val inset = if (isPillMode) dpF(3f) else dpF(5f)
        shapeRect.set(inset, inset, w - inset, h - inset)

        // 1. Soft outer periwinkle bloom (#664F8BFF -> Transparent)
        val cx = w * 0.5f
        val cy = h * 0.5f
        val bloomRadius = max(w, h) * (0.52f + smoothEnergy * 0.06f)
        bloomPaint.shader = RadialGradient(
            cx,
            cy,
            bloomRadius.coerceAtLeast(4f),
            intArrayOf(
                Color.parseColor("#664F8BFF"),
                Color.parseColor("#244F8BFF"),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0.55f, 0.82f, 1.0f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, bloomPaint)

        // 2. Crisp circle or capsule clip
        clipPath.reset()
        if (isPillMode) {
            val r = shapeRect.height() * 0.5f
            clipPath.addRoundRect(shapeRect, r, r, Path.Direction.CW)
        } else {
            val r = min(shapeRect.width(), shapeRect.height()) * 0.5f
            clipPath.addCircle(cx, cy, r, Path.Direction.CW)
        }

        val saveCount = canvas.save()
        canvas.clipPath(clipPath)

        // 3. Linear blue base fill
        basePaint.shader = if (isPillMode) {
            LinearGradient(
                shapeRect.left,
                shapeRect.top,
                shapeRect.right,
                shapeRect.bottom,
                intArrayOf(
                    Color.parseColor("#0A1124"),
                    Color.parseColor("#1D5BFF"),
                    Color.parseColor("#7EC8FF"),
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        } else {
            LinearGradient(
                shapeRect.left,
                shapeRect.top,
                shapeRect.right,
                shapeRect.bottom,
                intArrayOf(
                    Color.parseColor("#2A58FF"),
                    Color.parseColor("#3B93FF"),
                    Color.parseColor("#5468FF"),
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(shapeRect, basePaint)

        // 4. Five softly-feathered Lissajous-orbiting RadialGradient mist clouds
        val orbitAmpX = shapeRect.width() * (0.24f + smoothEnergy * 0.12f)
        val orbitAmpY = shapeRect.height() * (0.24f + smoothEnergy * 0.12f)
        val minDim = min(shapeRect.width(), shapeRect.height())

        for (i in 0 until 5) {
            val ox = cx + sin(phase * freqX[i] + phaseShift[i]) * orbitAmpX
            val oy = cy + cos(phase * freqY[i] + phaseShift[i] * 0.85f) * orbitAmpY
            val cloudRadius = (minDim * radiusScale[i] * (1f + smoothEnergy * 0.28f)).coerceAtLeast(6f)

            cloudPaint.shader = RadialGradient(
                ox,
                oy,
                cloudRadius,
                intArrayOf(cloudColors[i], Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(ox, oy, cloudRadius, cloudPaint)
        }

        canvas.restoreToCount(saveCount)

        // Subtle luminous rim
        rimPaint.strokeWidth = dpF(1f)
        if (isPillMode) {
            val r = shapeRect.height() * 0.5f
            canvas.drawRoundRect(shapeRect, r, r, rimPaint)
        } else {
            val r = min(shapeRect.width(), shapeRect.height()) * 0.5f
            canvas.drawCircle(cx, cy, r, rimPaint)
        }

        if (isAttachedToWindow && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    private fun dpF(v: Float): Float = v * resources.displayMetrics.density
}

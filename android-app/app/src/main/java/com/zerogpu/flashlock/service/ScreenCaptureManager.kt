package com.zerogpu.flashlock.service

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.zerogpu.flashlock.data.FlashlockStateStore
import com.zerogpu.flashlock.network.FlashlockApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import kotlin.math.abs

class ScreenCaptureManager(
    private val context: Context,
    private val onLiveFrame: (String) -> Unit,
) {
    companion object {
        private const val TAG = "ScreenCaptureManager"
        private const val INITIAL_DELAY_MS = 2000L
        private const val FRAME_INTERVAL_MS = 1000L // Continuous 1.0 FPS live vision
        private const val SCAN_API_COOLDOWN_MS = 5500L
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var captureJob: Job? = null

    private var captureWidth = 540
    private var captureHeight = 1200
    private var lastFrameByteLen = 0
    private var lastScanApiMs = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system/user")
            stop()
        }
    }

    fun start(resultCode: Int, resultData: Intent) {
        stop()

        val mpManager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            mpManager.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to obtain MediaProjection: ${e.message}")
            null
        } ?: return

        val dm = context.resources.displayMetrics
        captureWidth = ((dm.widthPixels / 2).coerceAtLeast(360) / 2) * 2
        captureHeight = ((dm.heightPixels / 2).coerceAtLeast(640) / 2) * 2
        val densityDpi = dm.densityDpi

        val ht = HandlerThread("FlashlockScreenCapture").apply { start() }
        val handler = Handler(ht.looper)
        bgThread = ht
        bgHandler = handler

        // MANDATORY Android 14-16 order: registerCallback BEFORE createVirtualDisplay!
        projection.registerCallback(projectionCallback, handler)

        val reader = ImageReader.newInstance(
            captureWidth,
            captureHeight,
            PixelFormat.RGBA_8888,
            2,
        )
        val vd = projection.createVirtualDisplay(
            "FlashlockLiveVision",
            captureWidth,
            captureHeight,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler,
        )

        mediaProjection = projection
        imageReader = reader
        virtualDisplay = vd
        FlashlockStateStore.setMediaProjectionActive(true)

        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        captureJob = scope.launch {
            // Let Gemini's opening greeting start cleanly before streaming 1 FPS frames
            delay(INITIAL_DELAY_MS)
            while (isActive) {
                captureSingleFrame()
                delay(FRAME_INTERVAL_MS)
            }
        }
    }

    private fun captureSingleFrame() {
        val reader = imageReader ?: return
        val t0 = SystemClock.elapsedRealtime()
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        var paddedBitmap: Bitmap? = null
        var croppedBitmap: Bitmap? = null
        try {
            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer ?: return
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * captureWidth
            val paddedWidth = captureWidth + (rowPadding / pixelStride).coerceAtLeast(0)

            paddedBitmap = Bitmap.createBitmap(
                paddedWidth,
                captureHeight,
                Bitmap.Config.ARGB_8888,
            )
            buffer.rewind()
            paddedBitmap.copyPixelsFromBuffer(buffer)

            val finalBitmap = if (paddedWidth > captureWidth) {
                Bitmap.createBitmap(paddedBitmap, 0, 0, captureWidth, captureHeight).also {
                    croppedBitmap = it
                }
            } else {
                paddedBitmap
            }

            val baos = ByteArrayOutputStream(48 * 1024)
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, 70, baos)
            val jpegBytes = baos.toByteArray()
            if (jpegBytes.isEmpty()) return

            val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            val elapsed = SystemClock.elapsedRealtime() - t0
            FlashlockStateStore.incrementFramesRead(elapsed)

            // CRITICAL INVARIANT: ALWAYS stream 1 FPS live vision across ALL apps including Chrome!
            // NEVER gate live video frames on isFrozenLocked!
            onLiveFrame(b64)

            // Only invoke unary OCR /api/scan-frame when NOT frozen and screen changed meaningfully
            val now = System.currentTimeMillis()
            val st = FlashlockStateStore.state.value
            if (!st.isFrozenLocked &&
                abs(jpegBytes.size - lastFrameByteLen) > 900 &&
                (now - lastScanApiMs > SCAN_API_COOLDOWN_MS)
            ) {
                lastFrameByteLen = jpegBytes.size
                lastScanApiMs = now
                scope.launch(Dispatchers.IO) {
                    FlashlockApiClient.sendScreenFrame(b64)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Frame capture warning: ${e.message}")
        } finally {
            try {
                image.close()
            } catch (_: Exception) {
            }
            try {
                croppedBitmap?.recycle()
            } catch (_: Exception) {
            }
            try {
                paddedBitmap?.recycle()
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        captureJob?.cancel()
        captureJob = null
        scope.cancel()

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
        } catch (_: Exception) {
        }
        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null

        try {
            bgThread?.quitSafely()
        } catch (_: Exception) {
        }
        bgThread = null
        bgHandler = null

        FlashlockStateStore.setMediaProjectionActive(false)
    }
}

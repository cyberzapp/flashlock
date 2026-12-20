package com.zerogpu.flashlock.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.zerogpu.flashlock.data.FlashlockStateStore

class FlashlockAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "FlashlockA11y"
        private const val EVENT_THROTTLE_MS = 350L

        @Volatile
        var instance: FlashlockAccessibilityService? = null

        fun clickOnScreenByText(targetText: String): Boolean {
            return instance?.performClickByText(targetText, allowScrollRetry = true) ?: false
        }

        fun scrollScreen(direction: String): Boolean {
            return instance?.performScrollGesture(direction) ?: false
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastScanElapsedMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        FlashlockStateStore.setAccessibilityConnected(true)
        Log.i(TAG, "FlashlockAccessibilityService connected")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        FlashlockStateStore.setAccessibilityConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        FlashlockStateStore.setAccessibilityConnected(false)
        super.onDestroy()
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastScanElapsedMs < EVENT_THROTTLE_MS) return
        lastScanElapsedMs = now

        val root = rootInActiveWindow ?: return
        val pkg = (root.packageName?.toString() ?: event?.packageName?.toString()).orEmpty()
        if (pkg.isBlank() || pkg == packageName) return

        val t0 = SystemClock.elapsedRealtime()
        val visibleChunks = ArrayList<String>(96)
        val clickableButtons = ArrayList<String>(24)

        collectVisibleTree(root, visibleChunks, clickableButtons, depth = 0)

        if (visibleChunks.isEmpty() && clickableButtons.isEmpty()) return

        val summary = buildString {
            append("App=").append(pkg)
            append(" | Visible: ")
            append(visibleChunks.distinct().take(18).joinToString(" ; ").take(460))
            if (clickableButtons.isNotEmpty()) {
                append(" | Clickable buttons: [")
                append(clickableButtons.distinct().take(14).joinToString(", ").take(260))
                append("]")
            }
        }

        // Update screen summary across ALL apps INCLUDING Chrome so Gemini 4 Live can see every step!
        FlashlockStateStore.updateVisibleScreenSummary(pkg, summary)

        // CRITICAL INVARIANT: Ingest UTR chunks ONLY when NOT frozen AND NOT inside a web browser!
        // Never re-scan Chrome form fields as new transactions, and NEVER touch Chrome's URL bar.
        val st = FlashlockStateStore.state.value
        if (!st.isFrozenLocked && !isBrowserPackage(pkg)) {
            val elapsed = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
            FlashlockStateStore.ingestScreenChunks(pkg, visibleChunks, elapsed)
        }
    }

    private fun collectVisibleTree(
        node: AccessibilityNodeInfo?,
        visibleChunks: MutableList<String>,
        clickableButtons: MutableList<String>,
        depth: Int,
    ) {
        if (node == null || depth > 26 || visibleChunks.size >= 180) return
        if (isForbiddenBrowserBarNode(node)) return
        if (!node.isVisibleToUser) return

        val txt = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val label = txt.ifBlank { desc }

        if (label.isNotEmpty()) {
            visibleChunks.add(label)
            val cls = node.className?.toString().orEmpty()
            if (node.isClickable || cls.contains("Button", ignoreCase = true)) {
                if (label.length in 1..48) {
                    clickableButtons.add(label)
                }
            }
        } else if (node.isClickable) {
            val childLabel = extractFirstChildLabel(node, 0)
            if (childLabel.length in 1..48) {
                clickableButtons.add(childLabel)
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            collectVisibleTree(node.getChild(i), visibleChunks, clickableButtons, depth + 1)
        }
    }

    private fun extractFirstChildLabel(node: AccessibilityNodeInfo?, depth: Int): String {
        if (node == null || depth > 4 || isForbiddenBrowserBarNode(node)) return ""
        val txt = node.text?.toString()?.trim().orEmpty()
        if (txt.isNotEmpty()) return txt
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (desc.isNotEmpty()) return desc
        for (i in 0 until node.childCount) {
            val found = extractFirstChildLabel(node.getChild(i), depth + 1)
            if (found.isNotEmpty()) return found
        }
        return ""
    }

    /**
     * Searches the active window (excluding Chrome URL/omnibox/toolbar nodes!) for a button
     * or element matching [rawTarget] (exact match first, then substring contains).
     * Scrolls down automatically and retries once after 520ms if off-screen or below fold.
     */
    fun performClickByText(rawTarget: String, allowScrollRetry: Boolean = true): Boolean {
        val targetClean = normalizeButtonLabel(rawTarget)
        if (targetClean.isEmpty()) return false

        val root = rootInActiveWindow ?: return false
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val bottomGuardPx = (80 * dm.density).toInt()

        val candidates = ArrayList<AccessibilityNodeInfo>()
        gatherMatchingNodes(root, candidates, depth = 0)

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        for (node in candidates) {
            val rawLabel = (node.text?.toString()?.trim().orEmpty())
                .ifBlank { node.contentDescription?.toString()?.trim().orEmpty() }
            val normLabel = normalizeButtonLabel(rawLabel)
            if (normLabel.isEmpty()) continue

            val isExact = normLabel == targetClean
            val isContains = !isExact && (normLabel.contains(targetClean) ||
                (targetClean.length >= 5 && targetClean.contains(normLabel) && normLabel.length >= 4))
            if (!isExact && !isContains) continue

            var score = if (isExact) 1000 else (500 - (normLabel.length - targetClean.length).coerceAtLeast(0))
            val cls = node.className?.toString().orEmpty()
            if (node.isClickable || hasClickableAncestor(node)) score += 120
            if (cls.contains("Button", ignoreCase = true)) score += 90

            if (score > bestScore) {
                bestScore = score
                bestNode = node
            }
        }

        if (bestNode == null) {
            if (allowScrollRetry) {
                Log.i(TAG, "Button '$rawTarget' not yet in viewport; scrolling down & retrying in 520ms")
                performScrollGesture("down")
                mainHandler.postDelayed({
                    performClickByText(rawTarget, allowScrollRetry = false)
                }, 520L)
                return true
            }
            Log.w(TAG, "Button '$rawTarget' not found after retry")
            return false
        }

        val rect = Rect()
        bestNode.getBoundsInScreen(rect)

        if ((rect.centerY() > screenH - bottomGuardPx || rect.height() <= 0 || rect.bottom <= 0) && allowScrollRetry) {
            Log.i(TAG, "Button '$rawTarget' below bottom edge (${rect.centerY()}); scrolling & retrying")
            performScrollGesture("down")
            mainHandler.postDelayed({
                performClickByText(rawTarget, allowScrollRetry = false)
            }, 520L)
            return true
        }

        val clickableNode = findClickableNodeOrAncestor(bestNode)
        val actionClicked = try {
            clickableNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        } catch (_: Exception) {
            false
        }
        if (actionClicked) {
            Log.i(TAG, "Clicked '$rawTarget' via ACTION_CLICK")
            return true
        }

        // Physical finger-tap fallback via dispatchGesture (works reliably inside Chrome DOM buttons!)
        if (rect.width() > 0 && rect.height() > 0) {
            val tapX = rect.centerX().coerceIn(12, (screenW - 12).coerceAtLeast(12)).toFloat()
            val tapY = rect.centerY().coerceIn(12, (screenH - 12).coerceAtLeast(12)).toFloat()
            val path = Path().apply { moveTo(tapX, tapY) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 80L))
                .build()
            val dispatched = dispatchGesture(gesture, null, null)
            Log.i(TAG, "Clicked '$rawTarget' via dispatchGesture at ($tapX, $tapY): $dispatched")
            return dispatched
        }

        return false
    }

    fun performScrollGesture(direction: String): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val isUp = direction.trim().equals("up", ignoreCase = true)
        // "down" means scroll page down (finger swipes from 74% up to 24%); "up" swipes 30% -> 74%.
        val startY = if (isUp) dm.heightPixels * 0.30f else dm.heightPixels * 0.74f
        val endY = if (isUp) dm.heightPixels * 0.74f else dm.heightPixels * 0.24f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 320L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun gatherMatchingNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int,
    ) {
        if (node == null || depth > 28 || out.size >= 300) return
        if (isForbiddenBrowserBarNode(node)) return
        if (!node.isVisibleToUser) return

        val txt = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (txt.isNotEmpty() || desc.isNotEmpty()) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            gatherMatchingNodes(node.getChild(i), out, depth + 1)
        }
    }

    private fun findClickableNodeOrAncestor(start: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = start
        var hops = 0
        while (cur != null && hops < 6) {
            if (isForbiddenBrowserBarNode(cur)) return null
            if (cur.isClickable) return cur
            cur = cur.parent
            hops++
        }
        return null
    }

    private fun hasClickableAncestor(start: AccessibilityNodeInfo?): Boolean {
        return findClickableNodeOrAncestor(start) != null
    }

    /**
     * Chrome URL-Bar & Toolbar Guard:
     * Explicitly excludes url_bar, omnibox, location_bar, search_box, and toolbar so Flashlock
     * NEVER taps, reads as form inputs, or injects text into the browser address bar.
     */
    private fun isForbiddenBrowserBarNode(node: AccessibilityNodeInfo): Boolean {
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        if (viewId.isEmpty()) return false
        return viewId.contains("url_bar") ||
            viewId.contains("omnibox") ||
            viewId.contains("location_bar") ||
            viewId.contains("search_box") ||
            viewId.contains("toolbar")
    }

    private fun isBrowserPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("chrome") ||
            p.contains("browser") ||
            p.contains("firefox") ||
            p.contains("edge") ||
            p.contains("brave") ||
            p.contains("opera")
    }

    private fun normalizeButtonLabel(raw: String): String {
        return raw.lowercase()
            .replace("&", " and ")
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}

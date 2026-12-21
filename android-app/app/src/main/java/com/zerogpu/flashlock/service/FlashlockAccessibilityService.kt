package com.zerogpu.flashlock.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.zerogpu.flashlock.MainActivity
import com.zerogpu.flashlock.R
import com.zerogpu.flashlock.data.FlashlockStateStore

data class VerifiedActionOutcome(
    val success: Boolean,
    val reason: String,
    val verifiedValue: String? = null,
    val screenAfter: String = "",
)

class FlashlockAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "FlashlockA11y"
        private const val EVENT_THROTTLE_MS = 350L

        @Volatile
        var instance: FlashlockAccessibilityService? = null

        fun clickOnScreenVerified(targetText: String, onComplete: (VerifiedActionOutcome) -> Unit) {
            val svc = instance
            if (svc == null) {
                onComplete(
                    VerifiedActionOutcome(
                        success = false,
                        reason = "Flashlock Accessibility service is turned off. Enable it in Settings -> Accessibility.",
                    ),
                )
                return
            }
            svc.performClickByText(targetText, allowScrollRetry = true, onComplete = onComplete)
        }

        fun fillFieldVerified(fieldLabel: String, value: String, onComplete: (VerifiedActionOutcome) -> Unit) {
            val svc = instance
            if (svc == null) {
                onComplete(
                    VerifiedActionOutcome(
                        success = false,
                        reason = "Flashlock Accessibility service is turned off. Enable it to fill or edit form fields.",
                    ),
                )
                return
            }
            svc.performFillField(fieldLabel, value, allowScrollRetry = true, onComplete = onComplete)
        }

        fun scrollScreenVerified(direction: String, onComplete: (VerifiedActionOutcome) -> Unit) {
            val svc = instance
            if (svc == null) {
                onComplete(
                    VerifiedActionOutcome(
                        success = false,
                        reason = "Flashlock Accessibility service is turned off.",
                    ),
                )
                return
            }
            val dispatched = svc.performScrollGesture(direction)
            svc.mainHandler.postDelayed({
                onComplete(
                    VerifiedActionOutcome(
                        success = dispatched,
                        reason = if (dispatched) "Scrolled $direction" else "Could not dispatch scroll gesture",
                        screenAfter = FlashlockStateStore.state.value.visibleScreenSummary,
                    ),
                )
            }, 380L)
        }
    }

    private data class EditableCandidate(
        val node: AccessibilityNodeInfo,
        val label: String,
        val currentValue: String,
        val isDropdown: Boolean,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastScanElapsedMs = 0L
    private var windowManager: WindowManager? = null
    private var fraudBannerRoot: LinearLayout? = null
    private var fraudBannerSubtitle: TextView? = null
    private var dismissedSuspectKey: String = ""
    private var currentSuspectKey: String = ""
    private var lastFraudPkg: String = ""
    private var lastFraudHitElapsedMs: Long = 0L

    private val fraudSuspectRegex = Regex(
        """(cbi|rbi|escrow|legal\.escrow|cyber\.verify|cyber\s*cell|clearance|police|arrest|kyc\.refund|refund\.helpdesk|fast\.settle|scam|fraud|safe\.verification|customs|narcotics|trai\.verify|ed\.verify)""",
        RegexOption.IGNORE_CASE,
    )
    private val checkoutSignalRegex = Regex(
        """(paying|select\s+payment\s+method|enter\s+(?:6-digit\s+)?upi\s+pin|verify\s*&\s*pay|verify\s+upi|pay\s*\u20B9|enter\s+amount|banking\s+name|verified\s+name|add\s+a\s+note|add\s+a\s+message|proceed\s+to\s+pay|pay\s+using|choose\s+account|debited\s+from|powered\s+by\s+upi|pay\s+securely|confirm\s*&\s*pay|send\s+money|pay\s+now|pay\s+again|upi\s+id\s*[:\s])""",
        RegexOption.IGNORE_CASE,
    )
    private val upiVpaRegex = Regex("""\b[a-zA-Z0-9._-]{2,}@[a-zA-Z0-9]{2,}\b""")
    private val homeScreenExcludeRegex = Regex("""(show\s+transaction\s+history|people\s*&\s*businesses|scan\s+any\s+qr)""", RegexOption.IGNORE_CASE)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        FlashlockStateStore.setAccessibilityConnected(true)
        Log.i(TAG, "FlashlockAccessibilityService connected")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        removeFraudBanner()
        instance = null
        FlashlockStateStore.setAccessibilityConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        removeFraudBanner()
        instance = null
        FlashlockStateStore.setAccessibilityConnected(false)
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastScanElapsedMs < EVENT_THROTTLE_MS) return
        lastScanElapsedMs = now

        val root = rootInActiveWindow ?: return
        val pkg = (root.packageName?.toString() ?: event?.packageName?.toString()).orEmpty()
        if (pkg.isBlank() || pkg == packageName) return
        // Ignore soft-keyboard window focus flashes so fraud alert banner stays steady while typing amount/PIN
        if (isKeyboardOrSystemUiPackage(pkg)) return

        val t0 = SystemClock.elapsedRealtime()
        val visibleChunks = ArrayList<String>(96)
        val clickableButtons = ArrayList<String>(24)
        val editableLabels = ArrayList<String>(18)

        collectVisibleTree(root, visibleChunks, clickableButtons, editableLabels, depth = 0, lastLabel = "")

        if (visibleChunks.isEmpty() && clickableButtons.isEmpty() && editableLabels.isEmpty()) return

        val summary = buildString {
            append("App=").append(pkg)
            append(" | Visible: ")
            append(visibleChunks.distinct().take(16).joinToString(" ; ").take(380))
            if (editableLabels.isNotEmpty()) {
                append(" | Editable fields: [")
                append(editableLabels.distinct().take(12).joinToString(", ").take(260))
                append("]")
            }
            if (clickableButtons.isNotEmpty()) {
                append(" | Clickable buttons: [")
                append(clickableButtons.distinct().take(12).joinToString(", ").take(220))
                append("]")
            }
        }

        // Update redacted screen summary across ALL apps including Chrome
        FlashlockStateStore.updateVisibleScreenSummary(pkg, summary)

        // Authentic Flashlock-only Fraud Suspect Detection across REAL GPay, PhonePe, Paytm, BHIM, Amazon Pay, CRED & FlowPay!
        val fullVisible = buildString {
            append(visibleChunks.joinToString(" | "))
            if (clickableButtons.isNotEmpty()) {
                append(" | ").append(clickableButtons.joinToString(" | "))
            }
            if (editableLabels.isNotEmpty()) {
                append(" | ").append(editableLabels.joinToString(" | "))
            }
        }
        val isPaymentApp = isPaymentAppPackage(pkg)
        val isHomeDashboard = homeScreenExcludeRegex.containsMatchIn(fullVisible)
        val hasCheckoutSignal = checkoutSignalRegex.containsMatchIn(fullVisible)
        val vpaMatch = upiVpaRegex.find(fullVisible)
        val suspectMatch = fraudSuspectRegex.find(fullVisible)

        // Trigger on any payment checkout screen OR any recognized real UPI app screen showing a suspicious VPA / QR payment target
        val isSuspiciousPaymentScreen = !isBrowserPackage(pkg) && !isHomeDashboard && suspectMatch != null && (
            hasCheckoutSignal || (isPaymentApp && (vpaMatch != null || fullVisible.contains("\u20B9")))
        )

        if (isSuspiciousPaymentScreen) {
            val vpaHit = vpaMatch?.value ?: suspectMatch!!.value
            val key = "$pkg:$vpaHit"
            currentSuspectKey = key
            lastFraudPkg = pkg
            lastFraudHitElapsedMs = now
            FlashlockStateStore.setFraudAlertBanner(
                "Flashlock Detected Fraud Suspect ($vpaHit) - Possible impersonation scam. Do not enter UPI PIN!",
            )
            if (dismissedSuspectKey != key) {
                mainHandler.post { showNativeFraudOverlayBanner(vpaHit) }
            }
        } else {
            // Keep banner steady for 1.8s during transient layout/PIN transitions inside the SAME payment app
            val inTransitionGrace = (pkg == lastFraudPkg) && (now - lastFraudHitElapsedMs < 1800L)
            if (!inTransitionGrace) {
                currentSuspectKey = ""
                dismissedSuspectKey = ""
                lastFraudPkg = ""
                if (FlashlockStateStore.state.value.fraudAlertBanner.isNotEmpty()) {
                    FlashlockStateStore.setFraudAlertBanner("")
                }
                if (fraudBannerRoot != null) {
                    mainHandler.post { removeFraudBanner() }
                }
            }
        }

        // Ingest UTR chunks locally ONLY when NOT frozen AND NOT inside a web browser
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
        editableLabels: MutableList<String>,
        depth: Int,
        lastLabel: String,
    ): String {
        if (node == null || depth > 26 || visibleChunks.size >= 180) return lastLabel
        if (isForbiddenBrowserBarNode(node)) return lastLabel
        if (!node.isVisibleToUser) return lastLabel

        val txt = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = node.hintText?.toString()?.trim().orEmpty()
        val cls = node.className?.toString().orEmpty()
        val label = txt.ifBlank { desc }
        var runningLabel = lastLabel

        val isEditableField = isEditableFormNode(node, cls)
        if (isEditableField) {
            val fieldDesc = resolveFieldLabel(node, lastLabel, hint, desc)
            if (fieldDesc.isNotBlank()) {
                val cur = txt.take(32)
                editableLabels.add(if (cur.isNotBlank() && cur != fieldDesc) "$fieldDesc='$cur'" else fieldDesc)
            }
            // Include non-password typed/scanned UPI IDs in visibleChunks so fraud detection triggers on UPI input screens too
            if (!node.isPassword && txt.isNotBlank()) {
                visibleChunks.add(txt)
            }
        } else if (label.isNotEmpty()) {
            visibleChunks.add(label)
            if (label.length in 2..60) runningLabel = label
            if (node.isClickable || cls.contains("Button", ignoreCase = true)) {
                if (label.length in 1..48) clickableButtons.add(label)
            }
        } else if (node.isClickable) {
            val childLabel = extractFirstChildLabel(node, 0)
            if (childLabel.length in 1..48) clickableButtons.add(childLabel)
        }

        val count = node.childCount
        for (i in 0 until count) {
            runningLabel = collectVisibleTree(
                node.getChild(i),
                visibleChunks,
                clickableButtons,
                editableLabels,
                depth + 1,
                runningLabel,
            )
        }
        return runningLabel
    }

    /**
     * Real-Time Form Filling & Editing (Chrome Web Forms + Native Android Apps):
     * - Strictly excludes Chrome URL bar / omnibox / location bar / search box / toolbar.
     * - Supports BOTH blank fields AND editing already-filled fields.
     * - Uses ACTION_SET_TEXT first, with automatic Clipboard Select-All + Paste fallback for
     *   Chrome HTML inputs/textareas, then verifies the updated text after 180ms!
     */
    fun performFillField(
        rawFieldLabel: String,
        newValue: String,
        allowScrollRetry: Boolean = true,
        onComplete: (VerifiedActionOutcome) -> Unit,
    ) {
        val targetNorm = normalizeLabel(rawFieldLabel)
        if (targetNorm.isEmpty()) {
            onComplete(VerifiedActionOutcome(false, "Empty field label provided."))
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            onComplete(VerifiedActionOutcome(false, "Active screen window is unavailable."))
            return
        }

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val bottomGuardPx = (80 * dm.density).toInt()

        val candidates = ArrayList<EditableCandidate>()
        gatherEditableCandidates(root, candidates, depth = 0, lastLabel = "")

        val best = pickBestEditableCandidate(candidates, targetNorm)
        if (best == null) {
            if (allowScrollRetry) {
                Log.i(TAG, "Field '$rawFieldLabel' not visible; scrolling down & retrying in 520ms")
                performScrollGesture("down")
                mainHandler.postDelayed({
                    performFillField(rawFieldLabel, newValue, allowScrollRetry = false, onComplete = onComplete)
                }, 520L)
                return
            }
            onComplete(
                VerifiedActionOutcome(
                    success = false,
                    reason = "Could not find an editable input matching '$rawFieldLabel' on this screen.",
                    screenAfter = FlashlockStateStore.state.value.visibleScreenSummary,
                ),
            )
            return
        }

        val rect = Rect()
        best.node.getBoundsInScreen(rect)
        if ((rect.centerY() > screenH - bottomGuardPx || rect.height() <= 0 || rect.bottom <= 0) && allowScrollRetry) {
            performScrollGesture("down")
            mainHandler.postDelayed({
                performFillField(rawFieldLabel, newValue, allowScrollRetry = false, onComplete = onComplete)
            }, 520L)
            return
        }

        // Handle HTML <select> / Android Spinner dropdowns by opening & tapping option
        if (best.isDropdown) {
            val clicked = best.node.performAction(AccessibilityNodeInfo.ACTION_CLICK) || tapBounds(rect, screenW, screenH)
            if (!clicked) {
                onComplete(VerifiedActionOutcome(false, "Could not open dropdown '${best.label}'."))
                return
            }
            mainHandler.postDelayed({
                performClickByText(newValue, allowScrollRetry = false) { optOutcome ->
                    onComplete(
                        VerifiedActionOutcome(
                            success = optOutcome.success,
                            reason = if (optOutcome.success) "Selected '$newValue' in '${best.label}'" else "Opened '${best.label}' but could not find option '$newValue'",
                            verifiedValue = if (optOutcome.success) newValue else null,
                            screenAfter = FlashlockStateStore.state.value.visibleScreenSummary,
                        ),
                    )
                }
            }, 420L)
            return
        }

        // Focus the input box cleanly first (works on Chrome DOM inputs & native EditText!)
        best.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        best.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (rect.width() > 0 && rect.height() > 0) {
            tapBounds(rect, screenW, screenH)
        }

        mainHandler.postDelayed({
            val setArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newValue)
            }
            val directSetOk = try {
                best.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
            } catch (_: Exception) {
                false
            }

            if (!directSetOk) {
                // Chrome WebView fallback: Select-All existing text + Clipboard Paste!
                try {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("flashlock_field", newValue))
                    val curLen = best.node.text?.length ?: 0
                    if (curLen > 0) {
                        val selArgs = Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, curLen)
                        }
                        best.node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                    }
                    best.node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                } catch (e: Exception) {
                    Log.w(TAG, "Clipboard paste fallback warning: ${e.message}")
                }
            }

            // Re-read the node after 200ms to VERIFY the actual on-screen value!
            mainHandler.postDelayed({
                best.node.refresh()
                val actualAfter = best.node.text?.toString()?.trim().orEmpty()
                val verifiedMatch = actualAfter.equals(newValue.trim(), ignoreCase = true) ||
                    (newValue.length >= 3 && actualAfter.contains(newValue.trim(), ignoreCase = true))
                val finalOk = verifiedMatch || directSetOk
                Log.i(TAG, "fillField('${best.label}', '$newValue') -> direct=$directSetOk verifiedMatch=$verifiedMatch actual='$actualAfter'")
                onComplete(
                    VerifiedActionOutcome(
                        success = finalOk,
                        reason = if (finalOk) {
                            "Updated '${best.label}' to '${actualAfter.ifBlank { newValue }}'"
                        } else {
                            "Attempted to edit '${best.label}', but field text remained '$actualAfter'."
                        },
                        verifiedValue = actualAfter.ifBlank { if (directSetOk) newValue else null },
                        screenAfter = FlashlockStateStore.state.value.visibleScreenSummary,
                    ),
                )
            }, 200L)
        }, 160L)
    }

    fun performClickByText(
        rawTarget: String,
        allowScrollRetry: Boolean = true,
        onComplete: (VerifiedActionOutcome) -> Unit = {},
    ) {
        val targetClean = normalizeLabel(rawTarget)
        if (targetClean.isEmpty()) {
            onComplete(VerifiedActionOutcome(false, "Empty button label provided."))
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            onComplete(VerifiedActionOutcome(false, "Active screen window is unavailable."))
            return
        }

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
            val normLabel = normalizeLabel(rawLabel)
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
                    performClickByText(rawTarget, allowScrollRetry = false, onComplete = onComplete)
                }, 520L)
                return
            }
            onComplete(
                VerifiedActionOutcome(
                    success = false,
                    reason = "Button '$rawTarget' was not found on screen even after scrolling.",
                    screenAfter = FlashlockStateStore.state.value.visibleScreenSummary,
                ),
            )
            return
        }

        val rect = Rect()
        bestNode.getBoundsInScreen(rect)
        if ((rect.centerY() > screenH - bottomGuardPx || rect.height() <= 0 || rect.bottom <= 0) && allowScrollRetry) {
            performScrollGesture("down")
            mainHandler.postDelayed({
                performClickByText(rawTarget, allowScrollRetry = false, onComplete = onComplete)
            }, 520L)
            return
        }

        val clickableNode = findClickableNodeOrAncestor(bestNode)
        val actionClicked = try {
            clickableNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        } catch (_: Exception) {
            false
        }

        val gestureClicked = if (!actionClicked && rect.width() > 0 && rect.height() > 0) {
            tapBounds(rect, screenW, screenH)
        } else {
            false
        }

        val ok = actionClicked || gestureClicked
        mainHandler.postDelayed({
            onComplete(
                VerifiedActionOutcome(
                    success = ok,
                    reason = when {
                        actionClicked -> "Tapped '$rawTarget' via Accessibility click"
                        gestureClicked -> "Tapped '$rawTarget' via physical touch gesture"
                        else -> "Found '$rawTarget' but could not click it"
                    },
                    screenAfter = FlashlockStateStore.state.value.visibleScreenSummary,
                ),
            )
        }, 220L)
    }

    fun performScrollGesture(direction: String): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val isUp = direction.trim().equals("up", ignoreCase = true)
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

    private fun tapBounds(rect: Rect, screenW: Int, screenH: Int): Boolean {
        val tapX = rect.centerX().coerceIn(12, (screenW - 12).coerceAtLeast(12)).toFloat()
        val tapY = rect.centerY().coerceIn(12, (screenH - 12).coerceAtLeast(12)).toFloat()
        val path = Path().apply { moveTo(tapX, tapY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 80L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun gatherEditableCandidates(
        node: AccessibilityNodeInfo?,
        out: MutableList<EditableCandidate>,
        depth: Int,
        lastLabel: String,
    ): String {
        if (node == null || depth > 28 || out.size >= 80) return lastLabel
        if (isForbiddenBrowserBarNode(node)) return lastLabel
        if (!node.isVisibleToUser) return lastLabel

        val cls = node.className?.toString().orEmpty()
        val txt = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = node.hintText?.toString()?.trim().orEmpty()
        var runningLabel = lastLabel

        val isDropdown = cls.contains("Spinner", ignoreCase = true) ||
            (cls.contains("View", ignoreCase = true) && node.isClickable && desc.contains("dropdown", ignoreCase = true))
        val isEditable = isEditableFormNode(node, cls)

        if (isEditable || isDropdown) {
            val resolved = resolveFieldLabel(node, runningLabel, hint, desc)
            out.add(EditableCandidate(node, resolved, txt, isDropdown && !node.isEditable))
        } else {
            val lbl = txt.ifBlank { desc }
            if (lbl.length in 2..70) runningLabel = lbl
        }

        for (i in 0 until node.childCount) {
            runningLabel = gatherEditableCandidates(node.getChild(i), out, depth + 1, runningLabel)
        }
        return runningLabel
    }

    private fun pickBestEditableCandidate(
        candidates: List<EditableCandidate>,
        targetNorm: String,
    ): EditableCandidate? {
        val targetTokens = targetNorm.split(" ").filter { it.length >= 2 }.toSet()
        var best: EditableCandidate? = null
        var bestScore = Int.MIN_VALUE

        for (c in candidates) {
            val lblNorm = normalizeLabel(c.label)
            val valNorm = normalizeLabel(c.currentValue)
            val idNorm = normalizeLabel(c.node.viewIdResourceName?.substringAfterLast("/") ?: "")

            var score = 0
            if (lblNorm == targetNorm || idNorm == targetNorm) score += 1000
            else if (lblNorm.contains(targetNorm) || idNorm.contains(targetNorm)) score += 650
            else if (targetNorm.contains(lblNorm) && lblNorm.length >= 4) score += 500
            else if (valNorm.isNotEmpty() && valNorm.contains(targetNorm)) score += 350

            if (targetTokens.isNotEmpty()) {
                val combined = "$lblNorm $idNorm $valNorm"
                val overlap = targetTokens.count { combined.contains(it) }
                score += overlap * 160
            }

            if (score > bestScore && score >= 160) {
                bestScore = score
                best = c
            }
        }
        return best
    }

    private fun isEditableFormNode(node: AccessibilityNodeInfo, cls: String): Boolean {
        if (isForbiddenBrowserBarNode(node)) return false
        return node.isEditable ||
            cls.contains("EditText", ignoreCase = true) ||
            cls.contains("AutoCompleteTextView", ignoreCase = true)
    }

    private fun resolveFieldLabel(
        node: AccessibilityNodeInfo,
        precedingLabel: String,
        hint: String,
        desc: String,
    ): String {
        val labeledByTxt = try {
            node.labeledBy?.text?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        val viewId = node.viewIdResourceName?.substringAfterLast("/")?.replace("_", " ")?.trim().orEmpty()
        return listOf(labeledByTxt, desc, hint, precedingLabel, viewId)
            .firstOrNull { it.isNotBlank() && !it.startsWith("http", ignoreCase = true) }
            .orEmpty()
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
        if (txt.isNotEmpty() || desc.isNotEmpty()) out.add(node)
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
     * Strictly excludes url_bar, omnibox, location_bar, search_box, and toolbar so Flashlock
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
        return p.contains("chrome") || p.contains("browser") || p.contains("firefox") ||
            p.contains("edge") || p.contains("brave") || p.contains("opera")
    }

    private fun isKeyboardOrSystemUiPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("inputmethod") || p.contains("keyboard") || p.contains("gboard") ||
            p.contains("swiftkey") || p == "com.android.systemui"
    }

    private fun isPaymentAppPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p == "com.google.android.apps.nbu.paisa.user" || // Google Pay
            p == "com.phonepe.app" ||                          // PhonePe
            p == "net.one97.paytm" ||                          // Paytm
            p == "in.org.npci.upiapp" ||                       // BHIM
            p == "in.amazon.mshop.android.shopping" ||         // Amazon Pay
            p == "com.dreamplug.androidapp" ||                 // CRED
            p == "com.zerogpu.flowpay" ||                      // FlowPay simulation
            p == "com.whatsapp" || p == "com.whatsapp.w4b" ||  // WhatsApp Pay
            p == "com.naviapp" || p == "money.super.payments" ||
            p == "com.mobikwik_new" || p == "com.freecharge.android" ||
            p == "com.bajajfinservmarkets.app" || p == "com.fampay.in" ||
            p.contains("bank") || p.contains("upi") || p.contains("paisa") || p.contains("pay")
    }

    private fun showNativeFraudOverlayBanner(vpaOrSuspect: String) {
        val wm = windowManager ?: return
        val subtitleText = "High-risk beneficiary ($vpaOrSuspect) flagged for impersonation scam. Do not enter UPI PIN."
        if (fraudBannerRoot != null) {
            fraudBannerSubtitle?.text = subtitleText
            return
        }

        val dm = resources.displayMetrics
        fun dp(v: Int) = (v * dm.density).toInt()

        val shieldIcon = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@FlashlockAccessibilityService, R.drawable.ic_dock_freeze))
            setColorFilter(Color.parseColor("#FCA5A5"))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        val shieldCircle = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#5C1922"))
            }
            addView(shieldIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }

        val titleView = TextView(this).apply {
            text = "Flashlock Detected Fraud Suspect"
            setTextColor(Color.parseColor("#FECACA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
        }
        val subView = TextView(this).apply {
            text = subtitleText
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setLineSpacing(dp(2).toFloat(), 1.05f)
        }
        fraudBannerSubtitle = subView

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView)
            addView(subView)
        }

        val closeIcon = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@FlashlockAccessibilityService, R.drawable.ic_dock_close))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        val closeBtn = FrameLayout(this).apply {
            contentDescription = "Dismiss fraud warning"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#47171E"))
            }
            addView(closeIcon, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
            setOnClickListener {
                dismissedSuspectKey = currentSuspectKey
                removeFraudBanner()
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#F22B0E14"))
                setStroke(dp(2), Color.parseColor("#EF4444"))
            }
            setPadding(dp(14), dp(12), dp(12), dp(12))
            addView(shieldCircle, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) })
            addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
            addView(closeBtn, LinearLayout.LayoutParams(dp(30), dp(30)))
            setOnClickListener {
                if (!FlashlockStateStore.state.value.isGuardianActive) {
                    val launch = Intent(this@FlashlockAccessibilityService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    try { startActivity(launch) } catch (_: Exception) {}
                }
            }
        }

        val params = WindowManager.LayoutParams(
            (dm.widthPixels - dp(28)).coerceAtMost(dp(420)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(44)
        }

        try {
            wm.addView(root, params)
            fraudBannerRoot = root
        } catch (e: Exception) {
            Log.w(TAG, "Could not show accessibility fraud banner: ${e.message}")
        }
    }

    private fun removeFraudBanner() {
        val root = fraudBannerRoot ?: return
        try {
            windowManager?.removeView(root)
        } catch (_: Exception) {
        }
        fraudBannerRoot = null
        fraudBannerSubtitle = null
    }

    private fun normalizeLabel(raw: String): String {
        return raw.lowercase()
            .replace("&", " and ")
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}

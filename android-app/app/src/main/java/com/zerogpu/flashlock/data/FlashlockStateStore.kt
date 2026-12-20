package com.zerogpu.flashlock.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

data class DetectedTransaction(
    val utr: String,
    val amount: Double,
    val payee: String,
    val vpa: String,
    val timestamp: String,
    val bankName: String = "",
    val appSource: String = "",
    val status: String = "completed",
    val rawSnippet: String = "",
    val selectedForFreeze: Boolean = true,
    val userOverride: Boolean? = null,
    val votes: Int = 1,
)

data class ChatMessage(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class FlashlockUiState(
    val isGuardianActive: Boolean = false,
    val accessibilityConnected: Boolean = false,
    val notificationListenerConnected: Boolean = false,
    val mediaProjectionActive: Boolean = false,
    val liveVoiceConnected: Boolean = false,
    val liveStatus: String = "Idle",
    val isNetworkAvailable: Boolean = true,
    val networkStatusText: String = "",
    val fraudAlertBanner: String = "",
    val isMicMuted: Boolean = false,
    val userAudioLevel: Float = 0f,
    val aiAudioLevel: Float = 0f,
    val calmPrompt: String = "Take a deep breath.",
    val spokenTranscript: String = "",
    val aiTranscript: String = "",
    val chatMessages: List<ChatMessage> = emptyList(),
    val lastNotifSummary: String = "",
    val visibleScreenSummary: String = "",
    val activePackageName: String = "",
    val framesRead: Int = 0,
    val lastReadLatencyMs: Long = 0L,
    val transactions: List<DetectedTransaction> = emptyList(),
    val coercionClues: List<String> = emptyList(),
    val autofillArmed: Boolean = false,
    val autofillStatus: String = "",
    val lastDocketId: String = "",
    val isFrozenLocked: Boolean = false,
    val sessionId: String = "",
    val backendBaseUrl: String = "https://flashlock-backend.onrender.com",
    val targetPortalUrl: String = "https://dummy-cybercrime.web.app/?mode=form&autofill=1",
)

object PrivacyRedactor {
    private val otpRegex = Regex(
        """\b(otp|one[\s-]*time[\s-]*password|verification\s*code|passcode|mpin|upi\s*pin|pin|cvv)\s*[:=\-#]?\s*(\d{3,8})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val panRegex = Regex("""\b([A-Z]{5}\d{4}[A-Z])\b""")
    private val aadhaarRegex = Regex(
        """\b(aadhaar|aadhar|uidai|uid)\s*[:=\-#]?\s*(\d{4}[\s-]?\d{4}[\s-]?\d{4})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val card16Regex = Regex("""\b(\d{4})[\s-]?(\d{4})[\s-]?(\d{4})[\s-]?(\d{4})\b""")

    fun redact(text: String): String {
        if (text.isBlank()) return text
        var out = otpRegex.replace(text) { m -> "${m.groupValues[1]}: [REDACTED]" }
        out = panRegex.replace(out, "[REDACTED-PAN]")
        out = aadhaarRegex.replace(out) { m -> "${m.groupValues[1]}: [REDACTED-AADHAAR]" }
        out = card16Regex.replace(out) { m -> "XXXX-XXXX-XXXX-${m.groupValues[4]}" }
        return out
    }
}

object FlashlockStateStore {
    private val _state = MutableStateFlow(FlashlockUiState())
    val state: StateFlow<FlashlockUiState> = _state.asStateFlow()

    private val utrRegex = Regex("""\b(\d{12})\b""")
    private val spacedUtrRegex = Regex("""\b(\d{4})\s+(\d{4})\s+(\d{4})\b""")
    private val amountRegex = Regex(
        """(?:\u20B9|Rs\.?|INR)\s*([0-9][0-9,]*(?:\.\d{1,2})?)""",
        RegexOption.IGNORE_CASE,
    )
    private val vpaRegex = Regex("""\b([a-zA-Z0-9._-]{2,}@[a-zA-Z]{2,})\b""")
    private val timeRegex = Regex(
        """\b((?:[01]?\d|2[0-3]):[0-5]\d(?:\s?(?:AM|PM|IST))?|\d{1,2}\s*mins?\s*ago|Just now)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val benignRegex = Regex(
        """\b(metro|kmrc|swiggy|instamart|zomato|dairy|milk|chai|tea|auto|uber|ola|blinkit|zepto|grocery)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val bankRegex = Regex(
        """\b(HDFC|SBI|ICICI|Axis|Kotak|PNB|BOB|Yes Bank)(?:\s*Bank)?(?:\s*[^\w\s]*\s*\d{4})?""",
        RegexOption.IGNORE_CASE,
    )
    private val refundedRegex = Regex("""\b(refunded|refund\s+credited|reversed|reversal|credited\s+back)\b""", RegexOption.IGNORE_CASE)
    private val failedRegex = Regex("""\b(failed|declined|unsuccessful|payment\s+failed)\b""", RegexOption.IGNORE_CASE)
    private val pendingRegex = Regex("""\b(pending|processing|awaiting|in\s+progress)\b""", RegexOption.IGNORE_CASE)

    private val coercionRules: List<Pair<String, Regex>> = listOf(
        "digital_arrest" to Regex("""digital\s*arrest|arrest\s*warrant""", RegexOption.IGNORE_CASE),
        "cbi_impersonation" to Regex("""\bcbi\b|central\s*bureau""", RegexOption.IGNORE_CASE),
        "rbi_escrow_coercion" to Regex("""\brbi\b|escrow|verification\s*account|safe\s*account""", RegexOption.IGNORE_CASE),
        "police_threat" to Regex("""\bpolice\b|fir\b|custody""", RegexOption.IGNORE_CASE),
        "urgency_pressure" to Regex("""immediately|urgent|within\s*\d+\s*min""", RegexOption.IGNORE_CASE),
    )

    fun formatAmountPlain(amount: Double): String {
        val bd = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP)
        val stripped = bd.stripTrailingZeros()
        return if (stripped.scale() <= 0) {
            bd.setScale(0, RoundingMode.HALF_UP).toPlainString()
        } else {
            bd.toPlainString()
        }
    }

    fun formatInrExact(amount: Double): String {
        val bd = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP)
        val whole = bd.toBigInteger().toString()
        val frac = bd.toPlainString().substringAfter(".", "00")
        val grouped = if (whole.length > 3) {
            val last3 = whole.takeLast(3)
            var rest = whole.dropLast(3)
            val parts = mutableListOf<String>()
            while (rest.length > 2) {
                parts.add(0, rest.takeLast(2))
                rest = rest.dropLast(2)
            }
            if (rest.isNotEmpty()) parts.add(0, rest)
            parts.joinToString(",") + "," + last3
        } else {
            whole
        }
        return if (frac == "00") "INR $grouped" else "INR $grouped.$frac"
    }

    fun setGuardianActive(active: Boolean) {
        _state.update {
            it.copy(
                isGuardianActive = active,
                liveStatus = if (active) "Connecting..." else "Idle",
                userAudioLevel = if (active) it.userAudioLevel else 0f,
                aiAudioLevel = if (active) it.aiAudioLevel else 0f,
            )
        }
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _state.update { it.copy(accessibilityConnected = connected) }
    }

    fun setNotificationListenerConnected(connected: Boolean) {
        _state.update { it.copy(notificationListenerConnected = connected) }
    }

    fun setMediaProjectionActive(active: Boolean) {
        _state.update { it.copy(mediaProjectionActive = active) }
    }

    fun setLiveVoiceConnected(connected: Boolean, status: String = if (connected) "Listening" else "Disconnected") {
        _state.update { it.copy(liveVoiceConnected = connected, liveStatus = status) }
    }

    fun setLiveStatus(status: String) {
        _state.update { it.copy(liveStatus = status) }
    }

    fun setNetworkState(available: Boolean, statusText: String = "") {
        _state.update {
            it.copy(
                isNetworkAvailable = available,
                networkStatusText = statusText,
            )
        }
    }

    fun setFraudAlertBanner(alert: String) {
        _state.update { it.copy(fraudAlertBanner = alert.take(220)) }
    }

    fun setMicMuted(muted: Boolean) {
        _state.update {
            it.copy(
                isMicMuted = muted,
                userAudioLevel = if (muted) 0f else it.userAudioLevel,
            )
        }
    }

    fun setAudioLevels(userLevel: Float? = null, aiLevel: Float? = null) {
        _state.update { cur ->
            cur.copy(
                userAudioLevel = userLevel?.coerceIn(0f, 1f) ?: cur.userAudioLevel,
                aiAudioLevel = aiLevel?.coerceIn(0f, 1f) ?: cur.aiAudioLevel,
            )
        }
    }

    fun setUserTranscript(text: String) {
        val clean = PrivacyRedactor.redact(text.trim())
        if (clean.isEmpty()) return
        val newClues = detectClues(clean)
        _state.update { cur ->
            val combined = if (cur.spokenTranscript.isBlank()) {
                clean
            } else if (cur.spokenTranscript.endsWith(clean)) {
                cur.spokenTranscript
            } else {
                (cur.spokenTranscript + " " + clean).takeLast(1600)
            }
            val updatedChat = appendOrMergeChat(cur.chatMessages, isUser = true, chunk = clean, reset = false)
            cur.copy(
                spokenTranscript = combined,
                chatMessages = updatedChat,
                coercionClues = (cur.coercionClues + newClues).distinct(),
            )
        }
    }

    fun addUserTextMessage(text: String) {
        val clean = PrivacyRedactor.redact(text.trim())
        if (clean.isEmpty()) return
        val newClues = detectClues(clean)
        _state.update { cur ->
            val msg = ChatMessage(id = System.nanoTime(), isUser = true, text = clean)
            cur.copy(
                spokenTranscript = (if (cur.spokenTranscript.isBlank()) clean else "${cur.spokenTranscript} $clean").takeLast(1600),
                chatMessages = (cur.chatMessages + msg).takeLast(40),
                coercionClues = (cur.coercionClues + newClues).distinct(),
            )
        }
    }

    fun appendAiTranscript(chunk: String, reset: Boolean = false) {
        if (chunk.isEmpty() && !reset) return
        _state.update { cur ->
            val base = if (reset) "" else cur.aiTranscript
            val next = (base + chunk).trimStart().takeLast(600)
            val updatedChat = appendOrMergeChat(cur.chatMessages, isUser = false, chunk = chunk, reset = reset)
            cur.copy(aiTranscript = next, chatMessages = updatedChat)
        }
    }

    private fun appendOrMergeChat(
        list: List<ChatMessage>,
        isUser: Boolean,
        chunk: String,
        reset: Boolean,
    ): List<ChatMessage> {
        val clean = chunk.trimStart()
        if (clean.isEmpty()) return list
        val last = list.lastOrNull()
        return if (!reset && last != null && last.isUser == isUser && (System.currentTimeMillis() - last.timestampMs) < 12_000L) {
            val sep = if (isUser && last.text.isNotEmpty() && !last.text.endsWith(" ")) " " else ""
            list.dropLast(1) + last.copy(text = (last.text + sep + chunk).trimStart().takeLast(900), timestampMs = System.currentTimeMillis())
        } else {
            (list + ChatMessage(id = System.nanoTime(), isUser = isUser, text = clean)).takeLast(40)
        }
    }

    fun setLastNotifSummary(summary: String) {
        _state.update { it.copy(lastNotifSummary = PrivacyRedactor.redact(summary).take(280)) }
    }

    fun updateVisibleScreenSummary(packageName: String, summary: String) {
        _state.update {
            it.copy(
                activePackageName = packageName,
                visibleScreenSummary = PrivacyRedactor.redact(summary).take(1100),
            )
        }
    }

    fun incrementFramesRead(latencyMs: Long = 0L) {
        _state.update {
            it.copy(
                framesRead = it.framesRead + 1,
                lastReadLatencyMs = if (latencyMs > 0L) latencyMs else it.lastReadLatencyMs,
            )
        }
    }

    fun setFrozenLocked(locked: Boolean) {
        _state.update { it.copy(isFrozenLocked = locked) }
    }

    fun setAutofillArmed(armed: Boolean, status: String = "") {
        _state.update { it.copy(autofillArmed = armed, autofillStatus = status) }
    }

    fun setLastDocketId(docketId: String) {
        if (docketId.isBlank()) return
        _state.update { it.copy(lastDocketId = docketId) }
    }

    fun setSessionId(sid: String) {
        _state.update { it.copy(sessionId = sid) }
    }

    fun updateEndpoints(backendUrl: String, portalUrl: String) {
        _state.update {
            it.copy(
                backendBaseUrl = backendUrl.trim().trimEnd('/').ifBlank { "https://flashlock-backend.onrender.com" },
                targetPortalUrl = portalUrl.trim().ifBlank { "https://dummy-cybercrime.web.app/?mode=form&autofill=1" },
            )
        }
    }

    fun toggleTransactionSelection(utr: String) {
        _state.update { cur ->
            cur.copy(
                transactions = cur.transactions.map { tx ->
                    if (tx.utr == utr) {
                        val nextSel = !tx.selectedForFreeze
                        tx.copy(selectedForFreeze = nextSel, userOverride = nextSel)
                    } else {
                        tx
                    }
                },
            )
        }
    }

    fun applyServerSyncedTransactions(synced: List<DetectedTransaction>) {
        if (synced.isEmpty()) return
        _state.update { cur ->
            cur.copy(transactions = synced)
        }
    }

    fun resetCase() {
        _state.update { cur ->
            cur.copy(
                spokenTranscript = "",
                aiTranscript = "",
                chatMessages = emptyList(),
                lastNotifSummary = "",
                visibleScreenSummary = "",
                framesRead = 0,
                lastReadLatencyMs = 0L,
                transactions = emptyList(),
                coercionClues = emptyList(),
                autofillArmed = false,
                autofillStatus = "",
                lastDocketId = "",
                isFrozenLocked = false,
                sessionId = "",
            )
        }
    }

    fun ingestScreenChunks(packageName: String, chunks: List<String>, elapsedMs: Long) {
        val cleaned = chunks.map { PrivacyRedactor.redact(it.trim()) }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty() || _state.value.isFrozenLocked) return

        val windows = mutableListOf<String>()
        for (i in cleaned.indices) {
            val end = minOf(cleaned.size, i + 5)
            windows.add(cleaned.subList(i, end).joinToString(" | "))
        }
        if (cleaned.size in 4..45) {
            windows.add(cleaned.joinToString(" | "))
        }

        val fullJoined = cleaned.joinToString(" | ")
        val discovered = LinkedHashMap<String, DetectedTransaction>()

        for (win in windows) {
            val normalizedWin = spacedUtrRegex.replace(win) { m ->
                "${m.groupValues[1]}${m.groupValues[2]}${m.groupValues[3]}"
            }
            val utrs = utrRegex.findAll(normalizedWin).map { it.groupValues[1] }.distinct().toList()
            if (utrs.isEmpty()) continue

            val amountMatch = amountRegex.find(normalizedWin)
                ?: if (cleaned.size in 4..45) amountRegex.find(fullJoined) else null
            val parsedAmount = amountMatch?.groupValues?.getOrNull(1)
                ?.replace(",", "")
                ?.toDoubleOrNull()
                ?.let { BigDecimal.valueOf(it).setScale(2, RoundingMode.HALF_UP).toDouble() }
                ?: 0.0

            val vpa = vpaRegex.find(normalizedWin)?.groupValues?.getOrNull(1)
                ?: (if (cleaned.size in 4..45) vpaRegex.find(fullJoined)?.groupValues?.getOrNull(1) else null)
                ?: ""

            val timeStr = timeRegex.find(normalizedWin)?.groupValues?.getOrNull(1)
                ?: (if (cleaned.size in 4..45) timeRegex.find(fullJoined)?.groupValues?.getOrNull(1) else null)
                ?: ""

            val bankStr = bankRegex.find(normalizedWin)?.value
                ?: (if (cleaned.size in 4..45) bankRegex.find(fullJoined)?.value else null)
                ?: ""

            val txStatus = detectStatus(normalizedWin)
            val payeeCandidate = guessPayeeName(normalizedWin, vpa)

            for (utr in utrs) {
                if (!isPlausibleNpciUtr(utr)) continue
                val existing = discovered[utr]
                val bestAmount = if (parsedAmount > 0.0) parsedAmount else (existing?.amount ?: 0.0)
                val bestVpa = vpa.ifBlank { existing?.vpa ?: "" }
                val bestPayee = payeeCandidate.ifBlank { existing?.payee ?: bestVpa }
                val combinedCheck = "$bestPayee $bestVpa $normalizedWin"
                val nonActionable = txStatus in setOf("failed", "pending", "refunded")
                val isBenign = nonActionable || benignRegex.containsMatchIn(combinedCheck) || (bestAmount > 0.0 && bestAmount < 500.0)

                if (existing == null || (existing.amount == 0.0 && bestAmount > 0.0) || (existing.vpa.isBlank() && bestVpa.isNotBlank())) {
                    discovered[utr] = DetectedTransaction(
                        utr = utr,
                        amount = bestAmount,
                        payee = bestPayee.ifBlank { bestVpa.ifBlank { "UPI Beneficiary" } },
                        vpa = bestVpa,
                        timestamp = timeStr.ifBlank { existing?.timestamp ?: "Just now" },
                        bankName = bankStr.ifBlank { existing?.bankName ?: "" },
                        appSource = packageName,
                        status = txStatus,
                        rawSnippet = normalizedWin.take(220),
                        selectedForFreeze = !isBenign,
                    )
                }
            }
        }

        val detectedClues = detectClues(fullJoined)
        if (discovered.isEmpty() && detectedClues.isEmpty()) return

        _state.update { cur ->
            if (cur.isFrozenLocked) return@update cur
            val merged = LinkedHashMap<String, DetectedTransaction>()
            for (old in cur.transactions) merged[old.utr] = old
            for ((utr, fresh) in discovered) {
                val prev = merged[utr]
                if (prev == null) {
                    merged[utr] = fresh
                } else {
                    val amt = if (fresh.amount > 0.0) fresh.amount else prev.amount
                    val vpa = fresh.vpa.ifBlank { prev.vpa }
                    val payee = if (prev.payee.isNotBlank() && prev.payee != "UPI Beneficiary" && prev.payee != prev.vpa) {
                        prev.payee
                    } else {
                        fresh.payee.ifBlank { prev.payee }
                    }
                    val status = if (fresh.status != "completed") fresh.status else prev.status
                    val nonActionable = status in setOf("failed", "pending", "refunded")
                    val benign = nonActionable || benignRegex.containsMatchIn("$payee $vpa ${fresh.rawSnippet}") || (amt > 0.0 && amt < 500.0)
                    val selected = when (prev.userOverride) {
                        true -> true
                        false -> false
                        null -> !benign
                    }
                    merged[utr] = prev.copy(
                        amount = amt,
                        payee = payee,
                        vpa = vpa,
                        status = status,
                        timestamp = prev.timestamp.ifBlank { fresh.timestamp },
                        bankName = prev.bankName.ifBlank { fresh.bankName },
                        votes = prev.votes + 1,
                        selectedForFreeze = selected,
                    )
                }
            }
            cur.copy(
                transactions = merged.values.toList(),
                coercionClues = (cur.coercionClues + detectedClues).distinct(),
                lastReadLatencyMs = elapsedMs,
            )
        }
    }

    fun mergeBackendTransactions(remoteList: List<DetectedTransaction>, remoteClues: List<String> = emptyList()) {
        if (remoteList.isEmpty() && remoteClues.isEmpty()) return
        _state.update { cur ->
            if (cur.isFrozenLocked) return@update cur
            val merged = LinkedHashMap<String, DetectedTransaction>()
            for (old in cur.transactions) merged[old.utr] = old
            for (rem in remoteList) {
                if (rem.utr.length != 12) continue
                val prev = merged[rem.utr]
                val amt = if (rem.amount > 0.0) rem.amount else (prev?.amount ?: 0.0)
                val vpa = rem.vpa.ifBlank { prev?.vpa ?: "" }
                val payee = rem.payee.ifBlank { prev?.payee ?: vpa.ifBlank { "UPI Beneficiary" } }
                val status = rem.status.ifBlank { prev?.status ?: "completed" }
                val override = rem.userOverride ?: prev?.userOverride
                val nonActionable = status in setOf("failed", "pending", "refunded")
                val benign = nonActionable || benignRegex.containsMatchIn("$payee $vpa ${rem.rawSnippet}") || (amt > 0.0 && amt < 500.0)
                val selected = when (override) {
                    true -> true
                    false -> false
                    null -> rem.selectedForFreeze && !benign
                }
                merged[rem.utr] = DetectedTransaction(
                    utr = rem.utr,
                    amount = amt,
                    payee = payee,
                    vpa = vpa,
                    timestamp = rem.timestamp.ifBlank { prev?.timestamp ?: "Just now" },
                    bankName = rem.bankName.ifBlank { prev?.bankName ?: "" },
                    appSource = rem.appSource.ifBlank { prev?.appSource ?: "vision" },
                    status = status,
                    rawSnippet = rem.rawSnippet.ifBlank { prev?.rawSnippet ?: "" },
                    selectedForFreeze = selected,
                    userOverride = override,
                    votes = maxOf(rem.votes, (prev?.votes ?: 0) + 1),
                )
            }
            cur.copy(
                transactions = merged.values.toList(),
                coercionClues = (cur.coercionClues + remoteClues).distinct(),
            )
        }
    }

    fun getSelectedFraudTransactions(): List<DetectedTransaction> {
        return _state.value.transactions.filter { it.selectedForFreeze }
    }

    fun buildUtrCsv(): String {
        return getSelectedFraudTransactions().joinToString(", ") { it.utr }
    }

    fun buildTotalDisputedAmount(): Double {
        var total = BigDecimal.ZERO
        for (tx in getSelectedFraudTransactions()) {
            total = total.add(BigDecimal.valueOf(tx.amount))
        }
        return total.setScale(2, RoundingMode.HALF_UP).toDouble()
    }

    fun buildPrimaryVpa(): String {
        val selected = getSelectedFraudTransactions()
        return selected.firstOrNull { it.vpa.isNotBlank() }?.vpa
            ?: selected.firstOrNull()?.payee
            ?: ""
    }

    /**
     * Builds complaint text strictly from REAL captured transactions (NEVER fabricates hardcoded demo data!).
     */
    fun buildFormalComplaint(): String {
        val st = _state.value
        val selected = st.transactions.filter { it.selectedForFreeze }
        if (selected.isEmpty()) return ""
        val total = buildTotalDisputedAmount()
        val txDetails = selected.joinToString("; ") { tx ->
            val who = if (tx.vpa.isNotBlank()) "${tx.payee} (${tx.vpa})" else tx.payee
            "UTR ${tx.utr} - ${formatInrExact(tx.amount)} to $who"
        }
        val clues = st.coercionClues.joinToString(", ").ifBlank { "impersonation and urgency coercion" }
        return (
            "Urgent Golden-Hour UPI Financial Fraud Report (1930 Protocol): " +
            "Complainant was coerced ($clues) into transferring a total of ${formatInrExact(total)} across " +
            "${selected.size} unauthorized/deceptive UPI transaction(s): $txDetails. " +
            "Benign, failed, pending, refunded, and user-excluded transactions were omitted. " +
            "Request immediate Layer-1 debit freeze/lien on beneficiary accounts under RBI Circular " +
            "DBR.No.Leg.BC.78 and FIR under BNS Sec 319(2), BNS Sec 318(4), and IT Act Sec 66D."
        ).take(1450)
    }

    private fun detectStatus(text: String): String {
        return when {
            refundedRegex.containsMatchIn(text) -> "refunded"
            failedRegex.containsMatchIn(text) -> "failed"
            pendingRegex.containsMatchIn(text) -> "pending"
            else -> "completed"
        }
    }

    private fun isPlausibleNpciUtr(utr: String): Boolean {
        if (utr.length != 12 || !utr.all { it.isDigit() }) return false
        val julian = utr.substring(1, 4).toIntOrNull() ?: return false
        return julian in 1..366
    }

    private fun guessPayeeName(windowText: String, vpa: String): String {
        val parts = windowText.split("|").map { it.trim() }
        for (p in parts) {
            if (p.length !in 3..44) continue
            if (p.contains("@")) continue
            if (utrRegex.containsMatchIn(p)) continue
            if (amountRegex.containsMatchIn(p)) continue
            if (p.any { it.isLetter() } && !p.startsWith("UTR", ignoreCase = true) && !p.startsWith("UPI", ignoreCase = true)) {
                val cleaned = p.replace(Regex("""^(Paid to|To|Sent to)\s+""", RegexOption.IGNORE_CASE), "").trim()
                if (cleaned.length >= 3) return cleaned
            }
        }
        return vpa
    }

    private fun detectClues(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        return coercionRules.mapNotNull { (name, rx) ->
            if (rx.containsMatchIn(text)) name else null
        }
    }
}

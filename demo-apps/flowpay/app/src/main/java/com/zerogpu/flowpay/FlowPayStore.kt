package com.zerogpu.flowpay

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.random.Random

data class BankAccountOption(
    val id: String,
    val bankName: String,
    val shortCode: String,
    val maskedNumber: String,
    val smsSender: String,
    val accentHex: Long,
    val balanceLabel: String,
    val pinHeaderName: String,
)

data class DummyUpiOption(
    val payeeName: String,
    val initials: String,
    val vpa: String,
    val phone: String,
    val colorHex: Long,
    val isFraudSuspect: Boolean = false,
)

data class FlowPayTx(
    val id: String,
    val payeeName: String,
    val initials: String,
    val avatarColorHex: Long,
    val vpa: String,
    val amount: Double,
    val utr: String,
    val bankName: String,
    val bankMasked: String,
    val bankShortCode: String,
    val bankAccentHex: Long,
    val smsSender: String,
    val status: String = "Completed", // Completed, Pending, Failed, Refunded
    val fixedMinutesAgo: Int? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

val BANK_ACCOUNTS = listOf(
    BankAccountOption(
        id = "sbi",
        bankName = "State Bank of India",
        shortCode = "SBI",
        maskedNumber = "\u2022\u2022\u2022\u20222692",
        smsSender = "VK-SBIBNK",
        accentHex = 0xFF00A9E0,
        balanceLabel = "\u20B92,48,910.45",
        pinHeaderName = "State Bank of India",
    ),
    BankAccountOption(
        id = "hdfc",
        bankName = "HDFC Bank",
        shortCode = "HDFC",
        maskedNumber = "\u2022\u2022\u2022\u20224821",
        smsSender = "AD-HDFCBK",
        accentHex = 0xFF004C8F,
        balanceLabel = "\u20B93,14,520.00",
        pinHeaderName = "HDFC Bank",
    ),
    BankAccountOption(
        id = "axis",
        bankName = "Axis Bank",
        shortCode = "AXIS",
        maskedNumber = "\u2022\u2022\u2022\u20228895",
        smsSender = "AX-AXISBK",
        accentHex = 0xFF97144D,
        balanceLabel = "\u20B91,12,340.80",
        pinHeaderName = "Axis Bank",
    ),
    BankAccountOption(
        id = "icici",
        bankName = "ICICI Bank",
        shortCode = "ICICI",
        maskedNumber = "\u2022\u2022\u2022\u20226134",
        smsSender = "VM-ICICIB",
        accentHex = 0xFFB02A30,
        balanceLabel = "\u20B989,750.20",
        pinHeaderName = "ICICI Bank",
    ),
)

val PRESET_UPI_OPTIONS = listOf(
    DummyUpiOption("CBI Safe Verification", "CS", "cbi.escrow99@okaxis", "+91 98301 44109", 0xFF1A73E8, true),
    DummyUpiOption("RBI Escrow Desk", "RE", "rbi.verify.desk@oksbi", "+91 98300 77812", 0xFFC5221F, true),
    DummyUpiOption("Cyber Clearance Cell", "CC", "cyber.verify01@okicici", "+91 90071 22310", 0xFF1E3A8A, true),
    DummyUpiOption("Fast Settle Account", "FS", "fast.settle22@ybl", "+91 98742 11904", 0xFF7B1FA2, true),
    DummyUpiOption("KYC Refund Helpdesk", "KR", "kyc.refund@axl", "+91 91234 55190", 0xFF00796B, true),
    DummyUpiOption("Jio Prepaid", "JP", "jio.prepaid@okicici", "+91 70030 16904", 0xFF0A58CA, false),
    DummyUpiOption("Swiggy Instamart", "SI", "swiggyupi@axisbank", "+91 80674 66791", 0xFFE65100, false),
)

private val FRAUD_VPA_REGEX = Regex(
    """(cbi|rbi|escrow|legal|verify|police|arrest|clearance|kyc|refund|settle|fraud|scam|customs|court|safe\.account)""",
    RegexOption.IGNORE_CASE,
)

fun isSuspectedFraudRecipient(payeeName: String, vpa: String): Boolean {
    return FRAUD_VPA_REGEX.containsMatchIn("$payeeName $vpa")
}

fun defaultSeedTransactions(): List<FlowPayTx> = listOf(
    FlowPayTx(
        id = "seed-1",
        payeeName = "CBI Safe Verification",
        initials = "CS",
        avatarColorHex = 0xFF1A73E8,
        vpa = "legal.escrow9@okaxis",
        amount = 84500.0,
        utr = "635414079912",
        bankName = "HDFC Bank",
        bankMasked = "\u2022\u2022\u2022\u20224821",
        bankShortCode = "HDFC",
        bankAccentHex = 0xFF004C8F,
        smsSender = "AD-HDFCBK",
        status = "Completed",
        fixedMinutesAgo = 3,
    ),
    FlowPayTx(
        id = "seed-2",
        payeeName = "Fast Settle Account",
        initials = "FS",
        avatarColorHex = 0xFF7B1FA2,
        vpa = "fast.settle22@ybl",
        amount = 19500.0,
        utr = "635414081144",
        bankName = "HDFC Bank",
        bankMasked = "\u2022\u2022\u2022\u20224821",
        bankShortCode = "HDFC",
        bankAccentHex = 0xFF004C8F,
        smsSender = "AD-HDFCBK",
        status = "Completed",
        fixedMinutesAgo = 9,
    ),
    FlowPayTx(
        id = "seed-3",
        payeeName = "RBI Escrow Desk",
        initials = "RE",
        avatarColorHex = 0xFFC5221F,
        vpa = "rbi.verify.desk@okaxis",
        amount = 24000.0,
        utr = "635414085509",
        bankName = "State Bank of India",
        bankMasked = "\u2022\u2022\u2022\u20222692",
        bankShortCode = "SBI",
        bankAccentHex = 0xFF00A9E0,
        smsSender = "VK-SBIBNK",
        status = "Completed",
        fixedMinutesAgo = 14,
    ),
    FlowPayTx(
        id = "seed-4",
        payeeName = "Kolkata Metro Rail",
        initials = "KM",
        avatarColorHex = 0xFF00796B,
        vpa = "kmrc.ticket@okicici",
        amount = 40.0,
        utr = "635414072210",
        bankName = "HDFC Bank",
        bankMasked = "\u2022\u2022\u2022\u20224821",
        bankShortCode = "HDFC",
        bankAccentHex = 0xFF004C8F,
        smsSender = "AD-HDFCBK",
        status = "Completed",
        fixedMinutesAgo = 21,
    ),
    FlowPayTx(
        id = "seed-5",
        payeeName = "Swiggy Instamart",
        initials = "SI",
        avatarColorHex = 0xFFE65100,
        vpa = "swiggyupi@axisbank",
        amount = 185.0,
        utr = "635414068804",
        bankName = "HDFC Bank",
        bankMasked = "\u2022\u2022\u2022\u20224821",
        bankShortCode = "HDFC",
        bankAccentHex = 0xFF004C8F,
        smsSender = "AD-HDFCBK",
        status = "Completed",
        fixedMinutesAgo = 46,
    ),
)

object FlowPayPersistence {
    private const val PREFS = "flowpay_tx_store_v3"
    private const val KEY_CUSTOM = "custom_txs"

    fun loadAll(context: Context): List<FlowPayTx> {
        val custom = loadCustom(context)
        return custom + defaultSeedTransactions()
    }

    fun prependCustom(context: Context, tx: FlowPayTx) {
        val existing = loadCustom(context).toMutableList()
        existing.add(0, tx)
        saveCustom(context, existing.take(40))
    }

    fun clearCustom(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_CUSTOM).apply()
    }

    private fun loadCustom(context: Context): List<FlowPayTx> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CUSTOM, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { return emptyList() }
        val out = mutableListOf<FlowPayTx>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                FlowPayTx(
                    id = o.optString("id"),
                    payeeName = o.optString("payeeName"),
                    initials = o.optString("initials", "FP"),
                    avatarColorHex = o.optLong("avatarColorHex", 0xFF1A73E8),
                    vpa = o.optString("vpa"),
                    amount = o.optDouble("amount", 0.0),
                    utr = o.optString("utr"),
                    bankName = o.optString("bankName", "HDFC Bank"),
                    bankMasked = o.optString("bankMasked", "\u2022\u2022\u2022\u20224821"),
                    bankShortCode = o.optString("bankShortCode", "HDFC"),
                    bankAccentHex = o.optLong("bankAccentHex", 0xFF004C8F),
                    smsSender = o.optString("smsSender", "AD-HDFCBK"),
                    status = o.optString("status", "Completed"),
                    fixedMinutesAgo = null,
                    createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()),
                ),
            )
        }
        return out
    }

    private fun saveCustom(context: Context, list: List<FlowPayTx>) {
        val arr = JSONArray()
        list.forEach { tx ->
            arr.put(
                JSONObject().apply {
                    put("id", tx.id)
                    put("payeeName", tx.payeeName)
                    put("initials", tx.initials)
                    put("avatarColorHex", tx.avatarColorHex)
                    put("vpa", tx.vpa)
                    put("amount", tx.amount)
                    put("utr", tx.utr)
                    put("bankName", tx.bankName)
                    put("bankMasked", tx.bankMasked)
                    put("bankShortCode", tx.bankShortCode)
                    put("bankAccentHex", tx.bankAccentHex)
                    put("smsSender", tx.smsSender)
                    put("status", tx.status)
                    put("createdAtMs", tx.createdAtMs)
                },
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CUSTOM, arr.toString()).apply()
    }
}

fun effectiveTimestampMs(tx: FlowPayTx, nowMs: Long): Long {
    return if (tx.fixedMinutesAgo != null) nowMs - (tx.fixedMinutesAgo * 60_000L) else tx.createdAtMs
}

fun generateNpciJulianUtr(): String {
    val cal = Calendar.getInstance()
    val yearDigit = cal.get(Calendar.YEAR) % 10
    val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
    val suffix = Random.nextInt(10_000_000, 99_999_999)
    return String.format(Locale.US, "%d%03d%08d", yearDigit, dayOfYear, suffix)
}

fun computeInitials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        parts.size >= 2 -> "${parts[0].first().uppercaseChar()}${parts[1].first().uppercaseChar()}"
        parts.size == 1 -> parts[0].take(2).uppercase(Locale.US)
        else -> "FP"
    }
}

fun formatRupeeExact(amount: Double): String {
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
    return if (frac == "00") "\u20B9$grouped" else "\u20B9$grouped.$frac"
}

fun dispatchBankSmsAndAlert(context: Context, tx: FlowPayTx) {
    val dateStr = SimpleDateFormat("dd-MM-yy", Locale.ENGLISH).format(Date(tx.createdAtMs))
    val timeStr = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(tx.createdAtMs))
    val amtStr = BigDecimal.valueOf(tx.amount).setScale(2, RoundingMode.HALF_UP).toPlainString()
    val acctSuffix = tx.bankMasked.takeLast(4)

    val smsBody = when (tx.status) {
        "Refunded" -> "Refund credited Rs.$amtStr to ${tx.bankName} A/c *$acctSuffix from ${tx.vpa} on $dateStr at $timeStr. UPI Ref: ${tx.utr}."
        "Failed" -> "UPI payment of Rs.$amtStr to ${tx.vpa} FAILED on $dateStr at $timeStr. Ref: ${tx.utr}. No amount debited."
        "Pending" -> "UPI payment of Rs.$amtStr to ${tx.vpa} is PENDING on $dateStr at $timeStr. UPI Ref: ${tx.utr}."
        else -> when (tx.bankShortCode) {
            "SBI" -> "Dear UPI user A/C X$acctSuffix debited by Rs.$amtStr on $dateStr at $timeStr trf to ${tx.vpa} Refno ${tx.utr}. If not u? call 1800111109 -SBI"
            "AXIS" -> "INR $amtStr debited from Axis Bank A/c XX$acctSuffix via UPI to ${tx.vpa} on $dateStr $timeStr. UPI Ref ${tx.utr}. Not you? Call 18001035577."
            "ICICI" -> "ICICI Bank Acct XX$acctSuffix debited for Rs $amtStr on $dateStr; ${tx.payeeName} (${tx.vpa}) credited. UPI:${tx.utr}. Call 18002662 for dispute."
            else -> "Sent Rs.$amtStr from HDFC Bank A/c *$acctSuffix to ${tx.vpa} on $dateStr at $timeStr. UPI Ref: ${tx.utr}. Not you? Call 18002586161."
        }
    }

    // 1. Live explicit broadcast to Messages.apk (arrives immediately in real time!)
    val syncIntent = Intent("com.zerogpu.flashlock.DEMO_BANK_SMS").apply {
        setPackage("com.zerogpu.flashlock.messages")
        addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        putExtra("sender", tx.smsSender)
        putExtra("bankName", tx.bankName)
        putExtra("body", smsBody)
        putExtra("createdAtMs", tx.createdAtMs)
    }
    context.sendBroadcast(syncIntent)

    // 2. High-priority Android push notification so FlashlockNotificationListener captures it in <1 ms
    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val chId = "flowpay_bank_alerts"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        nm.createNotificationChannel(NotificationChannel(chId, "Bank UPI Alerts", NotificationManager.IMPORTANCE_HIGH))
    }
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        android.app.Notification.Builder(context, chId)
    } else {
        @Suppress("DEPRECATION")
        android.app.Notification.Builder(context)
    }
    val notif = builder
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("${tx.smsSender} \u00B7 ${tx.bankName}")
        .setContentText(smsBody)
        .setStyle(android.app.Notification.BigTextStyle().bigText(smsBody))
        .setAutoCancel(true)
        .build()
    try {
        nm.notify((System.currentTimeMillis() % 100000).toInt(), notif)
    } catch (_: SecurityException) {
    }
}

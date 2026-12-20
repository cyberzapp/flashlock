package com.zerogpu.flashlock.messages

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val BgWhite = Color(0xFFFFFFFF)
private val SearchBg = Color(0xFFF1F4F9)
private val BubbleBg = Color(0xFFE9EEF6)
private val GoogleBlue = Color(0xFF1A73E8)
private val SoftBlue = Color(0xFFE8F0FE)
private val HdfcBlue = Color(0xFF004C8F)
private val SbiCyan = Color(0xFF0088CE)
private val AxisBurgundy = Color(0xFF97144D)
private val IciciRed = Color(0xFFB02A30)
private val Ink = Color(0xFF1F1F1F)
private val Muted = Color(0xFF5F6368)
private val DividerColor = Color(0xFFE0E3EB)

data class BankSmsItem(
    val body: String,
    val timestampMs: Long,
    val minutesAgoOverride: Int? = null,
    val isNew: Boolean = false,
)

data class BankThread(
    val senderId: String,
    val verifiedSubtitle: String,
    val shortCode: String,
    val avatarColor: Color,
    val messages: List<BankSmsItem>,
)

class MainActivity : ComponentActivity() {
    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = GoogleBlue,
                    background = BgWhite,
                    surface = BgWhite,
                    onBackground = Ink,
                    onSurface = Ink,
                ),
            ) {
                MessagesApp()
            }
        }
    }
}

@Composable
private fun MessagesApp() {
    val context = LocalContext.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var activeSenderId by remember { mutableStateOf<String?>(null) }
    val storeRevision by DemoSmsStore.revision.collectAsState()
    var pollTick by remember { mutableLongStateOf(0L) }

    // Refresh relative timestamps and immediately pick up any FlowPay broadcasts
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000L)
            nowMs = System.currentTimeMillis()
            pollTick++
        }
    }

    val threads = remember(nowMs, storeRevision, pollTick) {
        buildSyncedThreads(context, nowMs)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgWhite)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        val activeThread = threads.firstOrNull { it.senderId == activeSenderId }
        if (activeThread == null) {
            GoogleMessagesInboxScreen(
                threads = threads,
                nowMs = nowMs,
                onOpenThread = { activeSenderId = it.senderId },
                onFireDemoPush = { fireLiveDemoBankAlert(context, nowMs) },
                onResetCustom = { DemoSmsStore.clearCustomSms(context) },
            )
        } else {
            ThreadDetailScreen(
                thread = activeThread,
                nowMs = nowMs,
                onBack = { activeSenderId = null },
            )
        }
    }
}

@Composable
private fun GoogleMessagesInboxScreen(
    threads: List<BankThread>,
    nowMs: Long,
    onOpenThread: (BankThread) -> Unit,
    onFireDemoPush: () -> Unit,
    onResetCustom: () -> Unit,
) {
    var filter by remember { mutableStateOf("All") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        // Authentic Google Messages Material 3 Search Bar + Avatar
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = SearchBg,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp))
                Text(
                    "Messages",
                    color = Ink,
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onFireDemoPush, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.NotificationsActive, contentDescription = "Simulate Bank Alert", tint = GoogleBlue, modifier = Modifier.size(20.dp))
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(GoogleBlue),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("SC", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All", "Transactions", "Banks").forEach { tab ->
                    FilterChip(
                        selected = filter == tab,
                        onClick = { filter = tab },
                        label = { Text(tab, fontSize = 12.5.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = SoftBlue,
                            selectedLabelColor = GoogleBlue,
                        ),
                    )
                }
            }
            IconButton(onClick = onResetCustom, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Reset custom SMS", tint = Muted, modifier = Modifier.size(18.dp))
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(threads, key = { it.senderId }) { thread ->
                val latest = thread.messages.lastOrNull()
                val latestMins = latest?.let {
                    it.minutesAgoOverride?.toLong() ?: ((nowMs - it.timestampMs) / 60_000L).coerceAtLeast(0L)
                } ?: 0L
                val timeLabel = if (latestMins == 0L) "Just now" else "${latestMins}m"
                val hasFresh = latest?.isNew == true

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onOpenThread(thread) }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(thread.avatarColor),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(thread.shortCode, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                thread.senderId,
                                color = Ink,
                                fontWeight = if (hasFresh) FontWeight.ExtraBold else FontWeight.SemiBold,
                                fontSize = 15.5.sp,
                            )
                            Icon(Icons.Rounded.Verified, contentDescription = "Verified", tint = GoogleBlue, modifier = Modifier.size(16.dp))
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = latest?.body.orEmpty(),
                            color = if (hasFresh) Ink else Muted,
                            fontWeight = if (hasFresh) FontWeight.Medium else FontWeight.Normal,
                            fontSize = 13.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            timeLabel,
                            color = if (hasFresh) GoogleBlue else Muted,
                            fontWeight = if (hasFresh) FontWeight.Bold else FontWeight.Medium,
                            fontSize = 12.sp,
                        )
                        if (hasFresh) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(GoogleBlue),
                            )
                        }
                    }
                }
                HorizontalDivider(color = DividerColor.copy(alpha = 0.55f))
            }
        }
    }
}

@Composable
private fun ThreadDetailScreen(
    thread: BankThread,
    nowMs: Long,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Ink)
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(thread.avatarColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.AccountBalance, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(thread.senderId, color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Icon(Icons.Rounded.Verified, contentDescription = "Verified", tint = GoogleBlue, modifier = Modifier.size(16.dp))
                }
                Text(thread.verifiedSubtitle, color = Muted, fontSize = 12.sp)
            }
        }

        HorizontalDivider(color = DividerColor)

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { Spacer(modifier = Modifier.height(6.dp)) }
            items(thread.messages) { msg ->
                val mins = msg.minutesAgoOverride?.toLong() ?: ((nowMs - msg.timestampMs) / 60_000L).coerceAtLeast(0L)
                val clock = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(msg.timestampMs))
                val rel = if (mins == 0L) "Just now" else "$mins mins ago"

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.Start,
                ) {
                    Text(
                        text = "Today \u00B7 $clock ($rel)",
                        color = Muted,
                        fontSize = 11.5.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                    )
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = if (msg.isNew) SoftBlue else BubbleBg,
                    ) {
                        Text(
                            text = msg.body,
                            color = Ink,
                            fontSize = 14.5.sp,
                            lineHeight = 20.sp,
                            modifier = Modifier.padding(horizontal = 15.dp, vertical = 12.dp),
                        )
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }

        Surface(color = SearchBg, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Sender does not support replies",
                color = Muted,
                fontSize = 13.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 14.dp, horizontal = 18.dp),
            )
        }
    }
}

private fun buildSyncedThreads(context: Context, nowMs: Long): List<BankThread> {
    fun fmtDate(ts: Long) = SimpleDateFormat("dd-MM-yy", Locale.ENGLISH).format(Date(ts))
    fun fmtTime(ts: Long) = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(ts))

    val t46 = nowMs - 46 * 60_000L
    val t21 = nowMs - 21 * 60_000L
    val t14 = nowMs - 14 * 60_000L
    val t9 = nowMs - 9 * 60_000L
    val t3 = nowMs - 3 * 60_000L

    val hdfcMsgs = mutableListOf(
        BankSmsItem("Debited Rs.185.00 from HDFC Bank A/c *4821 to swiggyupi@axisbank on ${fmtDate(t46)} at ${fmtTime(t46)}. UPI Ref: 635414068804.", t46, 46),
        BankSmsItem("Debited Rs.40.00 from HDFC Bank A/c *4821 to kmrc.ticket@okicici on ${fmtDate(t21)} at ${fmtTime(t21)}. UPI Ref: 635414072210.", t21, 21),
        BankSmsItem("Sent Rs.19,500.00 from HDFC Bank A/c *4821 to fast.settle22@ybl on ${fmtDate(t9)} at ${fmtTime(t9)}. UPI Ref: 635414081144. Not you? Call 18002586161.", t9, 9),
        BankSmsItem("Sent Rs.84,500.00 from HDFC Bank A/c *4821 to legal.escrow9@okaxis on ${fmtDate(t3)} at ${fmtTime(t3)}. UPI Ref: 635414079912. Not you? Call 18002586161.", t3, 3),
    )

    val sbiMsgs = mutableListOf(
        BankSmsItem("Dear UPI user A/C X2692 debited by Rs.24,000.00 on ${fmtDate(t14)} at ${fmtTime(t14)} trf to rbi.verify.desk@okaxis Refno 635414085509. If not u? call 1800111109 -SBI", t14, 14),
    )

    val axisMsgs = mutableListOf<BankSmsItem>()
    val iciciMsgs = mutableListOf<BankSmsItem>()

    DemoSmsStore.loadCustomSms(context).forEach { sms ->
        val item = BankSmsItem(body = sms.body, timestampMs = sms.createdAtMs, minutesAgoOverride = null, isNew = true)
        when {
            sms.sender.equals("VK-SBIBNK", ignoreCase = true) -> sbiMsgs.add(item)
            sms.sender.equals("AX-AXISBK", ignoreCase = true) -> axisMsgs.add(item)
            sms.sender.equals("VM-ICICIB", ignoreCase = true) -> iciciMsgs.add(item)
            else -> hdfcMsgs.add(item)
        }
    }

    val list = mutableListOf(
        BankThread("AD-HDFCBK", "HDFC Bank Verified Sender", "HDFC", HdfcBlue, hdfcMsgs),
        BankThread("VK-SBIBNK", "State Bank of India Verified", "SBI", SbiCyan, sbiMsgs),
    )
    if (axisMsgs.isNotEmpty()) {
        list.add(BankThread("AX-AXISBK", "Axis Bank Verified Sender", "AXIS", AxisBurgundy, axisMsgs))
    }
    if (iciciMsgs.isNotEmpty()) {
        list.add(BankThread("VM-ICICIB", "ICICI Bank Verified Sender", "ICICI", IciciRed, iciciMsgs))
    }
    // Sort most recent thread to top so newly arrived bank SMS always jumps to #1!
    return list.sortedByDescending { it.messages.lastOrNull()?.timestampMs ?: 0L }
}

private fun fireLiveDemoBankAlert(context: Context, nowMs: Long) {
    val dateStr = SimpleDateFormat("dd-MM-yy", Locale.ENGLISH).format(Date(nowMs))
    val timeStr = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(nowMs))
    val body = "Sent Rs.84,500.00 from HDFC Bank A/c *4821 to legal.escrow9@okaxis on $dateStr at $timeStr. UPI Ref: 635414079912. Not you? Call 18002586161."
    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val chId = "demo_bank_sms_alerts"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        nm.createNotificationChannel(NotificationChannel(chId, "Bank SMS Alerts", NotificationManager.IMPORTANCE_HIGH))
    }
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        android.app.Notification.Builder(context, chId)
    } else {
        @Suppress("DEPRECATION")
        android.app.Notification.Builder(context)
    }
    val notif = builder
        .setSmallIcon(android.R.drawable.ic_dialog_email)
        .setContentTitle("AD-HDFCBK")
        .setContentText(body)
        .setStyle(android.app.Notification.BigTextStyle().bigText(body))
        .setAutoCancel(true)
        .build()
    try {
        nm.notify(84500, notif)
    } catch (_: SecurityException) {
    }
}

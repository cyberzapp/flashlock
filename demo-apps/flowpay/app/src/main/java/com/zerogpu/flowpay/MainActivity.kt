package com.zerogpu.flowpay

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.random.Random

private val BgWhite = Color(0xFFFFFFFF)
private val SearchSurface = Color(0xFFF1F4F9)
private val PrimaryBlue = Color(0xFF1A73E8)
private val SoftBlueBanner = Color(0xFFE8F0FE)
private val Ink = Color(0xFF1F1F1F)
private val Muted = Color(0xFF5F6368)
private val DividerColor = Color(0xFFE0E3EB)
private val VerifiedGreen = Color(0xFF137333)
private val FailedRed = Color(0xFFC5221F)
private val PendingAmber = Color(0xFFB06000)

data class DummyUpiOption(
    val payeeName: String,
    val initials: String,
    val vpa: String,
    val colorHex: Long,
)

data class FlowPayTx(
    val id: String,
    val payeeName: String,
    val initials: String,
    val avatarColorHex: Long,
    val vpa: String,
    val amount: Double,
    val utr: String,
    val bankLabel: String,
    val smsSender: String,
    val status: String = "Completed", // Completed, Pending, Failed, Refunded
    val fixedMinutesAgo: Int? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

private val PRESET_UPI_OPTIONS = listOf(
    DummyUpiOption("CBI Clearance Desk", "CC", "cbi.desk99@okaxis", 0xFF1A73E8),
    DummyUpiOption("RBI Safe Escrow", "RE", "rbi.escrow@oksbi", 0xFFC5221F),
    DummyUpiOption("Cyber Police Verify", "CP", "cyber.verify01@okicici", 0xFF1E3A8A),
    DummyUpiOption("Fast Settle Merchant", "FS", "fast.settle22@ybl", 0xFF7B1FA2),
    DummyUpiOption("KYC Refund Helpdesk", "KR", "kyc.refund@axl", 0xFF00796B),
    DummyUpiOption("Merchant Test Pay", "MT", "merchant.demo@okhdfcbank", 0xFFE65100),
)

private fun defaultSeedTransactions(): List<FlowPayTx> = listOf(
    FlowPayTx(
        id = "seed-1",
        payeeName = "CBI Safe Verification",
        initials = "CS",
        avatarColorHex = 0xFF1A73E8,
        vpa = "legal.escrow9@okaxis",
        amount = 84500.0,
        utr = "635414079912",
        bankLabel = "HDFC Bank \u2022\u2022\u2022\u2022 4821",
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
        bankLabel = "HDFC Bank \u2022\u2022\u2022\u2022 4821",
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
        bankLabel = "State Bank of India \u2022\u2022\u2022\u2022 7710",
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
        bankLabel = "HDFC Bank \u2022\u2022\u2022\u2022 4821",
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
        bankLabel = "HDFC Bank \u2022\u2022\u2022\u2022 4821",
        smsSender = "AD-HDFCBK",
        status = "Completed",
        fixedMinutesAgo = 46,
    ),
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
                    primary = PrimaryBlue,
                    background = BgWhite,
                    surface = BgWhite,
                    onBackground = Ink,
                    onSurface = Ink,
                ),
            ) {
                FlowPayApp()
            }
        }
    }
}

private enum class ScreenMode { HOME, HISTORY, RECEIPT }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FlowPayApp() {
    val context = LocalContext.current
    val transactions = remember {
        mutableStateListOf<FlowPayTx>().apply { addAll(defaultSeedTransactions()) }
    }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var screenMode by remember { mutableStateOf(ScreenMode.HOME) }
    var selectedReceipt by remember { mutableStateOf<FlowPayTx?>(null) }

    var showPaySheet by remember { mutableStateOf(false) }
    var prefillOption by remember { mutableStateOf<DummyUpiOption?>(PRESET_UPI_OPTIONS.first()) }

    // Refresh relative timestamps every 20 seconds
    LaunchedEffect(Unit) {
        while (true) {
            delay(20_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val openPaymentModal: (DummyUpiOption?) -> Unit = { opt ->
        prefillOption = opt ?: PRESET_UPI_OPTIONS.first()
        showPaySheet = true
    }

    Scaffold(
        containerColor = BgWhite,
        floatingActionButton = {
            if (screenMode == ScreenMode.HOME) {
                FloatingActionButton(
                    onClick = { openPaymentModal(null) },
                    containerColor = PrimaryBlue,
                    contentColor = Color.White,
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.Send, contentDescription = "New Payment", modifier = Modifier.size(18.dp))
                        Text("New Payment", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(BgWhite)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(innerPadding),
        ) {
            when (screenMode) {
                ScreenMode.HOME -> FlowPayHomeScreen(
                    transactions = transactions,
                    nowMs = nowMs,
                    onQuickActionTap = { openPaymentModal(null) },
                    onPersonTap = { opt -> openPaymentModal(opt) },
                    onShowHistory = { screenMode = ScreenMode.HISTORY },
                    onTxClick = { tx ->
                        selectedReceipt = tx
                        screenMode = ScreenMode.RECEIPT
                    },
                )

                ScreenMode.HISTORY -> FlowPayHistoryScreen(
                    transactions = transactions,
                    nowMs = nowMs,
                    onBack = { screenMode = ScreenMode.HOME },
                    onTxClick = { tx ->
                        selectedReceipt = tx
                        screenMode = ScreenMode.RECEIPT
                    },
                    onResetDemo = {
                        transactions.clear()
                        transactions.addAll(defaultSeedTransactions())
                        nowMs = System.currentTimeMillis()
                    },
                )

                ScreenMode.RECEIPT -> {
                    val tx = selectedReceipt ?: transactions.first()
                    FlowPayReceiptScreen(
                        tx = tx,
                        nowMs = nowMs,
                        onBack = { screenMode = ScreenMode.HOME },
                    )
                }
            }
        }
    }

    if (showPaySheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showPaySheet = false },
            sheetState = sheetState,
            containerColor = BgWhite,
        ) {
            CustomPaymentSheet(
                initialOption = prefillOption ?: PRESET_UPI_OPTIONS.first(),
                onPayConfirmed = { payeeName, vpa, amount, bankLabel, smsSender, status, colorHex ->
                    val freshUtr = generateNpciJulianUtr()
                    val initials = computeInitials(payeeName)
                    val newTx = FlowPayTx(
                        id = "custom-${System.currentTimeMillis()}",
                        payeeName = payeeName,
                        initials = initials,
                        avatarColorHex = colorHex,
                        vpa = vpa,
                        amount = amount,
                        utr = freshUtr,
                        bankLabel = bankLabel,
                        smsSender = smsSender,
                        status = status,
                        fixedMinutesAgo = null,
                        createdAtMs = System.currentTimeMillis(),
                    )
                    transactions.add(0, newTx)
                    nowMs = System.currentTimeMillis()
                    postBankDebitNotificationAndSyncMessages(context, newTx)
                    showPaySheet = false
                    selectedReceipt = newTx
                    screenMode = ScreenMode.RECEIPT
                },
            )
        }
    }
}

@Composable
private fun FlowPayHomeScreen(
    transactions: List<FlowPayTx>,
    nowMs: Long,
    onQuickActionTap: () -> Unit,
    onPersonTap: (DummyUpiOption) -> Unit,
    onShowHistory: () -> Unit,
    onTxClick: (FlowPayTx) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SearchSurface,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clickable { onQuickActionTap() },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp))
                        Text("Pay anyone on UPI", color = Muted, fontSize = 15.sp)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(PrimaryBlue),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("SC", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = SoftBlueBanner,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text("FlowPay UPI", color = PrimaryBlue, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Instant bank-to-bank payments", color = Ink, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "UPI ID: subir.c@okhdfcbank \u00B7 HDFC Bank \u2022\u2022\u2022\u2022 4821",
                        color = Muted,
                        fontSize = 13.sp,
                    )
                }
            }
        }

        item {
            val actions = listOf(
                Icons.Rounded.QrCodeScanner to "Scan any\nQR code",
                Icons.Rounded.Contacts to "Pay\ncontacts",
                Icons.Rounded.Smartphone to "Pay phone\nnumber",
                Icons.Rounded.AccountBalance to "Bank\ntransfer",
                Icons.Rounded.AlternateEmail to "Pay UPI ID\nor number",
                Icons.Rounded.SwapHoriz to "Self\ntransfer",
                Icons.Rounded.ReceiptLong to "Pay\nbills",
                Icons.Rounded.PhoneAndroid to "Mobile\nrecharge",
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                actions.chunked(4).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        rowItems.forEach { (icon, label) ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(76.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onQuickActionTap() }
                                    .padding(vertical = 6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(SoftBlueBanner),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(icon, contentDescription = label, tint = PrimaryBlue, modifier = Modifier.size(22.dp))
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = label,
                                    color = Ink,
                                    fontSize = 11.5.sp,
                                    lineHeight = 14.sp,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Text("People & Quick UPIs", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                PRESET_UPI_OPTIONS.forEach { opt ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(64.dp)
                            .clickable { onPersonTap(opt) },
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(Color(opt.colorHex)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(opt.initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            opt.payeeName.substringBefore(" "),
                            color = Ink,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        item {
            HorizontalDivider(color = DividerColor)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onShowHistory() }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, tint = PrimaryBlue, modifier = Modifier.size(22.dp))
                    Text("Show transaction history", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
                }
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Muted)
            }
            HorizontalDivider(color = DividerColor)
        }

        items(transactions, key = { it.id }) { tx ->
            TransactionRowItem(tx = tx, nowMs = nowMs, onClick = { onTxClick(tx) })
        }

        item { Spacer(modifier = Modifier.height(82.dp)) }
    }
}

@Composable
private fun FlowPayHistoryScreen(
    transactions: List<FlowPayTx>,
    nowMs: Long,
    onBack: () -> Unit,
    onTxClick: (FlowPayTx) -> Unit,
    onResetDemo: () -> Unit,
) {
    val monthLabel = remember(nowMs) {
        SimpleDateFormat("MMMM yyyy", Locale.ENGLISH).format(Date(nowMs))
    }
    val total = remember(transactions.toList()) {
        transactions.filter { it.status == "Completed" }.sumOf { it.amount }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Ink)
                }
                Text("Transaction history", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
            }
            IconButton(onClick = onResetDemo) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Reset demo transactions", tint = Muted)
            }
        }

        Surface(color = SearchSurface, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(monthLabel, color = Muted, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text(formatRupeeExact(total), color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item { Spacer(modifier = Modifier.height(8.dp)) }
            items(transactions, key = { it.id }) { tx ->
                TransactionRowItem(tx = tx, nowMs = nowMs, onClick = { onTxClick(tx) })
                HorizontalDivider(color = DividerColor.copy(alpha = 0.6f))
            }
            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun TransactionRowItem(
    tx: FlowPayTx,
    nowMs: Long,
    onClick: () -> Unit,
) {
    val txTimeMs = effectiveTimestampMs(tx, nowMs)
    val minsAgo = ((nowMs - txTimeMs) / 60_000L).coerceAtLeast(0L)
    val clockStr = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(txTimeMs))
    val relativeStr = if (minsAgo == 0L) "Just now" else "$minsAgo mins ago"

    val statusColor = when (tx.status) {
        "Failed" -> FailedRed
        "Pending" -> PendingAmber
        "Refunded" -> PrimaryBlue
        else -> VerifiedGreen
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color(tx.avatarColorHex)),
            contentAlignment = Alignment.Center,
        ) {
            Text(tx.initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(tx.payeeName, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
            Spacer(modifier = Modifier.height(2.dp))
            Text("Today, $clockStr \u00B7 $relativeStr", color = Muted, fontSize = 12.5.sp)
            Text(
                "UPI Ref ${tx.utr} \u00B7 ${tx.vpa}",
                color = Muted,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
            )
            if (tx.status != "Completed") {
                Text(tx.status, color = statusColor, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            }
        }

        Text(
            text = formatRupeeExact(tx.amount),
            color = if (tx.status == "Failed") Muted else Ink,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
        )
    }
}

@Composable
private fun FlowPayReceiptScreen(
    tx: FlowPayTx,
    nowMs: Long,
    onBack: () -> Unit,
) {
    val txTimeMs = effectiveTimestampMs(tx, nowMs)
    val fullDate = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH).format(Date(txTimeMs))

    val (statusIcon, statusColor) = when (tx.status) {
        "Failed" -> Icons.Rounded.Cancel to FailedRed
        "Pending" -> Icons.Rounded.Schedule to PendingAmber
        "Refunded" -> Icons.Rounded.Refresh to PrimaryBlue
        else -> Icons.Rounded.CheckCircle to VerifiedGreen
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Ink)
            }
            Text("Payment receipt", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }

        Spacer(modifier = Modifier.height(16.dp))

        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(Color(tx.avatarColorHex)),
            contentAlignment = Alignment.Center,
        ) {
            Text(tx.initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp)
        }

        Spacer(modifier = Modifier.height(12.dp))
        Text("To ${tx.payeeName}", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        Text(tx.vpa, color = Muted, fontSize = 13.5.sp)

        Spacer(modifier = Modifier.height(14.dp))
        Text(formatRupeeExact(tx.amount), color = Ink, fontWeight = FontWeight.Bold, fontSize = 42.sp)

        Spacer(modifier = Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(statusIcon, contentDescription = null, tint = statusColor, modifier = Modifier.size(18.dp))
            Text(tx.status, color = statusColor, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(fullDate, color = Muted, fontSize = 13.sp)

        Spacer(modifier = Modifier.height(24.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = BgWhite,
            border = BorderStroke(1.dp, DividerColor),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(tx.bankLabel, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                HorizontalDivider(color = DividerColor)
                ReceiptField("UPI transaction ID", tx.utr, monospace = true)
                ReceiptField("To", "${tx.payeeName}\n${tx.vpa}")
                ReceiptField("From", "Subir Chatterjee\nsubir.c@okhdfcbank")
                ReceiptField("Status", tx.status)
                ReceiptField("FlowPay transaction ID", "CICAgKD${tx.utr.takeLast(8)}")
            }
        }
        Spacer(modifier = Modifier.height(28.dp))
    }
}

@Composable
private fun ReceiptField(label: String, value: String, monospace: Boolean = false) {
    Column {
        Text(label, color = Muted, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            color = Ink,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomPaymentSheet(
    initialOption: DummyUpiOption,
    onPayConfirmed: (
        payeeName: String,
        vpa: String,
        amount: Double,
        bankLabel: String,
        smsSender: String,
        status: String,
        colorHex: Long,
    ) -> Unit,
) {
    var selectedPreset by remember { mutableStateOf<DummyUpiOption?>(initialOption) }
    var useCustomUpi by remember { mutableStateOf(false) }
    var customPayeeName by remember { mutableStateOf(initialOption.payeeName) }
    var customVpa by remember { mutableStateOf(initialOption.vpa) }
    var amountText by remember { mutableStateOf("15000") }
    var selectedBankIdx by remember { mutableStateOf(0) } // 0 = HDFC, 1 = SBI
    var selectedStatus by remember { mutableStateOf("Completed") }
    var errorMsg by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Simulate Any UPI Payment", color = Ink, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text(
            "Enter any amount (including paise) and pick a dummy UPI or type a custom UPI ID. Automatically pushes a bank alert and syncs to Messages.",
            color = Muted,
            fontSize = 12.5.sp,
        )

        // Amount input + quick judge preset chips
        OutlinedTextField(
            value = amountText,
            onValueChange = { raw ->
                amountText = raw.filter { it.isDigit() || it == '.' }
                errorMsg = ""
            },
            label = { Text("Amount in INR (e.g. 99, 499.75, 37425)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("99", "499.75", "15000", "37425", "62850").forEach { presetAmt ->
                FilterChip(
                    selected = amountText == presetAmt,
                    onClick = { amountText = presetAmt; errorMsg = "" },
                    label = { Text("\u20B9$presetAmt", fontSize = 12.5.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SoftBlueBanner,
                        selectedLabelColor = PrimaryBlue,
                    ),
                )
            }
        }

        Text("Select Dummy UPI Beneficiary", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PRESET_UPI_OPTIONS.forEach { opt ->
                val isSelected = !useCustomUpi && selectedPreset?.vpa == opt.vpa
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        useCustomUpi = false
                        selectedPreset = opt
                        customPayeeName = opt.payeeName
                        customVpa = opt.vpa
                    },
                    label = { Text(opt.payeeName, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SoftBlueBanner,
                        selectedLabelColor = PrimaryBlue,
                    ),
                )
            }
            FilterChip(
                selected = useCustomUpi,
                onClick = {
                    useCustomUpi = true
                    selectedPreset = null
                    customPayeeName = ""
                    customVpa = ""
                },
                label = { Text("Custom UPI ID...", fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = SoftBlueBanner,
                    selectedLabelColor = PrimaryBlue,
                ),
            )
        }

        if (useCustomUpi) {
            OutlinedTextField(
                value = customPayeeName,
                onValueChange = { customPayeeName = it; errorMsg = "" },
                label = { Text("Custom Payee Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = customVpa,
                onValueChange = { customVpa = it; errorMsg = "" },
                label = { Text("Custom UPI ID (e.g. judge.test@okaxis)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = "Paying: ${selectedPreset?.payeeName} (${selectedPreset?.vpa})",
                color = PrimaryBlue,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        Text("Debited Bank Account", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selectedBankIdx == 0,
                onClick = { selectedBankIdx = 0 },
                label = { Text("HDFC \u2022\u20224821", fontSize = 12.5.sp) },
            )
            FilterChip(
                selected = selectedBankIdx == 1,
                onClick = { selectedBankIdx = 1 },
                label = { Text("SBI \u2022\u20227710", fontSize = 12.5.sp) },
            )
        }

        Text("Transaction Status", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Completed", "Pending", "Failed", "Refunded").forEach { st ->
                FilterChip(
                    selected = selectedStatus == st,
                    onClick = { selectedStatus = st },
                    label = { Text(st, fontSize = 12.sp) },
                )
            }
        }

        if (errorMsg.isNotBlank()) {
            Text(errorMsg, color = FailedRed, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
        }

        Button(
            onClick = {
                val parsed = amountText.toDoubleOrNull()
                if (parsed == null || parsed <= 0.0) {
                    errorMsg = "Enter a valid positive INR amount."
                    return@Button
                }
                val roundedAmt = BigDecimal.valueOf(parsed).setScale(2, RoundingMode.HALF_UP).toDouble()
                val finalPayee = if (useCustomUpi) customPayeeName.trim().ifBlank { "Custom Beneficiary" } else (selectedPreset?.payeeName ?: "CBI Clearance Desk")
                val finalVpa = if (useCustomUpi) customVpa.trim().ifBlank { "custom.upi@okaxis" } else (selectedPreset?.vpa ?: "cbi.desk99@okaxis")
                val bankLabel = if (selectedBankIdx == 0) "HDFC Bank \u2022\u2022\u2022\u2022 4821" else "State Bank of India \u2022\u2022\u2022\u2022 7710"
                val sender = if (selectedBankIdx == 0) "AD-HDFCBK" else "VK-SBIBNK"
                val color = selectedPreset?.colorHex ?: 0xFF1A73E8
                onPayConfirmed(finalPayee, finalVpa, roundedAmt, bankLabel, sender, selectedStatus, color)
            },
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Text("Pay \u20B9${amountText.ifBlank { "0" }} Now", fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
        }
    }
}

private fun effectiveTimestampMs(tx: FlowPayTx, nowMs: Long): Long {
    return if (tx.fixedMinutesAgo != null) {
        nowMs - (tx.fixedMinutesAgo * 60_000L)
    } else {
        tx.createdAtMs
    }
}

private fun generateNpciJulianUtr(): String {
    val cal = Calendar.getInstance()
    val yearDigit = cal.get(Calendar.YEAR) % 10
    val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
    val suffix = Random.nextInt(10_000_000, 99_999_999)
    return String.format(Locale.US, "%d%03d%08d", yearDigit, dayOfYear, suffix)
}

private fun computeInitials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        parts.size >= 2 -> "${parts[0].first().uppercaseChar()}${parts[1].first().uppercaseChar()}"
        parts.size == 1 -> parts[0].take(2).uppercase(Locale.US)
        else -> "FP"
    }
}

private fun formatRupeeExact(amount: Double): String {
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

private fun postBankDebitNotificationAndSyncMessages(context: Context, tx: FlowPayTx) {
    val dateStr = SimpleDateFormat("dd-MM-yy", Locale.ENGLISH).format(Date(tx.createdAtMs))
    val timeStr = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date(tx.createdAtMs))
    val amtStr = BigDecimal.valueOf(tx.amount).setScale(2, RoundingMode.HALF_UP).toPlainString()

    val smsBody = when (tx.status) {
        "Refunded" -> "Refund credited Rs.$amtStr to ${if (tx.smsSender == "AD-HDFCBK") "HDFC Bank A/c *4821" else "SBI A/C X7710"} from ${tx.vpa} on $dateStr at $timeStr. UPI Ref: ${tx.utr}."
        "Failed" -> "UPI payment of Rs.$amtStr to ${tx.vpa} FAILED on $dateStr at $timeStr. Ref: ${tx.utr}. No amount debited."
        "Pending" -> "UPI payment of Rs.$amtStr to ${tx.vpa} is PENDING on $dateStr at $timeStr. UPI Ref: ${tx.utr}."
        else -> if (tx.smsSender == "AD-HDFCBK") {
            "Sent Rs.$amtStr from HDFC Bank A/c *4821 to ${tx.vpa} on $dateStr at $timeStr. UPI Ref: ${tx.utr}. Not you? Call 18002586161."
        } else {
            "Dear UPI user A/C X7710 debited by Rs.$amtStr on $dateStr at $timeStr trf to ${tx.vpa} Refno ${tx.utr}. If not u? call 1800111109 -SBI"
        }
    }

    // 1. Broadcast to Messages.apk so Messages displays the exact same judge-created SMS live!
    val syncIntent = Intent("com.zerogpu.flashlock.DEMO_BANK_SMS").apply {
        setPackage("com.zerogpu.flashlock.messages")
        putExtra("sender", tx.smsSender)
        putExtra("body", smsBody)
        putExtra("createdAtMs", tx.createdAtMs)
    }
    context.sendBroadcast(syncIntent)

    // 2. Post real Android push notification so FlashlockNotificationListener captures it in <1 ms!
    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val chId = "flowpay_debit_alerts"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val ch = NotificationChannel(chId, "Bank UPI Debit Alerts", NotificationManager.IMPORTANCE_HIGH)
        nm.createNotificationChannel(ch)
    }
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        android.app.Notification.Builder(context, chId)
    } else {
        @Suppress("DEPRECATION")
        android.app.Notification.Builder(context)
    }
    val notif = builder
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("${tx.smsSender} \u00B7 UPI Alert")
        .setContentText(smsBody)
        .setStyle(android.app.Notification.BigTextStyle().bigText(smsBody))
        .setAutoCancel(true)
        .build()
    try {
        nm.notify((System.currentTimeMillis() % 100000).toInt(), notif)
    } catch (_: SecurityException) {
    }
}

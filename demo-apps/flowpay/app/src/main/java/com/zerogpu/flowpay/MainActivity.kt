package com.zerogpu.flowpay

import android.Manifest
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

private val CheckoutDarkBg = Color(0xFF121317)
private val CheckoutSheetBg = Color(0xFF1E2028)
private val GpayLightBluePill = Color(0xFFA8C7FA)
private val GpayLightBlueText = Color(0xFF062E6F)
private val NpciNavyBar = Color(0xFF1B3280)

private enum class FlowPayRoute {
    HOME,
    HISTORY,
    QR_SCANNER,
    PAY_UPI_INPUT,
    PAY_AMOUNT,
    UPI_PIN,
    RECEIPT,
}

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
                FlowPayRootApp()
            }
        }
    }
}

@Composable
private fun FlowPayRootApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val transactions = remember {
        mutableStateListOf<FlowPayTx>().apply { addAll(FlowPayPersistence.loadAll(context)) }
    }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var route by remember { mutableStateOf(FlowPayRoute.HOME) }
    var selectedReceipt by remember { mutableStateOf<FlowPayTx?>(null) }

    // Active 4-step payment draft state
    var draftPayeeName by remember { mutableStateOf("CBI Safe Verification") }
    var draftVpa by remember { mutableStateOf("cbi.escrow99@okaxis") }
    var draftPhone by remember { mutableStateOf("") }
    var draftAvatarColor by remember { mutableLongStateOf(0xFF1A73E8) }
    var draftAmountText by remember { mutableStateOf("") }
    var draftBank by remember { mutableStateOf(BANK_ACCOUNTS.first()) }
    var draftStatus by remember { mutableStateOf("Completed") }
    var isProcessingPin by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(20_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val openRecipientCheckout: (name: String, vpa: String, phone: String, colorHex: Long, presetAmt: String) -> Unit =
        { name, vpa, phone, colorHex, presetAmt ->
            draftPayeeName = name
            draftVpa = vpa
            draftPhone = phone
            draftAvatarColor = colorHex
            draftAmountText = presetAmt
            draftStatus = "Completed"
            route = FlowPayRoute.PAY_AMOUNT
        }

    when (route) {
        FlowPayRoute.HOME -> FlowPayHomeScreen(
            transactions = transactions,
            nowMs = nowMs,
            onScanQr = { route = FlowPayRoute.QR_SCANNER },
            onPayUpiOrNumber = { route = FlowPayRoute.PAY_UPI_INPUT },
            onPersonClick = { opt ->
                openRecipientCheckout(opt.payeeName, opt.vpa, opt.phone, opt.colorHex, "")
            },
            onOpenHistory = { route = FlowPayRoute.HISTORY },
            onTxClick = { tx ->
                selectedReceipt = tx
                route = FlowPayRoute.RECEIPT
            },
        )

        FlowPayRoute.HISTORY -> RevampedTransactionHistoryScreen(
            transactions = transactions,
            nowMs = nowMs,
            onBack = { route = FlowPayRoute.HOME },
            onTxClick = { tx ->
                selectedReceipt = tx
                route = FlowPayRoute.RECEIPT
            },
            onResetDemo = {
                FlowPayPersistence.clearCustom(context)
                transactions.clear()
                transactions.addAll(defaultSeedTransactions())
                nowMs = System.currentTimeMillis()
            },
        )

        FlowPayRoute.QR_SCANNER -> QrScannerScreen(
            onClose = { route = FlowPayRoute.HOME },
            onUpiQrScanned = { qr ->
                val suspect = isSuspectedFraudRecipient(qr.payeeName, qr.vpa)
                openRecipientCheckout(
                    qr.payeeName,
                    qr.vpa,
                    "",
                    if (suspect) 0xFFC5221F else 0xFF1A73E8,
                    qr.presetAmount,
                )
            },
        )

        FlowPayRoute.PAY_UPI_INPUT -> EnterUpiIdOrNumberScreen(
            onBack = { route = FlowPayRoute.HOME },
            onOpenQr = { route = FlowPayRoute.QR_SCANNER },
            onVerifiedRecipient = { name, vpa, phone, color ->
                openRecipientCheckout(name, vpa, phone, color, "")
            },
        )

        FlowPayRoute.PAY_AMOUNT -> RealisticDarkPaymentScreen(
            payeeName = draftPayeeName,
            vpa = draftVpa,
            phone = draftPhone,
            avatarColorHex = draftAvatarColor,
            amountText = draftAmountText,
            onAmountChange = { draftAmountText = it },
            selectedBank = draftBank,
            onBankSelected = { draftBank = it },
            selectedStatus = draftStatus,
            onStatusSelected = { draftStatus = it },
            onClose = { route = FlowPayRoute.HOME },
            onProceedToPin = { route = FlowPayRoute.UPI_PIN },
        )

        FlowPayRoute.UPI_PIN -> AuthenticUpiPinScreen(
            bank = draftBank,
            payeeName = draftPayeeName,
            amount = draftAmountText.toDoubleOrNull() ?: 0.0,
            isProcessing = isProcessingPin,
            onCancel = { route = FlowPayRoute.PAY_AMOUNT },
            onSubmitPin = {
                if (isProcessingPin) return@AuthenticUpiPinScreen
                isProcessingPin = true
                scope.launch {
                    delay(550L)
                    val amt = BigDecimal.valueOf(draftAmountText.toDoubleOrNull() ?: 0.0)
                        .setScale(2, RoundingMode.HALF_UP)
                        .toDouble()
                    val newTx = FlowPayTx(
                        id = "fp-${System.currentTimeMillis()}",
                        payeeName = draftPayeeName,
                        initials = computeInitials(draftPayeeName),
                        avatarColorHex = draftAvatarColor,
                        vpa = draftVpa,
                        amount = amt,
                        utr = generateNpciJulianUtr(),
                        bankName = draftBank.bankName,
                        bankMasked = draftBank.maskedNumber,
                        bankShortCode = draftBank.shortCode,
                        bankAccentHex = draftBank.accentHex,
                        smsSender = draftBank.smsSender,
                        status = draftStatus,
                        fixedMinutesAgo = null,
                        createdAtMs = System.currentTimeMillis(),
                    )
                    FlowPayPersistence.prependCustom(context, newTx)
                    transactions.add(0, newTx)
                    nowMs = System.currentTimeMillis()
                    dispatchBankSmsAndAlert(context, newTx)
                    selectedReceipt = newTx
                    isProcessingPin = false
                    route = FlowPayRoute.RECEIPT
                }
            },
        )

        FlowPayRoute.RECEIPT -> {
            val tx = selectedReceipt ?: transactions.first()
            PaymentReceiptScreen(
                tx = tx,
                nowMs = nowMs,
                onDone = { route = FlowPayRoute.HOME },
            )
        }
    }
}

@Composable
private fun FlowPayHomeScreen(
    transactions: List<FlowPayTx>,
    nowMs: Long,
    onScanQr: () -> Unit,
    onPayUpiOrNumber: () -> Unit,
    onPersonClick: (DummyUpiOption) -> Unit,
    onOpenHistory: () -> Unit,
    onTxClick: (FlowPayTx) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BgWhite)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(modifier = Modifier.height(8.dp))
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
                        .clickable { onPayUpiOrNumber() },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp))
                        Text("Pay by name or phone number", color = Muted, fontSize = 14.5.sp)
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
                shape = RoundedCornerShape(22.dp),
                color = SoftBlueBanner,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("FlowPay UPI", color = PrimaryBlue, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                        Surface(shape = RoundedCornerShape(999.dp), color = BgWhite) {
                            Text(
                                "UPI Active",
                                color = VerifiedGreen,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Instant bank-to-bank payments", color = Ink, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "UPI ID: subir.c@oksbi \u00B7 State Bank of India \u2022\u2022\u2022\u20222692",
                        color = Muted,
                        fontSize = 12.5.sp,
                    )
                }
            }
        }

        item {
            val actions = listOf(
                Triple(Icons.Rounded.QrCodeScanner, "Scan any\nQR code", onScanQr),
                Triple(Icons.Rounded.AlternateEmail, "Pay UPI ID\nor number", onPayUpiOrNumber),
                Triple(Icons.Rounded.Contacts, "Pay\ncontacts", onPayUpiOrNumber),
                Triple(Icons.Rounded.AccountBalance, "Bank\ntransfer", onPayUpiOrNumber),
                Triple(Icons.Rounded.Smartphone, "Pay phone\nnumber", onPayUpiOrNumber),
                Triple(Icons.Rounded.SwapHoriz, "Self\ntransfer", onPayUpiOrNumber),
                Triple(Icons.AutoMirrored.Rounded.ReceiptLong, "Pay\nbills", onPayUpiOrNumber),
                Triple(Icons.Rounded.PhoneAndroid, "Mobile\nrecharge", onPayUpiOrNumber),
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                actions.chunked(4).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        rowItems.forEach { (icon, label, action) ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(78.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { action() }
                                    .padding(vertical = 6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(16.dp))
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
            Text("People & Businesses", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                PRESET_UPI_OPTIONS.forEach { opt ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(66.dp)
                            .clickable { onPersonClick(opt) },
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
                    .clickable { onOpenHistory() }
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

        items(transactions.take(6), key = { it.id }) { tx ->
            RevampedTransactionRow(tx = tx, nowMs = nowMs, onClick = { onTxClick(tx) })
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }
}

@Composable
private fun RevampedTransactionHistoryScreen(
    transactions: List<FlowPayTx>,
    nowMs: Long,
    onBack: () -> Unit,
    onTxClick: (FlowPayTx) -> Unit,
    onResetDemo: () -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf("All") }

    val filtered = remember(transactions.toList(), searchQuery, activeFilter) {
        transactions.filter { tx ->
            val q = searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                tx.payeeName.contains(q, ignoreCase = true) ||
                tx.vpa.contains(q, ignoreCase = true) ||
                tx.utr.contains(q, ignoreCase = true) ||
                tx.bankName.contains(q, ignoreCase = true)
            val matchesFilter = when (activeFilter) {
                "Completed" -> tx.status == "Completed"
                "Suspected" -> isSuspectedFraudRecipient(tx.payeeName, tx.vpa)
                "Pending/Failed" -> tx.status != "Completed"
                else -> true
            }
            matchesQuery && matchesFilter
        }
    }

    val monthLabel = remember(nowMs) { SimpleDateFormat("MMMM yyyy", Locale.ENGLISH).format(Date(nowMs)) }
    val monthTotal = filtered.filter { it.status == "Completed" }.sumOf { it.amount }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgWhite)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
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
                Text("Transaction history", color = Ink, fontWeight = FontWeight.Bold, fontSize = 19.sp)
            }
            IconButton(onClick = onResetDemo) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Reset demo transactions", tint = Muted)
            }
        }

        // Realistic Search Bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search name, UPI ID, bank, or UTR", fontSize = 14.sp, color = Muted) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp)) },
            singleLine = true,
            shape = RoundedCornerShape(999.dp),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = SearchSurface,
                focusedContainerColor = SearchSurface,
                unfocusedBorderColor = Color.Transparent,
                focusedBorderColor = PrimaryBlue,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Filter Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("All", "Completed", "Suspected", "Pending/Failed").forEach { label ->
                FilterChip(
                    selected = activeFilter == label,
                    onClick = { activeFilter = label },
                    label = { Text(label, fontSize = 12.5.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SoftBlueBanner,
                        selectedLabelColor = PrimaryBlue,
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Monthly Summary Strip
        Surface(color = SearchSurface, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(monthLabel, color = Muted, fontWeight = FontWeight.Medium, fontSize = 12.5.sp)
                    Text("${filtered.size} transaction(s)", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
                Text(formatRupeeExact(monthTotal), color = Ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Spacer(modifier = Modifier.height(6.dp)) }
            items(filtered, key = { it.id }) { tx ->
                RevampedTransactionRow(tx = tx, nowMs = nowMs, onClick = { onTxClick(tx) })
                HorizontalDivider(color = DividerColor.copy(alpha = 0.6f))
            }
            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun RevampedTransactionRow(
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
            .padding(vertical = 11.dp),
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
            Text(tx.payeeName, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.height(2.dp))
            Text("Today, $clockStr \u00B7 $relativeStr", color = Muted, fontSize = 12.sp)
            Text(
                "UPI Ref ${tx.utr} \u00B7 ${tx.vpa}",
                color = Muted,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(tx.bankAccentHex).copy(alpha = 0.12f),
                ) {
                    Text(
                        "${tx.bankShortCode} ${tx.bankMasked.takeLast(4)}",
                        color = Color(tx.bankAccentHex),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (tx.status != "Completed") {
                    Text(tx.status, color = statusColor, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = formatRupeeExact(tx.amount),
                color = if (tx.status == "Failed") Muted else Ink,
                fontWeight = FontWeight.Bold,
                fontSize = 15.5.sp,
            )
            Text(
                text = if (tx.status == "Refunded") "Credited" else "Debited",
                color = if (tx.status == "Refunded") VerifiedGreen else Muted,
                fontSize = 11.sp,
            )
        }
    }
}

/**
 * Step 1: Realistic UPI ID or Mobile Number entry screen (matching reference design).
 * Pay button stays disabled until a valid UPI ID (`contains("@")`) or 10-digit mobile number is entered.
 */
@Composable
private fun EnterUpiIdOrNumberScreen(
    onBack: () -> Unit,
    onOpenQr: () -> Unit,
    onVerifiedRecipient: (payeeName: String, vpa: String, phone: String, colorHex: Long) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val trimmed = input.trim()
    val digitsOnly = trimmed.filter { it.isDigit() }
    val isValidUpi = trimmed.contains("@") && trimmed.substringBefore("@").length >= 2 && trimmed.substringAfter("@").length >= 2
    val isValidPhone = digitsOnly.length == 10
    val canProceed = isValidUpi || isValidPhone

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgWhite)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Ink)
            }
            Column {
                Text("Pay UPI ID or number", color = Ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("Pay via UPI in seconds", color = Muted, fontSize = 12.sp)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("Enter UPI ID or mobile number") },
                placeholder = { Text("e.g. cbi.escrow99@okaxis or 9830144109") },
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = onOpenQr) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = "Scan QR", tint = PrimaryBlue)
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = PrimaryBlue,
                    unfocusedBorderColor = DividerColor,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Text(
                text = "Note: Enter a registered UPI ID or 10-digit mobile number used with BHIM, Google Pay, PhonePe, Paytm, or any banking UPI app.",
                color = Muted,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )

            Button(
                onClick = {
                    val existing = PRESET_UPI_OPTIONS.firstOrNull {
                        it.vpa.equals(trimmed, ignoreCase = true) ||
                            it.phone.filter { c -> c.isDigit() }.endsWith(digitsOnly.takeLast(10))
                    }
                    if (existing != null) {
                        onVerifiedRecipient(existing.payeeName, existing.vpa, existing.phone, existing.colorHex)
                    } else if (isValidUpi) {
                        val derivedName = trimmed.substringBefore("@")
                            .split(".", "_", "-")
                            .filter { it.isNotBlank() }
                            .joinToString(" ") { part -> part.replaceFirstChar { it.uppercaseChar() } }
                            .ifBlank { trimmed }
                        val suspect = isSuspectedFraudRecipient(derivedName, trimmed)
                        onVerifiedRecipient(derivedName, trimmed, "", if (suspect) 0xFFC5221F else 0xFF1A73E8)
                    } else {
                        val vpaFromPhone = "$digitsOnly@okaxis"
                        onVerifiedRecipient("Mobile User $digitsOnly", vpaFromPhone, "+91 $digitsOnly", 0xFF1A73E8)
                    }
                },
                enabled = canProceed,
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryBlue,
                    disabledContainerColor = SearchSurface,
                    contentColor = Color.White,
                    disabledContentColor = Muted,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                Text("Verify & Pay", fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
            }

            HorizontalDivider(color = DividerColor)

            Text("Suggested & Recent UPI IDs", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)

            PRESET_UPI_OPTIONS.forEach { opt ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = BgWhite,
                    border = BorderStroke(1.dp, DividerColor),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onVerifiedRecipient(opt.payeeName, opt.vpa, opt.phone, opt.colorHex)
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color(opt.colorHex)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(opt.initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(opt.payeeName, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                            Text(opt.vpa, color = Muted, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace)
                        }
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Muted)
                    }
                }
            }
        }
    }
}

/**
 * Step 2: Authentic Dark UPI Checkout Screen (matching the user's uploaded mobile photo)
 * with live "Flashlock Detected Fraud Suspect" banner + realistic Bank Selector + Pay button.
 */
@Composable
private fun RealisticDarkPaymentScreen(
    payeeName: String,
    vpa: String,
    phone: String,
    avatarColorHex: Long,
    amountText: String,
    onAmountChange: (String) -> Unit,
    selectedBank: BankAccountOption,
    onBankSelected: (BankAccountOption) -> Unit,
    selectedStatus: String,
    onStatusSelected: (String) -> Unit,
    onClose: () -> Unit,
    onProceedToPin: () -> Unit,
) {
    val parsedAmount = amountText.toDoubleOrNull() ?: 0.0
    val isFraud = remember(payeeName, vpa) { isSuspectedFraudRecipient(payeeName, vpa) }
    var showBankDropdown by remember { mutableStateOf(false) }
    var showBalance by remember { mutableStateOf(false) }
    var showStatusMenu by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CheckoutDarkBg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top bar (X close + 3-dot status selector for demo testing)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
            }
            Box {
                IconButton(onClick = { showStatusMenu = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "Options", tint = Color.White)
                }
                DropdownMenu(
                    expanded = showStatusMenu,
                    onDismissRequest = { showStatusMenu = false },
                ) {
                    listOf("Completed", "Pending", "Failed", "Refunded").forEach { st ->
                        DropdownMenuItem(
                            text = { Text("Simulate Status: $st${if (st == selectedStatus) " (Active)" else ""}") },
                            onClick = {
                                onStatusSelected(st)
                                showStatusMenu = false
                            },
                        )
                    }
                }
            }
        }

        // Center Paying Profile + Fraud Suspect Alert + Giant Rupee Input
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = 64.dp, start = 22.dp, end = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color(avatarColorHex))
                    .border(2.dp, Color.White.copy(alpha = 0.85f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(computeInitials(payeeName), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text("Paying", color = Color(0xFFB4BCD0), fontSize = 14.sp)
            Spacer(modifier = Modifier.height(2.dp))
            Text(payeeName, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, textAlign = TextAlign.Center)
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = if (phone.isNotBlank()) "$vpa ($phone)" else vpa,
                color = Color(0xFFB4BCD0),
                fontSize = 13.5.sp,
                textAlign = TextAlign.Center,
            )

            // LIVE FLASHLOCK FRAUD SUSPECT ALERT BANNER!
            if (isFraud) {
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF331418),
                    border = BorderStroke(1.2.dp, Color(0xFFEF4444)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GppBad,
                            contentDescription = "Fraud Warning",
                            tint = Color(0xFFF87171),
                            modifier = Modifier.size(24.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Flashlock Detected Fraud Suspect",
                                color = Color(0xFFFCA5A5),
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.5.sp,
                            )
                            Text(
                                text = "High-risk beneficiary flagged for impersonation scam. Do not share UPI PIN.",
                                color = Color(0xFFE5E7EB),
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(26.dp))

            // Giant centered ₹ amount input (exact GPay dark checkout style)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text("\u20B9", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.width(6.dp))
                BasicTextField(
                    value = amountText,
                    onValueChange = { raw ->
                        val cleaned = raw.filter { it.isDigit() || it == '.' }
                        if (cleaned.count { it == '.' } <= 1) onAmountChange(cleaned.take(10))
                    },
                    singleLine = true,
                    cursorBrush = SolidColor(GpayLightBluePill),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    textStyle = TextStyle(
                        color = Color.White,
                        fontSize = 48.sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.Start,
                    ),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (amountText.isEmpty()) {
                                Text("0", color = Color(0xFF6B7280), fontSize = 48.sp)
                            }
                            inner()
                        }
                    },
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (selectedStatus == "Completed") "Zero platform fee \u00B7 Instant UPI transfer" else "Simulated status: $selectedStatus",
                color = Color(0xFF9CA3AF),
                fontSize = 12.5.sp,
            )
        }

        // Bottom Rounded Payment Method Card (Exact match to user's phone photo!)
        Surface(
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            color = CheckoutSheetBg,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("Select payment method", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)

                // Selected Bank Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { showBankDropdown = !showBankDropdown }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // Authentic Bank Icon Card
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.White,
                        modifier = Modifier.size(width = 50.dp, height = 34.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Color(selectedBank.accentHex)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    selectedBank.shortCode.take(3),
                                    color = Color.White,
                                    fontSize = 7.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                )
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(selectedBank.bankName, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
                        Text(selectedBank.maskedNumber, color = Color(0xFFD1D5DB), fontSize = 13.5.sp)
                        Text(
                            text = if (showBalance) "Balance: ${selectedBank.balanceLabel}" else "Balance: Check now",
                            color = GpayLightBluePill,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.clickable { showBalance = !showBalance },
                        )
                    }

                    Icon(Icons.Rounded.ExpandMore, contentDescription = "Switch Bank", tint = Color(0xFFD1D5DB))
                }

                // Expandable realistic Bank Switcher
                if (showBankDropdown) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF15171E))
                            .padding(8.dp),
                    ) {
                        BANK_ACCOUNTS.forEach { bank ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (bank.id == selectedBank.id) Color(0xFF263044) else Color.Transparent)
                                    .clickable {
                                        onBankSelected(bank)
                                        showBankDropdown = false
                                        showBalance = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("${bank.bankName} ${bank.maskedNumber}", color = Color.White, fontSize = 13.5.sp)
                                if (bank.id == selectedBank.id) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = GpayLightBluePill, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }

                // Wide sky-blue Pay CTA pill (exact GPay dark style)
                Button(
                    onClick = onProceedToPin,
                    enabled = parsedAmount > 0.0,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GpayLightBluePill,
                        contentColor = GpayLightBlueText,
                        disabledContainerColor = Color(0xFF333845),
                        disabledContentColor = Color(0xFF9CA3AF),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text(
                        text = if (parsedAmount > 0.0) "Pay ${formatRupeeExact(parsedAmount)}" else "Enter amount to pay",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp,
                    )
                }

                // Authentic Bank | POWERED BY UPI footer
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(selectedBank.shortCode, color = Color(0xFFCBD5E1), fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    Text("  |  ", color = Color(0xFF64748B), fontSize = 12.5.sp)
                    Text("POWERED BY UPI", color = Color(0xFFCBD5E1), fontWeight = FontWeight.ExtraBold, fontSize = 12.sp, letterSpacing = 0.8.sp)
                }
            }
        }
    }
}

/**
 * Step 3: Authentic NPCI 6-Digit UPI PIN Pad (exact match to user's uploaded PIN screen!).
 */
@Composable
private fun AuthenticUpiPinScreen(
    bank: BankAccountOption,
    payeeName: String,
    amount: Double,
    isProcessing: Boolean,
    onCancel: () -> Unit,
    onSubmitPin: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    var showPin by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgWhite)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // White top bar: Bank Name on left, UPI badge on right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(bank.pinHeaderName, color = Ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("UPI", color = Color(0xFF374151), fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, letterSpacing = 1.sp)
                Box(
                    modifier = Modifier
                        .size(width = 6.dp, height = 16.dp)
                        .background(Color(0xFFEA580C), RoundedCornerShape(2.dp)),
                )
                Box(
                    modifier = Modifier
                        .size(width = 6.dp, height = 16.dp)
                        .background(Color(0xFF15803D), RoundedCornerShape(2.dp)),
                )
            }
        }

        // Deep Navy NPCI Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(NpciNavyBar)
                .padding(horizontal = 18.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "To: $payeeName",
                color = Color.White,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(formatRupeeExact(amount), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }

        // Center PIN Slots
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (isProcessing) {
                CircularProgressIndicator(color = NpciNavyBar)
                Spacer(modifier = Modifier.height(14.dp))
                Text("Processing UPI payment...", color = NpciNavyBar, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "ENTER 6-DIGIT UPI PIN",
                        color = Muted,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp,
                        letterSpacing = 0.6.sp,
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showPin = !showPin }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            if (showPin) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = "Toggle PIN",
                            tint = NpciNavyBar,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            if (showPin) "HIDE" else "SHOW",
                            color = NpciNavyBar,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(34.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (i in 0 until 6) {
                        val filled = i < pin.length
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.width(30.dp),
                        ) {
                            Box(
                                modifier = Modifier.height(32.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (filled) {
                                    Text(
                                        text = if (showPin) pin[i].toString() else "\u25CF",
                                        color = Ink,
                                        fontSize = if (showPin) 22.sp else 16.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.5.dp)
                                    .background(if (filled) NpciNavyBar else Color(0xFFBDBDBD)),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(28.dp))
                Text(
                    text = "Safe Demo PIN Pad - enter any 6 digits & tap checkmark",
                    color = Muted,
                    fontSize = 11.5.sp,
                )
            }
        }

        // Authentic Custom Numeric Keypad (matching reference image!)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFFF3F6FA))
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
            )
            rows.forEach { r ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    r.forEach { digit ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = BgWhite,
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                                .clickable { if (!isProcessing && pin.length < 6) pin += digit },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(digit, color = Ink, fontSize = 23.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Backspace
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xFFDDE8FA),
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .clickable {
                            if (!isProcessing) {
                                if (pin.isNotEmpty()) pin = pin.dropLast(1) else onCancel()
                            }
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = "Delete", tint = Ink)
                    }
                }
                // Zero
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = BgWhite,
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .clickable { if (!isProcessing && pin.length < 6) pin += "0" },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("0", color = Ink, fontSize = 23.sp, fontWeight = FontWeight.Medium)
                    }
                }
                // Submit Checkmark
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (pin.length == 6) NpciNavyBar else Color(0xFFDDE8FA),
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .clickable { if (!isProcessing && pin.length == 6) onSubmitPin() },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = "Confirm PIN",
                            tint = if (pin.length == 6) Color.White else Muted,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PaymentReceiptScreen(
    tx: FlowPayTx,
    nowMs: Long,
    onDone: () -> Unit,
) {
    val txTimeMs = effectiveTimestampMs(tx, nowMs)
    val fullDate = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH).format(Date(txTimeMs))
    val (statusIcon, statusColor, heading) = when (tx.status) {
        "Failed" -> Triple(Icons.Rounded.Cancel, FailedRed, "Payment Failed")
        "Pending" -> Triple(Icons.Rounded.Schedule, PendingAmber, "Payment Pending")
        "Refunded" -> Triple(Icons.Rounded.Refresh, PrimaryBlue, "Refund Credited")
        else -> Triple(Icons.Rounded.CheckCircle, VerifiedGreen, "Payment Successful")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgWhite)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(26.dp))
        Icon(statusIcon, contentDescription = null, tint = statusColor, modifier = Modifier.size(58.dp))
        Spacer(modifier = Modifier.height(10.dp))
        Text(heading, color = Ink, fontWeight = FontWeight.Bold, fontSize = 22.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "To ${tx.payeeName} (${tx.vpa})",
            color = Muted,
            fontSize = 13.5.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(14.dp))
        Text(formatRupeeExact(tx.amount), color = Ink, fontWeight = FontWeight.Bold, fontSize = 40.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Text(fullDate, color = Muted, fontSize = 13.sp)

        Spacer(modifier = Modifier.height(22.dp))

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = BgWhite,
            border = BorderStroke(1.dp, DividerColor),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color(tx.bankAccentHex)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(tx.bankShortCode.take(3), color = Color.White, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("${tx.bankName} ${tx.bankMasked}", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                }
                HorizontalDivider(color = DividerColor)
                ReceiptDetailRow("UPI transaction ID (UTR)", tx.utr, mono = true)
                ReceiptDetailRow("Payment mode", "UPI")
                ReceiptDetailRow("Beneficiary", "${tx.payeeName}\n${tx.vpa}")
                ReceiptDetailRow("From", "Subir Chatterjee (subir.c@oksbi)")
                ReceiptDetailRow("Status", tx.status)
            }
        }

        Spacer(modifier = Modifier.height(26.dp))

        Button(
            onClick = onDone,
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Text("Done", fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
        }
        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun ReceiptDetailRow(label: String, value: String, mono: Boolean = false) {
    Column {
        Text(label, color = Muted, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            color = Ink,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        )
    }
}

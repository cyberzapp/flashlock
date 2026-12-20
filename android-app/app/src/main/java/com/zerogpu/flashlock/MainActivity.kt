package com.zerogpu.flashlock

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ImageSearch
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.zerogpu.flashlock.data.FlashlockStateStore
import com.zerogpu.flashlock.data.FlashlockUiState
import com.zerogpu.flashlock.network.FlashlockApiClient
import com.zerogpu.flashlock.service.FlashlockOverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val ObsidianBlack = Color(0xFF000000)
private val SurfaceDark = Color(0xFF14161B)
private val SurfaceGlass = Color(0xFF1A1E29)
private val BorderSubtle = Color(0xFF283044)
private val CobaltPrimary = Color(0xFF2B59FF)
private val TextPrimary = Color(0xFFF5F7FA)
private val TextSecondary = Color(0xFF94A3B8)
private val EmeraldReady = Color(0xFF34D399)

private val FlashlockColorScheme = darkColorScheme(
    primary = CobaltPrimary,
    background = ObsidianBlack,
    surface = SurfaceDark,
    onPrimary = Color.White,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
)

data class PermissionSnapshot(
    val hasMic: Boolean = false,
    val hasOverlay: Boolean = false,
    val hasNotifAccess: Boolean = false,
    val hasAccessibility: Boolean = false,
    val hasRuntimeAlertsAndMedia: Boolean = false,
) {
    val grantedCount: Int
        get() = listOf(
            hasMic,
            hasOverlay,
            hasNotifAccess,
            hasAccessibility,
            hasRuntimeAlertsAndMedia,
        ).count { it }

    val allReady: Boolean
        get() = grantedCount == 5
}

class MainActivity : ComponentActivity() {

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            FlashlockOverlayService.startWithProjection(this, result.resultCode, data)
            // Auto-minimize on Cast: immediately drop to Home Screen so only the Blue Silk Orb floats!
            moveTaskToBack(true)
        } else {
            Toast.makeText(
                this,
                "Screen cast declined - starting voice-only guardian",
                Toast.LENGTH_SHORT,
            ).show()
            FlashlockOverlayService.startMicOnly(this)
            if (Settings.canDrawOverlays(this)) {
                moveTaskToBack(true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK

        setContent {
            MaterialTheme(colorScheme = FlashlockColorScheme) {
                FlashlockSanctuaryScreen(
                    onRequestStartCast = { requestScreenCastAndStart() },
                    onStopSession = { FlashlockOverlayService.stopService(this) },
                    onLaunchEmergencyPortal = { launchEmergencyPortalFromApp() },
                )
            }
        }
    }

    private fun requestScreenCastAndStart() {
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mpManager.createScreenCaptureIntent())
    }

    private fun launchEmergencyPortalFromApp() {
        val utrs = FlashlockStateStore.buildUtrCsv()
        val amount = FlashlockStateStore.buildTotalDisputedAmount()
        val vpa = FlashlockStateStore.buildPrimaryVpa()
        val summary = FlashlockStateStore.buildFormalComplaint()

        if (utrs.isBlank() || amount <= 0.0) {
            Toast.makeText(
                this,
                "No verified transactions captured yet. Open FlowPay or pick a receipt first.",
                Toast.LENGTH_LONG,
            ).show()
            return
        }

        FlashlockStateStore.setFrozenLocked(true)
        FlashlockStateStore.setAutofillArmed(false)

        val baseUri = Uri.parse(FlashlockStateStore.state.value.targetPortalUrl)
        val uriBuilder = baseUri.buildUpon()
        if (baseUri.getQueryParameter("mode") == null) uriBuilder.appendQueryParameter("mode", "form")
        if (baseUri.getQueryParameter("autofill") == null) uriBuilder.appendQueryParameter("autofill", "1")
        uriBuilder.appendQueryParameter("utrs", utrs)
        uriBuilder.appendQueryParameter("amount", FlashlockStateStore.formatAmountPlain(amount))
        if (vpa.isNotBlank()) uriBuilder.appendQueryParameter("vpa", vpa)
        uriBuilder.appendQueryParameter("summary", summary)

        val finalUri = uriBuilder.build()
        val chromeIntent = Intent(Intent.ACTION_VIEW, finalUri).apply {
            setPackage("com.android.chrome")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        try {
            startActivity(chromeIntent)
        } catch (_: Exception) {
            startActivity(
                Intent(Intent.ACTION_VIEW, finalUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FlashlockSanctuaryScreen(
    onRequestStartCast: () -> Unit,
    onStopSession: () -> Unit,
    onLaunchEmergencyPortal: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by FlashlockStateStore.state.collectAsState()

    var permSnapshot by remember { mutableStateOf(readPermissionsSnapshot(context)) }
    var showPermissionsSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permSnapshot = readPermissionsSnapshot(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Live ConnectivityManager monitor in Sanctuary UI so offline/online banner updates immediately!
    DisposableEffect(context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetwork
        val initOnline = active != null &&
            cm.getNetworkCapabilities(active)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        if (!initOnline) {
            FlashlockStateStore.setNetworkState(false, "No internet connection - waiting to reconnect...")
        }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                FlashlockStateStore.setNetworkState(true, "")
            }

            override fun onLost(network: Network) {
                val cur = cm.activeNetwork
                val stillOk = cur != null &&
                    cm.getNetworkCapabilities(cur)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                if (!stillOk) {
                    FlashlockStateStore.setNetworkState(false, "No internet connection - waiting to reconnect...")
                }
            }
        }
        try {
            cm.registerNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                cb,
            )
        } catch (_: Exception) {
        }
        onDispose {
            try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        }
    }

    // User-selected receipt sharing (privacy-first single-image picker, no blanket gallery access needed)
    val receiptPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val ok = scanSelectedReceiptUri(context, uri)
                Toast.makeText(
                    context,
                    if (ok) "Selected receipt sent for UTR consensus" else "Could not decode selected receipt",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permSnapshot = readPermissionsSnapshot(context)
    }

    val requestCoreRuntimePermissions: () -> Unit = {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
                add(Manifest.permission.READ_MEDIA_IMAGES)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
        runtimePermLauncher.launch(perms)
    }

    val handleTapToTalk: () -> Unit = {
        permSnapshot = readPermissionsSnapshot(context)
        when {
            !permSnapshot.hasMic -> {
                requestCoreRuntimePermissions()
                showPermissionsSheet = true
            }
            !permSnapshot.hasOverlay -> {
                showPermissionsSheet = true
            }
            else -> {
                onRequestStartCast()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 22.dp, vertical = 14.dp),
    ) {
        // 1. Top Bar: Left "Flashlock" + Right Shield status pill & circular 38dp settings icon
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Flashlock",
                color = TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Shield permissions pill ("Ready" or "3/5")
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SurfaceGlass,
                    border = BorderStroke(1.dp, BorderSubtle),
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable {
                            permSnapshot = readPermissionsSnapshot(context)
                            showPermissionsSheet = true
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = "Protection Readiness",
                            tint = if (permSnapshot.allReady) EmeraldReady else CobaltPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (permSnapshot.allReady) "Ready" else "${permSnapshot.grantedCount}/5",
                            color = TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                // Circular 38dp settings icon button (Icons.Rounded.Tune)
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(SurfaceGlass)
                        .border(1.dp, BorderSubtle, CircleShape)
                        .clickable { showSettingsSheet = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "Endpoints and Case Tools",
                        tint = TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Network resilience status banner (visible immediately when internet drops or reconnects)
        if (!uiState.isNetworkAvailable || uiState.networkStatusText.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = SurfaceGlass,
                border = BorderStroke(
                    1.dp,
                    if (uiState.isNetworkAvailable) EmeraldReady.copy(alpha = 0.6f) else Color(0xFFEF4444).copy(alpha = 0.65f),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(top = 52.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (uiState.isNetworkAvailable) Icons.Rounded.CheckCircle else Icons.Rounded.WifiOff,
                        contentDescription = null,
                        tint = if (uiState.isNetworkAvailable) EmeraldReady else Color(0xFFF87171),
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = uiState.networkStatusText.ifBlank { "No internet connection - waiting to reconnect..." },
                        color = TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        // 2. Center Stage: 216dp Pure Blue Silk Mist Orb + Calm Sanctuary Prompt
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SilkVoiceOrbCompose(
                userAudioLevel = uiState.userAudioLevel,
                aiAudioLevel = uiState.aiAudioLevel,
                isPillMode = false,
                width = 216.dp,
                height = 216.dp,
                modifier = Modifier.clickable {
                    if (!uiState.isGuardianActive) handleTapToTalk()
                },
            )

            Spacer(modifier = Modifier.height(28.dp))

            val headlineText = if (uiState.isGuardianActive && uiState.aiTranscript.isNotBlank()) {
                uiState.aiTranscript
            } else {
                uiState.calmPrompt
            }

            Text(
                text = headlineText,
                color = TextPrimary,
                fontSize = if (uiState.isGuardianActive && uiState.aiTranscript.isNotBlank()) 17.sp else 24.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp),
            )

            Spacer(modifier = Modifier.height(10.dp))

            val sublineText = if (uiState.isGuardianActive) {
                val fraudCount = uiState.transactions.count { it.selectedForFreeze }
                if (fraudCount > 0) {
                    "$fraudCount suspicious transfer(s) isolated - say \"Freeze it\""
                } else {
                    uiState.liveStatus
                }
            } else {
                "Tap once and speak in Bengali, Hindi, or English."
            }

            Text(
                text = sublineText,
                color = TextSecondary,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // 3. Bottom Dock: Full-width #2B59FF "Tap to Talk" pill when idle; 5-element Gemini-Live dock when live
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = uiState.isGuardianActive,
                transitionSpec = {
                    fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                },
                label = "BottomDockMorph",
            ) { isLive ->
                if (!isLive) {
                    Button(
                        onClick = handleTapToTalk,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CobaltPrimary,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Tap to Talk",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    LiveFiveElementDockCompose(
                        uiState = uiState,
                        onOpenChatTap = {
                            FlashlockOverlayService.openFloatingChat(context)
                            (context as? Activity)?.moveTaskToBack(true)
                        },
                        onAddScanTap = {
                            scope.launch {
                                val ok = scanLatestScreenshot(context)
                                Toast.makeText(
                                    context,
                                    if (ok) "Scanning latest screenshot..." else "Grant Photos/Media permission first",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        onFreezeTap = {
                            scope.launch(Dispatchers.IO) {
                                FlashlockApiClient.pushFreezePacketToBackend("Manual freeze from sanctuary dock")
                            }
                            onLaunchEmergencyPortal()
                        },
                        onOrbTap = {
                            onRequestStartCast()
                        },
                        onMicToggle = {
                            FlashlockStateStore.setMicMuted(!uiState.isMicMuted)
                        },
                        onCloseTap = {
                            onStopSession()
                        },
                    )
                }
            }
        }
    }

    if (showPermissionsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = {
                permSnapshot = readPermissionsSnapshot(context)
                showPermissionsSheet = false
            },
            sheetState = sheetState,
            containerColor = SurfaceDark,
            contentColor = TextPrimary,
        ) {
            PermissionsSheetContent(
                snapshot = permSnapshot,
                onRequestRuntimePerms = requestCoreRuntimePermissions,
                onOpenOverlaySettings = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    )
                    context.startActivity(intent)
                },
                onOpenNotificationAccess = {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                },
                onOpenAccessibility = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                onOpenAppInfo = {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${context.packageName}"),
                    )
                    context.startActivity(intent)
                },
            )
        }
    }

    if (showSettingsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = sheetState,
            containerColor = SurfaceDark,
            contentColor = TextPrimary,
        ) {
            EndpointsAndToolsSheetContent(
                uiState = uiState,
                onSaveEndpoints = { backend, portal ->
                    FlashlockStateStore.updateEndpoints(backend, portal)
                    Toast.makeText(context, "Endpoints updated", Toast.LENGTH_SHORT).show()
                },
                onScanScreenshot = {
                    scope.launch {
                        val ok = scanLatestScreenshot(context)
                        Toast.makeText(
                            context,
                            if (ok) "Latest screenshot sent for UTR consensus" else "No screenshot or permission missing",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                onPickReceiptImage = {
                    receiptPickerLauncher.launch("image/*")
                },
                onResetCase = {
                    scope.launch {
                        FlashlockApiClient.resetSession()
                        Toast.makeText(context, "Session wiped from RAM", Toast.LENGTH_SHORT).show()
                    }
                },
                onOpenEvidencePdf = { docketId ->
                    val pdfUrl = "${uiState.backendBaseUrl.trimEnd('/')}/api/download/$docketId.pdf"
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(pdfUrl)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            },
                        )
                    } catch (_: Exception) {
                        Toast.makeText(context, "No browser/PDF viewer available", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }
}

@Composable
private fun LiveFiveElementDockCompose(
    uiState: FlashlockUiState,
    onOpenChatTap: () -> Unit,
    onAddScanTap: () -> Unit,
    onFreezeTap: () -> Unit,
    onOrbTap: () -> Unit,
    onMicToggle: () -> Unit,
    onCloseTap: () -> Unit,
) {
    val hasFraud = uiState.transactions.any { it.selectedForFreeze }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (uiState.spokenTranscript.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = SurfaceDark.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, BorderSubtle),
            ) {
                Text(
                    text = uiState.spokenTranscript.takeLast(140),
                    color = TextSecondary,
                    fontSize = 12.5.sp,
                    fontStyle = FontStyle.Italic,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = SurfaceDark,
            border = BorderStroke(1.dp, BorderSubtle),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DockCircleIconButton(
                    icon = Icons.Rounded.ChatBubbleOutline,
                    description = "Open Floating Text Chat",
                    highlighted = false,
                    onClick = onOpenChatTap,
                )

                DockCircleIconButton(
                    icon = Icons.Rounded.Add,
                    description = "Scan Latest Screenshot",
                    highlighted = false,
                    onClick = onAddScanTap,
                )

                DockCircleIconButton(
                    icon = Icons.Rounded.ArrowUpward,
                    description = "Emergency Freeze and Launch Portal",
                    highlighted = hasFraud,
                    onClick = onFreezeTap,
                )

                SilkVoiceOrbCompose(
                    userAudioLevel = uiState.userAudioLevel,
                    aiAudioLevel = uiState.aiAudioLevel,
                    isPillMode = true,
                    width = 92.dp,
                    height = 50.dp,
                    modifier = Modifier.clickable { onOrbTap() },
                )

                DockCircleIconButton(
                    icon = if (uiState.isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    description = "Toggle Microphone",
                    highlighted = false,
                    mutedTint = uiState.isMicMuted,
                    onClick = onMicToggle,
                )

                DockCircleIconButton(
                    icon = Icons.Rounded.Close,
                    description = "End Session",
                    highlighted = false,
                    onClick = onCloseTap,
                )
            }
        }
    }
}

@Composable
private fun DockCircleIconButton(
    icon: ImageVector,
    description: String,
    highlighted: Boolean,
    mutedTint: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = when {
        highlighted -> CobaltPrimary
        mutedTint -> Color(0xFF2A3348)
        else -> Color(0xFF1F2430)
    }
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(bg)
            .border(
                1.dp,
                if (highlighted) Color(0xFF60A5FA) else Color(0xFF2E374B),
                CircleShape,
            )
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = Color.White,
            modifier = Modifier.size(19.dp),
        )
    }
}

/**
 * Pure Blue Silk Mist Voice Orb (Jetpack Compose Canvas).
 *
 * STRICTLY BLUE ONLY - NEVER switches to red or green and NEVER draws flat wave stripes.
 * Clips to a crisp circle or horizontal capsule with a soft outer periwinkle bloom
 * (#664F8BFF -> Transparent), linear blue base (#2A58FF -> #3B93FF -> #5468FF or
 * #0A1124 -> #1D5BFF -> #7EC8FF in pill mode), and 5 softly-feathered Lissajous-orbiting
 * RadialGradient mist clouds breathing smoothly with maxOf(userAudioLevel, aiAudioLevel).
 */
@Composable
fun SilkVoiceOrbCompose(
    userAudioLevel: Float,
    aiAudioLevel: Float,
    isPillMode: Boolean,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val targetEnergy = max(userAudioLevel, aiAudioLevel).coerceIn(0f, 1f)
    var phase by remember { mutableFloatStateOf(0f) }
    var smoothEnergy by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(targetEnergy) {
        // Keep smoothEnergy responsive to latest targetEnergy inside the 60fps loop
    }

    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = now
                val currentTarget = max(
                    FlashlockStateStore.state.value.userAudioLevel,
                    FlashlockStateStore.state.value.aiAudioLevel,
                ).coerceIn(0f, 1f)
                smoothEnergy += (currentTarget - smoothEnergy) * min(1f, dt * 11f)
                phase += dt * (0.95f + smoothEnergy * 2.55f)
            }
        }
    }

    val cloudColors = remember {
        listOf(
            Color(0xCC5B6CFF),
            Color(0xCC4DB8FF),
            Color(0xB82553FA),
            Color(0x99A6E1FF),
            Color(0x66E0F4FF),
        )
    }
    val freqX = remember { floatArrayOf(1.13f, 0.87f, 1.41f, 0.73f, 1.29f) }
    val freqY = remember { floatArrayOf(0.91f, 1.27f, 0.79f, 1.37f, 1.03f) }
    val phaseShift = remember { floatArrayOf(0.0f, 1.3f, 2.6f, 3.9f, 5.1f) }
    val radiusScale = remember { floatArrayOf(0.76f, 0.70f, 0.82f, 0.64f, 0.54f) }

    Canvas(
        modifier = Modifier
            .size(width = width, height = height)
            .then(modifier),
    ) {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val cy = h * 0.5f

        // 1. Soft outer periwinkle bloom (#664F8BFF -> Transparent)
        val bloomRadius = max(w, h) * (0.53f + smoothEnergy * 0.06f)
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.50f to Color(0x664F8BFF),
                    0.82f to Color(0x224F8BFF),
                    1.00f to Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = bloomRadius.coerceAtLeast(8f),
            ),
            radius = bloomRadius,
            center = Offset(cx, cy),
        )

        val inset = if (isPillMode) 3.dp.toPx() else 10.dp.toPx()
        val innerLeft = inset
        val innerTop = inset
        val innerW = (w - inset * 2f).coerceAtLeast(4f)
        val innerH = (h - inset * 2f).coerceAtLeast(4f)
        val innerRect = Rect(innerLeft, innerTop, innerLeft + innerW, innerTop + innerH)

        val clip = Path().apply {
            if (isPillMode) {
                val r = innerH * 0.5f
                addRoundRect(RoundRect(innerRect, CornerRadius(r, r)))
            } else {
                addOval(innerRect)
            }
        }

        clipPath(clip) {
            // 2. Base linear blue gradient
            val baseBrush = if (isPillMode) {
                Brush.linearGradient(
                    colors = listOf(Color(0xFF0A1124), Color(0xFF1D5BFF), Color(0xFF7EC8FF)),
                    start = Offset(innerRect.left, innerRect.top),
                    end = Offset(innerRect.right, innerRect.bottom),
                )
            } else {
                Brush.linearGradient(
                    colors = listOf(Color(0xFF2A58FF), Color(0xFF3B93FF), Color(0xFF5468FF)),
                    start = Offset(innerRect.left, innerRect.top),
                    end = Offset(innerRect.right, innerRect.bottom),
                )
            }
            drawRect(
                brush = baseBrush,
                topLeft = Offset(innerRect.left, innerRect.top),
                size = Size(innerW, innerH),
            )

            // 3. Five softly-feathered Lissajous-orbiting RadialGradient mist clouds
            val ampX = innerW * (0.24f + smoothEnergy * 0.12f)
            val ampY = innerH * (0.24f + smoothEnergy * 0.12f)
            val minDim = min(innerW, innerH)

            for (i in 0 until 5) {
                val ox = cx + sin(phase * freqX[i] + phaseShift[i]) * ampX
                val oy = cy + cos(phase * freqY[i] + phaseShift[i] * 0.85f) * ampY
                val cRadius = (minDim * radiusScale[i] * (1f + smoothEnergy * 0.28f)).coerceAtLeast(8f)

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(cloudColors[i], Color.Transparent),
                        center = Offset(ox, oy),
                        radius = cRadius,
                    ),
                    radius = cRadius,
                    center = Offset(ox, oy),
                )
            }
        }

        // Subtle glass rim
        if (isPillMode) {
            val r = innerH * 0.5f
            drawRoundRect(
                color = Color(0x38A8D8FF),
                topLeft = Offset(innerRect.left, innerRect.top),
                size = Size(innerW, innerH),
                cornerRadius = CornerRadius(r, r),
                style = Stroke(width = 1.dp.toPx()),
            )
        } else {
            drawCircle(
                color = Color(0x38A8D8FF),
                radius = min(innerW, innerH) * 0.5f,
                center = Offset(cx, cy),
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

@Composable
private fun PermissionsSheetContent(
    snapshot: PermissionSnapshot,
    onRequestRuntimePerms: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Guardian Readiness",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
        )
        Text(
            text = "Grant once before your live demo so Flashlock floats over every app and taps buttons hands-free.",
            fontSize = 13.sp,
            color = TextSecondary,
        )

        PermissionRowItem(
            title = "Microphone, Alerts & Media",
            subtitle = "16kHz voice duplex, status bar notice, and screenshot scan",
            granted = snapshot.hasMic && snapshot.hasRuntimeAlertsAndMedia,
            onClick = onRequestRuntimePerms,
        )
        PermissionRowItem(
            title = "Display Over Other Apps",
            subtitle = "Floating Blue Silk Orb over FlowPay, Messages, and Chrome",
            granted = snapshot.hasOverlay,
            onClick = onOpenOverlaySettings,
        )
        PermissionRowItem(
            title = "Notification Access",
            subtitle = "Instant sub-millisecond bank & UPI debit capture",
            granted = snapshot.hasNotifAccess,
            onClick = onOpenNotificationAccess,
        )
        PermissionRowItem(
            title = "Hands-Free Accessibility",
            subtitle = "Autonomous Next / Preview / Submit tapping on the portal",
            granted = snapshot.hasAccessibility,
            onClick = onOpenAccessibility,
        )

        OutlinedButton(
            onClick = onOpenAppInfo,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Rounded.Security,
                contentDescription = null,
                tint = TextSecondary,
                modifier = Modifier.size(17.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "App Info (Allow Restricted Settings on Android 14-16)",
                color = TextSecondary,
                fontSize = 12.5.sp,
            )
        }
    }
}

@Composable
private fun PermissionRowItem(
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceGlass,
        border = BorderStroke(1.dp, if (granted) EmeraldReady.copy(alpha = 0.4f) else BorderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable { onClick() },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = TextSecondary,
                    fontSize = 12.sp,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = if (granted) EmeraldReady else TextSecondary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun EndpointsAndToolsSheetContent(
    uiState: FlashlockUiState,
    onSaveEndpoints: (String, String) -> Unit,
    onScanScreenshot: () -> Unit,
    onPickReceiptImage: () -> Unit,
    onResetCase: () -> Unit,
    onOpenEvidencePdf: (String) -> Unit,
) {
    var backendInput by remember(uiState.backendBaseUrl) { mutableStateOf(uiState.backendBaseUrl) }
    var portalInput by remember(uiState.targetPortalUrl) { mutableStateOf(uiState.targetPortalUrl) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Endpoints & Case Controls",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
        )

        OutlinedTextField(
            value = backendInput,
            onValueChange = { backendInput = it },
            label = { Text("Backend URL (adb reverse tcp:8000 tcp:8000)") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CobaltPrimary,
                unfocusedBorderColor = BorderSubtle,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = portalInput,
            onValueChange = { portalInput = it },
            label = { Text("Cyber Crime Portal Replica URL") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CobaltPrimary,
                unfocusedBorderColor = BorderSubtle,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        Button(
            onClick = { onSaveEndpoints(backendInput, portalInput) },
            colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Save Endpoints", fontWeight = FontWeight.SemiBold)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onScanScreenshot,
                border = BorderStroke(1.dp, BorderSubtle),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.ImageSearch, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Scan Screenshot", fontSize = 12.5.sp)
            }

            OutlinedButton(
                onClick = onResetCase,
                border = BorderStroke(1.dp, BorderSubtle),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Wipe Session", fontSize = 12.5.sp)
            }
        }

        OutlinedButton(
            onClick = onPickReceiptImage,
            border = BorderStroke(1.dp, BorderSubtle),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Share Specific Receipt Image (Privacy-First)", fontSize = 12.5.sp)
        }

        if (uiState.lastDocketId.isNotBlank()) {
            Button(
                onClick = { onOpenEvidencePdf(uiState.lastDocketId) },
                colors = ButtonDefaults.buttonColors(containerColor = SurfaceGlass, contentColor = TextPrimary),
                border = BorderStroke(1.dp, CobaltPrimary.copy(alpha = 0.7f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Description,
                    contentDescription = null,
                    tint = CobaltPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Open Police Evidence PDF (${uiState.lastDocketId})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (uiState.transactions.isNotEmpty()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Captured Transactions (${uiState.transactions.size})",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
            )
            uiState.transactions.forEach { tx ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = SurfaceGlass,
                    border = BorderStroke(
                        1.dp,
                        if (tx.selectedForFreeze) CobaltPrimary.copy(alpha = 0.6f) else BorderSubtle,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { FlashlockStateStore.toggleTransactionSelection(tx.utr) },
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${tx.payee} - ${FlashlockStateStore.formatInrExact(tx.amount)}",
                                color = TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "UTR ${tx.utr} (${if (tx.selectedForFreeze) "Flagged" else "Excluded - ${tx.status}"})",
                                color = TextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun readPermissionsSnapshot(context: Context): PermissionSnapshot {
    val hasMic = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED

    val hasOverlay = Settings.canDrawOverlays(context)

    val enabledListeners = Settings.Secure.getString(
        context.contentResolver,
        "enabled_notification_listeners",
    ).orEmpty()
    val hasNotifAccess = enabledListeners.contains(context.packageName)

    val enabledA11y = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ).orEmpty()
    val hasA11y = enabledA11y.contains(context.packageName) ||
        FlashlockStateStore.state.value.accessibilityConnected

    val hasAlertsAndMedia = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_IMAGES,
            ) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
    }

    return PermissionSnapshot(
        hasMic = hasMic,
        hasOverlay = hasOverlay,
        hasNotifAccess = hasNotifAccess,
        hasAccessibility = hasA11y,
        hasRuntimeAlertsAndMedia = hasAlertsAndMedia,
    )
}

/**
 * 1-Tap Screenshot Scan: queries MediaStore.Images.Media.EXTERNAL_CONTENT_URI sorted by
 * DATE_ADDED DESC, downscales max edge to 1080px JPEG, and sends to FlashlockApiClient.sendScreenFrame(b64).
 */
private suspend fun scanLatestScreenshot(context: Context): Boolean = withContext(Dispatchers.IO) {
    val hasPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_MEDIA_IMAGES,
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
    }
    if (!hasPerm) return@withContext false

    val projection = arrayOf(MediaStore.Images.Media._ID)
    val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
    val uri: Uri = context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        projection,
        null,
        null,
        sortOrder,
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID))
            ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        } else {
            null
        }
    } ?: return@withContext false

    val rawBitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream)
    } ?: return@withContext false

    val maxEdge = max(rawBitmap.width, rawBitmap.height)
    val scaled = if (maxEdge > 1080) {
        val ratio = 1080f / maxEdge.toFloat()
        Bitmap.createScaledBitmap(
            rawBitmap,
            (rawBitmap.width * ratio).toInt().coerceAtLeast(1),
            (rawBitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    } else {
        rawBitmap
    }

    val baos = ByteArrayOutputStream(96 * 1024)
    scaled.compress(Bitmap.CompressFormat.JPEG, 78, baos)
    if (scaled !== rawBitmap) scaled.recycle()
    rawBitmap.recycle()

    val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    FlashlockApiClient.sendScreenFrame(b64)
    true
}

private suspend fun scanSelectedReceiptUri(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
    val rawBitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream)
    } ?: return@withContext false

    val maxEdge = max(rawBitmap.width, rawBitmap.height)
    val scaled = if (maxEdge > 1080) {
        val ratio = 1080f / maxEdge.toFloat()
        Bitmap.createScaledBitmap(
            rawBitmap,
            (rawBitmap.width * ratio).toInt().coerceAtLeast(1),
            (rawBitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    } else {
        rawBitmap
    }

    val baos = ByteArrayOutputStream(96 * 1024)
    scaled.compress(Bitmap.CompressFormat.JPEG, 78, baos)
    if (scaled !== rawBitmap) scaled.recycle()
    rawBitmap.recycle()

    val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    FlashlockApiClient.sendScreenFrame(b64)
    true
}

package com.zerogpu.flowpay

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

data class ParsedUpiQr(
    val vpa: String,
    val payeeName: String,
    val presetAmount: String = "",
)

fun parseUpiQrPayload(raw: String): ParsedUpiQr? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    if (text.startsWith("upi://", ignoreCase = true)) {
        val uri = try { Uri.parse(text) } catch (_: Exception) { return null }
        val pa = uri.getQueryParameter("pa")?.trim().orEmpty()
        if (pa.isBlank() || !pa.contains("@")) return null
        val pn = uri.getQueryParameter("pn")?.trim().orEmpty().ifBlank { pa.substringBefore("@") }
        val am = uri.getQueryParameter("am")?.trim().orEmpty()
        return ParsedUpiQr(vpa = pa, payeeName = pn, presetAmount = am)
    }
    if (text.contains("@") && !text.contains(" ")) {
        return ParsedUpiQr(vpa = text, payeeName = text.substringBefore("@"))
    }
    return null
}

@androidx.annotation.OptIn(ExperimentalGetImage::class)
@Composable
fun QrScannerScreen(
    onClose: () -> Unit,
    onUpiQrScanned: (ParsedUpiQr) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var torchEnabled by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var alreadyDecoded by remember { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPerm = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPerm) {
            permLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember { BarcodeScanning.getClient() }
    DisposableEffect(Unit) {
        onDispose {
            try { scanner.close() } catch (_: Exception) {}
            analyzerExecutor.shutdown()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (hasCameraPerm) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener({
                        try {
                            val cameraProvider = cameraProviderFuture.get()
                            val preview = Preview.Builder().build().also {
                                it.setSurfaceProvider(previewView.surfaceProvider)
                            }
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                            analysis.setAnalyzer(analyzerExecutor) { imageProxy ->
                                val mediaImage = imageProxy.image
                                if (mediaImage == null || alreadyDecoded) {
                                    imageProxy.close()
                                    return@setAnalyzer
                                }
                                val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                                scanner.process(input)
                                    .addOnSuccessListener { barcodes ->
                                        for (bc in barcodes) {
                                            val rawVal = bc.rawValue ?: continue
                                            val parsed = parseUpiQrPayload(rawVal)
                                            if (parsed != null && !alreadyDecoded) {
                                                alreadyDecoded = true
                                                previewView.post { onUpiQrScanned(parsed) }
                                                break
                                            }
                                        }
                                    }
                                    .addOnCompleteListener { imageProxy.close() }
                            }
                            cameraProvider.unbindAll()
                            boundCamera = cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                analysis,
                            )
                        } catch (e: Exception) {
                            Log.e("FlowPayQR", "CameraX bind error: ${e.message}")
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                },
            )
        } else {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
                Text(
                    "Camera permission is required to scan live UPI QR codes.",
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    fontSize = 15.sp,
                )
                Button(
                    onClick = { permLauncher.launch(Manifest.permission.CAMERA) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A73E8)),
                ) {
                    Text("Allow Camera")
                }
            }
        }

        // Crisp UPI scanner viewfinder corner brackets
        Canvas(
            modifier = Modifier
                .size(250.dp)
                .align(Alignment.Center),
        ) {
            val len = 34.dp.toPx()
            val stroke = 4.5.dp.toPx()
            val w = size.width
            val h = size.height
            val col = Color(0xFF60A5FA)
            // Top-left
            drawLine(col, Offset(0f, 0f), Offset(len, 0f), stroke, StrokeCap.Round)
            drawLine(col, Offset(0f, 0f), Offset(0f, len), stroke, StrokeCap.Round)
            // Top-right
            drawLine(col, Offset(w, 0f), Offset(w - len, 0f), stroke, StrokeCap.Round)
            drawLine(col, Offset(w, 0f), Offset(w, len), stroke, StrokeCap.Round)
            // Bottom-left
            drawLine(col, Offset(0f, h), Offset(len, h), stroke, StrokeCap.Round)
            drawLine(col, Offset(0f, h), Offset(0f, h - len), stroke, StrokeCap.Round)
            // Bottom-right
            drawLine(col, Offset(w, h), Offset(w - len, h), stroke, StrokeCap.Round)
            drawLine(col, Offset(w, h), Offset(w, h - len), stroke, StrokeCap.Round)
        }

        // Top controls (Close + Torch)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close scanner", tint = Color.White)
            }
            Text("Scan any UPI QR", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            IconButton(
                onClick = {
                    torchEnabled = !torchEnabled
                    boundCamera?.cameraControl?.enableTorch(torchEnabled)
                },
                modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape),
            ) {
                Icon(
                    if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                    contentDescription = "Flashlight",
                    tint = Color.White,
                )
            }
        }

        // Bottom caption + quick stage fallback button
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 22.dp)
                .align(Alignment.BottomCenter),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color.Black.copy(alpha = 0.65f),
            ) {
                Text(
                    "Point camera at any BharatQR / UPI QR code",
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            OutlinedButton(
                onClick = {
                    onUpiQrScanned(
                        ParsedUpiQr(
                            vpa = "cbi.escrow99@okaxis",
                            payeeName = "CBI Safe Verification Desk",
                            presetAmount = "",
                        ),
                    )
                },
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.45f),
                    contentColor = Color.White,
                ),
            ) {
                Text("Simulate Fraud QR Scan (Stage Backup)", fontSize = 12.5.sp)
            }
        }
    }
}


package com.vertex.harbour.feature.session

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.SystemClock

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape

import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue

import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

import androidx.core.content.ContextCompat

import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage

import androidx.compose.runtime.key
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.vertex.harbour.core.ui.findActivity
import com.vertex.harbour.core.ui.hasCameraPermission
import com.vertex.harbour.core.ui.hasFrontCamera
import com.vertex.harbour.core.ui.openAppSettings
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun BarcodeScannerPreview(
    modifier: Modifier = Modifier,
    /** Which codes count. Register uses [ScanFormats.StoreBarcodes] and [ScanFormats.QrOnly]. */
    formats: ScanFormats = ScanFormats.All,
    onBarcodeDetected: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember { mutableStateOf(context.hasCameraPermission()) }
    // True once Android stops showing the permission dialog ("Don't ask again").
    var permanentlyDenied by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        val activity = context.findActivity()
        permanentlyDenied = !granted && activity != null &&
                !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
    }

    // Re-check when coming back from the system settings screen.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) hasCameraPermission = context.hasCameraPermission()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasFrontCamera = remember(context) { context.hasFrontCamera() }

    when {
        !hasFrontCamera -> {
            ScannerMessage(
                modifier = modifier,
                title = "Front camera unavailable",
                description = "This device does not have a front-facing camera."
            )
        }

        !hasCameraPermission && permanentlyDenied -> {
            ScannerMessage(
                modifier = modifier,
                title = "Camera access is off",
                description = "Turn on camera access for Harbour in Settings to scan items.",
                actionLabel = "Open settings",
                onAction = { context.openAppSettings() }
            )
        }

        !hasCameraPermission -> {
            ScannerMessage(
                modifier = modifier,
                title = "Camera access required",
                description = "Harbour needs camera access to scan item barcodes and QR labels.",
                actionLabel = "Allow camera access",
                onAction = {
                    permissionLauncher.launch(
                        Manifest.permission.CAMERA
                    )
                }
            )
        }

        else -> {
            // A new key rebuilds the camera, scanner and executor from scratch on retry.
            var attempt by remember { mutableStateOf(0) }
            key(attempt, formats) {
                ActiveBarcodeCamera(
                    modifier = modifier,
                    formats = formats,
                    onBarcodeDetected = onBarcodeDetected,
                    onRetry = { attempt++ },
                )
            }
        }
    }
}

@Composable
private fun ActiveBarcodeCamera(
    modifier: Modifier,
    formats: ScanFormats,
    onBarcodeDetected: (String) -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hint by remember { mutableStateOf<String?>(null) }
    var cameraFailed by remember { mutableStateOf(false) }

    // Configure supported barcode formats.
    val options = remember {
        val wanted = formats.mlKit
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(wanted.first(), *wanted.drop(1).toIntArray())
            .build()
    }

    // Create ML Kit scanner.
    val barcodeScanner = remember {
        BarcodeScanning.getClient(options)
    }

    // Configure CameraX.
    val cameraController = remember(context) {
        LifecycleCameraController(context).apply {
            cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA

            // Preview is always enabled by CameraX.
            // Enable image analysis for barcode scanning.
            setEnabledUseCases(
                CameraController.IMAGE_ANALYSIS
            )

            setImageAnalysisBackpressureStrategy(
                ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            )
        }
    }

    val analysisExecutor = remember {
        Executors.newSingleThreadExecutor()
    }

    val mainExecutor = remember(context) {
        ContextCompat.getMainExecutor(context)
    }

    // Always use the latest callback from Compose.
    val latestOnBarcodeDetected by rememberUpdatedState(
        onBarcodeDetected
    )

    DisposableEffect(
        cameraController,
        lifecycleOwner,
        barcodeScanner,
        analysisExecutor,
        mainExecutor
    ) {
        // Prevent multiple frames from starting ML Kit tasks simultaneously.
        val processingFrame = AtomicBoolean(false)

        var lastDetectedCode: String? = null
        var lastDetectedAt = 0L

        // Standard CameraX image analyzer.
        val analyzer = ImageAnalysis.Analyzer { imageProxy ->

            if (!processingFrame.compareAndSet(false, true)) {
                imageProxy.close()
                return@Analyzer
            }

            var bitmap: Bitmap? = null
            var rotationDegrees = 0

            // Convert the CameraX frame before releasing the ImageProxy.
            try {
                bitmap = imageProxy.toBitmap()
                rotationDegrees = imageProxy.imageInfo.rotationDegrees

            } catch (_: Exception) {
                // One bad frame: drop it and wait for the next. Only a failed start is shown.
                bitmap?.recycle()
                processingFrame.set(false)
                return@Analyzer

            } finally {
                // Release CameraX frame regardless of conversion success.
                imageProxy.close()
            }

            val frameBitmap = bitmap ?: run {
                processingFrame.set(false)
                return@Analyzer
            }

            // Create an ML Kit image from the converted bitmap.
            val inputImage = try {
                InputImage.fromBitmap(
                    frameBitmap,
                    rotationDegrees
                )
            } catch (_: Exception) {
                frameBitmap.recycle()
                processingFrame.set(false)
                return@Analyzer
            }

            // Run barcode recognition asynchronously.
            barcodeScanner.process(inputImage)

                .addOnSuccessListener(mainExecutor) { barcodes ->

                    val codes = barcodes
                        .mapNotNull { it.rawValue?.trim()?.takeIf { value -> value.isNotEmpty() } }
                        .distinct()

                    hint = if (codes.size > 1) "Several codes in view. Show one at a time." else null
                    val detectedCode = codes.singleOrNull()

                    if (detectedCode != null) {
                        val currentTime =
                            SystemClock.elapsedRealtime()

                        // Avoid repeatedly submitting the same barcode.
                        val isNewDetection =
                            detectedCode != lastDetectedCode ||
                                    currentTime - lastDetectedAt >= 1500L

                        if (isNewDetection) {
                            lastDetectedCode = detectedCode
                            lastDetectedAt = currentTime

                            latestOnBarcodeDetected(detectedCode)
                        }
                    }
                }

                // A failed recognition affects one frame only; the next frame tries again.
                .addOnCompleteListener(mainExecutor) {
                    // Release bitmap after ML Kit finishes.
                    if (!frameBitmap.isRecycled) {
                        frameBitmap.recycle()
                    }

                    processingFrame.set(false)
                }
        }

        try {
            // Register analyzer.
            cameraController.setImageAnalysisAnalyzer(
                analysisExecutor,
                analyzer
            )

            // Bind camera to the current Compose lifecycle.
            cameraController.bindToLifecycle(lifecycleOwner)

        } catch (_: Exception) {
            cameraFailed = true
        }

        onDispose {
            // Stop camera analysis and release resources.
            cameraController.clearImageAnalysisAnalyzer()
            cameraController.unbind()

            analysisExecutor.shutdown()

            barcodeScanner.close()
        }
    }

    if (cameraFailed) {
        ScannerMessage(
            modifier = modifier,
            title = "Couldn't start the camera",
            description = "Another app may be using it. Try again.",
            actionLabel = "Try again",
            onAction = onRetry,
        )
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    PreviewView(viewContext).apply {
                        scaleType =
                            PreviewView.ScaleType.FILL_CENTER

                        implementationMode =
                            PreviewView.ImplementationMode.COMPATIBLE

                        controller = cameraController
                    }
                },
                update = { previewView ->
                    previewView.controller = cameraController
                }
            )

            // Barcode positioning guide.
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(
                        width = 230.dp,
                        height = 125.dp
                    )
                    .border(
                        width = 2.dp,
                        color = Color.White,
                        shape = RoundedCornerShape(12.dp)
                    )
            )

            Text(
                text = hint ?: "Align item code inside the frame",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(12.dp)
                    .background(
                        Color.Black.copy(alpha = 0.65f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(
                        horizontal = 10.dp,
                        vertical = 6.dp
                    )
            )
        }
    }
}

@Composable
private fun ScannerMessage(
    modifier: Modifier,
    title: String,
    description: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )

        if (actionLabel != null && onAction != null) {
            Button(
                onClick = onAction,
                modifier = Modifier.padding(top = 12.dp)
            ) {
                Text(actionLabel)
            }
        }
    }
}

/** Which codes the camera reads. */
enum class ScanFormats(val mlKit: List<Int>) {
    /** Sessions: Harbour labels (Code 128), QR-tagged items, and store barcodes (for the "scan the label" hint). */
    All(listOf(Barcode.FORMAT_QR_CODE) + STORE_FORMATS),
    /** Register step 1: a box's own barcode only, so a QR is never taken for one. */
    StoreBarcodes(STORE_FORMATS),
    /** Register "Scan a QR code": the QR's content becomes the item's code. */
    QrOnly(listOf(Barcode.FORMAT_QR_CODE)),
}

private val STORE_FORMATS = listOf(
    Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E,
    Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39, Barcode.FORMAT_CODE_93, Barcode.FORMAT_CODABAR,
    Barcode.FORMAT_ITF,
)

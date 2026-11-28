package com.this_way_up.rabbit.ui.catalogue

import android.content.Context
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.food.Barcodes
import com.this_way_up.rabbit.ui.log.CompactField
import com.this_way_up.rabbit.ui.log.PrimarySmallButton
import com.this_way_up.rabbit.ui.log.SheetHintText
import com.this_way_up.rabbit.ui.theme.RabbitColors

private const val TAG = "BarcodeScanner"

/** What a barcode scan gave. */
internal sealed interface ScanOutcome {
    /** Something was read (or typed): [code] is it normalised, or null when it isn't a product barcode. */
    data class Scanned(val code: String?, val raw: String) : ScanOutcome
    /** The barcode reader couldn't be set up at all. */
    data object Failed : ScanOutcome
}

/** Product barcodes only: EAN-13, EAN-8, UPC-A and UPC-E. */
private val ProductFormats = intArrayOf(Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E)

/** A barcode as read, normalised the same way as typed ones and the server's (UPC-E expanded). */
private fun Barcode.code(): String? {
    val raw = rawValue?.trim().orEmpty()
    return if (format == Barcode.FORMAT_UPC_E) Barcodes.normaliseUpcE(raw) ?: Barcodes.normalise(raw) else Barcodes.normalise(raw)
}

/**
 * Rabbit's barcode scanner: the camera (CameraX) with ML Kit reading product barcodes on the phone, in the scanners'
 * shared look (see [ScannerLayout]), with the torch and a field to type the digits of a worn code. A code counts once
 * it's been read the same way twice in a row and its check digit is right, so a glimpse of a half-read code never
 * opens the wrong product. Pinch to zoom and tap to focus come with the camera view.
 *
 * Asks for the camera the first time; without it, typing the barcode still works. Closing it gives nothing.
 */
@Composable
internal fun BarcodeScannerDialog(onResult: (ScanOutcome) -> Unit, onDismiss: () -> Unit) {
    ScannerDialog(onDismiss) { context, permission -> BarcodeScreen(context, permission, onResult, onDismiss) }
}

@Composable
private fun BarcodeScreen(context: Context, permission: CameraPermission, onResult: (ScanOutcome) -> Unit, onDismiss: () -> Unit) {
    val latest by rememberUpdatedState(onResult)
    val haptics = LocalHapticFeedback.current
    val granted = permission.granted
    val camera = rememberScannerCamera(context, granted, CameraController.IMAGE_ANALYSIS)

    /** The reader is still being downloaded by Google Play services. */
    var downloading by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }

    val reader = remember {
        try {
            BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_EAN_13, *ProductFormats).build())
        } catch (e: RuntimeException) {
            Log.w(TAG, "The barcode reader couldn't be set up.", e)
            null
        }
    }
    LaunchedEffect(reader) { if (reader == null) latest(ScanOutcome.Failed) }

    DisposableEffect(reader) {
        if (reader != null) {
            val executor = ContextCompat.getMainExecutor(context)
            var last: String? = null
            camera.controller.setImageAnalysisAnalyzer(
                executor,
                MlKitAnalyzer(listOf(reader), ImageAnalysis.COORDINATE_SYSTEM_ORIGINAL, executor) { result ->
                    if (found) return@MlKitAnalyzer
                    val failure = result.getThrowable(reader)
                    downloading = failure is MlKitException && failure.errorCode == MlKitException.UNAVAILABLE
                    val code = result.getValue(reader)?.firstNotNullOfOrNull { it.code() }
                    if (code != null && code == last) {
                        found = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        latest(ScanOutcome.Scanned(code, code))
                    }
                    last = code
                },
            )
        }
        onDispose {
            camera.controller.clearImageAnalysisAnalyzer()
            reader?.close()
        }
    }

    val frameColour by animateColorAsState(if (found) RabbitColors.AccentPrimary else RabbitColors.ForegroundPrimary, label = "frame")
    ScannerLayout(
        title = stringResource(R.string.barcode_scan),
        message = stringResource(
            when {
                !granted -> R.string.barcode_camera_needed
                camera.failed -> R.string.barcode_camera_failed
                downloading -> R.string.barcode_reader_downloading
                else -> R.string.barcode_line_up
            }),
        camera = camera,
        granted = granted,
        frameRatio = 0.55f,
        frameColour = frameColour,
        onDismiss = onDismiss,
    ) {
        CameraButton(context, permission, camera)
        CompactField(stringResource(R.string.barcode_type_label), typed, { typed = it.filter(Char::isDigit) },
            placeholder = stringResource(R.string.barcode_type_placeholder))
        PrimarySmallButton(stringResource(R.string.barcode_look_up), enabled = typed.isNotEmpty() && !found) {
            found = true
            latest(ScanOutcome.Scanned(Barcodes.normalise(typed), typed))
        }
        SheetHintText(stringResource(R.string.barcode_on_device))
    }
}

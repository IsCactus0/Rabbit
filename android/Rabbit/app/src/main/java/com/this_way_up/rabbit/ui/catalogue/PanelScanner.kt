package com.this_way_up.rabbit.ui.catalogue

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text as RecognisedText
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.food.NutritionPanel
import com.this_way_up.rabbit.food.PanelReading
import com.this_way_up.rabbit.food.PanelWord
import com.this_way_up.rabbit.ui.components.LoadingSpinner
import com.this_way_up.rabbit.ui.log.PrimarySmallButton
import com.this_way_up.rabbit.ui.log.SecondaryButton
import com.this_way_up.rabbit.ui.log.SheetHintText
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.util.concurrent.Executors
import kotlin.math.max

private const val TAG = "PanelScanner"

/** Photos are scaled down to this on their long side before reading: plenty for a panel's small print, and quick. */
private const val MAX_SIDE = 2400

private enum class PanelState { READY, READING, NOT_FOUND, DOWNLOADING, FAILED }

/**
 * The nutrition panel scanner: in the scanners' shared look (see [ScannerLayout]) with a tall frame for the panel.
 * **Take the photo** captures a full-resolution still (live frames are too small for a panel's print), which ML Kit's
 * text recognition reads on the phone; [NutritionPanel] turns the words into values. A photo that doesn't give a
 * usable panel says so and stays open to try again. The photo is only held in memory while it's read.
 *
 * [onRead] gets the reading; [onTypeInstead] goes to the ingredient editor without one.
 */
@Composable
internal fun PanelScannerDialog(onRead: (PanelReading) -> Unit, onTypeInstead: () -> Unit, onDismiss: () -> Unit) {
    ScannerDialog(onDismiss) { context, permission -> PanelScreen(context, permission, onRead, onTypeInstead, onDismiss) }
}

@Composable
private fun PanelScreen(
    context: Context,
    permission: CameraPermission,
    onRead: (PanelReading) -> Unit,
    onTypeInstead: () -> Unit,
    onDismiss: () -> Unit,
) {
    val latest by rememberUpdatedState(onRead)
    val haptics = LocalHapticFeedback.current
    val granted = permission.granted
    val camera = rememberScannerCamera(context, granted, CameraController.IMAGE_CAPTURE)
    var state by remember { mutableStateOf(PanelState.READY) }

    val recogniser = remember {
        try {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        } catch (e: RuntimeException) {
            Log.w(TAG, "The text reader couldn't be set up.", e)
            null
        }
    }
    // Decoding and scaling the photo happens off the main thread.
    val worker = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(recogniser) {
        onDispose {
            recogniser?.close()
            worker.shutdown()
        }
    }

    fun capture() {
        val reader = recogniser ?: run { state = PanelState.FAILED; return }
        val main = ContextCompat.getMainExecutor(context)
        state = PanelState.READING
        camera.controller.takePicture(worker, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val photo = try {
                    upright(image)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "The photo couldn't be decoded.", e)
                    null
                } finally {
                    image.close()
                }
                if (photo == null) {
                    main.execute { state = PanelState.FAILED }
                    return
                }
                reader.process(InputImage.fromBitmap(photo, 0))
                    .addOnSuccessListener(main) { text ->
                        val reading = NutritionPanel.read(words(text), skew(text))
                        if (reading != null && reading.usable) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            state = PanelState.READY
                            latest(reading)
                        } else {
                            state = PanelState.NOT_FOUND
                        }
                    }
                    .addOnFailureListener(main) { e ->
                        Log.w(TAG, "The photo couldn't be read.", e)
                        state = if (e is MlKitException && e.errorCode == MlKitException.UNAVAILABLE) PanelState.DOWNLOADING else PanelState.FAILED
                    }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.w(TAG, "The photo couldn't be taken.", exception)
                main.execute { state = PanelState.FAILED }
            }
        })
    }

    val reading = state == PanelState.READING
    val frameColour by animateColorAsState(if (reading) RabbitColors.AccentPrimary else RabbitColors.ForegroundPrimary, label = "frame")
    ScannerLayout(
        title = stringResource(R.string.panel_scan),
        message = stringResource(
            when {
                !granted -> R.string.panel_camera_needed
                camera.failed -> R.string.panel_camera_failed
                else -> when (state) {
                    PanelState.READY -> R.string.panel_line_up
                    PanelState.READING -> R.string.panel_reading
                    PanelState.NOT_FOUND -> R.string.panel_not_read
                    PanelState.DOWNLOADING -> R.string.panel_reader_downloading
                    PanelState.FAILED -> R.string.panel_failed
                }
            }),
        camera = camera,
        granted = granted,
        frameRatio = 1.25f,
        frameColour = frameColour,
        onDismiss = onDismiss,
    ) {
        CameraButton(context, permission, camera)
        if (reading) {
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LoadingSpinner()
                Text(stringResource(R.string.panel_reading), style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary)
            }
        } else {
            PrimarySmallButton(stringResource(R.string.panel_take_photo), enabled = granted && !camera.failed) { capture() }
        }
        SecondaryButton(stringResource(R.string.panel_type_instead), onTypeInstead, enabled = !reading)
        SheetHintText(stringResource(R.string.panel_on_device))
    }
}

/** The photo turned upright and scaled to at most [MAX_SIDE] on its long side. */
private fun upright(image: ImageProxy): Bitmap {
    val bitmap = image.toBitmap()
    val scale = minOf(1f, MAX_SIDE.toFloat() / max(bitmap.width, bitmap.height))
    val matrix = Matrix().apply {
        postRotate(image.imageInfo.rotationDegrees.toFloat())
        postScale(scale, scale)
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

/** Every recognised word with its box. */
private fun words(text: RecognisedText): List<PanelWord> =
    text.textBlocks.flatMap { block -> block.lines }.flatMap { line -> line.elements }.mapNotNull { element ->
        val box = element.boundingBox ?: return@mapNotNull null
        PanelWord(element.text, box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
    }

/** How far the text runs from level: the median of the lines' angles (clockwise, in degrees). */
private fun skew(text: RecognisedText): Float {
    val angles = text.textBlocks.flatMap { it.lines }.map { it.angle }.sorted()
    return if (angles.isEmpty()) 0f else angles[angles.size / 2]
}

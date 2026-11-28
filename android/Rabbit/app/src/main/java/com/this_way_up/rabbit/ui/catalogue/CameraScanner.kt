package com.this_way_up.rabbit.ui.catalogue

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons as MaterialIcons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.ui.log.SecondaryButton
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType

/*
 * What Rabbit's two camera scanners (barcodes and nutrition panels) share: a full-screen dialog, the camera
 * permission, the camera itself (CameraX, bound to the activity), and the look: black, the camera dimmed outside a
 * dashed frame, a title and close button at the top, and a white card at the bottom for the controls.
 */

/** A full-screen dialog for a scanner. [content] gets the activity's context, which the camera follows. */
@Composable
internal fun ScannerDialog(onDismiss: () -> Unit, content: @Composable (context: Context, permission: CameraPermission) -> Unit) {
    // From outside the dialog: the activity's context, and its permission request.
    val context = LocalContext.current
    val permission = rememberCameraPermission(context)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        content(context, permission)
    }
}

/** Whether Rabbit may use the camera, kept current (asked for on opening, and rechecked on coming back from Settings). */
internal class CameraPermission {
    var granted by mutableStateOf(false)
    /** Android has answered once, so asking again may do nothing: then Allow camera opens Settings. */
    var asked by mutableStateOf(false)
    var request: () -> Unit = {}
}

@Composable
private fun rememberCameraPermission(context: Context): CameraPermission {
    val state = remember { CameraPermission().apply { granted = context.hasCameraPermission() } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        state.granted = it
        state.asked = true
    }
    state.request = { launcher.launch(Manifest.permission.CAMERA) }
    LaunchedEffect(Unit) { if (!state.granted) state.request() }
    DisposableEffect(context) {
        val lifecycle = context.lifecycleOwner()?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) state.granted = context.hasCameraPermission()
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    return state
}

/** The camera while a scanner is open: its controller, the torch, and whether it failed to start. */
internal class ScannerCamera(val controller: LifecycleCameraController) {
    var hasTorch by mutableStateOf(false)
    var torch by mutableStateOf(false)
    var failed by mutableStateOf(false)
}

/**
 * The camera with [useCases] (CameraController.IMAGE_ANALYSIS, IMAGE_CAPTURE; the preview is always on), bound to the
 * activity while the camera is allowed, and released when the scanner closes.
 */
@Composable
internal fun rememberScannerCamera(context: Context, granted: Boolean, useCases: Int): ScannerCamera {
    val camera = remember {
        ScannerCamera(LifecycleCameraController(context).apply {
            setEnabledUseCases(useCases)
            imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
        })
    }
    DisposableEffect(granted) {
        val owner = context.lifecycleOwner()
        if (granted && owner != null) {
            val controller = camera.controller
            controller.bindToLifecycle(owner)
            controller.initializationFuture.addListener({
                camera.hasTorch = controller.cameraInfo?.hasFlashUnit() == true
                camera.failed = runCatching { controller.initializationFuture.get() }.isFailure
            }, ContextCompat.getMainExecutor(context))
        }
        onDispose { camera.controller.unbind() }
    }
    LaunchedEffect(camera.torch, camera.hasTorch) { if (camera.hasTorch) camera.controller.enableTorch(camera.torch) }
    return camera
}

/**
 * A scanner's screen: the camera (when allowed) under a dimmed overlay with a clear, dashed frame [frameRatio] times as
 * tall as it is wide, [title] and a close button at the top, [message] under the frame, and [card] at the bottom.
 */
@Composable
internal fun ScannerLayout(
    title: String,
    message: String,
    camera: ScannerCamera,
    granted: Boolean,
    frameRatio: Float,
    frameColour: Color,
    onDismiss: () -> Unit,
    card: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize().background(RabbitColors.BackgroundPrimary)) {
        if (granted) {
            AndroidView(
                factory = { viewContext ->
                    PreviewView(viewContext).apply {
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        controller = camera.controller
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        Column(Modifier.fillMaxSize().imePadding()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val frameWidth = min(maxWidth * 0.8f, (maxHeight * 0.6f) / frameRatio)
                val frameHeight = frameWidth * frameRatio
                // A dimmed camera view with a clear, dashed frame to line things up in.
                Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                    val size = Size(frameWidth.toPx(), frameHeight.toPx())
                    val topLeft = Offset((this.size.width - size.width) / 2, (this.size.height - size.height) / 2)
                    val corner = CornerRadius(20.dp.toPx(), 20.dp.toPx())
                    drawRect(RabbitColors.BackgroundScrim)
                    drawRoundRect(RabbitColors.BackgroundPrimary, topLeft, size, corner, blendMode = BlendMode.Clear)
                    drawRoundRect(
                        frameColour, topLeft, size, corner,
                        style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 8.dp.toPx()))),
                    )
                }

                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, style = RabbitType.DateTitle, color = RabbitColors.ForegroundPrimary, modifier = Modifier.weight(1f))
                    RoundIconButton(MaterialIcons.Rounded.Close, stringResource(R.string.barcode_close), onDismiss)
                }

                Text(
                    message,
                    style = RabbitType.NoticeBody,
                    color = RabbitColors.ForegroundPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(y = frameHeight / 2 + 40.dp)
                        .width(frameWidth),
                )
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RabbitShapes.Sheet)
                    .background(RabbitColors.BackgroundSecondary)
                    .navigationBarsPadding()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = card,
            )
        }
    }
}

/** Allow camera when it isn't allowed, else the torch (on phones with one). */
@Composable
internal fun CameraButton(context: Context, permission: CameraPermission, camera: ScannerCamera) {
    if (!permission.granted) {
        SecondaryButton(stringResource(R.string.barcode_allow_camera), {
            // Once Android stops asking (denied twice), only Settings can allow it.
            if (permission.asked) context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            else permission.request()
        })
    } else if (camera.hasTorch) {
        SecondaryButton(stringResource(if (camera.torch) R.string.barcode_torch_off else R.string.barcode_torch_on), { camera.torch = !camera.torch })
    }
}

/** A white icon on a dimmed circle, readable over the camera. */
@Composable
internal fun RoundIconButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .clip(RabbitShapes.Pill)
            .background(RabbitColors.BackgroundScrim)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = RabbitColors.ForegroundPrimary, modifier = Modifier.size(24.dp))
    }
}

private fun Context.hasCameraPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** The activity (or whatever owns this context's lifecycle), for binding the camera to. */
internal tailrec fun Context.lifecycleOwner(): LifecycleOwner? = when (this) {
    is LifecycleOwner -> this
    is ContextWrapper -> baseContext.lifecycleOwner()
    else -> null
}

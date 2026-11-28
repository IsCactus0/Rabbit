package com.this_way_up.rabbit.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.material.icons.Icons as MaterialIcons
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R

/*
 * Rabbit's popups: white sheets that slide up from the bottom over a blurred, darkened app, as in the Figma
 * "Log Event" frames. [SheetHost] wraps the whole app once; any screen shows a sheet with [RabbitSheet], and builds
 * it from [SheetFrame], [SheetField], [SheetHint] and [SheetButton] so every popup looks the same.
 */

/** How far below the sheet the white cover reaches. */
private val SpringCover = 24.dp

/** The sheet a screen has asked for. Only one shows at a time; a newer request replaces it. */
class SheetEntry(val key: Any, val visible: Boolean, val onDismiss: () -> Unit, val content: @Composable () -> Unit)

@Stable
class SheetHostState internal constructor() {
    internal var entry by mutableStateOf<SheetEntry?>(null)
}

private val LocalSheetHost = staticCompositionLocalOf<SheetHostState?> { null }

/** The open sheet's handle: dragging it down and letting go closes the sheet past 30% or on a fling. */
private class SheetDrag(val onDrag: (Float) -> Unit, val onDragStopped: suspend (Float) -> Unit)

private val LocalSheetDrag = compositionLocalOf<SheetDrag?> { null }

/**
 * Hosts Rabbit's popups over [content]. While one is open, [content] is blurred (20 dp; Android 12 and later) under
 * a 50% black scrim, and the sheet slides up from the bottom over 540 ms with a slight spring while the scrim and
 * blur fade in over 250 ms (the motion study's Expressive timings). A sheet closes when its handle is dragged down,
 * its cross or the scrim is tapped, or Back is pressed.
 */
@Composable
fun SheetHost(content: @Composable () -> Unit) {
    val host = remember { SheetHostState() }
    val entry = host.entry
    val open = entry?.visible == true
    val dismiss: () -> Unit = { entry?.onDismiss?.invoke() }

    // Only read inside layer, layout and draw lambdas below, so the animation never recomposes the app.
    val progress = animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = tween(RabbitMotion.SHEET, easing = RabbitMotion.Ease),
        label = "sheet",
    )
    val backdrop = animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = tween(RabbitMotion.BACKDROP, easing = RabbitMotion.Standard),
        label = "sheetBackdrop",
    )
    val sheetHeight = remember { mutableFloatStateOf(0f) }
    val drag = remember { mutableFloatStateOf(0f) }
    // How much of the scrim and blur shows: follows the backdrop fade and fades as the sheet is dragged down.
    fun shown(): Float {
        val height = sheetHeight.floatValue
        val dragFraction = if (height > 0f) (drag.floatValue / height).coerceIn(0f, 1f) else 0f
        return backdrop.value * (1f - dragFraction)
    }
    // Recomposes only when a sheet appears or has fully gone.
    val mounted by remember { derivedStateOf { progress.value > 0f || backdrop.value > 0f } }
    LaunchedEffect(open, mounted) {
        if (!open && !mounted) drag.floatValue = 0f
    }
    val sheetDrag = remember(entry) {
        SheetDrag(
            onDrag = { delta -> drag.floatValue = (drag.floatValue + delta).coerceAtLeast(0f) },
            onDragStopped = { velocity ->
                if (drag.floatValue > sheetHeight.floatValue * 0.3f || velocity > 1_500f) dismiss()
                else animate(drag.floatValue, 0f, animationSpec = tween(RabbitMotion.PILL, easing = RabbitMotion.Ease)) { value, _ ->
                    drag.floatValue = value
                }
            },
        )
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // Rounded to whole dp so a new blur is only made when the radius visibly changes. Android 12+.
                    val radius = (20f * shown()).roundToInt().dp.toPx()
                    renderEffect = if (radius > 0f) BlurEffect(radius, radius, TileMode.Clamp) else null
                    clip = radius > 0f
                },
        ) {
            CompositionLocalProvider(LocalSheetHost provides host) { content() }
        }

        if (entry != null && (open || mounted)) {
            BackHandler(enabled = open, onBack = dismiss)
            val closeLabel = stringResource(R.string.action_close)
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = shown() }
                    .background(RabbitColors.BackgroundScrim)
                    .pointerInput(open, entry) { detectTapGestures { if (open) dismiss() } }
                    .semantics { contentDescription = closeLabel },
            )
            // White under the sheet, so the gap is covered when its spring lifts it a few pixels past the bottom.
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(SpringCover)
                    .offset {
                        val sheetY = sheetHeight.floatValue * 1.05f * (1f - progress.value) + drag.floatValue
                        IntOffset(0, (sheetY + SpringCover.toPx() - 1f).roundToInt())
                    }
                    .background(RabbitColors.BackgroundSecondary),
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { sheetHeight.floatValue = it.height.toFloat() }
                    // Starts 5% below its own height, as in the motion study (translateY 105%).
                    .offset { IntOffset(0, (sheetHeight.floatValue * 1.05f * (1f - progress.value) + drag.floatValue).roundToInt()) },
            ) {
                CompositionLocalProvider(LocalSheetDrag provides sheetDrag) { entry.content() }
            }
        }
    }
}

/**
 * Shows [content] (usually a [SheetFrame]) as the app's popup while [visible]. [onDismiss] is called when it's
 * dragged down, its scrim is tapped or Back is pressed; set [visible] false to close it. Keep [content] showing
 * its last state while it slides away.
 */
@Composable
fun RabbitSheet(visible: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val host = LocalSheetHost.current ?: return
    val key = remember { Any() }
    SideEffect {
        val current = host.entry
        if (visible) host.entry = SheetEntry(key, true, onDismiss, content)
        else if (current != null && current.key === key && current.visible) host.entry = SheetEntry(key, false, onDismiss, content)
    }
    DisposableEffect(host, key) {
        onDispose {
            val current = host.entry
            if (current != null && current.key === key) host.entry = SheetEntry(key, false, current.onDismiss, current.content)
        }
    }
}

/**
 * The white sheet: the grip (drag it down to close) and cross, the [title] in the card label style, then
 * [content] 5 dp apart, with 20 dp padding; it keeps clear of the navigation bar and keyboard.
 */
@Composable
fun SheetFrame(title: String, onClose: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val drag = LocalSheetDrag.current
    val scope = rememberCoroutineScope()
    Column(
        modifier
            .fillMaxWidth()
            .clip(RabbitShapes.Sheet)
            .background(RabbitColors.BackgroundSecondary)
            // Swallow taps so they don't reach the scrim behind.
            .pointerInput(Unit) { detectTapGestures { } }
            .navigationBarsPadding()
            .imePadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .then(
                    if (drag == null) Modifier
                    else Modifier.draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta -> drag.onDrag(delta) },
                        onDragStopped = { velocity -> scope.launch { drag.onDragStopped(velocity) } },
                    ),
                ),
        ) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .size(width = 60.dp, height = 6.dp)
                    .clip(RabbitShapes.Small)
                    .background(RabbitColors.ForegroundLightGrey),
            )
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .size(40.dp)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.action_close), onClick = onClose),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(MaterialIcons.Rounded.Close, contentDescription = stringResource(R.string.action_close), tint = RabbitColors.ForegroundSecondary,
                    modifier = Modifier.size(24.dp))
            }
        }
        Text(title, style = RabbitType.CardLabel, color = RabbitColors.ForegroundSecondary, modifier = Modifier.padding(vertical = 7.dp))
        content()
    }
}

/** The sheet's grey input: a number pad for amounts, a short text field (up to three lines) otherwise. */
@Composable
fun SheetField(
    text: String,
    onChange: (String) -> Unit,
    placeholder: String,
    numeric: Boolean,
    modifier: Modifier = Modifier,
    decimal: Boolean = true,
    /** Overrides the keyboard for text fields (e.g. [KeyboardType.Uri]). */
    keyboardType: KeyboardType? = null,
    /** Hides what's typed, as dots (for keys and passwords). */
    secret: Boolean = false,
    onDone: () -> Unit = {},
) {
    BasicTextField(
        value = text,
        onValueChange = onChange,
        textStyle = RabbitType.SheetInput.copy(color = RabbitColors.ForegroundSecondary),
        cursorBrush = SolidColor(RabbitColors.ForegroundSecondary),
        singleLine = numeric || secret || keyboardType != null,
        maxLines = if (numeric || secret || keyboardType != null) 1 else 3,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = !secret && keyboardType == null,
            keyboardType = when {
                keyboardType != null -> keyboardType
                secret -> KeyboardType.Password
                !numeric -> KeyboardType.Text
                decimal -> KeyboardType.Decimal
                else -> KeyboardType.Number
            },
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { field ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RabbitShapes.Card)
                    .background(RabbitColors.BackgroundMiddleGrey)
                    .padding(horizontal = 24.dp, vertical = 18.dp),
            ) {
                if (text.isEmpty()) {
                    Text(placeholder, style = RabbitType.SheetInput, color = RabbitColors.ForegroundMiddleGrey)
                }
                field()
            }
        },
    )
}

/** Grey help text under an input, or a sheet's explanation. */
@Composable
fun SheetHint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = RabbitType.SheetHint, color = RabbitColors.ForegroundMiddleGrey, modifier = modifier)
}

/** The sheet's black 72 dp button ("Add it to the timeline."); faded while not [enabled]. 18 dp of space above. */
@Composable
fun SheetButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Spacer(Modifier.height(18.dp))
    Box(
        Modifier
            .fillMaxWidth()
            .height(72.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(RabbitShapes.Small)
            .background(RabbitColors.BackgroundPrimary)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RabbitType.SheetButton, color = RabbitColors.ForegroundPrimary)
    }
}

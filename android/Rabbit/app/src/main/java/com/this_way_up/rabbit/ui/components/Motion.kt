package com.this_way_up.rabbit.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import kotlinx.coroutines.delay

/**
 * Bumped by the app each time you tap through to a page, so the page's content staggers in as it arrives
 * (the motion study's "content transitions"). 0 means the page was never tapped to, so nothing animates;
 * swiping doesn't bump it, because the content is already in view under your finger.
 */
val LocalPageEnterKey = compositionLocalOf { 0 }

/**
 * One stagger: item i fades in and rises 9 dp over 440 ms, starting 65 ms after item i - 1. Restarts whenever
 * [key] changes; a null or 0 key shows everything at once.
 */
@Stable
class StaggerTimeline internal constructor(internal val time: Animatable<Float, AnimationVector1D>) {
    /** How far item [index] is through its entrance, eased: 0 hidden, 1 in place. */
    fun fraction(index: Int): Float {
        if (index >= RabbitMotion.STAGGER_ITEMS) return fraction(RabbitMotion.STAGGER_ITEMS - 1)
        val local = ((time.value - index * RabbitMotion.STAGGER) / RabbitMotion.CONTENT).coerceIn(0f, 1f)
        return RabbitMotion.ContentEase.transform(local)
    }
}

private val STAGGER_END = ((RabbitMotion.STAGGER_ITEMS - 1) * RabbitMotion.STAGGER + RabbitMotion.CONTENT).toFloat()

@Composable
fun rememberStaggerTimeline(key: Any?): StaggerTimeline {
    val animates = key != null && key != 0
    val time = remember { Animatable(if (animates) 0f else STAGGER_END) }
    LaunchedEffect(key) {
        if (!animates) return@LaunchedEffect
        time.snapTo(0f)
        time.animateTo(STAGGER_END, tween(STAGGER_END.toInt(), easing = LinearEasing))
    }
    return remember(time) { StaggerTimeline(time) }
}

/** Fades and lifts this element as item [index] of [timeline]. Only the layer redraws while it runs. */
fun Modifier.staggered(timeline: StaggerTimeline, index: Int): Modifier = graphicsLayer {
    val f = timeline.fraction(index)
    alpha = f
    translationY = (1f - f) * 9.dp.toPx()
}

/**
 * A column whose children enter in turn on [timeline], starting at item [firstIndex]. Lays out like
 * Column(verticalArrangement = spacedBy(spacing)); the animation only touches each child's layer.
 */
@Composable
fun StaggerColumn(
    timeline: StaggerTimeline,
    spacing: Dp,
    modifier: Modifier = Modifier,
    firstIndex: Int = 0,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val height = placeables.sumOf { it.height } + gap * (placeables.size - 1).coerceAtLeast(0)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else placeables.maxOfOrNull { it.width } ?: 0
        layout(width, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            placeables.forEachIndexed { i, placeable ->
                placeable.placeWithLayer(0, y) {
                    val f = timeline.fraction(firstIndex + i)
                    alpha = f
                    translationY = (1f - f) * 9.dp.toPx()
                }
                y += placeable.height + gap
            }
        }
    }
}

/** Shrinks to [pressed] while [interaction] is pressed (chips 0.97, tab icons 0.92), as in the motion study. */
@Composable
fun Modifier.pressScale(interaction: InteractionSource, pressed: Float = 0.97f): Modifier {
    val isPressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (isPressed) pressed else 1f, tween(RabbitMotion.PRESS), label = "press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * A chart's reveal: 0 to 1 over 750 ms after [delayMillis], restarting when [key] changes. Charts fade from 12% and
 * rise 4 dp with it; lines also draw in from the left. A null key skips it.
 */
@Composable
fun rememberChartReveal(key: Any?, delayMillis: Int = 0): Animatable<Float, AnimationVector1D> {
    val reveal = remember { Animatable(if (key == null) 1f else 0f) }
    LaunchedEffect(key) {
        if (key == null) return@LaunchedEffect
        reveal.snapTo(0f)
        delay(delayMillis.toLong())
        reveal.animateTo(1f, tween(RabbitMotion.CHART, easing = RabbitMotion.ChartEase))
    }
    return reveal
}

package com.this_way_up.rabbit.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * A row of chips of different widths with the motion study's sliding highlight: one [indicatorColor] pill behind
 * the chips travels to the selected one over 410 ms, instead of each chip changing colour. Scrolls sideways when
 * it doesn't fit. [chip] draws a chip's label (and outline) on a transparent background; pressing one shrinks it
 * to 97%. The highlight starts in place, without sliding in from the edge.
 */
@Composable
fun <T> SlidingChipRow(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    indicatorColor: Color,
    modifier: Modifier = Modifier,
    spacing: androidx.compose.ui.unit.Dp = 10.dp,
    indicatorShape: Shape = RabbitShapes.Pill,
    chip: @Composable (option: T, isSelected: Boolean) -> Unit,
) {
    val bounds = remember { mutableStateMapOf<Int, Rect>() }
    val index = options.indexOf(selected)
    val x = remember { Animatable(0f) }
    val width = remember { Animatable(0f) }
    val top = remember { mutableFloatStateOf(0f) }
    val height = remember { mutableFloatStateOf(0f) }
    var placed by remember { mutableStateOf(false) }
    val target = bounds[index]

    LaunchedEffect(index, target) {
        val b = target ?: return@LaunchedEffect
        top.floatValue = b.top
        height.floatValue = b.height
        if (!placed) {
            x.snapTo(b.left)
            width.snapTo(b.width)
            placed = true
        } else {
            launch { x.animateTo(b.left, tween(RabbitMotion.PILL, easing = RabbitMotion.Ease)) }
            launch { width.animateTo(b.width, tween(RabbitMotion.PILL, easing = RabbitMotion.Ease)) }
        }
    }

    Box(modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Row(
            // The highlight is drawn behind the chips in the draw phase, so sliding it never recomposes or re-lays
            // out the row.
            Modifier
                .drawBehind {
                    if (!placed) return@drawBehind
                    val w = width.value
                    val h = height.floatValue
                    if (w <= 0f || h <= 0f) return@drawBehind
                    translate(x.value, top.floatValue) {
                        drawOutline(indicatorShape.createOutline(Size(w, h), layoutDirection, this), indicatorColor)
                    }
                }
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { i, option ->
                val interaction = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .onPlaced { bounds[i] = Rect(it.positionInParent(), it.size.toSize()) }
                        .pressScale(interaction)
                        .clip(indicatorShape)
                        .selectable(
                            selected = i == index,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(option) },
                        ),
                ) { chip(option, i == index) }
            }
        }
    }
}

/**
 * The design's 42 dp segmented control (timescales) with the sliding highlight: equal options on a light grey
 * track, a white pill sliding under the selected one over 410 ms, its label bold and black.
 */
@Composable
fun <T> SlidingSegmented(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val index = options.indexOf(selected).coerceAtLeast(0)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RabbitShapes.Pill)
            .background(RabbitColors.BackgroundMiddleGrey)
            .padding(5.dp),
    ) {
        val gap = 10.dp
        val count = options.size.coerceAtLeast(1)
        val segment = (maxWidth - gap * (count - 1)) / count
        val offset = animateDpAsState((segment + gap) * index, tween(RabbitMotion.PILL, easing = RabbitMotion.Ease), label = "segment")
        Box(
            Modifier
                // Read in the layout phase, so sliding doesn't recompose the control.
                .offset { IntOffset(offset.value.roundToPx(), 0) }
                .width(segment)
                .fillMaxHeight()
                .clip(RabbitShapes.Pill)
                .background(RabbitColors.BackgroundSecondary),
        )
        Row(
            Modifier
                .fillMaxSize()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { i, option ->
                val isSelected = i == index
                val interaction = remember { MutableInteractionSource() }
                val colour by animateColorAsState(
                    if (isSelected) RabbitColors.ForegroundSecondary else RabbitColors.ForegroundMiddleGrey,
                    tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard),
                    label = "segmentColour",
                )
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pressScale(interaction)
                        .clip(RabbitShapes.Pill)
                        .selectable(
                            selected = isSelected,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(option) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label(option), style = if (isSelected) RabbitType.SegmentSelected else RabbitType.Segment,
                        color = colour, maxLines = 1)
                }
            }
        }
    }
}

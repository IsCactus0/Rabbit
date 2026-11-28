package com.this_way_up.rabbit.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType

/** The light grey panel every Insights chart and summary sits in (20 dp corners, 20 dp padding). */
@Composable
fun ChartPanel(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(20.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RabbitShapes.Card)
            .background(RabbitColors.BackgroundMiddleGrey)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        content = content,
    )
}

/** A chart panel with nothing to draw yet. */
@Composable
fun EmptyChart(text: String, height: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(RabbitShapes.Card)
            .background(RabbitColors.BackgroundMiddleGrey),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = RabbitType.CardCaption, color = RabbitColors.ForegroundMiddleGrey, textAlign = TextAlign.Center,
            modifier = Modifier.padding(20.dp))
    }
}

/** One stacked bar segment. */
data class BarSegment(val value: Float, val color: Color)

/** How a tapped bar stands out: grey (Activity), or full strength with the others faded (Sleep). */
enum class BarSelection { Grey, Fade }

/** A chart's y axis: evenly spaced [ticks] from the first (bottom) to the last (top). */
data class ChartAxis(val ticks: List<Float>) {
    val min: Float get() = ticks.first()
    val max: Float get() = ticks.last()

    companion object {
        /**
         * Round-numbered ticks covering [low]..[high] in about [intervals] steps (1, 2, 2.5, 3, 4 or 5 times a power
         * of ten): 0 / 5k / 10k for steps, 0h / 3h / 6h / 9h for sleep.
         */
        fun nice(low: Float, high: Float, intervals: Int = 2): ChartAxis {
            val top = if (high > low) high else low + 1f
            val raw = (top - low) / intervals
            val magnitude = 10.0.pow(floor(log10(raw.toDouble()))).toFloat()
            val step = listOf(1f, 2f, 2.5f, 3f, 4f, 5f, 10f).map { it * magnitude }.first { it >= raw }
            val first = floor(low / step) * step
            val last = ceil(top / step) * step
            val count = ((last - first) / step).roundToInt()
            return ChartAxis((0..count).map { first + it * step })
        }
    }
}

/** Text measured once per chart (not on every frame): the y tick labels and the x labels. */
private class ChartText(val ticks: List<TextLayoutResult>, val labels: List<TextLayoutResult?>, val lineHeight: Float) {
    /** The plot's left edge: the widest tick label plus a 12 dp gap. */
    fun plotLeft(density: Density): Float = (ticks.maxOfOrNull { it.size.width } ?: 0) + with(density) { 12.dp.toPx() }
}

@Composable
private fun rememberChartText(axis: ChartAxis, axisLabel: (Float) -> String, labels: List<String>): ChartText {
    val measurer = rememberTextMeasurer()
    val style = RabbitType.Axis.copy(color = RabbitColors.ForegroundMiddleGrey)
    return remember(axis, labels, style, measurer) {
        ChartText(
            ticks = axis.ticks.map { measurer.measure(axisLabel(it), style) },
            labels = labels.map { if (it.isEmpty()) null else measurer.measure(it, style) },
            lineHeight = measurer.measure("0", style).size.height.toFloat(),
        )
    }
}

/** Faint dashed gridlines at each tick and the tick labels at the left, as in the design. */
private fun DrawScope.drawAxis(axis: ChartAxis, text: ChartText, top: Float, bottom: Float, left: Float, solidBaseline: Boolean) {
    val labelRight = left - 12.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))
    axis.ticks.forEachIndexed { i, tick ->
        val y = bottom - (bottom - top) * ((tick - axis.min) / (axis.max - axis.min))
        val layout = text.ticks[i]
        drawText(layout, topLeft = Offset(labelRight - layout.size.width, y - layout.size.height / 2f))
        drawLine(
            RabbitColors.ForegroundLightGrey,
            Offset(left, y),
            Offset(size.width, y),
            strokeWidth = 1.dp.toPx(),
            pathEffect = if (solidBaseline && i == 0) null else dash,
        )
    }
}

/**
 * The design's bar chart: one bar per day (a stack of [BarSegment]s), round-numbered y labels with faint dashed
 * gridlines, [headroom] above the top tick, and [labels] under the bars. Bars take about two thirds of their slot.
 * Tapping a bar selects it ([onSelect]); [selected] is drawn per [selection]. [goal] adds a darker dashed line.
 * With [markEmpty], a day with no bar gets a small grey dot on the baseline, so "nothing recorded" reads differently
 * from a missing chart. Its reveal only moves the chart's layer, so the bars aren't redrawn while it runs.
 */
@Composable
fun BarChart(
    bars: List<List<BarSegment>>,
    labels: List<String>,
    axis: ChartAxis,
    axisLabel: (Float) -> String,
    modifier: Modifier = Modifier,
    selected: Int? = null,
    onSelect: ((Int) -> Unit)? = null,
    selection: BarSelection = BarSelection.Grey,
    goal: Float? = null,
    headroom: Dp = 10.dp,
    markEmpty: Boolean = false,
    revealKey: Any? = null,
    revealDelay: Int = 0,
) {
    val reveal = rememberChartReveal(revealKey, revealDelay)
    val text = rememberChartText(axis, axisLabel, labels)
    val density = LocalDensity.current
    Canvas(
        modifier
            .fillMaxWidth()
            .revealLayer(reveal)
            .then(
                if (onSelect == null) Modifier
                else Modifier.pointerInput(bars.size, text) {
                    detectTapGestures { offset ->
                        val left = text.plotLeft(density)
                        val slot = (size.width - left) / bars.size.coerceAtLeast(1)
                        val index = ((offset.x - left) / slot).toInt()
                        if (offset.x >= left && index in bars.indices) onSelect(index)
                    }
                },
            ),
    ) {
        val top = headroom.toPx()
        val bottom = size.height - text.lineHeight - 10.dp.toPx()
        val left = text.plotLeft(this)
        drawAxis(axis, text, top, bottom, left, solidBaseline = false)
        fun y(value: Float) = bottom - (bottom - top) * ((value - axis.min) / (axis.max - axis.min))

        val slot = (size.width - left) / bars.size.coerceAtLeast(1)
        val barWidth = slot * 0.64f
        val corner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        bars.forEachIndexed { i, stack ->
            val x = left + slot * i + (slot - barWidth) / 2f
            val isSelected = i == selected
            var base = y(axis.min)
            if (markEmpty && stack.none { it.value > 0f }) {
                drawCircle(if (isSelected) RabbitColors.ForegroundDarkGrey else RabbitColors.ForegroundLightGrey,
                    radius = 2.5.dp.toPx(), center = Offset(x + barWidth / 2f, base - 2.5.dp.toPx()))
            }
            for (segment in stack) {
                if (segment.value <= 0f) continue
                val segmentTop = base - (bottom - top) * (segment.value / (axis.max - axis.min))
                val color = when {
                    selection == BarSelection.Grey && isSelected -> RabbitColors.ForegroundMiddleGrey
                    selection == BarSelection.Fade && selected != null && !isSelected -> segment.color.copy(alpha = 0.55f)
                    else -> segment.color
                }
                drawRoundRect(color, Offset(x, segmentTop), Size(barWidth, base - segmentTop), corner)
                base = segmentTop
            }
        }
        goal?.let {
            drawLine(RabbitColors.ForegroundDarkGrey, Offset(left, y(it)), Offset(size.width, y(it)), strokeWidth = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx())))
        }
        text.labels.forEachIndexed { i, layout ->
            if (layout == null) return@forEachIndexed
            val x = (left + slot * i + slot / 2f - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
            drawText(layout, topLeft = Offset(x, bottom + 10.dp.toPx()))
        }
    }
}

/**
 * The design's line chart (Heart Rate): a 3 dp black line through [points] (x from 0 to 1, y in data units) over
 * the [axis] gridlines, with [labels] placed at their x fractions. Tap or drag to select the nearest point: a dashed
 * line and a grey dot with a white ring mark it. Pass already-thinned points; see lttb(). With [dots], each point
 * is drawn as its own dot and no line joins them, for separate measurements (ketones) where gaps mean no reading;
 * as in the v6 prototype, dots are black with a thin white edge, and the selected one springs open into a white
 * ring with a black outline (the previous one closes again). [breaks] are the indices that start a new stretch of
 * line, so a gap in the readings stays a gap rather than being joined across.
 *
 * The path is built once per size and data (drawWithCache); while the line draws in, each frame only moves a clip.
 */
@Composable
fun LineChart(
    points: List<Pair<Float, Float>>,
    labels: List<Pair<Float, String>>,
    axis: ChartAxis,
    axisLabel: (Float) -> String,
    modifier: Modifier = Modifier,
    selected: Int? = null,
    onSelect: ((Int) -> Unit)? = null,
    dots: Boolean = false,
    revealKey: Any? = null,
    revealDelay: Int = 0,
    breaks: Set<Int> = emptySet(),
) {
    val reveal = rememberChartReveal(revealKey, revealDelay)
    val text = rememberChartText(axis, axisLabel, labels.map { it.second })
    val density = LocalDensity.current
    // Dots: which point is opening into a ring and which is closing; read only while drawing.
    val ring = remember { Animatable(1f) }
    val ringed = remember { mutableStateOf(selected) }
    val unringed = remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(selected) {
        if (!dots || selected == ringed.value) return@LaunchedEffect
        unringed.value = ringed.value
        ringed.value = selected
        ring.snapTo(0f)
        ring.animateTo(1f, tween(RabbitMotion.PILL, easing = RabbitMotion.Ease))
    }
    fun nearest(x: Float, width: Float): Int? {
        val left = text.plotLeft(density)
        if (points.isEmpty() || width <= left) return null
        val fraction = ((x - left) / (width - left)).coerceIn(0f, 1f)
        return points.indices.minByOrNull { abs(points[it].first - fraction) }
    }
    Spacer(
        modifier
            .fillMaxWidth()
            .revealLayer(reveal)
            .then(
                if (onSelect == null) Modifier
                else Modifier
                    .pointerInput(points, text) { detectTapGestures { o -> nearest(o.x, size.width.toFloat())?.let(onSelect) } }
                    .pointerInput(points, text) {
                        detectHorizontalDragGestures { change, _ -> nearest(change.position.x, size.width.toFloat())?.let(onSelect) }
                    },
            )
            .drawWithCache {
                val top = 10.dp.toPx()
                val bottom = size.height - text.lineHeight - 10.dp.toPx()
                val left = text.plotLeft(this)
                fun px(p: Pair<Float, Float>) = Offset(
                    left + p.first * (size.width - left),
                    bottom - (bottom - top) * ((p.second - axis.min) / (axis.max - axis.min)),
                )
                val centres = if (dots) points.map(::px) else emptyList()
                val path = Path().apply {
                    if (dots) return@apply
                    points.forEachIndexed { i, p -> val o = px(p); if (i == 0 || i in breaks) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
                }
                val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))
                val marker = if (dots) null else selected?.takeIf { it in points.indices }?.let { px(points[it]) }
                val labelOrigins = labels.mapIndexed { i, (fraction, _) ->
                    val layout = text.labels[i] ?: return@mapIndexed null
                    Offset((left + fraction * (size.width - left) - layout.size.width / 2f).coerceIn(left, size.width - layout.size.width),
                        bottom + 10.dp.toPx())
                }
                onDrawBehind {
                    drawAxis(axis, text, top, bottom, left, solidBaseline = true)
                    marker?.let {
                        drawLine(RabbitColors.ForegroundMiddleGrey, Offset(it.x, top), Offset(it.x, bottom), strokeWidth = 1.dp.toPx(), pathEffect = dash)
                    }
                    if (points.isNotEmpty()) {
                        // The line draws in from the left as the chart reveals.
                        clipRect(right = left + (size.width - left) * reveal.value + 5.dp.toPx()) {
                            if (dots) {
                                val radius = 5.dp.toPx()
                                fun dot(center: Offset, open: Float) {
                                    val t = open.coerceIn(0f, 1.2f)
                                    drawCircle(lerp(RabbitColors.ForegroundSecondary, RabbitColors.BackgroundSecondary, t.coerceAtMost(1f)),
                                        radius = radius, center = center)
                                    drawCircle(lerp(RabbitColors.BackgroundSecondary, RabbitColors.ForegroundSecondary, t.coerceAtMost(1f)),
                                        radius = radius, center = center, style = Stroke(width = (1.5f + 1.5f * t).dp.toPx()))
                                }
                                val opening = ringed.value
                                val closing = unringed.value
                                centres.forEachIndexed { i, c -> if (i != opening && i != closing) dot(c, 0f) }
                                closing?.let { centres.getOrNull(it)?.let { c -> dot(c, 1f - ring.value) } }
                                opening?.let { centres.getOrNull(it)?.let { c -> dot(c, ring.value) } }
                            } else drawPath(path, RabbitColors.ForegroundSecondary, style = stroke)
                        }
                    }
                    marker?.let {
                        drawCircle(RabbitColors.BackgroundSecondary, radius = 7.dp.toPx(), center = it)
                        drawCircle(RabbitColors.ForegroundMiddleGrey, radius = 5.dp.toPx(), center = it)
                    }
                    labelOrigins.forEachIndexed { i, origin ->
                        val layout = text.labels[i]
                        if (origin != null && layout != null) drawText(layout, topLeft = origin)
                    }
                }
            },
    )
}

/**
 * Heart rate as ranges: one rounded bar per bucket from its lowest to highest reading over the [axis] gridlines.
 * Empty buckets ([ranges] null) are left blank. Tap or drag to select a bar; the others fade, and the selected
 * one shows its [averages] value as a white dot. [labels] sit under their bars (blank strings for none).
 */
@Composable
fun RangeBarChart(
    ranges: List<Pair<Float, Float>?>,
    averages: List<Float?>,
    labels: List<String>,
    axis: ChartAxis,
    axisLabel: (Float) -> String,
    modifier: Modifier = Modifier,
    selected: Int? = null,
    onSelect: ((Int) -> Unit)? = null,
    revealKey: Any? = null,
    revealDelay: Int = 0,
) {
    val reveal = rememberChartReveal(revealKey, revealDelay)
    val text = rememberChartText(axis, axisLabel, labels)
    val density = LocalDensity.current
    fun index(x: Float, width: Float): Int? {
        val left = text.plotLeft(density)
        if (ranges.isEmpty() || x < left) return null
        val i = ((x - left) / ((width - left) / ranges.size)).toInt().coerceIn(0, ranges.lastIndex)
        // Snap to the nearest bucket that has readings.
        return ranges.indices.filter { ranges[it] != null }.minByOrNull { abs(it - i) }
    }
    Canvas(
        modifier
            .fillMaxWidth()
            .revealLayer(reveal)
            .then(
                if (onSelect == null) Modifier
                else Modifier
                    .pointerInput(ranges, text) { detectTapGestures { o -> index(o.x, size.width.toFloat())?.let(onSelect) } }
                    .pointerInput(ranges, text) {
                        detectHorizontalDragGestures { change, _ -> index(change.position.x, size.width.toFloat())?.let(onSelect) }
                    },
            ),
    ) {
        val top = 10.dp.toPx()
        val bottom = size.height - text.lineHeight - 10.dp.toPx()
        val left = text.plotLeft(this)
        drawAxis(axis, text, top, bottom, left, solidBaseline = true)
        fun y(value: Float) = bottom - (bottom - top) * ((value - axis.min) / (axis.max - axis.min))
        val slot = (size.width - left) / ranges.size.coerceAtLeast(1)
        val barWidth = (slot * 0.62f).coerceIn(2.dp.toPx(), 16.dp.toPx())
        ranges.forEachIndexed { i, range ->
            val (low, high) = range ?: return@forEachIndexed
            val cx = left + slot * i + slot / 2f
            // A bucket with one value is a dot, so it never vanishes.
            val yTop = minOf(y(high), y(low) - barWidth)
            val yBottom = y(low)
            val faded = selected != null && i != selected
            drawRoundRect(
                if (faded) RabbitColors.ForegroundSecondary.copy(alpha = 0.3f) else RabbitColors.ForegroundSecondary,
                topLeft = Offset(cx - barWidth / 2f, yTop),
                size = Size(barWidth, yBottom - yTop),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
            if (i == selected) averages.getOrNull(i)?.let { avg ->
                drawCircle(RabbitColors.BackgroundSecondary, radius = (barWidth / 2f - 1.dp.toPx()).coerceAtLeast(1.5.dp.toPx()),
                    center = Offset(cx, y(avg).coerceIn(yTop + barWidth / 2f, yBottom - barWidth / 2f)))
            }
        }
        text.labels.forEachIndexed { i, layout ->
            if (layout == null) return@forEachIndexed
            val x = (left + slot * i + slot / 2f - layout.size.width / 2f).coerceIn(left, size.width - layout.size.width)
            drawText(layout, topLeft = Offset(x, bottom + 10.dp.toPx()))
        }
    }
}

/** The design's 42 dp segmented control, with the sliding highlight (see [SlidingSegmented]). */
@Composable
fun <T> SegmentedControl(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    SlidingSegmented(options, selected, label, onSelect, modifier)
}

/** The chart reveal from the motion study: from 12% opacity and 4 dp down to fully in place. */
private fun Modifier.revealLayer(reveal: Animatable<Float, AnimationVector1D>): Modifier = graphicsLayer {
    val r = reveal.value
    alpha = 0.12f + 0.88f * r
    translationY = (1f - r) * 4.dp.toPx()
}

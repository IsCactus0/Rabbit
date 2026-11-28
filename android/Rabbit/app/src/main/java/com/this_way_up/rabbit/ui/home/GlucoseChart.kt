package com.this_way_up.rabbit.ui.home

import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import com.this_way_up.rabbit.events.Mood
import com.this_way_up.rabbit.events.TimelineEvent
import com.this_way_up.rabbit.events.TimelineKind
import com.this_way_up.rabbit.food.MealCategory
import com.this_way_up.rabbit.ui.components.icon
import com.this_way_up.rabbit.health.glucose.GlucosePrediction
import com.this_way_up.rabbit.health.glucose.GlucoseReading
import com.this_way_up.rabbit.settings.GlucoseUnit
import com.this_way_up.rabbit.settings.LocalAppSettings
import com.this_way_up.rabbit.ui.components.rememberChartReveal
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import com.this_way_up.rabbit.text.UiText

// mmol/L. The top matches the official Libre apps closely enough that high readings aren't flattened at the edge
// (values above it are still drawn at the top rather than off the chart).
private const val Y_MIN = 0.0
private const val Y_MAX = 26.0
private val Y_LABELS = listOf(22, 16, 10, 4)
/** Readings further apart than this are drawn as separate segments (sensor gaps). */
private val MAX_GAP: Duration = Duration.ofMinutes(20)

/** The plot's horizontal extent in px, from the design's 306 dp graph: 10 dp padding and a 13 dp label column. */
private fun Density.plotLeft() = 33.dp.toPx()
private fun Density.plotRight(width: Float) = width - 10.dp.toPx()

/** What a shaded period on the glucose chart is; each has its own look. */
enum class PeriodKind {
    /** A light blue region. */
    EXERCISE,
    /** A soft grey region. */
    SLEEP,
    /** A light pink region, behind the others (it can cover days). */
    ILLNESS,
}

/** A period shaded on the glucose chart, from [start] to [end] (null while it's still going, e.g. an illness). */
data class GlucoseChartPeriod(
    val start: Instant,
    val end: Instant?,
    val label: com.this_way_up.rabbit.text.UiText,
    val kind: PeriodKind = PeriodKind.EXERCISE,
)

/** How close (in dp) a tap must land to a logged-event marker to pick it rather than a reading. */
private const val MARKER_HIT_DP = 14
/** The event icon at the foot of each marker. */
private const val MARKER_ICON_DP = 14

/**
 * The glucose graph from the Figma Home frame: a light grey plot with the target range band, history in black,
 * the forecast dashed in Accent Primary with its uncertainty band, and a dashed "now" line. Tap or drag across
 * it to show a reading's tooltip ("11:05 · 7.5 mmol/L"), as in the design. Units and the target band follow Settings.
 *
 * Context for the line: [periods] are shaded behind it (workouts light blue, sleep soft grey, illness light
 * pink), and each of [markers] (meals, insulin, mood
 * and other logged events) is a dotted vertical line with a dot where it meets the glucose line and the event's
 * icon at the bottom. Tapping a marker shows what was logged ("12:30 · Meal · 45g carbs").
 */
@Composable
fun GlucoseChart(
    readings: List<GlucoseReading>,
    predictions: List<GlucosePrediction>,
    window: GlucoseWindow,
    now: Instant,
    modifier: Modifier = Modifier,
    markers: List<TimelineEvent> = emptyList(),
    periods: List<GlucoseChartPeriod> = emptyList(),
    zone: ZoneId = ZoneId.systemDefault(),
) {
    // Icon painters for every kind (and mood), made once; drawing them is just a tinted draw call.
    val kindPainters = TimelineKind.entries.associateWith { rememberVectorPainter(it.icon) }
    val moodPainters = Mood.entries.associateWith { rememberVectorPainter(it.icon) }
    val mealPainters = MealCategory.entries.associateWith { rememberVectorPainter(it.icon) }
    val iconTint = remember { ColorFilter.tint(RabbitColors.ForegroundDarkGrey) }
    val measurer = rememberTextMeasurer()
    val axisStyle = RabbitType.Axis.copy(color = RabbitColors.ForegroundMiddleGrey)
    val tooltipStyle = RabbitType.Tooltip.copy(color = RabbitColors.ForegroundPrimary)
    val emptyStyle = RabbitType.CardCaption.copy(color = RabbitColors.ForegroundMiddleGrey)
    val timeFormat = remember { DateTimeFormatter.ofPattern("HH:mm") }
    val settings = LocalAppSettings.current
    val unit = settings.glucoseUnit
    val target = settings.targetRange
    val history = remember(readings) { readings.sortedBy { it.time } }
    var selected by remember(history) { mutableStateOf<GlucoseReading?>(null) }
    var selectedMarker by remember(markers) { mutableStateOf<TimelineEvent?>(null) }
    // The line draws in from the left when the chart appears or its timescale changes (the motion study).
    val reveal = rememberChartReveal(window)
    val start = now.minus(window.duration)
    val end = now.plus(PREDICTION_HORIZON)
    val spanMillis = Duration.between(start, end).toMillis().toFloat()
    val shownMarkers = remember(markers, start, now) {
        markers.filter { !it.time.isBefore(start) && !it.time.isAfter(now) }.sortedBy { it.time }
    }
    // Illness first (behind), then sleep, then workouts on top.
    val shownPeriods = remember(periods, start, now) {
        periods.filter { (it.end ?: now) > start && it.start < now }
            .sortedBy { when (it.kind) { PeriodKind.ILLNESS -> 0; PeriodKind.SLEEP -> 1; PeriodKind.EXERCISE -> 2 } }
    }
    val res = LocalResources.current
    fun clock(t: Instant) = timeFormat.format(t.atZone(zone))
    val windowLabel = res.getString(window.label)
    val description = (if (readings.isEmpty()) res.getString(R.string.chart_description_empty, windowLabel)
        else res.getString(R.string.chart_description, windowLabel) +
            if (predictions.isEmpty()) "" else res.getString(R.string.chart_description_forecast)) +
        listOfNotNull(
            shownMarkers.takeIf { it.isNotEmpty() }?.let { m ->
                res.getString(R.string.chart_description_logged,
                    m.joinToString(", ") { res.getString(R.string.chart_description_marker, it.title.resolve(res), clock(it.time)) })
            },
            shownPeriods.takeIf { it.isNotEmpty() }?.let { p ->
                res.getString(R.string.chart_description_shaded, p.joinToString(", ") {
                    val label = it.label.resolve(res)
                    it.end?.let { e -> res.getString(R.string.chart_description_period, label, clock(it.start), clock(e)) }
                        ?: res.getString(R.string.chart_description_period_ongoing, label, clock(it.start))
                })
            },
        ).joinToString("")

    /** The marker within [hit] px of [x], if any. */
    fun markerAt(x: Float, left: Float, right: Float, hit: Float): TimelineEvent? {
        if (shownMarkers.isEmpty() || right <= left) return null
        fun mx(t: Instant) = left + (right - left) * (Duration.between(start, t).toMillis() / spanMillis)
        return shownMarkers.minByOrNull { abs(mx(it.time) - x) }?.takeIf { abs(mx(it.time) - x) <= hit }
    }

    fun nearest(x: Float, left: Float, right: Float): GlucoseReading? {
        if (history.isEmpty() || right <= left) return null
        val millis = ((x - left) / (right - left) * spanMillis).toLong()
        val time = start.plusMillis(millis)
        return history.minByOrNull { abs(Duration.between(it.time, time).toMillis()) }
    }

    /** A tap or drag at [x]: a marker within [hit] px wins; otherwise the nearest reading. */
    fun select(x: Float, left: Float, right: Float, hit: Float) {
        val marker = markerAt(x, left, right, hit)
        selectedMarker = marker
        selected = if (marker == null) nearest(x, left, right) else null
    }

    // Text is measured once per data/window change, not on every frame of the reveal.
    val axisText = remember(start, window, zone, measurer, axisStyle, unit, res) {
        val mid = start.plus(window.duration.dividedBy(2))
        AxisText(
            // The gridline positions stay in mmol/L; in mg/dL their labels read 252, 180, 108 and 36.
            yLabels = Y_LABELS.map { it.toDouble() to measurer.measure(if (unit == GlucoseUnit.MMOL) it.toString() else unit.format(it.toDouble()), axisStyle) },
            xLabels = listOf(
                start to timeFormat.format(start.atZone(zone)),
                mid to timeFormat.format(mid.atZone(zone)),
                now to res.getString(R.string.chart_axis_now),
                end to res.getString(R.string.chart_axis_forecast, PREDICTION_HORIZON.toHours().toInt()),
            ).map { (time, text) -> time to measurer.measure(text, axisStyle) },
            lineHeight = measurer.measure("00:00", axisStyle).size.height.toFloat(),
            empty = measurer.measure(res.getString(R.string.chart_empty), emptyStyle),
        )
    }

    Spacer(
        modifier
            .semantics { contentDescription = description }
            .pointerInput(history, start, shownMarkers) {
                detectTapGestures { offset ->
                    select(offset.x, plotLeft(), plotRight(size.width.toFloat()), MARKER_HIT_DP.dp.toPx())
                }
            }
            .pointerInput(history, start, shownMarkers) {
                detectHorizontalDragGestures { change, _ ->
                    select(change.position.x, plotLeft(), plotRight(size.width.toFloat()), MARKER_HIT_DP.dp.toPx())
                }
            }
            .drawWithCache {
                // Geometry and paths: rebuilt only when the size or data change.
                val padding = 10.dp.toPx()
                val left = plotLeft()
                val right = plotRight(size.width)
                val top = padding
                val bottom = size.height - padding - axisText.lineHeight - padding
                val corner = 10.dp.toPx()
                val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))
                val stroke = 3.dp.toPx()
                fun x(time: Instant) = left + (right - left) * (Duration.between(start, time).toMillis() / spanMillis)
                fun y(value: Double) = bottom - (bottom - top) * (((value.coerceIn(Y_MIN, Y_MAX) - Y_MIN) / (Y_MAX - Y_MIN)).toFloat())

                val band = predictions.filter { it.lower != null && it.upper != null }.sortedBy { it.time }
                val area = if (band.size < 2) null else Path().apply {
                    band.forEachIndexed { i, p -> if (i == 0) moveTo(x(p.time), y(p.upper!!)) else lineTo(x(p.time), y(p.upper!!)) }
                    band.asReversed().forEach { p -> lineTo(x(p.time), y(p.lower!!)) }
                    close()
                }
                val points = history.map { it.time to it.mmolPerLitre }
                val historyPath = seriesPath(points, ::x, ::y)
                // Start the forecast at the latest reading so the two lines join.
                val forecastPath = if (predictions.isEmpty()) null
                    else seriesPath(listOfNotNull(points.lastOrNull()) + predictions.sortedBy { it.time }.map { it.time to it.mmolPerLitre }, ::x, ::y)
                val solid = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val dashed = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 10.dp.toPx())))
                val latest = points.lastOrNull()?.let { (time, value) -> Offset(x(time), y(value)) }
                val nowX = x(now)
                val labelCentre = padding + 6.5.dp.toPx()

                // Periods: rounded regions the plot's height, clipped to its edges.
                val periodRects = shownPeriods.map { p ->
                    val l = x(maxOf(p.start, start)).coerceIn(left, right)
                    val r = x(minOf(p.end ?: now, now)).coerceIn(left, right)
                    PeriodRect(p.kind, Offset(l, top), Size((r - l).coerceAtLeast(2.dp.toPx()), bottom - top))
                }
                // Markers: x, where the line is at that time (null in a sensor gap), and an icon slot. Icons that
                // would overlap stack upwards (up to three high) rather than covering each other.
                val icon = MARKER_ICON_DP.dp.toPx()
                val iconGap = 2.dp.toPx()
                val rowEnds = FloatArray(3) { Float.NEGATIVE_INFINITY }
                val markerDraws = shownMarkers.map { m ->
                    val mx = x(m.time)
                    val my = valueAt(history, m.time)?.let(::y)
                    val row = rowEnds.indices.firstOrNull { mx - icon / 2f >= rowEnds[it] + iconGap } ?: rowEnds.lastIndex
                    rowEnds[row] = mx + icon / 2f
                    val iconTop = bottom - iconGap * 2 - icon - row * (icon + iconGap * 2)
                    MarkerDraw(m, mx, my, Offset((mx - icon / 2f).coerceIn(left, right - icon), iconTop))
                }
                val markerLine = PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 4.dp.toPx()))

                onDrawBehind {
                    drawRoundRect(RabbitColors.BackgroundMiddleGrey, topLeft = Offset(left, top), size = Size(right - left, bottom - top),
                        cornerRadius = CornerRadius(corner, corner))
                    // The target range, a darker band across the plot.
                    drawRect(RabbitColors.ForegroundLightGrey.copy(alpha = 0.5f),
                        topLeft = Offset(left, y(target.endInclusive)),
                        size = Size(right - left, y(target.start) - y(target.endInclusive)))
                    for ((value, layout) in axisText.yLabels) {
                        drawText(layout, topLeft = Offset(labelCentre - layout.size.width / 2f, y(value) - layout.size.height / 2f))
                    }
                    for ((time, layout) in axisText.xLabels) {
                        val textLeft = (x(time) - layout.size.width / 2f).coerceIn(left, right - layout.size.width)
                        drawText(layout, topLeft = Offset(textLeft, bottom + padding))
                    }
                    if (history.isEmpty() && predictions.isEmpty()) {
                        val layout = axisText.empty
                        drawText(layout, topLeft = Offset((left + right - layout.size.width) / 2f, (top + bottom - layout.size.height) / 2f))
                        return@onDrawBehind
                    }

                    // Per frame: only the reveal clip and the selection are read here.
                    val current = selected
                    val currentMarker = selectedMarker
                    clipRect(left, top, left + (right - left) * reveal.value, bottom) {
                        for (rect in periodRects) {
                            val fill = when (rect.kind) {
                                PeriodKind.EXERCISE -> RabbitColors.AccentSecondary.copy(alpha = 0.16f)
                                PeriodKind.SLEEP -> RabbitColors.ForegroundDarkGrey.copy(alpha = 0.24f)
                                PeriodKind.ILLNESS -> RabbitColors.AccentPrimary.copy(alpha = 0.14f)
                            }
                            drawRoundRect(fill, topLeft = rect.topLeft, size = rect.size, cornerRadius = CornerRadius(corner, corner))
                        }
                        for (d in markerDraws) {
                            drawLine(if (d.event == currentMarker) RabbitColors.ForegroundDarkGrey else RabbitColors.ForegroundMiddleGrey,
                                Offset(d.x, top), Offset(d.x, bottom), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round,
                                pathEffect = markerLine)
                        }
                        drawLine(RabbitColors.ForegroundMiddleGrey, Offset(nowX, top), Offset(nowX, bottom),
                            strokeWidth = 1.dp.toPx(), pathEffect = dash)
                        area?.let { drawPath(it, RabbitColors.AccentPrimary.copy(alpha = 0.2f)) }
                        drawPath(historyPath, RabbitColors.ForegroundSecondary, style = solid)
                        forecastPath?.let { drawPath(it, RabbitColors.AccentPrimary, style = dashed) }
                        latest?.let { drawCircle(RabbitColors.ForegroundSecondary, radius = stroke * 1.5f, center = it) }
                        for (d in markerDraws) {
                            d.y?.let { my ->
                                // A white dot ringed in the line's colour, where the event meets the line.
                                drawCircle(RabbitColors.ForegroundSecondary, radius = stroke * 1.9f, center = Offset(d.x, my))
                                drawCircle(RabbitColors.BackgroundSecondary, radius = stroke * 1.2f, center = Offset(d.x, my))
                            }
                            val painter = d.event.mood?.let { moodPainters[it] } ?: d.event.mealCategory?.let { mealPainters[it] }
                                ?: kindPainters.getValue(d.event.kind)
                            drawCircle(RabbitColors.BackgroundSecondary, radius = icon * 0.72f,
                                center = Offset(d.iconTopLeft.x + icon / 2f, d.iconTopLeft.y + icon / 2f))
                            translate(d.iconTopLeft.x, d.iconTopLeft.y) {
                                with(painter) { draw(Size(icon, icon), colorFilter = iconTint) }
                            }
                        }
                        current?.let { reading ->
                            val sx = x(reading.time)
                            drawLine(RabbitColors.ForegroundMiddleGrey, Offset(sx, top), Offset(sx, bottom), strokeWidth = 1.dp.toPx(), pathEffect = dash)
                            drawCircle(RabbitColors.BackgroundSecondary, radius = stroke * 2f, center = Offset(sx, y(reading.mmolPerLitre)))
                            drawCircle(RabbitColors.ForegroundMiddleGrey, radius = stroke * 1.4f, center = Offset(sx, y(reading.mmolPerLitre)))
                        }
                    }

                    val tooltip = currentMarker?.let { m ->
                        listOfNotNull(timeFormat.format(m.time.atZone(zone)), m.title.resolve(res), m.detail?.resolve(res), m.nutrition?.resolve(res))
                            .joinToString(UiText.SEPARATOR) to m.time
                    } ?: current?.let { reading ->
                        // A reading during a workout, sleep or illness says so (the workout first, if they overlap).
                        val during = shownPeriods.lastOrNull { reading.time >= it.start && reading.time <= (it.end ?: now) }?.label?.resolve(res)
                        listOfNotNull(timeFormat.format(reading.time.atZone(zone)), unit.withUnit(reading.mmolPerLitre).resolve(res), during)
                            .joinToString(UiText.SEPARATOR) to reading.time
                    }
                    tooltip?.let { (text, time) ->
                        // Measured only while something is selected (taps and drags), never during the reveal.
                        val padX = 10.dp.toPx()
                        // A meal's nutrition can be long: wrap within the plot rather than run off it.
                        val layout = measurer.measure(text, tooltipStyle,
                            constraints = Constraints(maxWidth = (right - left - padX * 2).toInt().coerceAtLeast(1)))
                        val padY = 6.dp.toPx()
                        val w = layout.size.width + padX * 2
                        val h = layout.size.height + padY * 2
                        val boxLeft = (x(time) - w / 2f).coerceIn(left, (right - w).coerceAtLeast(left))
                        val boxTop = top + 10.dp.toPx()
                        drawRoundRect(RabbitColors.BackgroundPrimary, topLeft = Offset(boxLeft, boxTop), size = Size(w, h),
                            cornerRadius = CornerRadius(corner, corner))
                        drawText(layout, topLeft = Offset(boxLeft + padX, boxTop + padY))
                    }
                }
            },
    )
}

/** A period's precomputed region. */
private class PeriodRect(val kind: PeriodKind, val topLeft: Offset, val size: Size)

/** A marker's precomputed drawing: its line's x, the glucose line's y there (if any), and its icon's corner. */
private class MarkerDraw(val event: TimelineEvent, val x: Float, val y: Float?, val iconTopLeft: Offset)

/** The glucose at [time], between the readings either side (none inside a sensor gap or outside the readings). */
private fun valueAt(history: List<GlucoseReading>, time: Instant): Double? {
    val after = history.indexOfFirst { !it.time.isBefore(time) }
    if (after < 0) return null
    val next = history[after]
    if (next.time == time) return next.mmolPerLitre
    val previous = history.getOrNull(after - 1) ?: return null
    val gap = Duration.between(previous.time, next.time)
    if (gap > MAX_GAP) return null
    val f = Duration.between(previous.time, time).toMillis().toDouble() / gap.toMillis()
    return previous.mmolPerLitre + (next.mmolPerLitre - previous.mmolPerLitre) * f
}

/** The chart's text, measured once: y labels with their values, x labels with their times. */
private class AxisText(
    val yLabels: List<Pair<Double, TextLayoutResult>>,
    val xLabels: List<Pair<Instant, TextLayoutResult>>,
    val lineHeight: Float,
    val empty: TextLayoutResult,
)

/** One path through [points], broken where readings are more than [MAX_GAP] apart (sensor gaps). */
private fun seriesPath(points: List<Pair<Instant, Double>>, x: (Instant) -> Float, y: (Double) -> Float): Path {
    val path = Path()
    var previous: Instant? = null
    for ((time, value) in points) {
        val last = previous
        if (last == null || Duration.between(last, time) > MAX_GAP) path.moveTo(x(time), y(value))
        else path.lineTo(x(time), y(value))
        previous = time
    }
    return path
}

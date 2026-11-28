package com.this_way_up.rabbit.ui.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.data.remote.AnalyticsSession
import com.this_way_up.rabbit.data.remote.AnalyticsSessionEpisode
import com.this_way_up.rabbit.settings.GlucoseUnit
import com.this_way_up.rabbit.settings.LocalAppSettings
import com.this_way_up.rabbit.ui.components.ChartPanel
import com.this_way_up.rabbit.ui.components.DashedSeparator
import com.this_way_up.rabbit.ui.components.EmptyChart
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Read-only Session Explorer: one session's contents and recorded context. Uses the same server analysis as FoodCard's After Meals. */
@Composable
internal fun SessionExplorerCard(
    state: SessionExplorerState,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val date = remember { DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.getDefault()) }
    MetricCard(Icons.Meal, stringResource(R.string.session_title), stringResource(R.string.session_subtitle)) {
        when {
            !state.configured -> {
                EmptyChart(stringResource(R.string.session_not_configured), 150.dp)
                RefreshSessions(onRefresh)
            }
            state.loading -> LoadingSessions()
            state.error != null -> {
                Text(state.error, style = RabbitType.CardCaption, color = RabbitColors.ForegroundDarkGrey)
                RefreshSessions(onRefresh)
            }
            state.sessions.isEmpty() -> {
                EmptyChart(stringResource(R.string.session_empty), 140.dp)
                RefreshSessions(onRefresh)
            }
            else -> {
                Text(stringResource(R.string.session_count, state.sessions.size), style = RabbitType.CardCaption,
                    color = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.padding(horizontal = 10.dp))
                Column(Modifier.fillMaxWidth().background(RabbitColors.BackgroundMiddleGrey, RabbitShapes.Card)
                    .padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.sessions.take(8).forEachIndexed { index, session ->
                        SessionRow(session, state.selectedID == session.sessionID,
                            date.format(session.start.atZone(zone)), onSelect)
                        if (index < minOf(state.sessions.size, 8) - 1) DashedSeparator()
                    }
                    if (state.sessions.size > 8)
                        Text(stringResource(R.string.session_most_recent), style = RabbitType.RowSubtitle,
                            color = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.padding(8.dp))
                }
                when {
                    state.detailLoading -> LoadingSessions()
                    state.detailError != null -> {
                        Text(state.detailError, style = RabbitType.CardCaption, color = RabbitColors.ForegroundDarkGrey)
                        RefreshSessions(onRefresh)
                    }
                    state.episode != null && state.episode.session.sessionID == state.selectedID ->
                        SessionDetails(state.episode)
                }
                Text(stringResource(R.string.session_disclaimer), style = RabbitType.RowSubtitle,
                    color = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.padding(horizontal = 10.dp))
            }
        }
    }
}

@Composable
private fun LoadingSessions() {
    Row(Modifier.fillMaxWidth().height(105.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(modifier = Modifier.size(23.dp), color = RabbitColors.ForegroundDarkGrey,
            strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.session_loading), style = RabbitType.CardCaption,
            color = RabbitColors.ForegroundMiddleGrey)
    }
}

@Composable
private fun RefreshSessions(onClick: () -> Unit) {
    Text(stringResource(R.string.session_refresh), style = RabbitType.RowTitle,
        color = RabbitColors.ForegroundSecondary,
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick).padding(10.dp))
}

@Composable
private fun SessionRow(session: AnalyticsSession, selected: Boolean, time: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().background(if (selected) RabbitColors.BackgroundSecondary else RabbitColors.BackgroundMiddleGrey,
        RoundedCornerShape(12.dp)).clickable(role = Role.Button) { onSelect(session.sessionID) }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(session.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = RabbitType.RowTitle,
                color = RabbitColors.ForegroundSecondary)
            Text(time, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundDarkGrey)
        }
        Text(stringResource(R.string.session_entries_count, session.entries.size), style = RabbitType.RowSubtitle,
            color = RabbitColors.ForegroundDarkGrey)
    }
}

@Composable
private fun SessionDetails(episode: AnalyticsSessionEpisode) {
    val unit = LocalAppSettings.current.glucoseUnit
    val session = episode.session
    val time = remember { DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()) }
    val zone = ZoneId.systemDefault()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 12.dp)) {
        Text(stringResource(R.string.session_contents), style = RabbitType.CardLabel, color = RabbitColors.ForegroundSecondary)
        session.entries.forEach { entry ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(time.format(entry.time.atZone(zone)), style = RabbitType.RowSubtitle,
                    color = RabbitColors.ForegroundDarkGrey)
                Text(entry.name, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundSecondary,
                    modifier = Modifier.weight(1f))
                Text(entry.carbohydrateGrams?.let { stringResource(R.string.session_grams, formatGrams(it)) } ?: "—",
                    style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundDarkGrey)
            }
        }
        Text(
            if (session.unknownCarbohydrateEntries > 0)
                stringResource(R.string.session_carbs_partial, formatGrams(session.knownCarbohydrateGrams), session.unknownCarbohydrateEntries)
            else stringResource(R.string.session_carbs, formatGrams(session.knownCarbohydrateGrams)),
            style = RabbitType.CardCaption, color = RabbitColors.ForegroundSecondary,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
        Text(stringResource(R.string.session_glucose), style = RabbitType.CardLabel,
            color = RabbitColors.ForegroundSecondary)
        if (!episode.complete || episode.glucose.count { it.changeMmolL != null } < 2) {
            EmptyChart(stringResource(R.string.session_insufficient_glucose), 190.dp)
        } else {
            ChartPanel {
                SessionResponseChart(episode, unit)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(episode.baselineMmolL?.let(unit::format) ?: "—", style = RabbitType.SummaryValue,
                    color = RabbitColors.ForegroundSecondary)
                Text(stringResource(R.string.session_baseline, stringResource(unit.label)), style = RabbitType.RowSubtitle,
                    color = RabbitColors.ForegroundMiddleGrey)
            }
            Column(Modifier.weight(1f)) {
                Text(episode.peakChangeMmolL?.let { signedValue(unit, it) } ?: "—", style = RabbitType.SummaryValue,
                    color = RabbitColors.ForegroundSecondary)
                Text(stringResource(R.string.session_peak_change, stringResource(unit.label)), style = RabbitType.RowSubtitle,
                    color = RabbitColors.ForegroundMiddleGrey)
            }
        }
        Text(stringResource(R.string.session_recorded_context), style = RabbitType.CardLabel, color = RabbitColors.ForegroundSecondary)
        val insulin = episode.insulinPrevious6h + episode.insulinNext3h
        if (insulin.isEmpty()) {
            Text(stringResource(R.string.session_insulin_none), style = RabbitType.RowSubtitle,
                color = RabbitColors.ForegroundDarkGrey, modifier = Modifier.padding(horizontal = 10.dp))
        } else {
            insulin.sortedBy { it.minute }.forEach { event ->
                Text(stringResource(R.string.session_insulin_item, formatGrams(event.units), formatMinute(event.minute)),
                    style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundDarkGrey,
                    modifier = Modifier.padding(horizontal = 10.dp))
            }
        }
        val exercises = episode.exercisePrevious3h + episode.exerciseNext3h
        Text(stringResource(R.string.session_exercise_count, exercises.size), style = RabbitType.RowSubtitle,
            color = RabbitColors.ForegroundDarkGrey, modifier = Modifier.padding(horizontal = 10.dp))
        if (episode.precedingSessions > 0 || episode.followingSessions > 0)
            Text(stringResource(R.string.session_nearby, episode.precedingSessions, episode.followingSessions),
                style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundDarkGrey,
                modifier = Modifier.padding(horizontal = 10.dp))
        if (episode.contextFlags.isNotEmpty())
            Text(stringResource(R.string.session_context_flags, episode.contextFlags.joinToString(", ") { it.replace('_', ' ') }),
                style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundDarkGrey,
                modifier = Modifier.padding(horizontal = 10.dp))
    }
}

/** Neutral, gap-aware change-from-baseline chart. The server's null points are never bridged. */
@Composable
private fun SessionResponseChart(episode: AnalyticsSessionEpisode, unit: GlucoseUnit) {
    val readings = episode.glucose
    val values = readings.mapNotNull { it.changeMmolL?.let(unit::fromMmol) }
    val bottom = minOf(values.minOrNull() ?: -1.0, 0.0) - 0.75 * (if (unit == GlucoseUnit.MGDL) 18 else 1)
    val top = maxOf(values.maxOrNull() ?: 1.0, 0.0) + 0.75 * (if (unit == GlucoseUnit.MGDL) 18 else 1)
    var selectedMinute by remember(episode.session.sessionID) { mutableStateOf<Int?>(null) }
    val plotStart = -30f
    val plotEnd = 180f
    val start = plotStart.toDouble()
    val end = plotEnd.toDouble()
    fun nearestMinute(x: Float, width: Float): Int? {
        val minute = start + x.coerceIn(0f, width) / width.coerceAtLeast(1f) * (end - start)
        return readings.filter { it.changeMmolL != null }.minByOrNull { abs(it.minute - minute) }?.minute
    }
    val marker = selectedMinute?.let { minute -> readings.firstOrNull { it.minute == minute } }
    Text(stringResource(R.string.session_chart_note), style = RabbitType.RowSubtitle,
        color = RabbitColors.ForegroundDarkGrey)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(55.dp).height(215.dp)) {
            Text(signedNumber(unit, top), style = RabbitType.Axis, color = RabbitColors.ForegroundMiddleGrey,
                modifier = Modifier.align(Alignment.TopStart))
            Text("0", style = RabbitType.Axis, color = RabbitColors.ForegroundMiddleGrey,
                modifier = Modifier.offset(y = (215f * (top / (top - bottom))).toFloat().dp - 7.dp))
            Text(signedNumber(unit, bottom), style = RabbitType.Axis, color = RabbitColors.ForegroundMiddleGrey,
                modifier = Modifier.align(Alignment.BottomStart))
        }
        Canvas(Modifier.fillMaxWidth().height(215.dp)
            .semantics { contentDescription = "Glucose change from session start, in ${if (unit == GlucoseUnit.MMOL) "mmol/L" else "mg/dL"}; select points for details" }
            .pointerInput(episode.session.sessionID, readings) { detectTapGestures { position ->
                selectedMinute = nearestMinute(position.x, size.width.toFloat())
            } }
            .pointerInput(episode.session.sessionID, readings) { detectHorizontalDragGestures { change, _ ->
                selectedMinute = nearestMinute(change.position.x, size.width.toFloat())
            } }
        ) {
            fun x(minute: Double) = ((minute - start) / (end - start) * size.width).toFloat()
            fun y(value: Double) = ((top - value) / (top - bottom) * size.height).toFloat()
            val faint = RabbitColors.ForegroundLightGrey
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))
            for (tick in 0..4) {
                val yLine = size.height * tick / 4f
                drawLine(faint, Offset(0f, yLine), Offset(size.width, yLine), 1.dp.toPx(), pathEffect = dash)
            }
            drawLine(RabbitColors.ForegroundMiddleGrey, Offset(0f, y(0.0)), Offset(size.width, y(0.0)), 1.dp.toPx())
            drawLine(faint, Offset(x(0.0), 0f), Offset(x(0.0), size.height), 1.dp.toPx(), pathEffect = dash)
            // A short tick at the top for each logged food, and a dashed event line for nearby insulin.
            episode.session.entries.forEach { entry ->
                if (entry.minute in start..end) drawLine(RabbitColors.ForegroundDarkGrey,
                    Offset(x(entry.minute), 0f), Offset(x(entry.minute), 10.dp.toPx()), 2.dp.toPx())
            }
            (episode.insulinPrevious6h + episode.insulinNext3h).forEach { event ->
                if (event.minute in start..end) drawLine(RabbitColors.ForegroundMiddleGrey,
                    Offset(x(event.minute), 0f), Offset(x(event.minute), size.height), 1.dp.toPx(), pathEffect = dash)
            }
            var path = Path()
            var started = false
            readings.forEach { point ->
                val value = point.changeMmolL?.let(unit::fromMmol)
                if (value == null || point.minute.toDouble() !in start..end) {
                    if (started) drawPath(path, RabbitColors.ForegroundSecondary, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
                    path = Path()
                    started = false
                } else if (!started) {
                    path.moveTo(x(point.minute.toDouble()), y(value))
                    started = true
                } else path.lineTo(x(point.minute.toDouble()), y(value))
            }
            if (started) drawPath(path, RabbitColors.ForegroundSecondary, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
            marker?.changeMmolL?.let(unit::fromMmol)?.let { value ->
                val centre = Offset(x(marker.minute.toDouble()), y(value))
                drawLine(RabbitColors.ForegroundMiddleGrey, Offset(centre.x, 0f), Offset(centre.x, size.height),
                    1.dp.toPx(), pathEffect = dash)
                drawCircle(RabbitColors.BackgroundSecondary, radius = 6.dp.toPx(), center = centre)
                drawCircle(RabbitColors.ForegroundSecondary, radius = 4.dp.toPx(), center = centre)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 55.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf("−30", "0", "+60", "+120", "+180").forEach { tick ->
            Text(tick, style = RabbitType.Axis, color = RabbitColors.ForegroundMiddleGrey)
        }
    }
    Text(if (marker?.changeMmolL != null)
            stringResource(R.string.session_chart_selected, formatMinute(marker.minute.toDouble()),
                signedValue(unit, marker.changeMmolL))
         else stringResource(R.string.session_chart_hint),
        style = RabbitType.Tooltip, color = RabbitColors.ForegroundDarkGrey)
}

private fun formatGrams(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)
private fun formatMinute(value: Double): String = String.format(Locale.getDefault(), "%+.0f min", value)
private fun signedNumber(unit: GlucoseUnit, mmol: Double): String = String.format(Locale.getDefault(),
    if (unit == GlucoseUnit.MGDL) "%+.0f" else "%+.1f", mmol)
private fun signedValue(unit: GlucoseUnit, mmol: Double): String = signedNumber(unit, unit.fromMmol(mmol))

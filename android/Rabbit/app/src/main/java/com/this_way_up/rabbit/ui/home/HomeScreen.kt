package com.this_way_up.rabbit.ui.home

import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import java.util.Locale
import java.time.format.DateTimeFormatter
import java.time.ZoneId
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.events.spanText
import com.this_way_up.rabbit.events.IllnessEpisode
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.remember
import androidx.compose.animation.core.tween
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.events.TimelineEvent
import com.this_way_up.rabbit.events.TimelineKind
import com.this_way_up.rabbit.health.glucose.GlucosePrediction
import com.this_way_up.rabbit.health.glucose.GlucoseReading
import com.this_way_up.rabbit.ui.components.CardActionButton
import com.this_way_up.rabbit.ui.components.DashedSeparator
import com.this_way_up.rabbit.ui.components.RabbitCard
import com.this_way_up.rabbit.ui.components.RabbitScreen
import com.this_way_up.rabbit.ui.components.StaggerColumn
import com.this_way_up.rabbit.ui.components.rememberStaggerTimeline
import com.this_way_up.rabbit.ui.components.TimelineRow
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitTheme
import com.this_way_up.rabbit.ui.theme.RabbitType
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import com.this_way_up.rabbit.text.text

/**
 * The Today tab from the Figma "Home" frame: the date with the Connections button (Sources) and settings gear,
 * Latest Glucose, today's stats, and Recent Events with its "Add a note." button, which opens the Log Event
 * sheet on its list of types.
 */
@Composable
fun HomeScreen(
    state: HomeState,
    onSelectWindow: (GlucoseWindow) -> Unit,
    onConnect: () -> Unit,
    connecting: Boolean,
    onOpenGlucose: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHistory: () -> Unit,
    onLogEvent: () -> Unit,
    modifier: Modifier = Modifier,
    onResolveIllness: () -> Unit = {},
    onDismissIllness: () -> Unit = {},
    /** Opens a logged meal's details. */
    onOpenMeal: (String) -> Unit = {},
    /** Opens a logged medication dose. */
    onOpenMedication: (String) -> Unit = {},
) {
    // Keeps "5 minutes ago" and the chart's "Now" current between data refreshes.
    val now by produceState(Instant.now()) {
        while (true) {
            delay(30_000.milliseconds)
            value = Instant.now()
        }
    }

    RabbitScreen(stringResource(R.string.screen_rabbit), state.today, modifier, onOpenSettings = onOpenSettings) {
        if (state.needsHealthConnect)
            ConnectPrompt(onConnect, connecting)

        // The illness the card was showing, kept so it still has its text while it animates away once resolved.
        var promptIllness by remember { mutableStateOf(state.activeIllness) }
        LaunchedEffect(state.activeIllness) { state.activeIllness?.let { promptIllness = it } }

        // One item for the stagger: the Feeling Better card (while an illness is unresolved) above the glucose card.
        Column {
            AnimatedVisibility(
                visible = state.showIllnessPrompt,
                enter = fadeIn(tween(RabbitMotion.CONTENT, easing = RabbitMotion.ContentEase)) +
                    expandVertically(tween(RabbitMotion.CONTENT, easing = RabbitMotion.ContentEase)),
                exit = fadeOut(tween(RabbitMotion.CONTENT, easing = RabbitMotion.Standard)) +
                    shrinkVertically(tween(RabbitMotion.CONTENT, easing = RabbitMotion.Standard)),
            ) {
                // Its own 20 dp gap animates with it, so the glucose card slides up smoothly.
                Column {
                    promptIllness?.let { illness ->
                        IllnessPrompt(illness, now, onResolveIllness, onDismissIllness)
                    }
                    Spacer(Modifier.height(20.dp))
                }
            }

            GlucoseCard(
                latest = state.latestGlucose,
                readings = state.glucoseReadings,
                predictions = state.glucosePredictions,
                trend = state.glucoseTrend,
                window = state.window,
                now = now,
                onSelectWindow = onSelectWindow,
                onOpenDetails = onOpenGlucose,
                markers = state.glucoseMarkers,
                periods = state.chartPeriods,
                pumpDataUntil = state.pumpDataUntil,
            )
        }

        DailyStats(
            state.stepsToday,
            state.stepGoal,
            state.restingHeartRate,
            state.lastNightSleep,
        )

        RecentEventsCard(state.recentEvents, onOpenHistory, onLogEvent, onOpenMeal, onOpenMedication)
    }
}

@Composable
private fun ConnectPrompt(onConnect: () -> Unit, connecting: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, RabbitColors.ForegroundDarkGrey, RabbitShapes.Card)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.home_connect_prompt),
            style = RabbitType.CardCaption,
            color = RabbitColors.ForegroundPrimary,
        )
        Button(onClick = onConnect, enabled = !connecting) {
            Text(stringResource(if (connecting) R.string.home_connecting else R.string.home_connect), style = RabbitType.RowTitle)
        }
    }
}

/**
 * Shown above the glucose card while an illness logged in the Log Event sheet is unresolved: how long it's been,
 * the symptoms noted, and two buttons. "Yes, I'm better" resolves it (as the sheet's Resolve does); "Not yet"
 * hides the card until tomorrow.
 */
@Composable
private fun IllnessPrompt(illness: IllnessEpisode, now: Instant, onResolve: () -> Unit, onDismiss: () -> Unit) {
    val started = remember(illness.start) {
        DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(illness.start.atZone(ZoneId.systemDefault()))
    }
    val span = spanText(illness.duration(now)).resolve()
    val note = illness.note?.takeIf { it.isNotBlank() }
    val notYet = stringResource(R.string.illness_prompt_not_yet_description)
    RabbitCard(stringResource(R.string.illness_prompt_title)) {
        Text(
            if (note == null) stringResource(R.string.illness_prompt_text, span, started)
            else stringResource(R.string.illness_prompt_text_with_note, span, started, note),
            style = RabbitType.CardCaption,
            color = RabbitColors.ForegroundSecondary,
        )
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PromptButton(stringResource(R.string.illness_prompt_better), RabbitColors.BackgroundPrimary, RabbitColors.ForegroundPrimary, onResolve,
                Modifier.weight(1f))
            PromptButton(stringResource(R.string.illness_prompt_not_yet), RabbitColors.BackgroundMiddleGrey, RabbitColors.ForegroundSecondary, onDismiss,
                Modifier.weight(1f).semantics { stateDescription = notYet })
        }
    }
}

@Composable
private fun PromptButton(label: String, background: Color, content: Color, onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier
            .height(48.dp)
            .clip(RabbitShapes.IconTile)
            .background(background)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RabbitType.RowTitle, color = content)
    }
}

/**
 * Recent Events: rows 5 dp apart with dashed rules, then the black "Add a note." button, which opens the Log
 * Event sheet on its list of types. The arrow opens History.
 */
@Composable
private fun RecentEventsCard(events: List<TimelineEvent>, onOpenHistory: () -> Unit, onLogEvent: () -> Unit, onOpenMeal: (String) -> Unit,
    onOpenMedication: (String) -> Unit) {
    RabbitCard(stringResource(R.string.recent_events), onOpen = onOpenHistory, openLabel = stringResource(R.string.recent_events_open_history), spacing = 5.dp) {
        if (events.isEmpty()) {
            Text(
                stringResource(R.string.recent_events_empty),
                style = RabbitType.RowSubtitle,
                color = RabbitColors.ForegroundMiddleGrey,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }

        // When something new is logged, the rows stagger in.
        val rows = rememberStaggerTimeline(events.firstOrNull()?.id)
        StaggerColumn(rows, spacing = 5.dp) {
            events.forEachIndexed { index, event ->
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (index > 0) DashedSeparator()
                    TimelineRow(event, showDay = true, onClick = when (event.kind) {
                        TimelineKind.MEAL -> ({ onOpenMeal(event.id) })
                        TimelineKind.MEDICATION -> ({ onOpenMedication(event.id) })
                        else -> null
                    })
                }
            }
        }

        CardActionButton(stringResource(R.string.recent_events_add_note), onLogEvent, onClickLabel = stringResource(R.string.recent_events_log_event))
    }
}

@Preview(widthDp = 412, heightDp = 915, showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun HomeScreenPreview() {
    val now = Instant.now()
    val readings = (0..72).map { i ->
        GlucoseReading(now.minus(Duration.ofMinutes(5L * (72 - i))), 6.6 + 1.8 * sin(i / 9.0), "preview")
    }
    val last = readings.last().mmolPerLitre
    val predictions = (1..12).map { i ->
        GlucosePrediction(now.plus(Duration.ofMinutes(5L * i)), last + 0.06 * i, last + 0.06 * i - 0.08 * i, last + 0.06 * i + 0.08 * i)
    }
    RabbitTheme {
        HomeScreen(
            state = HomeState(
                glucoseDay = readings,
                glucosePredictions = predictions,
                stepsToday = 8432,
                restingHeartRate = 62,
                lastNightSleep = Duration.ofMinutes(440),
                loggedEvents = listOf(
                    TimelineEvent("1", TimelineKind.MEAL, text(R.string.meal_category_lunch), text(R.string.timeline_carbs, "45g"), text(R.string.timeline_meal_quick), now.minus(Duration.ofHours(1))),
                    TimelineEvent("2", TimelineKind.WATER, text(R.string.timeline_hydration), text(R.string.timeline_hydration_volume, "250"), text(R.string.timeline_logged_in_rabbit), now.minus(Duration.ofHours(2))),
                ),
            ),
            onSelectWindow = {},
            onConnect = {},
            connecting = false,
            onOpenGlucose = {},
            onOpenSettings = {},
            onOpenHistory = {},
            onLogEvent = {},
        )
    }
}

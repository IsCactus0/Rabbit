package com.this_way_up.rabbit.ui.history

import com.this_way_up.rabbit.events.TimelineKind
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.ui.components.ChoiceChips
import com.this_way_up.rabbit.ui.components.DashedSeparator
import com.this_way_up.rabbit.ui.components.RabbitCard
import com.this_way_up.rabbit.ui.components.RabbitDatePickerDialog
import com.this_way_up.rabbit.ui.components.RabbitScreen
import com.this_way_up.rabbit.ui.components.StaggerColumn
import com.this_way_up.rabbit.ui.components.rememberStaggerTimeline
import com.this_way_up.rabbit.ui.components.TimelineRow
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import androidx.compose.ui.res.pluralStringResource

/** The History tab from the Figma "History" frame: the date selector, filter chips and the day's Timeline. */
@Composable
fun HistoryScreen(
    state: HistoryState,
    onPreviousDay: () -> Unit,
    onNextDay: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onSelectFilter: (HistoryFilter) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens a logged meal's details (meal rows only). */
    onOpenMeal: (String) -> Unit = {},
    /** Opens a logged medication dose. */
    onOpenMedication: (String) -> Unit = {},
) {
    RabbitScreen(stringResource(R.string.screen_history), state.today, modifier, onOpenSettings = onOpenSettings) {
        DateSelector(state.date, state.today, state.canGoForward, onPreviousDay, onNextDay, onSelectDate)

        ChoiceChips(HistoryFilter.entries, state.filter, { stringResource(it.label) }, onSelectFilter)

        val events = state.events
        RabbitCard(stringResource(R.string.history_timeline), trailingLabel = pluralStringResource(R.plurals.history_event_count, events.size, events.size), spacing = 5.dp) {
            if (events.isEmpty()) {
                Text(
                    if (state.filter == HistoryFilter.ALL) stringResource(R.string.history_empty)
                    else stringResource(R.string.history_empty_filtered, stringResource(state.filter.label).lowercase()),
                    style = RabbitType.RowSubtitle,
                    color = RabbitColors.ForegroundMiddleGrey,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
            // Rows stagger in when the day or filter changes (the motion study's timeline).
            val rows = rememberStaggerTimeline(state.date to state.filter)
            StaggerColumn(rows, spacing = 5.dp) {
                events.forEachIndexed { index, event ->
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (index > 0) DashedSeparator()
                        TimelineRow(event, onClick = when {
                            event.kind == TimelineKind.MEAL && !event.id.startsWith("pending-") -> ({ onOpenMeal(event.id) })
                            event.kind == TimelineKind.MEDICATION -> ({ onOpenMedication(event.id) })
                            else -> null
                        })
                    }
                }
            }
            state.pumpNote?.let { note ->
                Text(
                    note.resolve(),
                    style = RabbitType.RowSubtitle,
                    color = RabbitColors.ForegroundMiddleGrey,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/**
 * The 80 dp date selector: a dark grey outline with 20 dp corners, the day in the middle and arrows either side.
 * The forward arrow is dark grey (and does nothing) on today. Tapping the day opens a calendar (up to today).
 */
@Composable
private fun DateSelector(
    date: LocalDate,
    today: LocalDate,
    canGoForward: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    if (choosing) {
        RabbitDatePickerDialog(
            initial = date,
            latest = today,
            onDismiss = { choosing = false },
            onSelect = { choosing = false; onSelect(it) },
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, RabbitColors.ForegroundDarkGrey, RabbitShapes.Card)
            .padding(horizontal = 18.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DayArrow(Icons.NavigateLeft, stringResource(R.string.history_previous_day), enabled = true, onClick = onPrevious)
        Text(
            DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()).format(date),
            style = RabbitType.DateTitle,
            color = RabbitColors.ForegroundPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier
                .weight(1f)
                .clip(RabbitShapes.Small)
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.history_choose_day)) { choosing = true },
        )
        DayArrow(Icons.NavigateRight, stringResource(R.string.history_next_day), enabled = canGoForward, onClick = onNext)
    }
}

/** The design's arrows are 20 × 32 dp glyphs: the Material Symbol drawn at 64 dp inside a 48 × 40 dp target. */
@Composable
private fun DayArrow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(width = 48.dp, height = 40.dp)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) RabbitColors.ForegroundPrimary else RabbitColors.ForegroundDarkGrey,
            modifier = Modifier.requiredSize(64.dp),
        )
    }
}

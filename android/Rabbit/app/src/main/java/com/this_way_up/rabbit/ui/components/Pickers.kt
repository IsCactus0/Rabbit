@file:OptIn(ExperimentalMaterial3Api::class)

package com.this_way_up.rabbit.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import com.this_way_up.rabbit.ui.theme.Typography
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Rabbit's date and time pickers: white sheets with black text in Zain, black for the selected day and
 * hour, greys for the rest. Every calendar or clock in the app goes through these rather than the
 * platform dialogs, which follow the phone's theme instead of Rabbit's.
 */

/** Material's light slots filled from [RabbitColors], so the stock picker internals come out black on white. */
private val PickerColorScheme = with(RabbitColors) {
    lightColorScheme(
        primary = ForegroundSecondary, onPrimary = ForegroundPrimary,
        primaryContainer = ForegroundSecondary, onPrimaryContainer = ForegroundPrimary,
        inversePrimary = ForegroundPrimary,
        secondary = ForegroundSecondary, onSecondary = ForegroundPrimary,
        secondaryContainer = BackgroundMiddleGrey, onSecondaryContainer = ForegroundSecondary,
        tertiary = ForegroundSecondary, onTertiary = ForegroundPrimary,
        tertiaryContainer = ForegroundSecondary, onTertiaryContainer = ForegroundPrimary,
        background = BackgroundSecondary, onBackground = ForegroundSecondary,
        surface = BackgroundSecondary, onSurface = ForegroundSecondary,
        surfaceVariant = BackgroundMiddleGrey, onSurfaceVariant = ForegroundDarkGrey,
        surfaceTint = BackgroundSecondary,
        inverseSurface = BackgroundPrimary, inverseOnSurface = ForegroundPrimary,
        error = ForegroundSecondary, onError = ForegroundPrimary,
        errorContainer = BackgroundMiddleGrey, onErrorContainer = ForegroundSecondary,
        outline = ForegroundMiddleGrey, outlineVariant = ForegroundLightGrey,
        scrim = BackgroundScrim,
        surfaceBright = BackgroundSecondary, surfaceDim = BackgroundMiddleGrey,
        surfaceContainer = BackgroundSecondary, surfaceContainerHigh = BackgroundSecondary,
        surfaceContainerHighest = BackgroundMiddleGrey,
        surfaceContainerLow = BackgroundSecondary, surfaceContainerLowest = BackgroundSecondary,
    )
}

/** A white dialog sheet in the picker theme, with a title, the picker, and Cancel / Done underneath. */
@Composable
private fun PickerDialog(
    width: androidx.compose.ui.unit.Dp,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        MaterialTheme(colorScheme = PickerColorScheme, typography = Typography, shapes = MaterialTheme.shapes) {
            Surface(
                modifier = Modifier.requiredWidth(width).heightIn(max = 600.dp).wrapContentHeight(),
                shape = RabbitShapes.Card,
                color = RabbitColors.BackgroundSecondary,
                contentColor = RabbitColors.ForegroundSecondary,
            ) {
                Column {
                    Box(Modifier.weight(1f, fill = false)) { content() }
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PickerButton(stringResource(R.string.action_cancel), filled = false, enabled = true, onClick = onDismiss)
                        PickerButton(stringResource(R.string.action_done_short), filled = true, enabled = confirmEnabled, onClick = onConfirm)
                    }
                }
            }
        }
    }
}

/** Pill buttons as elsewhere in the app: black with white text for the action, plain grey text to back out. */
@Composable
private fun PickerButton(label: String, filled: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val container = when {
        !filled -> RabbitColors.BackgroundSecondary
        enabled -> RabbitColors.BackgroundPrimary
        else -> RabbitColors.ForegroundLightGrey
    }
    Box(
        Modifier
            .clip(RabbitShapes.Pill)
            .background(container)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = RabbitType.SheetChip,
            color = if (filled) RabbitColors.ForegroundPrimary else RabbitColors.ForegroundDarkGrey,
        )
    }
}

@Composable
private fun PickerTitle(text: String, padding: PaddingValues) {
    Text(text.uppercase(), style = RabbitType.SectionLabel, color = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.padding(padding))
}

/** DatePicker hands out midnight UTC for each day; these keep that out of the callers. */
private fun LocalDate.toPickerMillis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun Long.toPickerDate() = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()

/**
 * Pick a day. [latest] (inclusive) greys out later days, so the future can't be chosen.
 */
@Composable
fun RabbitDatePickerDialog(
    initial: LocalDate,
    onDismiss: () -> Unit,
    onSelect: (LocalDate) -> Unit,
    latest: LocalDate? = null,
    title: String = stringResource(R.string.picker_choose_date),
) {
    val selectable = remember(latest) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = latest == null || utcTimeMillis.toPickerDate() <= latest
            override fun isSelectableYear(year: Int) = latest == null || year <= latest.year
        }
    }
    val years = remember(latest) { DatePickerDefaults.YearRange.first..(latest?.year ?: DatePickerDefaults.YearRange.last) }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initial.toPickerMillis(),
        yearRange = years,
        selectableDates = selectable,
    )
    val headline = remember { DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.getDefault()) }
    val selected = state.selectedDateMillis?.toPickerDate()

    PickerDialog(
        width = 360.dp,
        onDismiss = onDismiss,
        onConfirm = { selected?.let(onSelect) },
        confirmEnabled = selected != null,
    ) {
        DatePicker(
            state = state,
            showModeToggle = false,
            title = { PickerTitle(title, PaddingValues(start = 24.dp, end = 12.dp, top = 20.dp)) },
            headline = {
                Text(
                    selected?.let(headline::format) ?: "",
                    style = RabbitType.DateTitle,
                    color = RabbitColors.ForegroundSecondary,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp),
                )
            },
            colors = DatePickerDefaults.colors(
                containerColor = RabbitColors.BackgroundSecondary,
                dividerColor = RabbitColors.ForegroundLightGrey,
            ),
        )
    }
}

/**
 * Pick a time of day on the clock dial, in 12-hour form like the times shown beside it. With [latest],
 * Done is greyed out (with a note) while the dial shows a later time, e.g. later today.
 */
@Composable
fun RabbitTimePickerDialog(
    initialHour: Int,
    initialMinute: Int,
    onDismiss: () -> Unit,
    onSelect: (hour: Int, minute: Int) -> Unit,
    latest: LocalTime? = null,
    title: String = stringResource(R.string.picker_choose_time),
) {
    val start = LocalTime.of(initialHour, initialMinute).let { if (latest != null && it > latest) latest else it }
    val state = rememberTimePickerState(initialHour = start.hour, initialMinute = start.minute, is24Hour = false)
    val allowed = latest == null || LocalTime.of(state.hour, state.minute) <= latest
    PickerDialog(
        width = 328.dp,
        onDismiss = onDismiss,
        onConfirm = { if (allowed) onSelect(state.hour, state.minute) },
        confirmEnabled = allowed,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            PickerTitle(title, PaddingValues(top = 20.dp, bottom = 20.dp))
            TimePicker(
                state = state,
                modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally),
                layoutType = TimePickerLayoutType.Vertical,
                colors = TimePickerDefaults.colors(containerColor = RabbitColors.BackgroundSecondary),
            )
            if (!allowed) {
                Text(
                    stringResource(R.string.picker_time_in_future),
                    style = RabbitType.SheetHint,
                    color = RabbitColors.ForegroundDarkGrey,
                    modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
                )
            }
        }
    }
}

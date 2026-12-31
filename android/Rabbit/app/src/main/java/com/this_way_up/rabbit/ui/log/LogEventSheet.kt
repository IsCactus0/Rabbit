package com.this_way_up.rabbit.ui.log

import androidx.activity.compose.BackHandler
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.ui.components.DashedSeparator
import com.this_way_up.rabbit.ui.components.ListRow
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.components.SegmentedControl
import com.this_way_up.rabbit.health.loggedExerciseType
import com.this_way_up.rabbit.health.ExerciseCategory
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.events.EventDraft
import com.this_way_up.rabbit.events.EventInput
import com.this_way_up.rabbit.events.EventType
import com.this_way_up.rabbit.events.IllnessEpisode
import com.this_way_up.rabbit.events.IllnessPhase
import com.this_way_up.rabbit.events.MedicationDose
import com.this_way_up.rabbit.events.Mood
import com.this_way_up.rabbit.events.spanText
import com.this_way_up.rabbit.ui.components.icon
import com.this_way_up.rabbit.ui.components.RabbitSheet
import com.this_way_up.rabbit.ui.components.SheetButton
import com.this_way_up.rabbit.ui.components.SheetField
import com.this_way_up.rabbit.ui.components.SheetFrame
import com.this_way_up.rabbit.ui.components.SheetHint
import com.this_way_up.rabbit.ui.components.SheetHost
import com.this_way_up.rabbit.ui.components.SlidingChipRow
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import androidx.annotation.StringRes

/**
 * Hosts the app and its popups ([SheetHost]) and the Log Event sheet from the Figma "Log Event" frames, shown
 * while [open]. [onAdd] receives the event to save; the sheet then closes.
 */
@Composable
fun LogEventHost(
    open: Boolean,
    onClose: () -> Unit,
    onAdd: (EventDraft) -> Unit,
    activeIllness: IllnessEpisode? = null,
    /** Opens the sheet on this type (from a reminder); [onRequestHandled] is called once it has switched. */
    requestedType: EventType? = null,
    onRequestHandled: () -> Unit = {},
    /** Meal saving, for the quick meal form. */
    meals: MealLogViewModel,
    /** Opens the sheet on this quick meal entry, to edit it (from the meal detail sheet). */
    editingMeal: MealEntry? = null,
    /** The meal form's "Log from Snacks": closes the sheet and opens that screen. */
    onLogFromCatalogue: () -> Unit = {},
    /** Medications logged before, for the medication form. */
    recentMedications: List<MedicationDose> = emptyList(),
    content: @Composable () -> Unit,
) {
    SheetHost {
        content()
        RabbitSheet(visible = open, onDismiss = onClose) {
            if (editingMeal != null) {
                SheetFrame(stringResource(R.string.log_edit_meal), onClose = onClose) {
                    QuickMealForm(meals, editingMeal, onLogFromCatalogue = null, onDone = onClose)
                }
            } else {
                LogEventSheet(
                    open = open,
                    onClose = onClose,
                    onAdd = onAdd,
                    activeIllness = activeIllness,
                    requestedType = requestedType,
                    onRequestHandled = onRequestHandled,
                    meals = meals,
                    onLogFromCatalogue = onLogFromCatalogue,
                    recentMedications = recentMedications,
                )
            }
        }
    }
}

/** The second line of each type in the sheet's list. */
@StringRes
private fun EventType.description(activeIllness: IllnessEpisode?): Int = when (this) {
    EventType.MEAL -> R.string.event_meal_description
    EventType.INSULIN -> R.string.event_insulin_description
    EventType.MEDICATION -> R.string.event_medication_description
    EventType.WATER -> R.string.event_water_description
    EventType.ACTIVITY -> R.string.event_activity_description
    EventType.KETONES -> R.string.event_ketones_description
    EventType.MOOD -> R.string.event_mood_description
    EventType.ILLNESS -> if (activeIllness != null) R.string.event_illness_resolve_description else R.string.event_illness_description
    EventType.NOTE -> R.string.event_note_description
}

/**
 * The sheet, in two steps: first "LOG EVENT" with every type as a row, then the chosen
 * type's form ("LOG MEAL", the input with its hint, and the black "Add it to the timeline." button) under a
 * "‹ Event types" link that goes back (as does Back). A reminder or Insights card opens straight on its type.
 */
@Composable
private fun LogEventSheet(
    open: Boolean,
    onClose: () -> Unit,
    onAdd: (EventDraft) -> Unit,
    activeIllness: IllnessEpisode?,
    requestedType: EventType?,
    onRequestHandled: () -> Unit,
    meals: MealLogViewModel,
    onLogFromCatalogue: () -> Unit,
    recentMedications: List<MedicationDose>,
) {
    /** Null while choosing a type. */
    var type by rememberSaveable { mutableStateOf<EventType?>(null) }
    var showQuickMeal by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    var mood by rememberSaveable { mutableStateOf<Mood?>(null) }
    /** Activity only: its group, saved to Health Connect as that kind of workout. */
    var activity by rememberSaveable { mutableStateOf(ExerciseCategory.WALKING) }
    val focus = LocalFocusManager.current
    val choose: (EventType?) -> Unit = { option ->
        type = option
        showQuickMeal = false
        text = ""
        mood = null
    }
    LaunchedEffect(requestedType) {
        val requested = requestedType ?: return@LaunchedEffect
        choose(requested)
        onRequestHandled()
    }
    // Back returns to the list of types before it closes the sheet.
    BackHandler(enabled = open && type != null) { focus.clearFocus(); choose(null) }
    BackHandler(enabled = open && type == EventType.MEAL && showQuickMeal) {
        focus.clearFocus()
        showQuickMeal = false
    }

    val close = { focus.clearFocus(); onClose() }
    val current = type
    if (current == null) {
        SheetFrame(stringResource(R.string.log_event), onClose = close) {
            EventTypeList(activeIllness, onSelect = choose)
        }
        return
    }

    val trimmed = text.trim()
    val amount = trimmed.replace(',', '.').toDoubleOrNull()
    val valid = when (current.input) {
        // A ketone reading of 0 is a real result; the other amounts must be above zero.
        EventInput.NUMBER -> amount != null && (amount > 0 || (current == EventType.KETONES && amount >= 0))
        EventInput.TEXT -> trimmed.isNotEmpty()
        EventInput.MOOD -> mood != null
        EventInput.ILLNESS -> true
        EventInput.MEDICATION -> false // Its form has its own button.
    }
    val submit = submit@{
        if (valid) {
            onAdd(
                when (current.input) {
                    EventInput.NUMBER ->
                        when (current) {
                            EventType.ACTIVITY -> EventDraft(current, amount = amount, exerciseType = activity.loggedExerciseType)
                            else -> EventDraft(current, amount = amount)
                        }
                    EventInput.TEXT -> EventDraft(current, note = trimmed)
                    EventInput.MOOD -> EventDraft(current, note = trimmed.ifEmpty { null }, mood = mood)
                    EventInput.ILLNESS ->
                        if (activeIllness != null) EventDraft(current, illness = IllnessPhase.RESOLVED)
                        else EventDraft(current, note = trimmed.ifEmpty { null }, illness = IllnessPhase.STARTED)
                    EventInput.MEDICATION -> return@submit
                },
            )
            text = ""
            mood = null
            close()
        }
    }
    val buttonLabel = when {
        current.input != EventInput.ILLNESS -> stringResource(R.string.log_add_to_timeline)
        activeIllness != null -> stringResource(R.string.log_mark_resolved)
        else -> stringResource(R.string.log_start_illness)
    }

    SheetFrame(stringResource(R.string.log_event_type_title, stringResource(current.chip).uppercase()), onClose = close) {
        // The form settles in when it opens: from 65% and 5 dp down, over 440 ms (the motion study's entry form).
        val entry = remember { Animatable(0f) }
        LaunchedEffect(current) {
            entry.snapTo(0f)
            entry.animateTo(1f, tween(RabbitMotion.CONTENT, easing = RabbitMotion.ContentEase))
        }
        Column(
            Modifier.graphicsLayer {
                alpha = 0.65f + 0.35f * entry.value
                translationY = (1f - entry.value) * 5.dp.toPx()
            },
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            // Meals have their own form (quick entry, with a link to log from the catalogue) and button.
            if (current == EventType.MEAL) {
                if (showQuickMeal) {
                    QuickMealForm(
                        meals, editing = null,
                        onLogFromCatalogue = { focus.clearFocus(); onLogFromCatalogue() },
                        onDone = close,
                    )
                } else {
                    Spacer(Modifier.height(4.dp))
                    MealPrototypeButton(stringResource(R.string.prototype_quick_meal_entry), { showQuickMeal = true })
                    Text(stringResource(R.string.prototype_quick_hint),
                        style = RabbitType.SheetHint, color = RabbitColors.ForegroundMiddleGrey)
                    Spacer(Modifier.height(10.dp))
                    MealPrototypeButton(stringResource(R.string.prototype_combine_meal), {
                        focus.clearFocus()
                        onLogFromCatalogue()
                    }, outlined = true)
                    Text(stringResource(R.string.prototype_combine_hint),
                        style = RabbitType.SheetHint, color = RabbitColors.ForegroundMiddleGrey)
                    Spacer(Modifier.height(4.dp))
                }
                return@Column
            }
            if (current == EventType.MEDICATION) {
                MedicationForm(recentMedications, onAdd = { onAdd(it); close() })
                return@Column
            }
            when (current.input) {
                EventInput.MEDICATION -> Unit
                EventInput.NUMBER, EventInput.TEXT -> {
                    if (current == EventType.ACTIVITY) {
                        // The same sliding segmented control as the Insights cards, in the Exercise card's groups.
                        SegmentedControl(ExerciseCategory.entries, activity, { stringResource(it.shortLabel) }, { activity = it })
                        Spacer(Modifier.height(5.dp))
                    }
                    SheetField(text, { text = it }, stringResource(current.placeholder), numeric = current.numeric, onDone = submit)
                    SheetHint(stringResource(current.hint))
                    when (current) {
                        EventType.WATER -> DrinkPresets(amount, onPick = { text = it.toString() })
                        else -> Unit
                    }
                }
                EventInput.MOOD -> {
                    MoodPicker(mood, onSelect = { mood = it })
                    Spacer(Modifier.height(5.dp))
                    SheetField(text, { text = it }, stringResource(current.placeholder), numeric = false, onDone = submit)
                    Text(
                        mood?.let { stringResource(R.string.log_mood_feeling, stringResource(it.label).lowercase()) } ?: stringResource(current.hint),
                        style = RabbitType.SheetHint, color = RabbitColors.ForegroundMiddleGrey,
                    )
                }
                EventInput.ILLNESS ->
                    if (activeIllness != null) {
                        IllnessStatus(activeIllness)
                        Text(stringResource(R.string.log_resolve_hint), style = RabbitType.SheetHint, color = RabbitColors.ForegroundMiddleGrey)
                    } else {
                        SheetField(text, { text = it }, stringResource(current.placeholder), numeric = false, onDone = submit)
                        SheetHint(stringResource(current.hint))
                    }
            }
            SheetButton(buttonLabel, enabled = valid, onClick = submit)
        }
    }
}

/** Step one: every event type as a row (its icon, name and what it records) with a chevron, dashed rules between. */
@Composable
private fun EventTypeList(activeIllness: IllnessEpisode?, onSelect: (EventType) -> Unit) {
    SheetScroll(spacing = 5.dp) {
        EventType.entries.forEachIndexed { index, option ->
            if (index > 0) DashedSeparator()
            val name = stringResource(option.chip)
            ListRow(
                option.icon, name, stringResource(option.description(activeIllness)),
                modifier = Modifier.clickable(role = Role.Button,
                    onClickLabel = stringResource(R.string.log_event_type_action, name.lowercase())) { onSelect(option) },
                trailing = {
                    Icon(Icons.NavigateRight, contentDescription = null, tint = RabbitColors.ForegroundMiddleGrey,
                        modifier = Modifier.padding(horizontal = 10.dp).size(18.dp))
                },
            )
        }
    }
}

/** Amounts for when the exact volume isn't known; picking one fills in the field. */
private val DRINK_PRESETS = listOf(R.string.drink_sip to 20, R.string.drink_drink to 100)

/** Sip (20 mL) and Drink (100 mL), under the water field. The one matching the field is highlighted. */
@Composable
private fun DrinkPresets(current: Double?, onPick: (Int) -> Unit) {
    Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        for ((label, millilitres) in DRINK_PRESETS) {
            val selected = current == millilitres.toDouble()
            val background by animateColorAsState(
                if (selected) RabbitColors.BackgroundPrimary else RabbitColors.BackgroundMiddleGrey,
                tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard), label = "presetBackground",
            )
            val content by animateColorAsState(
                if (selected) RabbitColors.ForegroundPrimary else RabbitColors.ForegroundSecondary,
                tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard), label = "presetText",
            )
            Box(
                Modifier
                    .height(38.dp)
                    .clip(RabbitShapes.Pill)
                    .background(background)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.drink_preset_action, millilitres)) { onPick(millilitres) }
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.drink_preset, stringResource(label), millilitres), style = RabbitType.SheetChip, color = content)
            }
        }
    }
}

/**
 * The mood icons in order, most to least positive, on a grey track. The black highlight slides to the chosen one
 * (it appears in place on the first pick), and its icon turns white.
 */
@Composable
private fun MoodPicker(selected: Mood?, onSelect: (Mood) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RabbitShapes.Pill)
            .background(RabbitColors.BackgroundMiddleGrey),
    ) {
        SlidingChipRow<Mood?>(
            Mood.entries,
            selected,
            onSelect = { it?.let(onSelect) },
            indicatorColor = RabbitColors.BackgroundPrimary,
            modifier = Modifier.padding(6.dp),
            spacing = 2.dp,
            indicatorShape = RabbitShapes.Pill,
        ) { option, isSelected ->
            val tint by animateColorAsState(
                if (isSelected) RabbitColors.ForegroundPrimary else RabbitColors.ForegroundDarkGrey,
                tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard), label = "moodTint",
            )
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                Icon(requireNotNull(option).icon, contentDescription = stringResource(option.label), tint = tint, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** Shown instead of the input while an illness period is active: when it started, how long ago, and its note. */
@Composable
private fun IllnessStatus(episode: IllnessEpisode) {
    val started = remember(episode.start) {
        DateTimeFormatter.ofPattern("EEE d MMM, H:mm", Locale.getDefault()).format(episode.start.atZone(ZoneId.systemDefault()))
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RabbitShapes.Card)
            .background(RabbitColors.BackgroundMiddleGrey)
            .padding(horizontal = 24.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.illness_active), style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary)
        Text(stringResource(R.string.illness_started_ago, started, spanText(episode.duration(Instant.now())).resolve()), style = RabbitType.RowSubtitle,
            color = RabbitColors.ForegroundMiddleGrey)
        episode.note?.let { Text(it, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundDarkGrey) }
    }
}

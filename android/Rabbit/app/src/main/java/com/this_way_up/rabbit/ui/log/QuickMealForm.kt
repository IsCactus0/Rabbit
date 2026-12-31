package com.this_way_up.rabbit.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons as MaterialIcons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.ui.components.RabbitDatePickerDialog
import com.this_way_up.rabbit.ui.components.RabbitTimePickerDialog
import com.this_way_up.rabbit.food.CarbBasis
import com.this_way_up.rabbit.food.MealCategory
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.food.MealMethod
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.food.Nutrients
import com.this_way_up.rabbit.text.resolve
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * LOG MEAL > Quick meal entry, including its compact category pills and time picker. Carbohydrate is required;
 * Other nutrients opens protein, fat, the usual label details and caffeine (two to a row), open from the start when
 * an entry being edited has any. Blank values stay unknown, never 0.
 */
@Composable
internal fun QuickMealForm(
    meals: MealLogViewModel,
    editing: MealEntry?,
    onLogFromCatalogue: (() -> Unit)?,
    onDone: () -> Unit,
) {
    val key = editing?.id
    val values = remember(key) {
        mutableStateMapOf<Nutrient, String>().apply {
            if (editing?.method == MealMethod.QUICK) {
                Nutrient.entries.forEach { n -> editing.totals[n]?.let { put(n, it.field()) } }
            }
        }
    }
    val details = remember(key) { MealDetails(editing) }
    var chosenTime by remember(key) { mutableStateOf<Instant?>(editing?.time) }
    var showOthers by remember(key) {
        mutableStateOf(editing?.method == MealMethod.QUICK && Nutrient.quick.any { editing.totals[it] != null })
    }
    // A value that isn't a number (or is below zero) keeps the fields open so it can be fixed.
    val invalidOther = Nutrient.quick.any { n -> values[n].orEmpty().let { it.isNotBlank() && it.amount() == null } }
    val valid = values[Nutrient.CARBOHYDRATE]?.amount() != null &&
        values.values.all { it.isBlank() || it.amount() != null }

    fun submit() {
        if (!valid) return
        val now = Instant.now()
        val nutrients = Nutrients(values.mapNotNull { (n, text) ->
            text.amount()?.let { n.code to it }
        }.toMap())
        meals.saveMeal(MealEntry.quick(
            editing?.id ?: UUID.randomUUID().toString(),
            chosenTime ?: details.time(now), nutrients,
            editing?.totals?.carbBasis ?: CarbBasis.UNSPECIFIED,
            now, details.category, details.trimmedName, details.trimmedNotes,
        ))
        onDone()
    }

    Column(
        Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.73f).dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        MealPrototypeInput(
            stringResource(R.string.prototype_carbs_grams),
            values[Nutrient.CARBOHYDRATE].orEmpty(),
            { values[Nutrient.CARBOHYDRATE] = it },
            placeholder = stringResource(R.string.prototype_quick_carbs_placeholder), numeric = true,
        )
        Text(
            stringResource(if (showOthers || invalidOther) R.string.prototype_quick_hide_nutrients else R.string.prototype_quick_other_nutrients),
            style = RabbitType.RowTitle.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold),
            color = Color.Black,
            modifier = Modifier
                .clip(RoundedCornerShape(40.dp))
                .background(RabbitColors.BackgroundMiddleGrey)
                .clickable(role = Role.Button, enabled = !invalidOther) { showOthers = !showOthers }
                .padding(horizontal = 17.dp, vertical = 9.dp),
        )
        if (showOthers || invalidOther) {
            for (pair in Nutrient.quick.chunked(2)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (n in pair) {
                        MealPrototypeInput(n.fieldLabel.resolve(), values[n].orEmpty(), { values[n] = it },
                            numeric = true, modifier = Modifier.weight(1f))
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            if (invalidOther) {
                Text(
                    stringResource(R.string.prototype_quick_invalid),
                    style = RabbitType.SheetHint.copy(fontSize = 12.sp),
                    color = Color(0xFF888888),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            MealCategory.entries.forEach { category ->
                val active = details.category == category
                Box(
                    Modifier
                        .clip(RoundedCornerShape(40.dp))
                        .background(if (active) Color.Black else RabbitColors.BackgroundMiddleGrey)
                        .clickable(role = Role.Button) { details.category = category }
                        .padding(horizontal = 17.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(category.label),
                        style = RabbitType.Segment.copy(fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal),
                        color = if (active) Color.White else Color(0xFF777777),
                    )
                }
            }
        }
        MealPrototypeInput(
            stringResource(R.string.prototype_description_optional),
            details.name, { details.name = it },
            placeholder = stringResource(R.string.prototype_quick_description_placeholder),
        )
        MealPrototypeTimeField(chosenTime ?: Instant.now(), onSelect = { chosenTime = it })
        MealPrototypeInput(
            stringResource(R.string.prototype_notes_optional),
            details.notes, { details.notes = it }, placeholder = stringResource(R.string.prototype_note_placeholder),
        )
        Text(
            stringResource(R.string.prototype_quick_unknown_note),
            style = RabbitType.SheetHint.copy(fontSize = 12.sp),
            color = Color(0xFF888888),
        )
        MealPrototypeButton(
            stringResource(if (editing == null) R.string.prototype_log_to_timeline else R.string.meal_save_changes),
            onClick = ::submit, enabled = valid,
        )
        if (onLogFromCatalogue != null) {
            MealPrototypeButton(
                stringResource(R.string.prototype_combine_instead), onClick = onLogFromCatalogue, outlined = true,
            )
        }
    }
}

/** Shared date and time input for the quick form, the full composer and the medication form. */
@Composable
internal fun MealPrototypeTimeField(
    value: Instant,
    label: String = stringResource(R.string.prototype_eaten_time),
    onSelect: (Instant) -> Unit,
) {
    val zone = remember { ZoneId.systemDefault() }
    val shown = value.atZone(zone)
    val formatter = remember { DateTimeFormatter.ofPattern("dd/MM/yyyy hh:mm a") }
    // The day first, then the time on that day.
    var choosingDate by remember { mutableStateOf(false) }
    var chosenDate by remember { mutableStateOf<LocalDate?>(null) }
    // Meals can't be logged in the future: later days are greyed out, and later times today.
    if (choosingDate) {
        val today = LocalDate.now(zone)
        RabbitDatePickerDialog(
            initial = minOf(shown.toLocalDate(), today),
            latest = today,
            onDismiss = { choosingDate = false },
            onSelect = { choosingDate = false; chosenDate = it },
        )
    }
    chosenDate?.let { date ->
        RabbitTimePickerDialog(
            initialHour = shown.hour,
            initialMinute = shown.minute,
            latest = remember(date) { if (date >= LocalDate.now(zone)) LocalTime.now(zone) else null },
            onDismiss = { chosenDate = null },
            onSelect = { hour, minute ->
                chosenDate = null
                val chosen = LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(zone).toInstant()
                onSelect(minOf(chosen, Instant.now()))
            },
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(
            label.uppercase(),
            style = RabbitType.SheetHint.copy(fontSize = 11.sp, fontWeight = FontWeight.Normal),
            color = Color(0xFF777777),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 45.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(RabbitColors.BackgroundMiddleGrey)
                .clickable(role = Role.Button) { choosingDate = true }
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(formatter.format(shown), modifier = Modifier.weight(1f),
                style = RabbitType.RowTitle.copy(fontSize = 16.sp), color = Color.Black)
            Icon(MaterialIcons.Rounded.DateRange, contentDescription = null,
                tint = Color.White)
        }
    }
}

package com.this_way_up.rabbit.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.events.DoseUnit
import com.this_way_up.rabbit.events.EventDraft
import com.this_way_up.rabbit.events.EventType
import com.this_way_up.rabbit.events.MedicationDose
import com.this_way_up.rabbit.events.MedicationEvent
import com.this_way_up.rabbit.events.amountText
import com.this_way_up.rabbit.events.medicationDose
import com.this_way_up.rabbit.pump.amount
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.resolve
import com.this_way_up.rabbit.ui.components.SheetFrame
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * LOG MEDICATION: the medications logged before ([recent]), which fill in the form with the dose last taken, then
 * the name, strength, amount, unit, time and note. Nothing is saved until the button is pressed, so a dose can be
 * checked first.
 */
@Composable
internal fun MedicationForm(recent: List<MedicationDose>, onAdd: (EventDraft) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var strength by rememberSaveable { mutableStateOf("") }
    var taken by rememberSaveable { mutableStateOf("") }
    var unit by rememberSaveable { mutableStateOf(DoseUnit.TABLET) }
    var note by rememberSaveable { mutableStateOf("") }
    // Null means now, worked out when it's saved.
    var time by remember { mutableStateOf<Instant?>(null) }
    val dose = medicationDose(name, strength, taken, unit)

    SheetScroll(spacing = 13.dp) {
        if (recent.isNotEmpty()) {
            PillRow(recent, { it.key == dose?.key }, { "${it.title()}${UiText.SEPARATOR}${it.amountText().resolve()}" }) {
                name = it.name
                strength = it.strength.orEmpty()
                taken = amount(it.amount, 3)
                unit = it.unit
            }
        }
        MealPrototypeInput(stringResource(R.string.medication_name), name, { name = it },
            placeholder = stringResource(R.string.medication_name_placeholder))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MealPrototypeInput(stringResource(R.string.medication_amount), taken, { taken = it },
                placeholder = stringResource(R.string.medication_amount_placeholder), numeric = true, modifier = Modifier.weight(1f))
            MealPrototypeInput(stringResource(R.string.medication_strength), strength, { strength = it },
                placeholder = stringResource(R.string.medication_strength_placeholder), modifier = Modifier.weight(1f))
        }
        PillRow(DoseUnit.entries, { it == unit }, { stringResource(it.label) }) { unit = it }
        MealPrototypeTimeField(time ?: Instant.now(), label = stringResource(R.string.medication_time), onSelect = { time = it })
        MealPrototypeInput(stringResource(R.string.prototype_notes_optional), note, { note = it },
            placeholder = stringResource(R.string.medication_note_placeholder))
        MealPrototypeButton(stringResource(R.string.log_add_to_timeline), enabled = dose != null, onClick = {
            if (dose != null) onAdd(EventDraft(EventType.MEDICATION, note = note, medication = dose, time = time))
        })
        SheetHintText(stringResource(R.string.event_medication_hint))
    }
}

/** A logged dose, from History or Recent Events, with Delete (which asks again first). */
@Composable
internal fun MedicationDetailSheet(event: MedicationEvent, onClose: () -> Unit, onDelete: () -> Unit) {
    var confirmDelete by remember(event.id) { mutableStateOf(false) }
    val time = remember(event.time) {
        DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", Locale.getDefault()).format(event.time.atZone(ZoneId.systemDefault()))
    }
    SheetFrame(stringResource(R.string.medication_logged), onClose = onClose) {
        SheetScroll {
            Text(event.dose.title(), style = RabbitType.SummaryValue, color = RabbitColors.ForegroundSecondary)
            SheetHintText(listOf(time, event.dose.amountText().resolve()).joinToString(UiText.SEPARATOR))
            event.note?.let { Text(it, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundSecondary) }
            Spacer(Modifier.height(4.dp))
            MealPrototypeButton(
                stringResource(if (confirmDelete) R.string.action_tap_to_delete else R.string.prototype_delete_entry),
                onClick = { if (confirmDelete) onDelete() else confirmDelete = true }, outlined = true,
            )
            SheetHintText(stringResource(R.string.medication_delete_note))
        }
    }
}

/** "Example 200 mg". */
private fun MedicationDose.title(): String = listOfNotNull(name, strength).joinToString(" ")

/** Pills to choose from, scrolling sideways; the chosen one is black. */
@Composable
private fun <T> PillRow(options: List<T>, isSelected: (T) -> Boolean, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        for (option in options) {
            val chosen = isSelected(option)
            Text(
                label(option),
                style = RabbitType.SheetChip,
                color = if (chosen) RabbitColors.ForegroundPrimary else RabbitColors.ForegroundSecondary,
                maxLines = 1,
                modifier = Modifier
                    .clip(RabbitShapes.Pill)
                    .background(if (chosen) RabbitColors.BackgroundPrimary else RabbitColors.BackgroundMiddleGrey)
                    .clickable(role = Role.Button) { onSelect(option) }
                    .semantics { selected = chosen }
                    .padding(horizontal = 17.dp, vertical = 11.dp),
            )
        }
    }
}

package com.this_way_up.rabbit.ui.log

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.food.MealMethod
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.resolve
import com.this_way_up.rabbit.ui.components.SheetFrame
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A logged meal from the timeline: its name, time, recorded nutrition and what was in it, with Edit and Delete.
 * Laid out like the recipe popup. Everything shown is the entry's own snapshot ([MealEntry.totals] and its items'
 * copies): no catalogue lookups or re-summing against definitions that may have changed since logging.
 */
@Composable
fun MealDetailSheet(entry: MealEntry, onClose: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val time = remember(entry.time) {
        DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
            .format(entry.time.atZone(ZoneId.systemDefault()))
    }
    var confirmDelete by remember(entry.id) { mutableStateOf(false) }
    SheetFrame(stringResource(R.string.prototype_logged_meal), onClose = onClose) {
        SheetScroll {
            Text(entry.title.resolve(), style = RabbitType.SummaryValue, color = RabbitColors.ForegroundSecondary)
            // "12:30 · Lunch · 3 ingredients": the category only when the title is a name (otherwise it is the title).
            SheetHintText(
                listOfNotNull(
                    time,
                    stringResource(entry.category.label).takeIf { !entry.name.isNullOrBlank() },
                    if (entry.method == MealMethod.QUICK || entry.items.isEmpty()) stringResource(R.string.prototype_quick_meal_subtitle)
                    else pluralStringResource(R.plurals.recipe_ingredient_count, entry.items.size, entry.items.size),
                ).joinToString(UiText.SEPARATOR)
            )
            Spacer(Modifier.height(4.dp))
            NutritionSummary(entry.totals, showDetails = true)

            if (entry.items.isNotEmpty()) {
                SheetSection(stringResource(R.string.meal_ingredients))
                for (item in entry.items) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.name, style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary)
                            Text(listOfNotNull(item.brand, item.quantity.describe().resolve()).joinToString(UiText.SEPARATOR),
                                style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
                        }
                        Text(carbsText(item.nutrients[Nutrient.CARBOHYDRATE]),
                            style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundSecondary)
                    }
                }
            }

            entry.notes?.takeIf { it.isNotBlank() }?.let {
                SheetSection(stringResource(R.string.meal_notes))
                Text(it, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundSecondary)
            }

            Spacer(Modifier.height(4.dp))
            MealPrototypeButton(stringResource(R.string.prototype_edit_meal_entry), onClick = onEdit)
            MealPrototypeButton(
                stringResource(if (confirmDelete) R.string.action_tap_to_delete else R.string.prototype_delete_entry),
                onClick = { if (confirmDelete) onDelete() else confirmDelete = true }, outlined = true,
            )
            SheetHintText(stringResource(R.string.prototype_snapshot_note))
        }
    }
}

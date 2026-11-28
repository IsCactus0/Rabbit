package com.this_way_up.rabbit.ui.log

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons as MaterialIcons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.food.CarbBasis
import com.this_way_up.rabbit.food.Food
import com.this_way_up.rabbit.food.FoodSource
import com.this_way_up.rabbit.food.FoodSourceType
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.food.Nutrients
import com.this_way_up.rabbit.food.NutritionFacts
import com.this_way_up.rabbit.food.QuantityUnit
import com.this_way_up.rabbit.food.Serving
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.Instant
import java.util.UUID
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import androidx.annotation.StringRes

/** What a food's values are per, in the editor. */
private enum class Basis(@StringRes val label: Int, val unit: QuantityUnit) {
    PER_100G(R.string.food_per_100g, QuantityUnit.GRAM),
    PER_100ML(R.string.food_per_100ml, QuantityUnit.MILLILITRE),
    PER_SERVING(R.string.food_per_serving, QuantityUnit.SERVING),
}

/** An editable serving row: its name and, if known, its weight (or volume). */
private class ServingRow(label: String = "", amount: String = "") {
    var label by mutableStateOf(label)
    var amount by mutableStateOf(amount)
}

/**
 * Creates or edits a catalogue food, in the Catalogue's Add food / Edit food popup (which shows the title). Values
 * are per 100 g (or mL) or per serving; blank values stay unknown. Saving a food changes the catalogue only: meals
 * already logged keep their own copies.
 */
@Composable
internal fun FoodEditor(
    food: Food?,
    initialName: String,
    onCancel: () -> Unit,
    onSave: (Food) -> Unit,
    onDelete: (() -> Unit)?,
    /** For a new ingredient: its brand to start with, and where it came from (e.g. a scanned barcode). */
    initialBrand: String = "",
    initialSource: FoodSource? = null,
    /** For a new ingredient: values and servings to start with (e.g. read from a nutrition panel). */
    initialFacts: NutritionFacts? = null,
    initialServings: List<Serving> = emptyList(),
    /** Shown above the fields, e.g. which values to check. */
    notes: List<String> = emptyList(),
    /** The save button's label: "Save", or e.g. "Continue" when the food goes on to a meal instead. */
    saveLabel: String = stringResource(R.string.action_save),
) {
    val facts = food?.facts ?: initialFacts
    val defaultServing = stringResource(R.string.food_default_serving)
    var name by remember { mutableStateOf(food?.name ?: initialName) }
    var brand by remember { mutableStateOf(food?.brand ?: initialBrand) }
    var basis by remember {
        mutableStateOf(when (facts?.perUnit) { QuantityUnit.MILLILITRE -> Basis.PER_100ML; QuantityUnit.SERVING -> Basis.PER_SERVING; else -> Basis.PER_100G })
    }
    var perServingLabel by remember { mutableStateOf(facts?.perServing?.label ?: defaultServing) }
    var perServingWeight by remember { mutableStateOf(facts?.perServing?.amount?.field().orEmpty()) }
    val values = remember { mutableStateMapOf<Nutrient, String>().apply { Nutrient.entries.forEach { n -> facts?.nutrients?.get(n)?.let { put(n, it.field()) } } } }
    // Not asked for: an edit keeps the definition it had (imports may carry one); a new ingredient's is unspecified.
    val carbBasis = facts?.carbBasis ?: CarbBasis.UNSPECIFIED
    val servings = remember { mutableStateListOf<ServingRow>().apply { (food?.servings ?: initialServings).forEach { add(ServingRow(it.label, it.amount?.field().orEmpty())) } } }

    // Every typed number must be a number; blank is fine (unknown).
    val badNumber = values.values.any { it.isNotBlank() && it.amount() == null } ||
        servings.any { it.amount.isNotBlank() && it.amount.amount() == null } ||
        (perServingWeight.isNotBlank() && perServingWeight.amount() == null)
    val valid = name.isNotBlank() && !badNumber && (basis != Basis.PER_SERVING || perServingLabel.isNotBlank())
    val measureUnit = if (basis == Basis.PER_100ML) QuantityUnit.MILLILITRE else QuantityUnit.GRAM

    fun build(): Food {
        val now = Instant.now()
        val nutrients = Nutrients(
            // Keep codes this version doesn't show (from imports) as they were.
            (facts?.nutrients?.values.orEmpty().filterKeys { Nutrient.fromCode(it) == null }) +
                values.mapNotNull { (n, text) -> text.amount()?.let { n.code to it } },
        )
        val perServing = if (basis == Basis.PER_SERVING)
            Serving(perServingLabel.trim(), perServingWeight.amount()?.takeIf { it > 0 }, perServingWeight.amount()?.let { QuantityUnit.GRAM })
        else null
        return Food(
            id = food?.id ?: UUID.randomUUID().toString(),
            name = name.trim(),
            brand = brand.trim().ifEmpty { null },
            facts = NutritionFacts(if (basis == Basis.PER_SERVING) 1.0 else 100.0, basis.unit, nutrients, carbBasis, perServing),
            servings = servings.filter { it.label.isNotBlank() }.map { row ->
                val amount = row.amount.amount()?.takeIf { it > 0 }
                Serving(row.label.trim(), amount, amount?.let { if (basis == Basis.PER_SERVING) QuantityUnit.GRAM else measureUnit })
            },
            source = food?.source ?: initialSource ?: FoodSource(),
            pinned = food?.pinned ?: false,
            createdAt = food?.createdAt ?: now,
            updatedAt = now,
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (note in notes) Text(note, style = RabbitType.SheetHint, color = RabbitColors.ForegroundDarkGrey)
        CompactField(stringResource(R.string.food_name), name, { name = it }, placeholder = stringResource(R.string.food_name_placeholder), numeric = false)
        CompactField(stringResource(R.string.food_brand_optional), brand, { brand = it }, placeholder = stringResource(R.string.food_brand_placeholder), numeric = false)

        Text(stringResource(R.string.food_nutrition), style = RabbitType.SheetHint, color = RabbitColors.ForegroundDarkGrey)
        ChoicePills(Basis.entries, basis, { stringResource(it.label) }, { basis = it })
        if (basis == Basis.PER_SERVING) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CompactField(stringResource(R.string.food_serving), perServingLabel, { perServingLabel = it }, Modifier.weight(1f), stringResource(R.string.food_serving_placeholder), numeric = false)
                CompactField(stringResource(R.string.food_serving_weight_optional), perServingWeight, { perServingWeight = it }, Modifier.weight(1f))
            }
        }
        SheetHintText(
            if (basis == Basis.PER_SERVING) stringResource(R.string.food_values_per_serving)
            else stringResource(R.string.food_values_per_100, stringResource(measureUnit.short))
        )
        NutrientFields(Nutrient.editable, values)
        SheetHintText(stringResource(R.string.food_carbohydrate_note))

        SheetSection(stringResource(R.string.food_servings))
        SheetHintText(
            if (basis == Basis.PER_SERVING) stringResource(R.string.food_other_portions)
            else stringResource(R.string.food_portions)
        )
        for (row in servings) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
                CompactField(stringResource(R.string.food_serving), row.label, { row.label = it }, Modifier.weight(1f), stringResource(R.string.food_slice_placeholder), numeric = false)
                CompactField(stringResource(R.string.food_serving_weight, stringResource(if (basis == Basis.PER_SERVING) QuantityUnit.GRAM.short else measureUnit.short)), row.amount, { row.amount = it }, Modifier.weight(1f))
                SmallIconButton(MaterialIcons.Rounded.Close, stringResource(R.string.food_remove_serving), { servings.remove(row) })
            }
        }
        Pill(stringResource(R.string.food_add_serving), false) { servings.add(ServingRow()) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            SecondaryButton(stringResource(R.string.action_cancel), onCancel, Modifier.weight(1f))
            PrimarySmallButton(saveLabel, enabled = valid, modifier = Modifier.weight(1f)) { onSave(build()) }
        }
        if (onDelete != null) {
            SecondaryButton(stringResource(R.string.food_remove), onDelete)
            SheetHintText(stringResource(R.string.food_remove_note))
        }
    }
}

/** Nutrient inputs, two per row. */
@Composable
private fun NutrientFields(nutrients: List<Nutrient>, values: MutableMap<Nutrient, String>) {
    for (pair in nutrients.chunked(2)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (n in pair) {
                CompactField(n.fieldLabel.resolve(), values[n].orEmpty(), { values[n] = it }, Modifier.weight(1f))
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
internal fun SheetHintText(text: String) {
    Text(text, style = RabbitType.SheetHint, color = RabbitColors.ForegroundMiddleGrey)
}

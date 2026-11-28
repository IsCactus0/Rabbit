package com.this_way_up.rabbit.ui.log

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons as MaterialIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.food.CarbBasis
import com.this_way_up.rabbit.food.Food
import com.this_way_up.rabbit.food.FoodSourceType
import com.this_way_up.rabbit.food.MealCategory
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.food.MealItem
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.food.NutritionTotals
import com.this_way_up.rabbit.food.Quantity
import com.this_way_up.rabbit.food.QuantityUnit
import com.this_way_up.rabbit.food.SavedMeal
import com.this_way_up.rabbit.food.adjustedCarbohydrate
import com.this_way_up.rabbit.settings.LocalAppSettings
import com.this_way_up.rabbit.food.amountText
import com.this_way_up.rabbit.food.number
import com.this_way_up.rabbit.ui.components.ListRow
import com.this_way_up.rabbit.ui.theme.Icons
import java.time.Instant
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import androidx.compose.ui.res.pluralStringResource
import com.this_way_up.rabbit.text.UiText

/* Small building blocks shared by meal logging, the Catalogue's popups and the meal detail sheet. */

/** A typed amount: a non-negative number (comma or point), or null when blank or not a number. */
internal fun String.amount(): Double? = trim().replace(',', '.').toDoubleOrNull()?.takeIf { it >= 0 && it.isFinite() }

/** A number for an input field: "45", "4.5". */
internal fun Double.field(): String = com.this_way_up.rabbit.food.number(this)

/** A section label inside the sheet, e.g. "IN THIS MEAL". */
@Composable
internal fun SheetSection(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = RabbitType.Segment, color = RabbitColors.ForegroundSecondary, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** A labelled grey input, smaller than SheetField so two fit side by side. Blank means unknown; an empty [label] shows none. */
@Composable
internal fun CompactField(
    label: String,
    text: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = stringResource(R.string.nutrient_unknown),
    numeric: Boolean = true,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (label.isNotEmpty()) Text(label, style = RabbitType.SheetHint, color = RabbitColors.ForegroundDarkGrey)
        BasicTextField(
            value = text,
            onValueChange = onChange,
            singleLine = true,
            textStyle = RabbitType.RowTitle.copy(color = RabbitColors.ForegroundSecondary),
            cursorBrush = SolidColor(RabbitColors.ForegroundSecondary),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label.ifEmpty { placeholder } },
            decorationBox = { field ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RabbitShapes.IconTile)
                        .background(RabbitColors.BackgroundMiddleGrey)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    if (text.isEmpty()) Text(placeholder, style = RabbitType.RowTitle, color = RabbitColors.ForegroundMiddleGrey)
                    field()
                }
            },
        )
    }
}

/** Pills to pick one of [options]; the chosen one is black. They wrap onto more lines when needed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ChoicePills(options: List<T>, selected: T?, label: @Composable (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (option in options) Pill(label(option), option == selected) { onSelect(option) }
    }
}

@Composable
internal fun Pill(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val background by animateColorAsState(
        if (selected) RabbitColors.BackgroundPrimary else RabbitColors.BackgroundMiddleGrey,
        tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard), label = "pillBackground",
    )
    val content by animateColorAsState(
        if (selected) RabbitColors.ForegroundPrimary else RabbitColors.ForegroundSecondary,
        tween(RabbitMotion.COLOUR, easing = RabbitMotion.Standard), label = "pillText",
    )
    Box(
        modifier
            .heightIn(min = 34.dp)
            .clip(RabbitShapes.Pill)
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = RabbitType.Segment, color = content)
    }
}

/** A small square icon button (edit, remove). */
@Composable
internal fun SmallIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(36.dp)
            .clip(RabbitShapes.IconTile)
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = RabbitColors.ForegroundSecondary, modifier = Modifier.size(20.dp))
    }
}

/** A black 48 dp action (smaller than the sheet's main button). */
@Composable
internal fun PrimarySmallButton(label: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RabbitShapes.IconTile)
            .background(if (enabled) RabbitColors.BackgroundPrimary else RabbitColors.ForegroundLightGrey)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RabbitType.RowTitle, color = RabbitColors.ForegroundPrimary)
    }
}

/** A secondary action: grey, full width. */
@Composable
internal fun SecondaryButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RabbitShapes.IconTile)
            .background(RabbitColors.BackgroundMiddleGrey)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RabbitType.RowTitle, color = if (enabled) RabbitColors.ForegroundSecondary else RabbitColors.ForegroundMiddleGrey)
    }
}

/**
 * A meal's nutrition: carbohydrate large, protein and fat beside it, the rest below when [showDetails]. Unknown
 * values read "Unknown"; a total some items couldn't add to reads "at least" (≥). No targets or judgements.
 */
@Composable
internal fun NutritionSummary(totals: NutritionTotals, showDetails: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RabbitShapes.Card)
            .background(RabbitColors.BackgroundMiddleGrey)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text(amountText(totals[Nutrient.CARBOHYDRATE], Nutrient.CARBOHYDRATE, totals.isIncomplete(Nutrient.CARBOHYDRATE))?.resolve()
                    ?: stringResource(R.string.nutrient_unknown),
                    style = RabbitType.InsightValueSmall, color = RabbitColors.ForegroundSecondary)
                Text(stringResource(R.string.nutrient_carbohydrate), style = RabbitType.SheetHint, color = RabbitColors.ForegroundDarkGrey)
            }
            for (n in listOf(Nutrient.PROTEIN, Nutrient.FAT)) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(amountText(totals[n], n, totals.isIncomplete(n))?.resolve() ?: "—", style = RabbitType.SummaryValue,
                        color = RabbitColors.ForegroundSecondary)
                    Text(stringResource(n.label), style = RabbitType.SheetHint, color = RabbitColors.ForegroundDarkGrey)
                }
            }
        }
        // With Settings → Food's adjusted carbohydrate on, foods and meals with sugar alcohols show it here as well,
        // beside the recorded figure (an estimate; nothing stored changes).
        val adjusted = totals.adjustedCarbohydrate(LocalAppSettings.current.sugarAlcoholAdjustment)
        if (adjusted != null) {
            Text(
                stringResource(
                    R.string.adjusted_carbs_line,
                    amountText(adjusted.grams, Nutrient.CARBOHYDRATE)!!.resolve(),
                    amountText(adjusted.subtracted, Nutrient.CARBOHYDRATE)!!.resolve(),
                ),
                style = RabbitType.RowSubtitle,
                color = RabbitColors.ForegroundSecondary,
            )
        }
        if (showDetails) {
            // The usual details always (unknown ones say so), then extras from imports only when there's some.
            val extras = Nutrient.extra.filter { (totals[it] ?: 0.0) > 0.0 }
            for (n in Nutrient.details + extras) {
                Row {
                    Text(stringResource(n.label), style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundDarkGrey, modifier = Modifier.weight(1f))
                    Text(amountText(totals[n], n, totals.isIncomplete(n))?.resolve() ?: stringResource(R.string.nutrient_unknown), style = RabbitType.RowSubtitle,
                        color = RabbitColors.ForegroundSecondary, textAlign = TextAlign.End)
                }
            }
        }
        val notes = listOfNotNull(
            stringResource(R.string.nutrition_incomplete_note)
                .takeIf { totals.incomplete.isNotEmpty() },
            stringResource(R.string.adjusted_carbs_incomplete_note).takeIf { adjusted?.incomplete == true },
            when (totals.carbBasis) {
                CarbBasis.AVAILABLE -> stringResource(R.string.carb_basis_available_note)
                CarbBasis.TOTAL -> stringResource(R.string.carb_basis_total_note)
                CarbBasis.MIXED -> stringResource(R.string.carb_basis_mixed_note)
                else -> null
            },
        )
        for (note in notes) Text(note, style = RabbitType.SheetHint, color = RabbitColors.ForegroundMiddleGrey)
    }
}

/**
 * Popup content that may be taller than the screen scrolls inside the sheet: up to 60% of the screen, leaving room
 * for the sheet's grip, title and button. Items are [spacing] apart.
 */
@Composable
internal fun SheetScroll(spacing: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.6f).dp
    Column(
        Modifier
            .heightIn(max = maxHeight)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/**
 * One food being measured (logged from the catalogue, a logged meal being edited, or an ingredient of a saved meal):
 * its snapshot item and the amount as typed. Changing the amount or unit rescales from the item's own copy of the
 * food's nutrition, never from the catalogue.
 */
internal class BasketLine(item: MealItem) {
    var item by mutableStateOf(item)
        private set
    var amount by mutableStateOf(item.quantity.amount.field())
        private set
    val valid: Boolean get() = amount.amount()?.let { it > 0 && item.withQuantity(item.quantity.copy(amount = it)) != null } == true

    /** Every way this item can be measured (grams, its servings…). */
    val options: List<Quantity> get() = item.quantityOptions()

    /** The option matching the current unit (options carry their own amounts, so match on the unit and serving). */
    val selectedOption: Quantity? get() = options.firstOrNull { it.unit == item.quantity.unit && it.serving == item.quantity.serving }

    fun updateAmount(text: String) {
        amount = text
        val a = text.amount()?.takeIf { it > 0 } ?: return
        item.withQuantity(item.quantity.copy(amount = a))?.let { item = it }
    }

    /** Switches to [option] at one of it (100 g, 1 slice…). */
    fun selectUnit(option: Quantity) {
        item.withQuantity(option)?.let { item = it; amount = option.amount.field() }
    }
}

/** "g", "mL" or a serving's name ("1 slice"), for the unit pills. */
@Composable
internal fun Quantity.unitLabel(): String = if (unit == QuantityUnit.SERVING) serving?.label ?: stringResource(R.string.unit_serving)
    else stringResource(unit.short)

/** A line's amount field and unit pills (only when there's more than one way to measure it). */
@Composable
internal fun AmountFields(line: BasketLine, modifier: Modifier = Modifier) {
    val quantity = line.item.quantity
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CompactField(
            stringResource(if (quantity.unit == QuantityUnit.SERVING) R.string.meal_how_many else R.string.meal_how_much, quantity.unitLabel()),
            line.amount, line::updateAmount, placeholder = stringResource(R.string.meal_amount),
        )
        val options = line.options
        if (options.size > 1) ChoicePills(options, line.selectedOption, { it.unitLabel() }, line::selectUnit)
        if (!line.valid) SheetHintText(stringResource(R.string.meal_amount_invalid))
    }
}

/** "Eaten" choices for a new meal, in minutes before now. */
internal val EATEN_AGO = listOf(0, 15, 30, 60)

/** "Now", "15 min ago", "1 hour ago". */
@Composable
internal fun eatenAgoLabel(minutes: Int): String = when (minutes) {
    0 -> stringResource(R.string.meal_eaten_now)
    60 -> stringResource(R.string.meal_eaten_hour)
    else -> stringResource(R.string.meal_eaten_minutes, minutes)
}

/** The details every meal entry has besides its nutrition: category, when (new meals), name and notes. */
@Stable
internal class MealDetails(entry: MealEntry?) {
    val isNew = entry == null
    private val existingTime = entry?.time
    var category by mutableStateOf(entry?.category ?: MealCategory.MEAL)
    var name by mutableStateOf(entry?.name.orEmpty())
    var notes by mutableStateOf(entry?.notes.orEmpty())
    var eatenAgo by mutableIntStateOf(0)

    /** An edited meal keeps its time; a new one is now, or the chosen minutes ago. */
    fun time(now: Instant): Instant = existingTime ?: now.minusSeconds(eatenAgo * 60L)
    val trimmedName: String? get() = name.trim().ifEmpty { null }
    val trimmedNotes: String? get() = notes.trim().ifEmpty { null }
}

/** Category and "Eaten" pills, then the name (when [showName]) and notes fields. */
@Composable
internal fun MealDetailsFields(details: MealDetails, showName: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.meal_category), style = RabbitType.SheetHint, color = RabbitColors.ForegroundDarkGrey)
        ChoicePills(MealCategory.entries, details.category, { stringResource(it.label) }, { details.category = it })
        if (details.isNew) {
            Text(stringResource(R.string.meal_eaten), style = RabbitType.SheetHint, color = RabbitColors.ForegroundDarkGrey)
            ChoicePills(EATEN_AGO, details.eatenAgo, { eatenAgoLabel(it) },
                { details.eatenAgo = it })
        }
        if (showName) CompactField(stringResource(R.string.meal_name_optional), details.name, { details.name = it }, placeholder = stringResource(R.string.meal_name_placeholder), numeric = false)
        CompactField(stringResource(R.string.meal_notes_optional), details.notes, { details.notes = it }, placeholder = stringResource(R.string.meal_notes_placeholder), numeric = false)
    }
}

/** "40g carbs per 100 g", "22g carbs per 1 bar", or that it's unknown. */
@Composable
internal fun Food.perText(): String {
    val per = facts.perServing?.takeIf { facts.perUnit == QuantityUnit.SERVING }?.label
        ?: stringResource(R.string.quantity_measure, number(facts.perAmount), stringResource(facts.perUnit.short))
    return stringResource(R.string.food_carbs_per, carbsText(facts.nutrients[Nutrient.CARBOHYDRATE]), per)
}

/** "45g carbs", or "carbs unknown". */
@Composable
internal fun carbsText(grams: Double?, incomplete: Boolean = false): String =
    amountText(grams, Nutrient.CARBOHYDRATE, incomplete)?.let { stringResource(R.string.timeline_carbs, it.resolve()) }
        ?: stringResource(R.string.carbs_unknown)

/** A food's list caption: its brand, then its carbohydrate per reference amount. */
@Composable
internal fun Food.caption(): String = listOfNotNull(brand, perText()).joinToString(UiText.SEPARATOR)

/** Where a food's values came from, in words. */
@Composable
internal fun Food.sourceText(): String? = when (source.type) {
    // Whether it was typed in or copied from a label isn't asked any more, so only imports say where they're from.
    FoodSourceType.USER, FoodSourceType.PACKAGING -> null
    FoodSourceType.IMPORT -> source.provider?.let { stringResource(R.string.food_imported_from, it) } ?: stringResource(R.string.food_imported)
}

/** A food's nutrition as given, shaped for [NutritionSummary]. */
internal fun Food.factsTotals(): NutritionTotals = NutritionTotals(facts.nutrients, emptySet(), facts.carbBasis)

/** One serving of a saved meal, worked out from its foods (deleted ones included). */
internal fun SavedMeal.perServing(foods: Map<String, Food>): NutritionTotals = MealEntry.totalsOf(itemsFor(1.0, foods))

/** A saved meal's list caption: "3 foods · 45g carbs per serving". */
@Composable
internal fun SavedMeal.caption(foods: Map<String, Food>): String {
    val serving = perServing(foods)
    return listOfNotNull(
        pluralStringResource(R.plurals.recipe_food_count, items.size, items.size),
        amountText(serving[Nutrient.CARBOHYDRATE], Nutrient.CARBOHYDRATE, serving.isIncomplete(Nutrient.CARBOHYDRATE))
            ?.let { stringResource(R.string.recipe_carbs_per_serving, it.resolve()) },
    ).joinToString(UiText.SEPARATOR)
}

/** A catalogue row: name and caption, the pin when it's pinned, and a chevron. No icon tile: it said nothing about the item. */
@Composable
internal fun CatalogueRow(title: String, subtitle: String, pinned: Boolean, onClick: () -> Unit) {
    ListRow(
        null, title, subtitle,
        modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.action_open_item, title), onClick = onClick),
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (pinned) Icon(Icons.Pinned, contentDescription = stringResource(R.string.pinned), tint = RabbitColors.ForegroundSecondary,
                    modifier = Modifier.size(18.dp))
                Icon(Icons.NavigateRight, contentDescription = null, tint = RabbitColors.ForegroundMiddleGrey,
                    modifier = Modifier.padding(horizontal = 10.dp).size(18.dp))
            }
        },
    )
}

/** An outlined link row to another screen: a title, a grey line under it, and a chevron (the sheet's "Log from Snacks"). */
@Composable
internal fun LinkRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RabbitShapes.Card)
            .border(1.dp, RabbitColors.ForegroundLightGrey, RabbitShapes.Card)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary)
            Text(subtitle, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
        }
        Icon(Icons.NavigateRight, contentDescription = null, tint = RabbitColors.ForegroundSecondary, modifier = Modifier.size(20.dp))
    }
}

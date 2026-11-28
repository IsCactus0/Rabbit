package com.this_way_up.rabbit.ui.log

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons as MaterialIcons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.food.Food
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.food.MealItem
import com.this_way_up.rabbit.food.MealMethod
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.food.QuantityUnit
import com.this_way_up.rabbit.food.SavedMeal
import com.this_way_up.rabbit.food.amountText
import com.this_way_up.rabbit.ui.components.RabbitCard
import com.this_way_up.rabbit.ui.components.RabbitScreen
import com.this_way_up.rabbit.ui.components.SheetButton
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.resolve
import androidx.compose.ui.res.pluralStringResource
import com.this_way_up.rabbit.text.UiText
import androidx.annotation.StringRes

/** The two halves of Snacks: ingredients (foods) and recipes (saved meals). */
enum class CatalogueSection(@StringRes val label: Int) { FOODS(R.string.catalogue_ingredients), SAVED_MEALS(R.string.catalogue_recipes) }

/** A new draft (optionally started from Snacks), or an existing meal to edit. */
sealed interface MealLogRequest {
    data object Draft : MealLogRequest
    data class Ingredient(val id: String) : MealLogRequest
    data class Recipe(val id: String) : MealLogRequest
    data class Edit(val entry: MealEntry) : MealLogRequest
}

/**
 * Detailed meal logging uses the same editor whether it starts empty, from an ingredient,
 * or from a saved recipe in Snacks. Nothing is logged until the draft is confirmed.
 *
 * [MealLogRequest.Edit] uses the same composer with the recorded item snapshots; saving
 * updates that historical entry, rather than logging another meal.
 *
 * Back ([onBack]) returns to where it came from.
 */
@Composable
fun MealLogScreen(
    meals: MealLogViewModel,
    today: LocalDate,
    request: MealLogRequest,
    onBack: () -> Unit,
    onDone: () -> Unit,
    /** False while it slides away, so Back then goes elsewhere. */
    active: Boolean = true,
) {
    val foods by meals.foods.collectAsState()
    val savedMeals by meals.savedMeals.collectAsState()
    BackHandler(enabled = active, onBack = onBack)

    RabbitScreen(
        stringResource(R.string.screen_meal), today,
        scrollState = remember(request) { ScrollState(0) },
        enterKey = request,
        onBack = onBack,
        backLabel = stringResource(if (request is MealLogRequest.Ingredient || request is MealLogRequest.Recipe) R.string.meal_back_to_snacks else R.string.action_back),
    ) {
        when (request) {
            MealLogRequest.Draft -> DraftMealStep(meals, "new", onDone)
            is MealLogRequest.Edit -> DraftMealStep(meals, "edit:${request.entry.id}", onDone, existingEntry = request.entry)
            is MealLogRequest.Ingredient -> {
                val food = foods.firstOrNull { it.id == request.id }
                if (food != null) DraftMealStep(meals, "food:${request.id}", onDone, initialFood = food)
                else NotFound(stringResource(R.string.ingredient_not_found))
            }
            is MealLogRequest.Recipe -> {
                val meal = savedMeals.firstOrNull { it.id == request.id }
                if (meal != null) DraftMealStep(meals, "recipe:${request.id}", onDone, initialRecipe = meal)
                else NotFound(stringResource(R.string.recipe_not_found))
            }
        }
    }
}

/** When what was chosen has since been removed. */
@Composable
private fun NotFound(text: String) {
    RabbitCard(stringResource(R.string.not_found)) { EmptyText(text) }
}

@Composable
internal fun EmptyText(text: String) {
    Text(text, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
}

/** The chosen item's name in large type, with its caption under it. */
@Composable
private fun ChosenHeading(name: String, caption: String) {
    Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, style = RabbitType.SummaryValue, color = RabbitColors.ForegroundSecondary)
        Text(caption, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
    }
}

/** "All nutrients" / "Fewer nutrients", under a summary. */
@Composable
private fun DetailsToggle(showAll: Boolean, onToggle: () -> Unit) {
    Pill(stringResource(if (showAll) R.string.meal_fewer_nutrients else R.string.meal_all_nutrients), false, onClick = onToggle)
}

/** Step two for a food: how much (grams, mL or one of its servings), its nutrition, and the meal's details. */
@Composable
private fun LogFoodStep(meals: MealLogViewModel, food: Food, onDone: () -> Unit) {
    // Its first serving, or its reference amount (100 g); null if nothing about it can be measured.
    val line = remember(food.id) {
        val options = food.quantityOptions()
        (options.firstOrNull { it.unit == QuantityUnit.SERVING } ?: options.firstOrNull())?.let(food::snapshot)?.let(::BasketLine)
    }
    val details = remember(food.id) { MealDetails(null).apply { name = food.name } }
    var showAll by remember { mutableStateOf(false) }

    RabbitCard(stringResource(R.string.log_ingredient)) {
        ChosenHeading(food.name, food.caption())
        if (line == null) {
            SheetHintText(stringResource(R.string.ingredient_unmeasurable))
            return@RabbitCard
        }
        AmountFields(line)
        NutritionSummary(MealEntry.totalsOf(listOf(line.item)), showDetails = showAll)
        DetailsToggle(showAll) { showAll = !showAll }
        MealDetailsFields(details)
        SheetButton(stringResource(R.string.log_add_to_timeline), enabled = line.valid) {
            val now = Instant.now()
            val items = listOf(line.item)
            meals.saveMeal(
                MealEntry(
                    UUID.randomUUID().toString(), details.time(now), details.category, details.trimmedName, details.trimmedNotes,
                    MealMethod.FOODS, items, MealEntry.totalsOf(items), createdAt = now, updatedAt = now,
                ),
            )
            onDone()
        }
        SheetHintText(stringResource(R.string.ingredient_copy_note))
    }
}

/** Step two for a saved meal: how many servings, the resulting foods and nutrition, and the meal's details. */
@Composable
private fun LogSavedMealStep(meals: MealLogViewModel, meal: SavedMeal, foods: Map<String, Food>, onDone: () -> Unit) {
    var servings by remember(meal.id) { mutableStateOf("1") }
    val details = remember(meal.id) { MealDetails(null).apply { name = meal.name } }
    var showAll by remember { mutableStateOf(false) }
    val count = servings.amount()?.takeIf { it > 0 }
    val items = count?.let { meal.itemsFor(it, foods) }.orEmpty()
    val missing = meal.items.size - meal.itemsFor(1.0, foods).size

    RabbitCard(stringResource(R.string.log_recipe)) {
        ChosenHeading(meal.name, meal.caption(foods))
        CompactField(stringResource(R.string.recipe_servings), servings, { servings = it }, placeholder = "1")
        SheetHintText(
            if (count == null) stringResource(R.string.recipe_servings_invalid)
            else pluralStringResource(R.plurals.recipe_makes, if (meal.yieldServings == 1.0) 1 else 2, meal.yieldServings.field())
        )
        NutritionSummary(MealEntry.totalsOf(items), showDetails = showAll)
        DetailsToggle(showAll) { showAll = !showAll }
        if (items.isNotEmpty()) ItemList(items)
        if (missing > 0) SheetHintText(pluralStringResource(R.plurals.recipe_missing_ingredients, missing, missing))
        MealDetailsFields(details)
        SheetButton(stringResource(R.string.log_add_to_timeline), enabled = count != null && items.isNotEmpty()) {
            val now = Instant.now()
            meals.saveMeal(
                MealEntry(
                    UUID.randomUUID().toString(), details.time(now), details.category, details.trimmedName, details.trimmedNotes,
                    MealMethod.SAVED, items, MealEntry.totalsOf(items), savedMealId = meal.id, servings = count,
                    createdAt = now, updatedAt = now,
                ),
                usedSavedMeal = meal.id,
            )
            onDone()
        }
        SheetHintText(stringResource(R.string.recipe_copy_note))
    }
}

/** A meal's foods: name, amount and carbohydrate. */
@Composable
private fun ItemList(items: List<MealItem>) {
    SheetSection(stringResource(R.string.meal_ingredients))
    for (item in items) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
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

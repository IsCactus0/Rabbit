package com.this_way_up.rabbit.food

import java.time.Instant
import java.util.UUID

/**
 * A temporary combination of foods that can be logged without creating a reusable SavedMeal.
 * A draft is not a Room entity and does not enter the upload queue until it becomes a MealEntry.
 * Each item is a nutritional snapshot, independent of later changes to the catalogue.
 */
data class MealDraft(val items: List<MealItem> = emptyList()) {
    val totals: NutritionTotals get() = MealEntry.totalsOf(items)
    val canLog: Boolean get() = items.isNotEmpty()

    fun addFood(food: Food, quantity: Quantity): MealDraft? {
        if (!quantity.amount.isFinite() || quantity.amount <= 0) return null
        val item = food.snapshot(quantity) ?: return null
        return copy(items = items + item)
    }

    /** Reject an incomplete saved meal rather than silently omitting missing foods. */
    fun addSavedMeal(meal: SavedMeal, servings: Double, foods: Map<String, Food>): MealDraft? {
        if (!servings.isFinite() || servings <= 0 || meal.items.isEmpty()) return null
        val added = meal.itemsFor(servings, foods)
        if (added.size != meal.items.size || added.any { !it.quantity.amount.isFinite() || it.quantity.amount <= 0 }) return null
        return copy(items = items + added)
    }

    fun updateQuantity(itemID: String, quantity: Quantity): MealDraft? {
        if (!quantity.amount.isFinite() || quantity.amount <= 0) return null
        val index = items.indexOfFirst { it.id == itemID }
        if (index < 0) return null
        val changed = items[index].withQuantity(quantity) ?: return null
        return copy(items = items.toMutableList().apply { set(index, changed) })
    }

    fun removeItem(itemID: String): MealDraft = copy(items = items.filterNot { it.id == itemID })

    /** Creates one history entry. Catalogue definitions are never saved by this operation. */
    fun toMealEntry(
        time: Instant,
        category: MealCategory,
        name: String?,
        notes: String?,
        now: Instant,
        existing: MealEntry? = null,
    ): MealEntry {
        require(canLog) { "A meal needs at least one food." }
        // A saved recipe keeps its attribution if only the meal's details were edited.
        // Once items or amounts change, it becomes a custom combination and cannot
        // truthfully claim the original recipe's serving count.
        if (existing != null) {
            val unchangedRecipe = existing.method == MealMethod.SAVED && existing.items == items
            return existing.copy(
                time = time,
                category = category,
                name = name?.trim()?.ifEmpty { null },
                notes = notes?.trim()?.ifEmpty { null },
                method = if (unchangedRecipe) MealMethod.SAVED else MealMethod.FOODS,
                items = items,
                totals = totals,
                savedMealId = if (unchangedRecipe) existing.savedMealId else null,
                servings = if (unchangedRecipe) existing.servings else null,
                updatedAt = now,
            )
        }
        return MealEntry(
            id = UUID.randomUUID().toString(),
            time = time,
            category = category,
            name = name?.trim()?.ifEmpty { null },
            notes = notes?.trim()?.ifEmpty { null },
            method = MealMethod.FOODS,
            items = items,
            totals = totals,
            createdAt = now,
            updatedAt = now,
        )
    }
}

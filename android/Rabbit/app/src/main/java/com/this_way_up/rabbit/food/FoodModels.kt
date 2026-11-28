package com.this_way_up.rabbit.food

import androidx.annotation.StringRes
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.raw
import com.this_way_up.rabbit.text.text
import java.time.Instant
import java.util.UUID

/** Where a food's values came from; imported values are kept as received, corrections are edits. */
enum class FoodSourceType(val code: String) {
    /** Typed in. */
    USER("user"),
    /** Copied from a product's label. */
    PACKAGING("packaging"),
    /** From a nutrition database or barcode lookup ([FoodSource.provider], [FoodSource.externalId]). */
    IMPORT("import"),
    ;

    companion object {
        fun fromCode(code: String?): FoodSourceType = entries.firstOrNull { it.code == code } ?: USER
    }
}

data class FoodSource(
    val type: FoodSourceType = FoodSourceType.USER,
    /** E.g. "AFCD", "Open Food Facts", "USDA FoodData Central". */
    val provider: String? = null,
    /** The provider's ID for it (barcode, food code). */
    val externalId: String? = null,
    val note: String? = null,
)

/**
 * A reusable food or product: a definition only. Meals copy what they need from it when logged, so editing or
 * deleting a food never changes a logged meal. Deleting is soft ([deletedAt]) so saved meals still resolve.
 */
data class Food(
    val id: String,
    val name: String,
    val brand: String? = null,
    val facts: NutritionFacts,
    /** Named portions, e.g. "1 slice" (35 g). */
    val servings: List<Serving> = emptyList(),
    val source: FoodSource = FoodSource(),
    /** Pinned to the top of its list, in Snacks and when logging. */
    val pinned: Boolean = false,
    val createdAt: Instant,
    val updatedAt: Instant,
    val deletedAt: Instant? = null,
) {
    /** Every way to measure this food that its nutrition can actually be worked out for. */
    fun quantityOptions(): List<Quantity> = com.this_way_up.rabbit.food.quantityOptions(facts, servings)

    /** What's offered first when the food is added to a meal: its first serving, otherwise its reference amount. */
    fun defaultQuantity(): Quantity =
        quantityOptions().firstOrNull { it.unit == QuantityUnit.SERVING } ?: quantityOptions().first()

    /** This food eaten in [quantity], as a snapshot for a meal; null if [quantity] can't be worked out. */
    fun snapshot(quantity: Quantity): MealItem? {
        val nutrients = facts.nutrientsFor(quantity) ?: return null
        return MealItem(UUID.randomUUID().toString(), id, name, brand, quantity, facts, servings, nutrients)
    }
}

/**
 * Every way to measure something with [facts] and [servings] whose nutrition can actually be worked out (one
 * unit's worth each): its reference measure, its per-serving serving, and servings with a usable weight.
 */
fun quantityOptions(facts: NutritionFacts, servings: List<Serving>): List<Quantity> {
    val options = mutableListOf<Quantity>()
    if (facts.perUnit.isMeasure) options += Quantity(facts.perAmount, facts.perUnit)
    facts.perServing?.let { options += Quantity(1.0, QuantityUnit.SERVING, it) }
    for (s in servings) {
        val q = Quantity(1.0, QuantityUnit.SERVING, s)
        if (options.none { it.serving == s } && facts.factorFor(q) != null) options += q
    }
    // Grams (or mL) for a per-serving food whose serving weight is known.
    facts.perServing?.takeIf { it.measured }?.let { s ->
        if (options.none { it.unit == s.unit }) options += Quantity(s.amount!!, s.unit!!)
    }
    return options
}

enum class MealCategory(val code: String, @StringRes val label: Int) {
    MEAL("meal", R.string.meal_category_meal),
    BREAKFAST("breakfast", R.string.meal_category_breakfast),
    LUNCH("lunch", R.string.meal_category_lunch),
    DINNER("dinner", R.string.meal_category_dinner),
    SNACK("snack", R.string.meal_category_snack),
    ;

    companion object {
        fun fromCode(code: String?): MealCategory = entries.firstOrNull { it.code == code } ?: MEAL
    }
}

/** How a meal entry was put together. */
enum class MealMethod(val code: String) {
    /** Values typed straight in, no foods. */
    QUICK("quick"),
    /** Foods picked from the catalogue. */
    FOODS("foods"),
    /** From a saved meal (its items may then have been adjusted). */
    SAVED("saved"),
    ;

    companion object {
        fun fromCode(code: String?): MealMethod = entries.firstOrNull { it.code == code } ?: QUICK
    }
}

/**
 * One food in a meal entry, as it was when logged: its name, the [quantity] eaten, a copy of its nutrition
 * ([facts]) and [servings], and the resulting [nutrients]. [foodId] only records where it came from; nothing is read
 * back from the food, so a later quantity edit rescales from this copy ([withQuantity]).
 */
data class MealItem(
    val id: String,
    val foodId: String?,
    val name: String,
    val brand: String?,
    val quantity: Quantity,
    val facts: NutritionFacts,
    val servings: List<Serving>,
    val nutrients: Nutrients,
) {
    /** The ways this item can be measured, from its own copy of the food's nutrition and servings. */
    fun quantityOptions(): List<Quantity> = com.this_way_up.rabbit.food.quantityOptions(facts, servings)

    /** The same item with a new quantity, worked out from its own copy; null if it can't be. */
    fun withQuantity(quantity: Quantity): MealItem? =
        facts.nutrientsFor(quantity)?.let { copy(quantity = quantity, nutrients = it) }
}

/**
 * A meal that was eaten: when, what, and its nutrition at the time. Quick entries have no [items] and [totals] are
 * what was typed; otherwise [totals] are the sum of the items, worked out when it was logged or edited and stored.
 * Edits bump [revision] and [updatedAt]; deleting sets [deletedAt] (kept so the deletion can sync).
 */
data class MealEntry(
    val id: String,
    val time: Instant,
    val category: MealCategory = MealCategory.MEAL,
    val name: String? = null,
    val notes: String? = null,
    val method: MealMethod,
    val items: List<MealItem> = emptyList(),
    val totals: NutritionTotals,
    /** Provenance for [MealMethod.SAVED]: which saved meal, and how many servings of it. */
    val savedMealId: String? = null,
    val servings: Double? = null,
    val revision: Int = 1,
    val createdAt: Instant,
    val updatedAt: Instant,
    val deletedAt: Instant? = null,
) {
    val carbohydrate: Double? get() = totals[Nutrient.CARBOHYDRATE]

    /** The title shown for it: its name, or its category ("Lunch"). */
    val title: UiText get() = name?.takeIf { it.isNotBlank() }?.let(::raw) ?: text(category.label)

    companion object {
        /** A quick entry: [nutrients] as typed (unknown ones left out). */
        fun quick(id: String, time: Instant, nutrients: Nutrients, basis: CarbBasis, now: Instant,
            category: MealCategory = MealCategory.MEAL, name: String? = null, notes: String? = null) = MealEntry(
            id, time, category, name, notes, MealMethod.QUICK, emptyList(),
            NutritionTotals(nutrients, emptySet(), if (nutrients[Nutrient.CARBOHYDRATE] != null) basis else CarbBasis.UNSPECIFIED),
            createdAt = now, updatedAt = now,
        )

        fun totalsOf(items: List<MealItem>): NutritionTotals = totalOf(items.map { it.nutrients to it.facts.carbBasis })
    }
}

data class SavedMealItem(val foodId: String, val quantity: Quantity)

/**
 * A reusable combination of foods (a recipe when [yieldServings] is more than one). It refers to its foods, since
 * it's a definition; logging it snapshots them into a [MealEntry].
 */
data class SavedMeal(
    val id: String,
    val name: String,
    val notes: String? = null,
    /** Pinned to the top of its list, in Snacks and when logging. */
    val pinned: Boolean = false,
    /** How many servings [items] make. */
    val yieldServings: Double = 1.0,
    val items: List<SavedMealItem>,
    val lastUsedAt: Instant? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
    val deletedAt: Instant? = null,
) {
    /**
     * [servings] of this meal as snapshot items, with each quantity scaled from the yield. Foods missing from
     * [foods], or whose quantity can't be worked out, are left out (the caller can say so).
     */
    fun itemsFor(servings: Double, foods: Map<String, Food>): List<MealItem> {
        val factor = if (yieldServings > 0) servings / yieldServings else servings
        return items.mapNotNull { item -> foods[item.foodId]?.snapshot(item.quantity.scaled(factor)) }
    }
}

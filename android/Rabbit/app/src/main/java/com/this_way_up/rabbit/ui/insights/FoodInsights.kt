package com.this_way_up.rabbit.ui.insights

import com.this_way_up.rabbit.text.UiText
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * A logged meal as the Food card needs it. Carbohydrate is null when unknown and [carbohydrateIncomplete] when some of
 * its items' carbohydrate is unknown (so the figure is a minimum); likewise caffeine.
 */
data class FoodMeal(
    val id: String,
    val time: Instant,
    val title: UiText,
    val carbohydrate: Double?,
    val carbohydrateIncomplete: Boolean = false,
    val caffeine: Double? = null,
    val caffeineIncomplete: Boolean = false,
)

/** One day's meals. */
data class FoodDay(val date: LocalDate, val meals: List<FoodMeal> = emptyList()) {
    /** The known carbohydrate, or null when no meal that day has any. */
    val carbohydrate: Double? = meals.mapNotNull { it.carbohydrate }.takeIf { it.isNotEmpty() }?.sum()

    /** A meal's carbohydrate is unknown or partly unknown, so [carbohydrate] is at least that. */
    val carbohydrateIncomplete: Boolean = meals.any { it.carbohydrate == null || it.carbohydrateIncomplete }

    /** Caffeine where it was recorded; meals without any are taken as having none. */
    val caffeine: Double? = meals.mapNotNull { it.caffeine }.takeIf { it.isNotEmpty() }?.sum()
    val caffeineIncomplete: Boolean = meals.any { it.caffeine != null && it.caffeineIncomplete }
}

/**
 * The Food card's daily totals over the Insights range, from the meals on the phone (so they work offline). Glucose
 * after meals comes from the server instead: see [afterMeals].
 */
data class FoodInsights(
    /** The range's days including today, oldest first. */
    val days: List<FoodDay> = emptyList(),
) {
    val meals: Int get() = days.sumOf { it.meals.size }

    /** Over days with meals whose carbohydrate is known. */
    val averageCarbohydrate: Double? get() = days.mapNotNull { it.carbohydrate }.takeIf { it.isNotEmpty() }?.average()

    /** Over days with meals (those without caffeine count as none). */
    val averageCaffeine: Double? get() = days.filter { it.meals.isNotEmpty() }.takeIf { it.isNotEmpty() }
        ?.takeIf { d -> d.any { it.caffeine != null } }?.map { it.caffeine ?: 0.0 }?.average()
}

/** The Food card's daily totals from [meals] (any order) for [dates] (local to [zone]), up to [now]. */
fun foodInsights(meals: List<FoodMeal>, dates: List<LocalDate>, now: Instant, zone: ZoneId): FoodInsights {
    if (dates.isEmpty()) return FoodInsights()
    val start = dates.first().atStartOfDay(zone).toInstant()
    val end = dates.last().plusDays(1).atStartOfDay(zone).toInstant()
    val byDay = meals.filter { it.time >= start && it.time < end && !it.time.isAfter(now) }.sortedBy { it.time }
        .groupBy { it.time.atZone(zone).toLocalDate() }
    return FoodInsights(days = dates.map { FoodDay(it, byDay[it].orEmpty()) })
}

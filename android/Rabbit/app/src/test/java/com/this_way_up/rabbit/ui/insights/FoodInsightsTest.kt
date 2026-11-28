package com.this_way_up.rabbit.ui.insights

import com.this_way_up.rabbit.text.raw
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class FoodInsightsTest {
    private val zone: ZoneId = ZoneOffset.ofHours(8)
    private val monday = LocalDate.of(2026, 10, 12)
    private val dates = (0L..6L).map { monday.plusDays(it) }
    private val later = monday.plusDays(7).atStartOfDay(zone).toInstant()

    private fun at(day: Int, hour: Int, minute: Int = 0): Instant =
        monday.plusDays(day.toLong()).atTime(hour, minute).atZone(zone).toInstant()

    private fun meal(id: String, time: Instant, carbs: Double?, incomplete: Boolean = false, caffeine: Double? = null) =
        FoodMeal(id, time, raw(id), carbs, incomplete, caffeine)

    @Test
    fun daysAddUpTheirMealsAndSayWhenATotalIsAMinimum() {
        val food = foodInsights(listOf(
            meal("breakfast", at(0, 8), 45.0, caffeine = 80.0),
            meal("lunch", at(0, 12, 30), 60.0, incomplete = true),
            meal("snack", at(0, 15), null),
            meal("dinner", at(1, 18), 70.0),
        ), dates, later, zone)

        val monday = food.days[0]
        assertEquals(3, monday.meals.size)
        assertEquals(105.0, monday.carbohydrate!!, 0.0)
        assertTrue(monday.carbohydrateIncomplete)
        assertEquals(80.0, monday.caffeine!!, 0.0)
        assertEquals(70.0, food.days[1].carbohydrate!!, 0.0)
        assertEquals(false, food.days[1].carbohydrateIncomplete)
        assertNull(food.days[2].carbohydrate)
        assertEquals(4, food.meals)
        // Over the two days with meals.
        assertEquals(87.5, food.averageCarbohydrate!!, 0.0)
        assertEquals(40.0, food.averageCaffeine!!, 0.0)
    }

    @Test
    fun mealsOutsideTheRangeOrStillToComeAreLeftOut() {
        val food = foodInsights(listOf(
            meal("before", at(-1, 20), 50.0),
            meal("in", at(3, 12), 50.0),
            meal("future", at(3, 20), 50.0),
        ), dates, at(3, 18), zone)
        assertEquals(listOf("in"), food.days.flatMap { it.meals }.map { it.id })
        assertEquals(1, food.meals)
    }

    @Test
    fun mealsAreInTimeOrderWithinTheirDay() {
        val food = foodInsights(listOf(meal("late", at(2, 19), 10.0), meal("early", at(2, 7), 10.0)), dates, later, zone)
        assertEquals(listOf("early", "late"), food.days[2].meals.map { it.id })
    }
}

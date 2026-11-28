package com.this_way_up.rabbit.food

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdjustedCarbohydrateTest {
    /** Milk chocolate, no added sugar (AUSNUT F010138): 47.6 g carbohydrate, 35 g of it sugar alcohols. */
    private val chocolate = NutritionTotals(Nutrients.of(Nutrient.CARBOHYDRATE to 47.6, Nutrient.SUGAR_ALCOHOLS to 35.0), carbBasis = CarbBasis.AVAILABLE)

    @Test fun offShowsNothing() = assertNull(chocolate.adjustedCarbohydrate(SugarAlcoholAdjustment.OFF))

    @Test fun halfOrAllIsTakenOff() {
        val half = chocolate.adjustedCarbohydrate(SugarAlcoholAdjustment.HALF)!!
        assertEquals(30.1, half.grams, 1e-9)
        assertEquals(17.5, half.subtracted, 1e-9)
        assertFalse(half.incomplete)
        assertEquals(12.6, chocolate.adjustedCarbohydrate(SugarAlcoholAdjustment.ALL)!!.grams, 1e-9)
    }

    @Test fun unknownOrNoSugarAlcoholsShowNothing() {
        // Typed-in foods: sugar alcohols unknown, never treated as none.
        assertNull(NutritionTotals(Nutrients.of(Nutrient.CARBOHYDRATE to 40.0)).adjustedCarbohydrate(SugarAlcoholAdjustment.ALL))
        // AUSNUT foods with none: nothing to adjust.
        assertNull(NutritionTotals(Nutrients.of(Nutrient.CARBOHYDRATE to 46.2, Nutrient.SUGAR_ALCOHOLS to 0.0)).adjustedCarbohydrate(SugarAlcoholAdjustment.ALL))
        // Unknown carbohydrate.
        assertNull(NutritionTotals(Nutrients.of(Nutrient.SUGAR_ALCOHOLS to 5.0)).adjustedCarbohydrate(SugarAlcoholAdjustment.ALL))
    }

    @Test fun neverBelowZero() {
        val odd = NutritionTotals(Nutrients.of(Nutrient.CARBOHYDRATE to 2.0, Nutrient.SUGAR_ALCOHOLS to 5.0))
        assertEquals(0.0, odd.adjustedCarbohydrate(SugarAlcoholAdjustment.ALL)!!.grams, 1e-9)
    }

    @Test fun aMealWithSomeUnknownSugarAlcoholsIsMarkedIncomplete() {
        val withPolyols = Nutrients.of(Nutrient.CARBOHYDRATE to 47.6, Nutrient.SUGAR_ALCOHOLS to 35.0)
        val typedIn = Nutrients.of(Nutrient.CARBOHYDRATE to 20.0)
        val meal = totalOf(listOf(withPolyols to CarbBasis.AVAILABLE, typedIn to CarbBasis.UNSPECIFIED))
        val adjusted = meal.adjustedCarbohydrate(SugarAlcoholAdjustment.ALL)!!
        assertEquals(32.6, adjusted.grams, 1e-9)
        assertTrue(adjusted.incomplete)
    }
}

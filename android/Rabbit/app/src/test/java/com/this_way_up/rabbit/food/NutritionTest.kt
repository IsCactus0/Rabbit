package com.this_way_up.rabbit.food

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class NutritionTest {
    private val t = Instant.parse("2026-10-17T01:00:00Z")
    private val slice = Serving("1 slice", 35.0, QuantityUnit.GRAM)
    private val bread = Food(
        "bread", "Wholemeal bread", null,
        NutritionFacts.per100g(Nutrients.of(Nutrient.CARBOHYDRATE to 40.0, Nutrient.PROTEIN to 10.0), CarbBasis.AVAILABLE),
        listOf(slice, Serving("1 roll")), createdAt = t, updatedAt = t,
    )

    @Test fun gramsAndMeasuredServingsScaleFrom100g() {
        assertEquals(20.0, bread.facts.nutrientsFor(Quantity(50.0, QuantityUnit.GRAM))!![Nutrient.CARBOHYDRATE]!!, 1e-9)
        // Two 35 g slices: 70 g.
        assertEquals(28.0, bread.facts.nutrientsFor(Quantity(2.0, QuantityUnit.SERVING, slice))!![Nutrient.CARBOHYDRATE]!!, 1e-9)
    }

    @Test fun noInventedConversions() {
        // A roll with no known weight can't be worked out from per-100 g values…
        assertNull(bread.facts.factorFor(Quantity(1.0, QuantityUnit.SERVING, Serving("1 roll"))))
        // …millilitres aren't grams…
        assertNull(bread.facts.factorFor(Quantity(100.0, QuantityUnit.MILLILITRE)))
        // …and per-serving values with no serving weight can't take grams.
        val bar = NutritionFacts(1.0, QuantityUnit.SERVING, Nutrients.of(Nutrient.CARBOHYDRATE to 22.0), perServing = Serving("1 bar"))
        assertNull(bar.factorFor(Quantity(30.0, QuantityUnit.GRAM)))
        assertEquals(44.0, bar.nutrientsFor(Quantity(2.0, QuantityUnit.SERVING, Serving("1 bar")))!![Nutrient.CARBOHYDRATE]!!, 1e-9)
        // The unusable roll isn't offered.
        assertTrue(bread.quantityOptions().none { it.serving?.label == "1 roll" })
    }

    @Test fun perServingWithKnownWeightTakesGrams() {
        val bar = NutritionFacts(1.0, QuantityUnit.SERVING, Nutrients.of(Nutrient.CARBOHYDRATE to 22.0),
            perServing = Serving("1 bar", 40.0, QuantityUnit.GRAM))
        assertEquals(11.0, bar.nutrientsFor(Quantity(20.0, QuantityUnit.GRAM))!![Nutrient.CARBOHYDRATE]!!, 1e-9)
    }

    @Test fun unknownIsNotZeroAndTotalsSayWhenIncomplete() {
        val butter = NutritionFacts.per100g(Nutrients.of(Nutrient.FAT to 80.0, Nutrient.CARBOHYDRATE to 0.5), CarbBasis.AVAILABLE)
        val toast = bread.snapshot(Quantity(70.0, QuantityUnit.GRAM))!!
        val spread = toast.copy(id = "b", facts = butter, nutrients = butter.nutrientsFor(Quantity(10.0, QuantityUnit.GRAM))!!)
        val totals = MealEntry.totalsOf(listOf(toast, spread))
        assertEquals(28.05, totals[Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertFalse(totals.isIncomplete(Nutrient.CARBOHYDRATE))
        // Protein known only for the bread; fat only for the butter: summed, and marked incomplete.
        assertEquals(7.0, totals[Nutrient.PROTEIN]!!, 1e-9)
        assertTrue(totals.isIncomplete(Nutrient.PROTEIN))
        assertTrue(totals.isIncomplete(Nutrient.FAT))
        // Fibre: nobody knows it, so it's unknown rather than 0.
        assertNull(totals[Nutrient.FIBRE])
        assertEquals(CarbBasis.AVAILABLE, totals.carbBasis)
    }

    @Test fun mixedCarbohydrateDefinitionsAreMarkedNotConverted() {
        val us = NutritionFacts.per100g(Nutrients.of(Nutrient.CARBOHYDRATE to 50.0, Nutrient.FIBRE to 10.0), CarbBasis.TOTAL)
        val a = bread.snapshot(Quantity(100.0, QuantityUnit.GRAM))!!
        val b = a.copy(id = "b", facts = us, nutrients = us.nutrients)
        val totals = MealEntry.totalsOf(listOf(a, b))
        // 40 + 50: fibre is never subtracted.
        assertEquals(90.0, totals[Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertEquals(CarbBasis.MIXED, totals.carbBasis)
    }

    @Test fun snapshotsDontFollowTheFood() {
        val item = bread.snapshot(Quantity(1.0, QuantityUnit.SERVING, slice))!!
        // The food is edited afterwards: the item keeps its own copy, and rescales from it.
        val edited = bread.copy(facts = bread.facts.copy(nutrients = Nutrients.of(Nutrient.CARBOHYDRATE to 99.0)))
        assertEquals(99.0, edited.facts.nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertEquals(40.0, item.facts.nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertEquals(14.0, item.nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertEquals(28.0, item.withQuantity(Quantity(2.0, QuantityUnit.SERVING, slice))!!.nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
    }

    @Test fun savedMealsScaleByYield() {
        val meal = SavedMeal("m", "Toast", yieldServings = 2.0,
            items = listOf(SavedMealItem("bread", Quantity(4.0, QuantityUnit.SERVING, slice))), createdAt = t, updatedAt = t)
        // One of two servings: 2 slices, 70 g, 28 g carbs.
        val items = meal.itemsFor(1.0, mapOf("bread" to bread))
        assertEquals(2.0, items.single().quantity.amount, 1e-9)
        assertEquals(28.0, items.single().nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
        // A food that no longer exists is left out rather than guessed.
        assertTrue(meal.itemsFor(1.0, emptyMap()).isEmpty())
    }

    @Test fun quickEntriesKeepOnlyWhatWasTyped() {
        val e = MealEntry.quick("q", t, Nutrients.of(Nutrient.CARBOHYDRATE to 45.0, Nutrient.PROTEIN to null), CarbBasis.UNSPECIFIED, t)
        assertEquals(45.0, e.carbohydrate!!, 0.0)
        assertNull(e.totals[Nutrient.PROTEIN])
        assertEquals(text(R.string.meal_category_meal), e.title)
    }
}

package com.this_way_up.rabbit.food

import com.this_way_up.rabbit.data.remote.RabbitHttpException
import com.this_way_up.rabbit.data.remote.ReferenceFoodMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant

class ReferenceFoodsTest {
    private val t = Instant.parse("2026-10-18T13:00:00Z")
    private val match = ReferenceFoodMatch("ausnut", "F005634", "Milk, cow, fluid, regular fat (~3.5%)", "Dairy milk", 5.4, "g", "AUSNUT 2023")

    /** Milk as AUSNUT gives it: per 100 g, available carbohydrate, servings with gram weights. */
    private val milk = Food(
        "milk", match.name, null,
        NutritionFacts.per100g(
            Nutrients.of(Nutrient.CARBOHYDRATE to 5.4, Nutrient.SUGAR_ALCOHOLS to 0.0, Nutrient.ENERGY to 270.0), CarbBasis.AVAILABLE),
        listOf(Serving("1 cup (250 mL)", 257.5, QuantityUnit.GRAM)),
        FoodSource(FoodSourceType.IMPORT, "AUSNUT 2023", "F005634", "AUSNUT 2023, Food Standards Australia New Zealand"),
        createdAt = t, updatedAt = t,
    )

    @Test fun anAddedFoodIsRecognisedByItsKeyAndDataset() {
        assertTrue(milk.isFrom(match))
        // A later release of the same dataset is the same food.
        assertTrue(milk.isFrom(match.copy(providerLabel = "AUSNUT 2027")))
        assertFalse(milk.isFrom(match.copy(key = "F005599")))
        assertFalse(milk.isFrom(match.copy(providerLabel = "AFCD Release 3")))
        // Typed-in foods never match, even with the same name.
        assertFalse(milk.copy(source = FoodSource()).isFrom(match))
    }

    @Test fun servingsWithGramWeightsCanBeLogged() {
        val cup = milk.servings.single()
        assertEquals(5.4 * 2.575, milk.facts.nutrientsFor(Quantity(1.0, QuantityUnit.SERVING, cup))!![Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertEquals(Quantity(1.0, QuantityUnit.SERVING, cup), milk.defaultQuantity())
    }

    @Test fun newNutrientCodesAreKnown() {
        assertEquals(Nutrient.SUGAR_ALCOHOLS, Nutrient.fromCode("sugar_alcohols"))
        assertEquals(Nutrient.CAFFEINE, Nutrient.fromCode("caffeine_mg"))
        assertTrue(Nutrient.SUGAR_ALCOHOLS in Nutrient.editable)
        assertTrue(Nutrient.CAFFEINE in Nutrient.editable)
        assertTrue(Nutrient.CAFFEINE in Nutrient.quick)
        assertFalse(Nutrient.STARCH in Nutrient.editable)
    }

    @Test fun problemsAreTold() {
        assertEquals(ReferenceProblem.NOT_BUILT, ReferenceFoods.problem(RabbitHttpException(503, "not built")))
        assertEquals(ReferenceProblem.FAILED, ReferenceFoods.problem(RabbitHttpException(500, "error")))
        assertEquals(ReferenceProblem.OFFLINE, ReferenceFoods.problem(IOException("unreachable")))
        assertEquals(ReferenceProblem.FAILED, ReferenceFoods.problem(IllegalStateException("bad JSON")))
    }
}

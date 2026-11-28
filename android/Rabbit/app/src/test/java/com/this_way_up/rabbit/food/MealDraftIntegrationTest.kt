package com.this_way_up.rabbit.food

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Integration-level checks for the complete meal document, without requiring Android or a server.
 * These exercise the same conversion code that Room and Rabbit.Api use, but do not replace
 * device tests of transactions, the upload queue, or server acknowledgement.
 */
class MealDraftIntegrationTest {
    private val loggedAt = Instant.parse("2026-10-20T12:00:00.000Z")
    private val editedAt = Instant.parse("2026-10-20T13:00:00.000Z")

    private val rice = Food(
        id = "rice", name = "Rice", createdAt = loggedAt, updatedAt = loggedAt,
        facts = NutritionFacts.per100g(
            Nutrients.of(Nutrient.CARBOHYDRATE to 28.0, Nutrient.PROTEIN to 2.5),
            CarbBasis.AVAILABLE,
        ),
    )
    private val yoghurt = Food(
        id = "yoghurt", name = "Plain yoghurt", createdAt = loggedAt, updatedAt = loggedAt,
        facts = NutritionFacts.per100g(
            Nutrients.of(Nutrient.CARBOHYDRATE to 6.0, Nutrient.FAT to 3.0),
            CarbBasis.AVAILABLE,
        ),
    )

    private fun meal(): MealEntry = MealDraft()
        .addFood(rice, Quantity(150.0, QuantityUnit.GRAM))!!
        .addFood(yoghurt, Quantity(100.0, QuantityUnit.GRAM))!!
        .toMealEntry(loggedAt, MealCategory.LUNCH, "Rice and yoghurt", "With fruit", loggedAt)

    @Test fun combinedMealRoundTripsThroughRoomDocumentConverters() {
        val original = meal()
        val restored = original.stored().entry()

        assertEquals(original, restored)
        assertEquals(original.id, restored.id)
        assertEquals(2, restored.items.size)
        assertEquals(48.0, restored.carbohydrate!!, 1e-9)
        assertEquals(CarbBasis.AVAILABLE, restored.totals.carbBasis)
        assertEquals(MealMethod.FOODS, restored.method)
    }

    @Test fun editedMealRoundTripsWithoutChangingItsIdentityOrHistoricalTime() {
        val original = meal().stored().entry().copy(revision = 3)
        val updated = MealDraft(original.items)
            .updateQuantity(original.items.first().id, Quantity(200.0, QuantityUnit.GRAM))!!
            .toMealEntry(original.time, MealCategory.DINNER, "Updated meal", "Edited note", editedAt, existing = original)
        val restored = updated.stored().entry()

        assertEquals(updated, restored)
        assertEquals(original.id, restored.id)
        assertEquals(original.createdAt, restored.createdAt)
        assertEquals(original.time, restored.time)
        // The model preserves revision; EventLog.saveMeal increments it in the Room transaction.
        assertEquals(original.revision, restored.revision)
        assertEquals(62.0, restored.carbohydrate!!, 1e-9)
        assertEquals(editedAt, restored.updatedAt)
        assertEquals(MealCategory.DINNER, restored.category)
    }

    @Test fun uploadAndServerRestoreKeepAllIngredientSnapshotsAndNutrition() {
        val original = meal().copy(revision = 2, updatedAt = editedAt)
        val restored = RestoreDocuments.mealEntry(FoodUploads.mealEntry(original))

        assertEquals(original, restored)
        assertEquals(2, restored!!.items.size)
        assertEquals(original.items.map { it.id }, restored.items.map { it.id })
        assertEquals(original.items.map { it.facts }, restored.items.map { it.facts })
        assertEquals(original.items.map { it.nutrients }, restored.items.map { it.nutrients })
    }

    @Test fun deletedOrRevisedCatalogueFoodDoesNotAlterRecordedNutrition() {
        val original = meal()
        val revisedFood = rice.copy(
            facts = NutritionFacts.per100g(Nutrients.of(Nutrient.CARBOHYDRATE to 99.0)),
            updatedAt = editedAt,
            deletedAt = editedAt,
        )
        assertEquals(99.0, revisedFood.facts.nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)

        val reopened = RestoreDocuments.mealEntry(FoodUploads.mealEntry(original))!!
        val riceItem = reopened.items.first()
        val resized = riceItem.withQuantity(Quantity(200.0, QuantityUnit.GRAM))!!

        assertEquals(28.0, riceItem.facts.nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertEquals(56.0, resized.nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertEquals(48.0, reopened.carbohydrate!!, 1e-9)
        assertEquals(original.id, reopened.id)
    }

    @Test fun unknownNutrientsStayUnknownRatherThanBecomingZero() {
        val noCarbEstimate = Food(
            id = "unknown", name = "Unlabelled food", createdAt = loggedAt, updatedAt = loggedAt,
            facts = NutritionFacts.per100g(Nutrients.of(Nutrient.PROTEIN to 12.0)),
        )
        val draft = MealDraft()
            .addFood(rice, Quantity(100.0, QuantityUnit.GRAM))!!
            .addFood(noCarbEstimate, Quantity(100.0, QuantityUnit.GRAM))!!
        val restored = RestoreDocuments.mealEntry(FoodUploads.mealEntry(
            draft.toMealEntry(loggedAt, MealCategory.MEAL, null, null, loggedAt),
        ))!!

        assertEquals(28.0, restored.carbohydrate!!, 1e-9)
        assertTrue(restored.totals.isIncomplete(Nutrient.CARBOHYDRATE))
        assertNull(restored.items.last().nutrients[Nutrient.CARBOHYDRATE])
        assertFalse(restored.totals.isIncomplete(Nutrient.PROTEIN))
    }

    @Test fun loggingTheSameIngredientTwiceKeepsIndependentLineIds() {
        val original = MealDraft()
            .addFood(rice, Quantity(100.0, QuantityUnit.GRAM))!!
            .addFood(rice, Quantity(50.0, QuantityUnit.GRAM))!!
            .toMealEntry(loggedAt, MealCategory.LUNCH, null, null, loggedAt)
        val reopened = original.stored().entry()

        assertNotEquals(reopened.items[0].id, reopened.items[1].id)
        val changed = MealDraft(reopened.items)
            .updateQuantity(reopened.items[1].id, Quantity(200.0, QuantityUnit.GRAM))!!
        assertEquals(28.0, changed.items[0].nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertEquals(56.0, changed.items[1].nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
    }

    @Test fun savedRecipeKeepsAttributionForNotesOnlyAndLosesItWhenIngredientsChange() {
        val recipe = SavedMeal(
            id = "rice-bowl", name = "Rice bowl", yieldServings = 2.0,
            items = listOf(SavedMealItem(rice.id, Quantity(200.0, QuantityUnit.GRAM))),
            createdAt = loggedAt, updatedAt = loggedAt,
        )
        val items = MealDraft().addSavedMeal(recipe, 1.0, mapOf(rice.id to rice))!!.items
        val original = MealDraft(items)
            .toMealEntry(loggedAt, MealCategory.LUNCH, recipe.name, null, loggedAt)
            .copy(method = MealMethod.SAVED, savedMealId = recipe.id, servings = 1.0)
        val recorded = original.stored().entry()

        val notesOnly = MealDraft(recorded.items).toMealEntry(
            recorded.time, recorded.category, recorded.name, "Edited", editedAt, existing = recorded,
        )
        assertEquals(MealMethod.SAVED, notesOnly.method)
        assertEquals(recipe.id, notesOnly.savedMealId)
        assertEquals(1.0, notesOnly.servings!!, 1e-9)

        val modified = MealDraft(recorded.items)
            .addFood(yoghurt, Quantity(50.0, QuantityUnit.GRAM))!!
            .toMealEntry(recorded.time, recorded.category, recorded.name, null, editedAt, existing = recorded)
        assertEquals(MealMethod.FOODS, modified.method)
        assertNull(modified.savedMealId)
        assertNull(modified.servings)
        assertEquals(recorded.id, modified.id)
        assertEquals(modified, RestoreDocuments.mealEntry(FoodUploads.mealEntry(modified)))
    }

    @Test fun newerEditedMealWinsOnServerRestore() {
        val old = meal()
        val edited = MealDraft(old.items)
            .addFood(rice, Quantity(50.0, QuantityUnit.GRAM))!!
            .toMealEntry(old.time, old.category, old.name, old.notes, editedAt, existing = old)
        assertTrue(restoreApplies(old.version, edited.version))
        assertFalse(restoreApplies(edited.version, old.version))
        assertEquals(RestoreOutcome.UPDATED, restoreOutcome(old.version, edited.version))
    }
}

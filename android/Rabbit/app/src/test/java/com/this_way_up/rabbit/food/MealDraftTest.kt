package com.this_way_up.rabbit.food

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MealDraftTest {
    private val now = Instant.parse("2026-10-20T12:00:00Z")
    private val rice = Food(
        id = "rice", name = "Rice", createdAt = now, updatedAt = now,
        facts = NutritionFacts.per100g(
            Nutrients.of(Nutrient.CARBOHYDRATE to 28.0, Nutrient.PROTEIN to 2.5),
            CarbBasis.AVAILABLE,
        ),
    )

    @Test fun severalFoodsBecomeOneMealEntry() {
        val draft = MealDraft()
            .addFood(rice, Quantity(100.0, QuantityUnit.GRAM))!!
            .addFood(rice, Quantity(50.0, QuantityUnit.GRAM))!!
        assertEquals(2, draft.items.size)
        assertNotEquals(draft.items[0].id, draft.items[1].id)
        assertEquals(42.0, draft.totals[Nutrient.CARBOHYDRATE]!!, 1e-9)
        val entry = draft.toMealEntry(now, MealCategory.LUNCH, null, null, now)
        assertEquals(MealMethod.FOODS, entry.method)
        assertEquals(2, entry.items.size)
        assertEquals(42.0, entry.carbohydrate!!, 1e-9)
        assertNull(entry.savedMealId)
    }

    @Test fun quantityChangesUseOriginalSnapshot() {
        val draft = MealDraft().addFood(rice, Quantity(100.0, QuantityUnit.GRAM))!!
        val changedCatalogueFood = rice.copy(facts = NutritionFacts.per100g(Nutrients.of(Nutrient.CARBOHYDRATE to 99.0)))
        assertEquals(99.0, changedCatalogueFood.facts.nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
        val resized = draft.updateQuantity(draft.items.single().id, Quantity(150.0, QuantityUnit.GRAM))!!
        assertEquals(42.0, resized.totals[Nutrient.CARBOHYDRATE]!!, 1e-9)
    }

    @Test fun removedFoodIsNotLogged() {
        val draft = MealDraft().addFood(rice, Quantity(100.0, QuantityUnit.GRAM))!!
        assertFalse(draft.removeItem(draft.items.single().id).canLog)
        assertNull(draft.updateQuantity("missing", Quantity(50.0, QuantityUnit.GRAM)))
        assertNull(draft.addFood(rice, Quantity(0.0, QuantityUnit.GRAM)))
    }

    @Test fun savedMealCanBeUsedWithoutSavingAnotherDefinition() {
        val saved = SavedMeal(
            id = "recipe", name = "Rice bowl", yieldServings = 2.0,
            items = listOf(SavedMealItem(rice.id, Quantity(200.0, QuantityUnit.GRAM))),
            createdAt = now, updatedAt = now,
        )
        val draft = MealDraft().addSavedMeal(saved, 1.0, mapOf(rice.id to rice))!!
        assertEquals(28.0, draft.totals[Nutrient.CARBOHYDRATE]!!, 1e-9)
        assertNull(MealDraft().addSavedMeal(saved, 1.0, emptyMap()))
        assertTrue(draft.canLog)
    }

    @Test fun editingExistingMealKeepsIdentityTimestampAndOriginalFoodSnapshot() {
        val originalItem = rice.snapshot(Quantity(100.0, QuantityUnit.GRAM))!!
        val earlier = now.minusSeconds(7200)
        val original = MealDraft(listOf(originalItem)).toMealEntry(
            earlier, MealCategory.LUNCH, "Original", null, earlier,
        ).copy(revision = 3)
        val editedItem = originalItem.withQuantity(Quantity(150.0, QuantityUnit.GRAM))!!
        val edited = MealDraft(listOf(editedItem)).toMealEntry(
            original.time, MealCategory.DINNER, "  Updated  ", "  Note  ", now, existing = original,
        )

        assertEquals(original.id, edited.id)
        assertEquals(original.time, edited.time)
        assertEquals(original.createdAt, edited.createdAt)
        assertEquals(original.revision, edited.revision) // EventLog increments it on persist.
        assertEquals(now, edited.updatedAt)
        assertEquals(MealMethod.FOODS, edited.method)
        assertEquals("Updated", edited.name)
        assertEquals("Note", edited.notes)
        assertEquals(42.0, edited.carbohydrate!!, 1e-9)
        assertEquals(28.0, original.carbohydrate!!, 1e-9)
        assertEquals(originalItem.id, edited.items.single().id)
        assertEquals(originalItem.facts, edited.items.single().facts)
    }

    @Test fun detailOnlyEditPreservesSavedRecipeAttribution() {
        val originalItem = rice.snapshot(Quantity(100.0, QuantityUnit.GRAM))!!
        val earlier = now.minusSeconds(7200)
        val original = MealDraft(listOf(originalItem)).toMealEntry(
            earlier, MealCategory.LUNCH, "Rice bowl", null, earlier,
        ).copy(method = MealMethod.SAVED, savedMealId = "recipe", servings = 2.0)

        val edited = MealDraft(original.items).toMealEntry(
            original.time, original.category, original.name, "Edited note", now, existing = original,
        )
        assertEquals(MealMethod.SAVED, edited.method)
        assertEquals("recipe", edited.savedMealId)
        assertEquals(2.0, edited.servings!!, 1e-9)
        assertEquals(original.id, edited.id)
    }

    @Test fun modifyingSavedRecipeItemsConvertsToFoodsWithoutCreatingAnotherEntry() {
        val originalItem = rice.snapshot(Quantity(100.0, QuantityUnit.GRAM))!!
        val earlier = now.minusSeconds(7200)
        val original = MealDraft(listOf(originalItem)).toMealEntry(
            earlier, MealCategory.LUNCH, "Rice bowl", null, earlier,
        ).copy(method = MealMethod.SAVED, savedMealId = "recipe", servings = 2.0)
        val anotherItem = rice.snapshot(Quantity(50.0, QuantityUnit.GRAM))!!
        val edited = MealDraft(listOf(originalItem, anotherItem)).toMealEntry(
            original.time, original.category, original.name, null, now, existing = original,
        )

        assertEquals(original.id, edited.id)
        assertEquals(MealMethod.FOODS, edited.method)
        assertNull(edited.savedMealId)
        assertNull(edited.servings)
        assertEquals(42.0, edited.carbohydrate!!, 1e-9)
        assertEquals(1, original.items.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyMealDraftCannotOverwriteAnExistingEntry() {
        val original = MealDraft().addFood(rice, Quantity(100.0, QuantityUnit.GRAM))!!
            .toMealEntry(now, MealCategory.LUNCH, null, null, now)
        MealDraft().toMealEntry(original.time, original.category, null, null, now, existing = original)
    }
}

package com.this_way_up.rabbit.food

import com.this_way_up.rabbit.events.IllnessEvent
import com.this_way_up.rabbit.events.IllnessPhase
import com.this_way_up.rabbit.events.InsulinEvent
import com.this_way_up.rabbit.events.MoodEvent
import com.this_way_up.rabbit.events.Mood
import com.this_way_up.rabbit.events.NoteEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class RestoreTest {
    private val t = Instant.parse("2026-10-18T13:00:00.123Z")
    private fun v(minutes: Long, deleted: Boolean = false) = RecordVersion(t.plusSeconds(minutes * 60), deleted)

    @Test fun theNewerCopyWins() {
        assertTrue(restoreApplies(null, v(0)))
        assertTrue(restoreApplies(v(0), v(1)))
        assertFalse(restoreApplies(v(1), v(0)))
        assertFalse(restoreApplies(v(1), v(1)))
    }

    @Test fun outcomesAreCounted() {
        assertEquals(RestoreOutcome.ADDED, restoreOutcome(null, v(0)))
        assertEquals(RestoreOutcome.UPDATED, restoreOutcome(v(0), v(1)))
        assertEquals(RestoreOutcome.UPDATED, restoreOutcome(v(0, deleted = true), v(1))) // Undeleted elsewhere.
        assertEquals(RestoreOutcome.REMOVED, restoreOutcome(v(0), v(1, deleted = true)))
        assertEquals(RestoreOutcome.UNCHANGED, restoreOutcome(v(2), v(1)))
        assertEquals(RestoreOutcome.UNCHANGED, restoreOutcome(v(1), v(1)))
        // Only deleted copies: kept, not mentioned.
        assertEquals(RestoreOutcome.QUIET, restoreOutcome(null, v(0, deleted = true)))
        assertEquals(RestoreOutcome.QUIET, restoreOutcome(v(0, deleted = true), v(1, deleted = true)))
        assertEquals(RestoreOutcome.QUIET, restoreOutcome(v(2, deleted = true), v(1)))

        val counts = listOf(RestoreOutcome.ADDED, RestoreOutcome.ADDED, RestoreOutcome.UPDATED, RestoreOutcome.QUIET, RestoreOutcome.UNCHANGED)
            .fold(RestoreCounts()) { c, o -> c + o }
        assertEquals(RestoreCounts(added = 2, updated = 1, unchanged = 1), counts)
        assertEquals(3, counts.changed)
    }

    private val milk = Food(
        "milk", "Milk, cow, fluid, regular fat (~3.5%)", null,
        NutritionFacts.per100g(Nutrients.of(Nutrient.CARBOHYDRATE to 5.4, Nutrient.CAFFEINE to 0.0), CarbBasis.AVAILABLE),
        listOf(Serving("1 cup (250 mL)", 257.5, QuantityUnit.GRAM)),
        FoodSource(FoodSourceType.IMPORT, "AUSNUT 2023", "F005634", null),
        pinned = true, createdAt = t, updatedAt = t.plusSeconds(60),
    )

    @Test fun anUploadedFoodComesBackTheSame() {
        assertEquals(milk, RestoreDocuments.food(FoodUploads.food(milk)))
        val deleted = milk.copy(deletedAt = t.plusSeconds(120))
        assertEquals(deleted, RestoreDocuments.food(FoodUploads.food(deleted)))
    }

    @Test fun theServersTimeFormatIsRead() {
        // The server writes DateTimeOffset as "+00:00", and JSON nulls for missing values.
        val o = FoodUploads.food(milk).put("updatedAt", "2026-10-18T13:01:00.123+00:00").put("brand", JSONObject.NULL)
        assertEquals(t.plusSeconds(60), RestoreDocuments.food(o)!!.updatedAt)
    }

    @Test fun mealsAndSavedMealsComeBackTheSame() {
        val entry = MealEntry.quick("m", t, Nutrients.of(Nutrient.CARBOHYDRATE to 45.0, Nutrient.CAFFEINE to 80.0), CarbBasis.AVAILABLE, t,
            category = MealCategory.LUNCH, name = "Sandwich").copy(revision = 3, updatedAt = t.plusSeconds(30))
        assertEquals(entry, RestoreDocuments.mealEntry(FoodUploads.mealEntry(entry)))

        val saved = SavedMeal("s", "Porridge", "with honey", pinned = true, yieldServings = 2.0,
            items = listOf(SavedMealItem("milk", Quantity(250.0, QuantityUnit.GRAM))), lastUsedAt = t, createdAt = t, updatedAt = t)
        assertEquals(saved, RestoreDocuments.savedMeal(FoodUploads.savedMeal(saved)))
    }

    @Test fun brokenDocumentsAreUnreadableNotFatal() {
        assertNull(RestoreDocuments.food(JSONObject().put("id", "x")))
        assertNull(RestoreDocuments.food(FoodUploads.food(milk).put("updatedAt", "yesterday")))
        assertNull(RestoreDocuments.mealEntry(JSONObject()))
    }

    private fun event(type: String, amount: Double? = null, note: String? = null, mood: String? = null, illness: String? = null) =
        JSONObject().put("id", "e").put("type", type).put("timestamp", "2026-10-18T13:00:00.123+00:00")
            .put("amount", amount ?: JSONObject.NULL).put("note", note ?: JSONObject.NULL)
            .put("mood", mood ?: JSONObject.NULL).put("illness", illness ?: JSONObject.NULL)

    @Test fun eventsAreReadByType() {
        assertEquals(InsulinEvent("e", t, 4.5, "bolus"), RestoreDocuments.event(event("INSULIN", 4.5, "bolus")))
        assertEquals(MoodEvent("e", t, Mood.HAPPY), RestoreDocuments.event(event("MOOD", mood = "HAPPY")))
        assertEquals(IllnessEvent("e", t, IllnessPhase.STARTED, "cold"), RestoreDocuments.event(event("ILLNESS", note = "cold", illness = "STARTED")))
        assertEquals(NoteEvent("e", t, "new sensor"), RestoreDocuments.event(event("NOTE", note = "new sensor")))
        // Ones this version can't describe.
        assertNull(RestoreDocuments.event(event("INSULIN")))
        assertNull(RestoreDocuments.event(event("MOOD", mood = "ELATED")))
        assertNull(RestoreDocuments.event(event("NOTE")))
        assertNull(RestoreDocuments.event(event("WATER", 250.0)))
    }
}

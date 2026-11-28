package com.this_way_up.rabbit.food

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.this_way_up.rabbit.health.local.RabbitDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/** Exercises actual Room storage and upload-queue statements on an Android emulator/device. */
@RunWith(AndroidJUnit4::class)
class MealDraftStorageTest {
    private lateinit var db: RabbitDatabase
    private val first = Instant.parse("2026-10-20T10:00:00.000Z")
    private val later = Instant.parse("2026-10-20T11:00:00.000Z")
    private val oats = Food(
        id = "oats", name = "Rolled oats", createdAt = first, updatedAt = first,
        facts = NutritionFacts.per100g(Nutrients.of(Nutrient.CARBOHYDRATE to 60.0), CarbBasis.AVAILABLE),
    )

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), RabbitDatabase::class.java).build()
    }

    @After fun close() = db.close()

    private fun initialMeal(): MealEntry = MealDraft()
        .addFood(oats, Quantity(50.0, QuantityUnit.GRAM))!!
        .toMealEntry(first, MealCategory.BREAKFAST, "Porridge", null, first)

    @Test fun editingOneMealUpdatesItsRoomRowAndRequeuesTheSameId() = runBlocking {
        val initial = initialMeal()
        db.withTransaction {
            db.foods().upsert(initial.stored())
            db.measurements().queueUpload(FoodSync.MEAL_ENTRY, FoodSync.SOURCE, initial.id)
        }
        val before = db.measurements().pendingUploads(10).single()
        val previouslySaved = db.foods().mealEntry(initial.id)!!.entry()
        val newDraft = MealDraft(previouslySaved.items)
            .updateQuantity(previouslySaved.items.single().id, Quantity(100.0, QuantityUnit.GRAM))!!
        val changed = newDraft.toMealEntry(
            previouslySaved.time, previouslySaved.category, previouslySaved.name, "Revised", later,
            existing = previouslySaved,
        ).copy(revision = previouslySaved.revision + 1)
        db.withTransaction {
            db.foods().upsert(changed.stored())
            db.measurements().queueUpload(FoodSync.MEAL_ENTRY, FoodSync.SOURCE, changed.id)
        }

        assertEquals(1, db.foods().mealEntries().size)
        val fromRoom = db.foods().mealEntry(initial.id)!!.entry()
        assertEquals(initial.id, fromRoom.id)
        assertEquals(initial.time, fromRoom.time)
        assertEquals(2, fromRoom.revision)
        assertEquals(60.0, fromRoom.carbohydrate!!, 1e-9)
        assertEquals(1, fromRoom.items.size)
        val after = db.measurements().pendingUploads(10).single()
        assertEquals(FoodSync.MEAL_ENTRY, after.kind)
        assertEquals(FoodSync.SOURCE, after.packageName)
        assertEquals(initial.id, after.recordId)
        assertTrue(after.seq > before.seq)
    }

    @Test fun deletingCatalogueFoodDoesNotChangeEarlierMealSnapshot() = runBlocking {
        val original = initialMeal()
        db.foods().upsert(oats.stored())
        db.foods().upsert(original.stored())
        db.foods().upsert(oats.copy(updatedAt = later, deletedAt = later).stored())

        assertEquals(0, db.foods().foods().size)
        val restored = db.foods().mealEntry(original.id)!!.entry()
        assertEquals(original, restored)
        assertEquals(30.0, restored.carbohydrate!!, 1e-9)
        val resized = restored.items.single().withQuantity(Quantity(100.0, QuantityUnit.GRAM))!!
        assertEquals(60.0, resized.nutrients[Nutrient.CARBOHYDRATE]!!, 1e-9)
    }

    @Test fun deletingMealHidesItFromHistoryButKeepsSyncTombstone() = runBlocking {
        val original = initialMeal()
        db.foods().upsert(original.stored())
        val deleted = original.copy(deletedAt = later, updatedAt = later, revision = 2)
        db.withTransaction {
            db.foods().upsert(deleted.stored())
            db.measurements().queueUpload(FoodSync.MEAL_ENTRY, FoodSync.SOURCE, deleted.id)
        }

        assertTrue(db.foods().mealEntries().isEmpty())
        assertEquals(deleted, db.foods().mealEntry(original.id)!!.entry())
        assertNotNull(db.foods().mealEntry(original.id))
        assertTrue(db.measurements().pendingUploads(10).any {
            it.kind == FoodSync.MEAL_ENTRY && it.recordId == original.id
        })
    }
}

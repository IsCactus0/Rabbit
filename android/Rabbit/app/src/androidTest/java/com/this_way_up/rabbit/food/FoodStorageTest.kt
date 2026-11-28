package com.this_way_up.rabbit.food

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.this_way_up.rabbit.health.local.RabbitDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/** Foods, saved meals and meal entries round-trip through Room and their JSON documents unchanged. */
@RunWith(AndroidJUnit4::class)
class FoodStorageTest {
    private lateinit var db: RabbitDatabase
    private val t = Instant.parse("2026-10-17T01:02:03.456Z")
    private val slice = Serving("1 slice", 35.0, QuantityUnit.GRAM)
    private val bread = Food("bread", "Wholemeal bread", "Home",
        NutritionFacts.per100g(Nutrients(mapOf("carbohydrate" to 40.0, "protein" to 10.0, "future_nutrient" to 1.5)), CarbBasis.AVAILABLE),
        listOf(slice, Serving("1 roll")), FoodSource(FoodSourceType.PACKAGING, note = "From the bag"), pinned = true,
        createdAt = t, updatedAt = t)

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), RabbitDatabase::class.java).build()
    }

    @After fun close() = db.close()

    @Test fun foodRoundTripsWithUnknownNutrientsKept() = runBlocking {
        db.foods().upsert(bread.stored())
        assertEquals(bread, db.foods().food("bread")!!.food())
    }

    @Test fun mealEntrySnapshotRoundTrips() = runBlocking {
        val item = bread.snapshot(Quantity(2.0, QuantityUnit.SERVING, slice))!!
        val entry = MealEntry("e", t, MealCategory.LUNCH, "Toast", "Before a walk", MealMethod.FOODS, listOf(item),
            MealEntry.totalsOf(listOf(item)), createdAt = t, updatedAt = t)
        db.foods().upsert(entry.stored())
        assertEquals(entry, db.foods().mealEntry("e")!!.entry())
        assertEquals(28.0, entry.carbohydrate!!, 1e-9)
        assertNull(entry.totals[Nutrient.FIBRE])
    }

    @Test fun deletedRecordsLeaveListsButStayReadable() = runBlocking {
        db.foods().upsert(bread.copy(deletedAt = t).stored())
        assertEquals(emptyList<StoredFood>(), db.foods().foods())
        assertEquals("bread", db.foods().allFoods().single().id)
    }
}

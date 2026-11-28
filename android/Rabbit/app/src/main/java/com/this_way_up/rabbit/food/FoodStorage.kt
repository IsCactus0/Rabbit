package com.this_way_up.rabbit.food

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/*
 * Room storage for foods, saved meals and meal entries. Nutrition, servings and items are JSON documents in their
 * rows (FoodJson), so a meal's snapshot is saved, read and uploaded as one piece. Times are Unix milliseconds.
 */

@Entity(tableName = "foods", indices = [Index("name")])
data class StoredFood(
    @PrimaryKey val id: String,
    val name: String,
    val brand: String?,
    val factsJson: String,
    val servingsJson: String,
    val sourceType: String,
    val sourceProvider: String?,
    val sourceId: String?,
    val sourceNote: String?,
    /** Pinned (the column predates the name; renaming it would need a migration on both ends). */
    val favourite: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

@Entity(tableName = "saved_meals")
data class StoredSavedMeal(
    @PrimaryKey val id: String,
    val name: String,
    val notes: String?,
    /** Pinned (see StoredFood.favourite). */
    val favourite: Boolean,
    val yieldServings: Double,
    val itemsJson: String,
    val lastUsedAt: Long?,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

@Entity(tableName = "meal_entries", indices = [Index("timeMillis")])
data class StoredMealEntry(
    @PrimaryKey val id: String,
    val timeMillis: Long,
    val category: String,
    val name: String?,
    val notes: String?,
    val method: String,
    val itemsJson: String,
    val totalsJson: String,
    val savedMealId: String?,
    val servings: Double?,
    val revision: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

@Dao
interface FoodDao {
    @Query("SELECT * FROM foods WHERE deletedAt IS NULL") suspend fun foods(): List<StoredFood>
    /** Includes deleted foods, so saved meals that use one still resolve. */
    @Query("SELECT * FROM foods") suspend fun allFoods(): List<StoredFood>
    @Query("SELECT * FROM foods WHERE id = :id") suspend fun food(id: String): StoredFood?
    @Upsert suspend fun upsert(food: StoredFood)

    @Query("SELECT * FROM saved_meals WHERE deletedAt IS NULL") suspend fun savedMeals(): List<StoredSavedMeal>
    @Query("SELECT * FROM saved_meals WHERE id = :id") suspend fun savedMeal(id: String): StoredSavedMeal?
    /** Includes deleted ones, for Restore from Server. */
    @Query("SELECT * FROM saved_meals") suspend fun allSavedMeals(): List<StoredSavedMeal>
    @Upsert suspend fun upsert(meal: StoredSavedMeal)

    @Query("SELECT * FROM meal_entries WHERE deletedAt IS NULL") suspend fun mealEntries(): List<StoredMealEntry>
    /** Includes a deleted entry, for uploading its deletion. */
    @Query("SELECT * FROM meal_entries WHERE id = :id") suspend fun mealEntry(id: String): StoredMealEntry?
    /** Includes deleted ones, for Restore from Server. */
    @Query("SELECT * FROM meal_entries") suspend fun allMealEntries(): List<StoredMealEntry>
    @Upsert suspend fun upsert(entry: StoredMealEntry)
}

private fun Instant.ms() = toEpochMilli()
private fun Long.instant(): Instant = Instant.ofEpochMilli(this)

/** The stored row's version, without reading its JSON (Restore from Server compares these). */
val StoredFood.version get() = RecordVersion(updatedAt.instant(), deletedAt != null)
val StoredSavedMeal.version get() = RecordVersion(updatedAt.instant(), deletedAt != null)
val StoredMealEntry.version get() = RecordVersion(updatedAt.instant(), deletedAt != null)

fun Food.stored() = StoredFood(
    id, name, brand, FoodJson.facts(facts).toString(), FoodJson.servings(servings).toString(),
    source.type.code, source.provider, source.externalId, source.note, pinned,
    createdAt.ms(), updatedAt.ms(), deletedAt?.ms(),
)

fun StoredFood.food() = Food(
    id, name, brand, FoodJson.facts(JSONObject(factsJson)), FoodJson.servings(JSONArray(servingsJson)),
    FoodSource(FoodSourceType.fromCode(sourceType), sourceProvider, sourceId, sourceNote), favourite,
    createdAt.instant(), updatedAt.instant(), deletedAt?.instant(),
)

fun SavedMeal.stored() = StoredSavedMeal(
    id, name, notes, pinned, yieldServings, FoodJson.savedItems(items).toString(), lastUsedAt?.ms(),
    createdAt.ms(), updatedAt.ms(), deletedAt?.ms(),
)

fun StoredSavedMeal.savedMeal() = SavedMeal(
    id, name, notes, favourite, yieldServings, FoodJson.savedItems(JSONArray(itemsJson)), lastUsedAt?.instant(),
    createdAt.instant(), updatedAt.instant(), deletedAt?.instant(),
)

fun MealEntry.stored() = StoredMealEntry(
    id, time.ms(), category.code, name, notes, method.code, FoodJson.items(items).toString(),
    FoodJson.totals(totals).toString(), savedMealId, servings, revision, createdAt.ms(), updatedAt.ms(), deletedAt?.ms(),
)

fun StoredMealEntry.entry() = MealEntry(
    id, timeMillis.instant(), MealCategory.fromCode(category), name, notes, MealMethod.fromCode(method),
    FoodJson.items(JSONArray(itemsJson)), FoodJson.totals(JSONObject(totalsJson)), savedMealId, servings, revision,
    createdAt.instant(), updatedAt.instant(), deletedAt?.instant(),
)

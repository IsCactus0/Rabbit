package com.this_way_up.rabbit.food

import android.content.Context
import androidx.room.withTransaction
import com.this_way_up.rabbit.data.remote.ServerUploadScheduler
import com.this_way_up.rabbit.health.local.RabbitDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant

/** Upload-queue kinds for the food system (package [FoodSync.SOURCE]). */
object FoodSync {
    const val FOOD = "food"
    const val SAVED_MEAL = "saved_meal"
    const val MEAL_ENTRY = "meal_entry"
    /** Logged in Rabbit itself, like events. */
    const val SOURCE = "rabbit"
}

/**
 * The personal food catalogue and saved meals: definitions you reuse. Every change is saved and queued for the
 * server in one transaction (deletions are soft, so they sync and saved meals still resolve). Logged meals live in
 * EventLog and never read from here after they're saved. One instance per process.
 */
class FoodCatalogue private constructor(context: Context) {
    private val database = RabbitDatabase.getInstance(context)
    private val dao = database.foods()
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var loaded = false

    private val foodState = MutableStateFlow<List<Food>>(emptyList())
    private val savedState = MutableStateFlow<List<SavedMeal>>(emptyList())
    /** Foods not deleted, pinned first, then by name. */
    val foods: StateFlow<List<Food>> = foodState.asStateFlow()
    /** Saved meals not deleted, pinned first, then most recently used. */
    val savedMeals: StateFlow<List<SavedMeal>> = savedState.asStateFlow()

    suspend fun ensureLoaded() = mutex.withLock {
        if (!loaded) {
            reload()
            loaded = true
        }
    }

    /** Creates or updates [food]; [updatedAt][Food.updatedAt] is set here. */
    suspend fun saveFood(food: Food): Food = change { now ->
        food.copy(updatedAt = now).also { dao.upsert(it.stored()); queue(FoodSync.FOOD, it.id) }
    }

    suspend fun setPinned(food: Food, pinned: Boolean) = saveFood(food.copy(pinned = pinned))

    /** Soft-deletes a food: it leaves the catalogue, logged meals keep their copies, saved meals still resolve it. */
    suspend fun deleteFood(id: String) = change { now ->
        dao.food(id)?.food()?.copy(deletedAt = now, updatedAt = now)?.let { dao.upsert(it.stored()); queue(FoodSync.FOOD, id) }
    }

    suspend fun saveSavedMeal(meal: SavedMeal): SavedMeal = change { now ->
        meal.copy(updatedAt = now).also { dao.upsert(it.stored()); queue(FoodSync.SAVED_MEAL, it.id) }
    }

    /** Records that a saved meal was just logged, so it sorts first. */
    suspend fun markUsed(id: String) = change { now ->
        dao.savedMeal(id)?.savedMeal()?.copy(lastUsedAt = now, updatedAt = now)
            ?.let { dao.upsert(it.stored()); queue(FoodSync.SAVED_MEAL, id) }
    }

    suspend fun deleteSavedMeal(id: String) = change { now ->
        dao.savedMeal(id)?.savedMeal()?.copy(deletedAt = now, updatedAt = now)
            ?.let { dao.upsert(it.stored()); queue(FoodSync.SAVED_MEAL, id) }
    }

    /**
     * Applies foods and saved meals from the server (Restore from Server). Each replaces this phone's copy only when
     * there's none or the server's is newer, keeping the server's times. Nothing is queued for upload: the server
     * already has them.
     */
    suspend fun restore(foods: List<Food>, savedMeals: List<SavedMeal>): Pair<RestoreCounts, RestoreCounts> {
        ensureLoaded()
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val counts = database.withTransaction {
                    val localFoods = dao.allFoods().associate { it.id to it.version }
                    var foodCounts = RestoreCounts()
                    for (food in foods) {
                        val local = localFoods[food.id]
                        if (restoreApplies(local, food.version)) dao.upsert(food.stored())
                        foodCounts += restoreOutcome(local, food.version)
                    }
                    val localMeals = dao.allSavedMeals().associate { it.id to it.version }
                    var mealCounts = RestoreCounts()
                    for (meal in savedMeals) {
                        val local = localMeals[meal.id]
                        if (restoreApplies(local, meal.version)) dao.upsert(meal.stored())
                        mealCounts += restoreOutcome(local, meal.version)
                    }
                    foodCounts to mealCounts
                }
                reload()
                counts
            }
        }
    }

    /** Foods by ID, deleted ones included (for resolving saved meals). */
    suspend fun foodsById(): Map<String, Food> = withContext(Dispatchers.IO) { dao.allFoods().map { it.food() }.associateBy { it.id } }

    /** Catalogue foods matching [query] in name or brand (all of them for a blank query), pinned first. */
    fun search(query: String): List<Food> {
        val q = query.trim()
        return if (q.isEmpty()) foodState.value
        else foodState.value.filter { it.name.contains(q, ignoreCase = true) || it.brand?.contains(q, ignoreCase = true) == true }
    }

    private suspend fun <T> change(block: suspend (Instant) -> T): T {
        ensureLoaded()
        val result = mutex.withLock {
            withContext(Dispatchers.IO) {
                val r = database.withTransaction { block(Instant.now()) }
                reload()
                r
            }
        }
        ServerUploadScheduler.uploadSoon(appContext)
        return result
    }

    private suspend fun queue(kind: String, id: String) = database.measurements().queueUpload(kind, FoodSync.SOURCE, id)

    private suspend fun reload() = withContext(Dispatchers.IO) {
        foodState.value = dao.foods().map { it.food() }
            .sortedWith(compareByDescending<Food> { it.pinned }.thenBy { it.name.lowercase() })
        savedState.value = dao.savedMeals().map { it.savedMeal() }
            .sortedWith(compareByDescending<SavedMeal> { it.pinned }.thenByDescending { it.lastUsedAt ?: it.createdAt })
    }

    companion object {
        @Volatile private var instance: FoodCatalogue? = null
        fun getInstance(context: Context): FoodCatalogue =
            instance ?: synchronized(this) { instance ?: FoodCatalogue(context.applicationContext).also { instance = it } }
    }
}

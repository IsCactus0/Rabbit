package com.this_way_up.rabbit.data.remote

import android.content.Context
import com.this_way_up.rabbit.events.EventLog
import com.this_way_up.rabbit.food.FoodCatalogue
import com.this_way_up.rabbit.food.RestoreCounts
import com.this_way_up.rabbit.food.RestoreDocuments
import org.json.JSONObject
import java.io.IOException

/** What Restore from Server did, per kind. */
data class RestoreResult(
    val foods: RestoreCounts,
    val savedMeals: RestoreCounts,
    val meals: RestoreCounts,
    val events: RestoreCounts,
) {
    val all: List<RestoreCounts> get() = listOf(foods, savedMeals, meals, events)
    val changed: Int get() = all.sumOf { it.changed }
    val unreadable: Int get() = all.sumOf { it.unreadable }
}

/**
 * Restore from Server: copies ingredients, recipes, logged meals and Log Event entries back from the Rabbit server,
 * e.g. onto a new phone. Everything is downloaded first and only then applied, so a dropped connection changes
 * nothing. Applying merges rather than replaces: a record is only written when this phone has no copy or the
 * server's is newer, so nothing here is lost (see food/Restore.kt). Drinks and activity aren't included: they live in
 * Health Connect, not in Rabbit.
 */
class ServerRestore(context: Context) {
    private val catalogue = FoodCatalogue.getInstance(context)
    private val eventLog = EventLog.getInstance(context)

    /** [onProgress] gets the number of records downloaded so far, after each page. */
    suspend fun restore(api: RabbitApiClient, onProgress: (Int) -> Unit = {}): RestoreResult {
        var downloaded = 0

        /** Every page of [kind], parsed; documents this version can't read are counted instead. */
        suspend fun <T : Any> download(kind: String, parse: (JSONObject) -> T?): Pair<List<T>, Int> {
            val items = mutableListOf<T>()
            var unreadable = 0
            var after: String? = null
            do {
                val page = api.getRestorePage(kind, after)
                for (o in page.items) {
                    val item = parse(o)
                    if (item != null) items += item else unreadable++
                }
                downloaded += page.items.size
                onProgress(downloaded)
                // A cursor that doesn't move would page forever.
                if (page.next != null && page.next == after) throw IOException("The server sent the same restore page twice.")
                after = page.next
            } while (after != null)
            return items to unreadable
        }

        val (foods, badFoods) = download("foods", RestoreDocuments::food)
        val (savedMeals, badSavedMeals) = download("saved-meals", RestoreDocuments::savedMeal)
        val (entries, badEntries) = download("meal-entries", RestoreDocuments::mealEntry)
        val (events, badEvents) = download("events", RestoreDocuments::event)

        // Foods before saved meals and meals, so everything they refer to is there when the lists reload.
        val (foodCounts, savedMealCounts) = catalogue.restore(foods, savedMeals)
        val (mealCounts, eventCounts) = eventLog.restore(entries, events)
        return RestoreResult(
            foods = foodCounts.copy(unreadable = badFoods),
            savedMeals = savedMealCounts.copy(unreadable = badSavedMeals),
            meals = mealCounts.copy(unreadable = badEntries),
            events = eventCounts.copy(unreadable = badEvents),
        )
    }
}

package com.this_way_up.rabbit.ui.log

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.this_way_up.rabbit.events.EventLog
import com.this_way_up.rabbit.events.MealEvent
import com.this_way_up.rabbit.food.BarcodeResult
import com.this_way_up.rabbit.food.Food
import com.this_way_up.rabbit.food.FoodCatalogue
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.data.remote.ReferenceFoodMatch
import com.this_way_up.rabbit.food.ReferenceFoods
import com.this_way_up.rabbit.food.ReferencePreview
import com.this_way_up.rabbit.food.ReferenceSearch
import com.this_way_up.rabbit.food.SavedMeal
import com.this_way_up.rabbit.food.barcode
import com.this_way_up.rabbit.food.isFrom
import com.this_way_up.rabbit.settings.AppSettingsStore
import com.this_way_up.rabbit.settings.UiPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Data for meal logging, the Catalogue tab and the meal detail sheet: the food catalogue, saved meals and logged
 * meals. Saves run in this view model's scope, so closing a screen straight after tapping Save doesn't cut it short.
 */
class MealLogViewModel(application: Application) : AndroidViewModel(application) {
    private val catalogue = FoodCatalogue.getInstance(application)
    private val eventLog = EventLog.getInstance(application)

    val foods: StateFlow<List<Food>> = catalogue.foods
    val savedMeals: StateFlow<List<SavedMeal>> = catalogue.savedMeals

    /**
     * Every food by ID, deleted ones included, so saved meals still resolve; refreshed whenever the catalogue
     * changes. (Logged meals never need it: they carry their own copies.)
     */
    val foodsById: StateFlow<Map<String, Food>> = foods
        .map { catalogue.foodsById() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Food IDs from logged meals, most recently eaten first, for ordering the catalogue. */
    val recentFoodIds: StateFlow<List<String>> = eventLog.events
        .map { events ->
            events.filterIsInstance<MealEvent>().sortedByDescending { it.time }
                .flatMap { e -> e.entry.items.mapNotNull { it.foodId } }.distinct()
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val reference = ReferenceFoods(AppSettingsStore.getInstance(application).settings)
    private val referenceQuery = MutableStateFlow("")

    /**
     * The Australian Food Database search under the Ingredients list (on the Rabbit server), for what's typed there:
     * waits until typing pauses, and drops a search when the text changes before it answers.
     */
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val referenceSearch: StateFlow<ReferenceSearch> = referenceQuery
        .debounce { if (it.length < ReferenceFoods.MIN_QUERY) 0L else 300L }
        .distinctUntilChanged()
        .transformLatest { q ->
            if (q.length < ReferenceFoods.MIN_QUERY || !reference.configured) {
                emit(ReferenceSearch.Idle)
                return@transformLatest
            }
            emit(ReferenceSearch.Searching(q))
            emit(
                try {
                    ReferenceSearch.Found(q, reference.search(q))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ReferenceSearch.Failed(q, ReferenceFoods.problem(e))
                })
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReferenceSearch.Idle)

    /**
     * Packaged foods from Open Food Facts for the same text, searched separately so they never hold up the database's
     * results: from [ReferenceFoods.MIN_PACKAGED_QUERY] characters, and only after a longer pause in typing, since each
     * new search goes out to Open Food Facts (the server caches them).
     */
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val packagedSearch: StateFlow<ReferenceSearch> = referenceQuery
        .debounce { if (it.length < ReferenceFoods.MIN_PACKAGED_QUERY) 0L else 700L }
        .distinctUntilChanged()
        .transformLatest { q ->
            if (q.length < ReferenceFoods.MIN_PACKAGED_QUERY || !reference.configured) {
                emit(ReferenceSearch.Idle)
                return@transformLatest
            }
            emit(ReferenceSearch.Searching(q))
            emit(
                try {
                    ReferenceSearch.Found(q, reference.searchPackaged(q))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ReferenceSearch.Failed(q, ReferenceFoods.problem(e))
                })
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReferenceSearch.Idle)

    init {
        viewModelScope.launch {
            catalogue.ensureLoaded()
            eventLog.ensureLoaded()
        }
    }

    // These sessions survive leaving the composer and returning to it, as long as
    // the ViewModel is alive. They are never written to Room or uploaded.
    private val draftSessions = mutableMapOf<String, MealDraftSession>()

    internal fun draftSession(key: String, existing: MealEntry?, initialName: String): MealDraftSession =
        draftSessions.getOrPut(key) { MealDraftSession(existing, initialName) }

    internal fun discardDraft(key: String) {
        draftSessions.remove(key)
    }

    /** Report persistence outcome before closing the editor. A failed save retains the draft. */
    internal fun saveDraftMeal(entry: MealEntry, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = try {
                eventLog.saveMeal(entry)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            onResult(success)
        }
    }

    fun meal(id: String): MealEntry? = eventLog.meal(id)

    /** Logs [entry] (or saves an edit to it). [usedSavedMeal] marks the saved meal it came from as just used. */
    fun saveMeal(entry: MealEntry, usedSavedMeal: String? = null) {
        viewModelScope.launch {
            eventLog.saveMeal(entry)
            usedSavedMeal?.let { catalogue.markUsed(it) }
        }
    }

    fun deleteMeal(id: String) {
        viewModelScope.launch { eventLog.deleteMeal(id) }
    }

    /** Saves a new or edited food, then hands it to [then] (e.g. to add it to the meal being built). */
    fun saveFood(food: Food, then: (Food) -> Unit = {}) {
        viewModelScope.launch { then(catalogue.saveFood(food)) }
    }

    /** Searches the Australian Food Database for [query] (see [referenceSearch]). */
    fun searchReference(query: String) {
        referenceQuery.value = query.trim()
    }

    /** A reference food's full nutrition and servings, as a Food that isn't saved yet. Throws when it can't be fetched. */
    suspend fun previewReference(match: ReferenceFoodMatch): ReferencePreview = reference.preview(match)

    private val uiPrefs = UiPreferences.getInstance(application)

    /**
     * Whether a food scanned into a meal (from Open Food Facts or a label) is also saved to Ingredients. Off, it's a
     * one-off copy in that meal. Remembered between meals.
     */
    var saveScannedFoods by mutableStateOf(uiPrefs.flag(UiPreferences.SAVE_SCANNED_FOODS, false))
        private set

    fun updateSaveScannedFoods(save: Boolean) {
        saveScannedFoods = save
        uiPrefs.put(UiPreferences.SAVE_SCANNED_FOODS, save)
    }

    /** Whether barcodes can be looked up (a Rabbit server is set up). */
    val barcodeLookupAvailable: Boolean get() = reference.configured

    /** The ingredient already saved with barcode [code] (normalised), if any: scanning it again opens that one. */
    fun foodWithBarcode(code: String): Food? = foods.value.firstOrNull { it.barcode == code }

    /** [code] looked up in Open Food Facts, through the Rabbit server. Throws when it can't be asked. */
    suspend fun lookupBarcode(code: String): BarcodeResult = reference.lookupBarcode(code)

    /** The catalogue food already added from [match], if any. */
    fun addedFrom(match: ReferenceFoodMatch): Food? = foods.value.firstOrNull { it.isFrom(match) }

    /**
     * Adds a reference food to the catalogue (an ordinary Food from then on, uploaded like any other) and hands it to
     * [then]; if it was already added, hands over that one instead of a duplicate.
     */
    fun addReference(preview: ReferencePreview, then: (Food) -> Unit) {
        addedFrom(preview.match)?.let(then) ?: saveFood(preview.food, then)
    }

    fun deleteFood(id: String) {
        viewModelScope.launch { catalogue.deleteFood(id) }
    }

    /** Pins (or unpins) a food to the top of its lists. */
    fun setPinned(food: Food, pinned: Boolean) {
        viewModelScope.launch { catalogue.setPinned(food, pinned) }
    }

    /** Pins (or unpins) a saved meal to the top of its lists. */
    fun setPinned(meal: SavedMeal, pinned: Boolean) {
        viewModelScope.launch { catalogue.saveSavedMeal(meal.copy(pinned = pinned)) }
    }

    /** Saves a new or edited saved meal (a definition: nothing is logged). */
    fun saveSavedMeal(meal: SavedMeal, then: (SavedMeal) -> Unit = {}) {
        viewModelScope.launch { then(catalogue.saveSavedMeal(meal)) }
    }

    fun deleteSavedMeal(id: String) {
        viewModelScope.launch { catalogue.deleteSavedMeal(id) }
    }
}

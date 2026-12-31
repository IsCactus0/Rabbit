package com.this_way_up.rabbit.events

import com.this_way_up.rabbit.food.*
import com.this_way_up.rabbit.notifications.CheckIns
import com.this_way_up.rabbit.data.remote.ServerUploadScheduler
import android.content.Context
import androidx.room.withTransaction
import com.this_way_up.rabbit.health.local.RabbitDatabase
import com.this_way_up.rabbit.health.write.ManualHealthLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * Events logged from the Log Event sheet, stored in Room (one table per type, see StoredEvents.kt). Saving an event
 * also queues it for the server in the same transaction, like Health Connect records. One instance per process;
 * screens observe [events].
 *
 * Older versions kept events in filesDir/events.json. The first load imports that file once and renames it to
 * events.json.imported, which is kept as a backup.
 */
class EventLog private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val database = RabbitDatabase.getInstance(context)
    private val dao = database.events()
    private val foodDao = database.foods()
    private val legacyFile = File(context.applicationContext.filesDir, "events.json")
    private val state = MutableStateFlow<List<LoggedEvent>>(emptyList())
    /** Newest first. Empty until [ensureLoaded] has run. */
    val events: StateFlow<List<LoggedEvent>> = state.asStateFlow()
    private val mutex = Mutex()
    private var loaded = false

    suspend fun ensureLoaded() = mutex.withLock {
        if (loaded) return@withLock
        withContext(Dispatchers.IO) {
            importLegacyFile()
            state.value = (dao.all() + meals()).sortedByDescending { it.time }
        }
        loaded = true
    }

    /** Saves a Log Event entry. Water and activity go to Health Connect instead (see ManualHealthLog). */
    suspend fun add(draft: EventDraft, time: Instant) {
        val health = ManualHealthLog.getInstance(appContext)
        if (health.handles(draft.type)) return health.add(draft, time)
        ensureLoaded()
        val event = draft.toEvent(UUID.randomUUID().toString(), time) ?: return
        mutex.withLock {
            withContext(Dispatchers.IO) { save(listOf(event)) }
            state.value = (state.value + event).sortedByDescending { it.time }
            ServerUploadScheduler.uploadSoon(appContext)
            CheckIns.onLogged(appContext, event.type, event.time)
        }
    }

    /**
     * Saves a meal entry from the meal composer: a new one, or an edit of an existing one (same ID), which bumps
     * its revision. The entry is the snapshot; nothing here reads back from foods. Queued for the server with it.
     */
    suspend fun saveMeal(entry: MealEntry) {
        ensureLoaded()
        mutex.withLock {
            val existing = withContext(Dispatchers.IO) { foodDao.mealEntry(entry.id)?.entry() }
            val now = Instant.now()
            val saved = if (existing == null) entry.copy(createdAt = now, updatedAt = now, revision = 1)
                else entry.copy(createdAt = existing.createdAt, updatedAt = now, revision = existing.revision + 1, deletedAt = null)
            withContext(Dispatchers.IO) { storeMeal(saved) }
            state.value = (state.value.filterNot { it.id == saved.id } + MealEvent(saved)).sortedByDescending { it.time }
            ServerUploadScheduler.uploadSoon(appContext)
            if (existing == null) CheckIns.onLogged(appContext, EventType.MEAL, saved.time)
        }
    }

    /** Deletes a meal entry. It's kept, marked deleted, so the deletion reaches the server. */
    suspend fun deleteMeal(id: String) {
        ensureLoaded()
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val existing = foodDao.mealEntry(id)?.entry() ?: return@withContext
                val now = Instant.now()
                storeMeal(existing.copy(deletedAt = now, updatedAt = now, revision = existing.revision + 1))
            }
            state.value = state.value.filterNot { it.id == id }
            ServerUploadScheduler.uploadSoon(appContext)
        }
    }

    /** Deletes a medication dose. Like a meal, it's kept, marked deleted, so the deletion reaches the server. */
    suspend fun deleteMedication(id: String) {
        ensureLoaded()
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val existing = dao.find(id) as? MedicationEvent ?: return@withContext
                save(listOf(existing.copy(deletedAt = Instant.now())))
            }
            state.value = state.value.filterNot { it.id == id }
            ServerUploadScheduler.uploadSoon(appContext)
        }
    }

    /**
     * Applies meal entries and events from the server (Restore from Server). A meal entry replaces this phone's copy
     * only when there's none or the server's is newer; events are never edited, so only missing ones are added.
     * Nothing is queued for upload (the server already has them) and check-ins aren't touched.
     */
    suspend fun restore(entries: List<MealEntry>, events: List<LoggedEvent>): Pair<RestoreCounts, RestoreCounts> {
        ensureLoaded()
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val counts = database.withTransaction {
                    val localEntries = foodDao.allMealEntries().associate { it.id to it.version }
                    var mealCounts = RestoreCounts()
                    for (entry in entries) {
                        val local = localEntries[entry.id]
                        if (restoreApplies(local, entry.version)) foodDao.upsert(entry.stored())
                        mealCounts += restoreOutcome(local, entry.version)
                    }
                    val known = dao.all().mapTo(HashSet()) { it.id } + dao.deletedMedicationIds()
                    var eventCounts = RestoreCounts()
                    for (event in events) {
                        if (event is MealEvent) continue
                        eventCounts += if (event.id in known) RestoreOutcome.UNCHANGED
                            else {
                                dao.save(event)
                                if (event is MedicationEvent && event.deletedAt != null) RestoreOutcome.QUIET else RestoreOutcome.ADDED
                            }
                    }
                    mealCounts to eventCounts
                }
                state.value = (dao.all() + meals()).sortedByDescending { it.time }
                counts
            }
        }
    }

    /** The meal entry with [id] (null once deleted). */
    fun meal(id: String): MealEntry? = (state.value.firstOrNull { it.id == id } as? MealEvent)?.entry

    /** The medication dose with [id] (null once deleted). */
    fun medication(id: String): MedicationEvent? = state.value.firstOrNull { it.id == id } as? MedicationEvent

    private suspend fun meals(): List<MealEvent> = foodDao.mealEntries().map { MealEvent(it.entry()) }

    private suspend fun storeMeal(entry: MealEntry) = database.withTransaction {
        foodDao.upsert(entry.stored())
        database.measurements().queueUpload(FoodSync.MEAL_ENTRY, FoodSync.SOURCE, entry.id)
    }

    /** The stored event with [id], for the uploader. */
    suspend fun find(id: String): LoggedEvent? = withContext(Dispatchers.IO) { dao.find(id) }

    private suspend fun save(events: List<LoggedEvent>) = database.withTransaction {
        for (event in events) {
            dao.save(event)
            database.measurements().queueUpload(EVENT_KIND, EVENT_SOURCE, event.id)
        }
    }

    /**
     * Moves events.json into Room, once. Old water and activity entries go to Health Connect like new ones; entries
     * the file can't describe are skipped.
     */
    private suspend fun importLegacyFile() {
        if (!legacyFile.exists()) return
        val imported = try {
            val array = JSONArray(legacyFile.readText())
            (0 until array.length()).mapNotNull { i ->
                val o = array.getJSONObject(i)
                val type = EventType.entries.firstOrNull { it.name == o.optString("type") } ?: return@mapNotNull null
                EventDraft(
                    type = type,
                    amount = if (o.has("amount")) o.getDouble("amount") else null,
                    note = if (o.has("note")) o.getString("note") else null,
                    mood = Mood.entries.firstOrNull { it.name == o.optString("mood") },
                    illness = IllnessPhase.entries.firstOrNull { it.name == o.optString("illness") },
                ).let { Triple(it, o.getString("id"), Instant.parse(o.getString("time"))) }
            }
        } catch (_: Exception) {
            null // A damaged file is left where it is rather than renamed, so nothing is lost.
        } ?: return
        save(imported.mapNotNull { (draft, id, time) -> draft.toEvent(id, time) })
        // Old meals become quick meal entries: their carbs, and the note as the name.
        for ((draft, id, time) in imported) {
            val carbs = draft.amount ?: continue
            if (draft.type != EventType.MEAL) continue
            storeMeal(MealEntry.quick(id, time, Nutrients.of(Nutrient.CARBOHYDRATE to carbs), CarbBasis.UNSPECIFIED, time,
                name = draft.note?.trim()?.ifEmpty { null }))
        }
        val health = ManualHealthLog.getInstance(appContext)
        for ((draft, _, time) in imported) if (health.handles(draft.type)) health.add(draft, time)
        legacyFile.renameTo(File(legacyFile.parentFile, legacyFile.name + ".imported"))
    }

    companion object {
        /** Upload-queue kind for logged events (Health Connect kinds are MeasurementType IDs). */
        const val EVENT_KIND = "event"
        /** Upload-queue "package" for logged events: they come from Rabbit itself. */
        const val EVENT_SOURCE = "rabbit"

        @Volatile private var instance: EventLog? = null

        fun getInstance(context: Context): EventLog =
            instance ?: synchronized(this) {
                instance ?: EventLog(context.applicationContext).also { instance = it }
            }
    }
}

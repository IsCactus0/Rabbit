package com.this_way_up.rabbit.data.remote

import org.json.JSONObject
import com.this_way_up.rabbit.food.*
import android.content.Context
import androidx.room.withTransaction
import com.this_way_up.rabbit.events.EventLog
import com.this_way_up.rabbit.events.IllnessEvent
import com.this_way_up.rabbit.events.InsulinEvent
import com.this_way_up.rabbit.events.KetoneEvent
import com.this_way_up.rabbit.events.LoggedEvent
import com.this_way_up.rabbit.events.MealEvent
import com.this_way_up.rabbit.events.MedicationEvent
import com.this_way_up.rabbit.events.MoodEvent
import com.this_way_up.rabbit.events.NoteEvent
import com.this_way_up.rabbit.health.MeasurementType
import com.this_way_up.rabbit.health.local.QueuedUpload
import com.this_way_up.rabbit.health.local.RabbitDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

/** Another upload (manual or background) is already running; it carries on with the same queue. */
class UploadInProgressException : IllegalStateException("An upload is already running.")

/** What's waiting for the server: queued health records (heart rate counted by sample) and logged events. */
data class PendingUploads(val records: Int, val heartRateSamples: Int, val events: Int) {
    /** Heart-rate samples, every other queued record (including deletions), and events. */
    val measurements: Int get() = records + heartRateSamples + events
}

/** Progress through one sync: what the server has acknowledged so far, by kind ("heart", "steps", "events"…). */
data class UploadProgress(val counts: Map<String, Int> = emptyMap()) {
    val measurements: Int get() = counts.values.sum()
    operator fun plus(other: Map<String, Int>) = UploadProgress((counts.keys + other.keys).associateWith { (counts[it] ?: 0) + (other[it] ?: 0) })
}

/**
 * Uploads everything Rabbit stores to Rabbit.Api in small batches: Room's upload queue (heart rate, steps, sleep,
 * workouts, water, distance, calories, and deletions of any of them) and the events logged in the Log Event sheet.
 *
 * - **Batches:** each batch is about [BATCH_SIZE] measurements (a heart-rate sample counts as one), sent as arrays
 *   per kind, never one request per measurement. A heart-rate record with more samples than that goes in a batch
 *   of its own.
 * - **Acknowledgement:** every response must report receiving exactly what was sent. Only then are the batch's
 *   records taken off the queue, in one transaction, and only if they haven't changed meanwhile.
 * - **Failures:** a failed or partial batch leaves its records queued. Retrying sends the same keys, which the
 *   server updates in place, so nothing is duplicated.
 * - **Changes after upload:** saving a newer version of a record re-queues it with a higher sequence number
 *   (LocalMeasurementStore), so it's uploaded again; heart-rate records replace all their samples on the server.
 *   A change made while its batch was in flight keeps the newer entry queued.
 * - **Deletions:** a record deleted at its source is queued like a change and sent to /api/deletions.
 * - **Events:** logged events are in the same queue (kind [EventLog.EVENT_KIND]), saved and queued together by
 *   EventLog, and sent to /api/events, which files each in its type's table. So they're batched, acknowledged and
 *   retried exactly like Health Connect records, and an edited event would upload again.
 */
class ServerUploader(context: Context, private val database: RabbitDatabase) {
    private val dao = database.measurements()
    private val eventLog = EventLog.getInstance(context)

    init {
        // Clears the event IDs that older versions tracked here; events go through the upload queue.
        context.applicationContext.getSharedPreferences("server_upload", Context.MODE_PRIVATE).edit().clear().apply()
    }

    suspend fun pending(): PendingUploads = withContext(Dispatchers.IO) {
        eventLog.ensureLoaded() // Imports any old events file, which queues its events.
        database.withTransaction {
            val queued = dao.queuedRecords()
            val heartRecords = dao.uploadableRecords(MeasurementType.HEART_RATE.id)
            val events = dao.queued(EventLog.EVENT_KIND)
            PendingUploads((queued - heartRecords - events).coerceAtLeast(0), dao.uploadableSamples(), events)
        }
    }

    /**
     * Uploads batches until nothing is left, reporting progress after each acknowledged batch. Throws on the first
     * failure; batches acknowledged before it stay acknowledged.
     */
    suspend fun uploadAll(api: RabbitApiClient, onProgress: (UploadProgress) -> Unit = {}): UploadProgress {
        if (!lock.tryLock()) throw UploadInProgressException()
        try {
            eventLog.ensureLoaded()
            var progress = UploadProgress()
            for (i in 0 until MAX_BATCHES_PER_SYNC) {
                val batch = nextBatch() ?: break
                progress += send(api, batch)
                acknowledge(batch.entries)
                onProgress(progress)
            }
            return progress
        } finally {
            lock.unlock()
        }
    }

    /** One batch's payloads by endpoint, and the queue entries they acknowledge. */
    private class Batch(val entries: List<QueuedUpload>) {
        val heart = mutableListOf<HeartRateRecordUpload>()
        val steps = mutableListOf<StepUpload>()
        val sleep = mutableListOf<SleepUpload>()
        val exercise = mutableListOf<ExerciseUpload>()
        val hydration = mutableListOf<ValueUpload>()
        val distance = mutableListOf<ValueUpload>()
        val calories = mutableListOf<ValueUpload>()
        val deletions = mutableListOf<DeletionUpload>()
        val events = mutableListOf<EventUpload>()
        val foods = mutableListOf<JSONObject>()
        val savedMeals = mutableListOf<JSONObject>()
        val mealEntries = mutableListOf<JSONObject>()
    }

    /**
     * The oldest queued records whose measurements fit in one batch (at least one record), read in one transaction
     * so each record's data matches the queue entry that's acknowledged for it.
     */
    private suspend fun nextBatch(): Batch? = withContext(Dispatchers.IO) {
        database.withTransaction {
            val queued = dao.pendingUploads(QUEUE_PAGE)
            if (queued.isEmpty()) return@withTransaction null
            val entries = mutableListOf<QueuedUpload>()
            val batch = Batch(entries)
            var size = 0
            for (entry in queued) {
                val (kind, pkg, id) = Triple(entry.kind, entry.packageName, entry.recordId)
                if (kind == FoodSync.FOOD || kind == FoodSync.SAVED_MEAL || kind == FoodSync.MEAL_ENTRY) {
                    // The food system: the record's whole current document, deleted or not (deletedAt says so).
                    val foodDao = database.foods()
                    val add: (Batch) -> Unit = when (kind) {
                        FoodSync.FOOD -> foodDao.food(id)?.food()?.let { f -> { b: Batch -> b.foods += FoodUploads.food(f) } }
                        FoodSync.SAVED_MEAL -> foodDao.savedMeal(id)?.savedMeal()?.let { m -> { b: Batch -> b.savedMeals += FoodUploads.savedMeal(m) } }
                        else -> foodDao.mealEntry(id)?.entry()?.let { e -> { b: Batch -> b.mealEntries += FoodUploads.mealEntry(e) } }
                    } ?: { _: Batch -> } // Gone: nothing to send; the entry is still acknowledged.
                    if (entries.isNotEmpty() && size + 1 > BATCH_SIZE) break
                    entries += entry
                    add(batch)
                    size += 1
                    continue
                }
                if (kind == EventLog.EVENT_KIND) {
                    // A logged event: its current state, from its type's table (none if it's gone).
                    val upload = database.events().find(id)?.let { toUpload(it) }
                    if (entries.isNotEmpty() && size + 1 > BATCH_SIZE) break
                    entries += entry
                    upload?.let { batch.events += it }
                    size += 1
                    continue
                }
                val record = dao.record(kind, pkg, id)
                val type = MeasurementType.fromId(kind)
                // Server-side validation would reject the whole request, so invalid values are left out here
                // (their queue entries are still acknowledged, as there's nothing valid to send).
                val add: (Batch) -> Unit
                val items: Int
                when {
                    record == null || type == null -> { add = {}; items = 0 } // Cleared or unknown: nothing to send.
                    record.deletedAt != null -> { add = { it.deletions += DeletionUpload(kind, pkg, id) }; items = 1 }
                    type == MeasurementType.HEART_RATE -> {
                        val samples = dao.samplesFor(kind, pkg, id).filter { it.bpm > 0 }
                            .map { Instant.ofEpochSecond(it.seconds, it.nanos.toLong()) to it.bpm }
                        add = { it.heart += HeartRateRecordUpload(pkg, id, samples) }
                        items = samples.size.coerceAtLeast(1)
                    }
                    type == MeasurementType.STEPS -> {
                        val ok = record.end() > record.start() && (record.stepCount ?: 0) >= 0
                        add = { if (ok) it.steps += StepUpload(pkg, id, record.start(), record.end(), record.stepCount ?: 0) }
                        items = 1
                    }
                    type == MeasurementType.SLEEP -> {
                        val details = dao.sleepSessionFor(kind, pkg, id)
                        val stages = dao.sleepStagesFor(kind, pkg, id).map {
                            Triple(Instant.ofEpochSecond(it.startSeconds, it.startNanos.toLong()),
                                Instant.ofEpochSecond(it.endSeconds, it.endNanos.toLong()), it.stage)
                        }.filter { it.second >= it.first }
                        val ok = record.end() > record.start()
                        add = { if (ok) it.sleep += SleepUpload(pkg, id, record.start(), record.end(), details?.title, details?.notes, stages) }
                        items = 1
                    }
                    type == MeasurementType.EXERCISE -> {
                        val details = dao.exerciseSessionFor(kind, pkg, id)
                        val ok = record.end() > record.start()
                        add = {
                            if (ok) it.exercise += ExerciseUpload(pkg, id, record.start(), record.end(),
                                details?.exerciseType ?: 0, details?.title, details?.notes, record.recordingMethod)
                        }
                        items = 1
                    }
                    else -> {
                        val value = when (type) {
                            MeasurementType.HYDRATION -> record.volumeMilliliters
                            MeasurementType.DISTANCE -> record.distanceMeters
                            else -> record.energyKilocalories
                        }
                        // Water may be an instant (end == start); distance and calories need an interval.
                        val ok = value != null && value >= 0 && value.isFinite() &&
                            (if (type == MeasurementType.HYDRATION) record.end() >= record.start() else record.end() > record.start())
                        val upload = ValueUpload(pkg, id, record.start(), record.end(), value ?: 0.0, record.recordingMethod)
                        add = {
                            if (ok) when (type) {
                                MeasurementType.HYDRATION -> it.hydration += upload
                                MeasurementType.DISTANCE -> it.distance += upload
                                else -> it.calories += upload
                            }
                        }
                        items = 1
                    }
                }
                if (entries.isNotEmpty() && size + items > BATCH_SIZE) break
                entries += entry
                add(batch)
                size += items
            }
            batch
        }
    }

    /** Sends each kind's array and checks every response; returns what was acknowledged, by kind. */
    private suspend fun send(api: RabbitApiClient, batch: Batch): Map<String, Int> {
        suspend fun <T> check(items: List<T>, what: String, upload: suspend (List<T>) -> Int) {
            for (chunk in items.chunked(RabbitApiClient.MAX_BATCH)) {
                val received = upload(chunk)
                if (received != chunk.size) throw IOException("The server acknowledged $received of ${chunk.size} $what.")
            }
        }
        check(batch.heart, "heart-rate records") { api.uploadHeartRateRecords(it) }
        check(batch.steps, "step records") { api.uploadSteps(it) }
        check(batch.sleep, "sleep sessions") { api.uploadSleep(it) }
        check(batch.exercise, "workouts") { api.uploadExercise(it) }
        check(batch.hydration, "drinks") { api.uploadHydration(it) }
        check(batch.distance, "distance records") { api.uploadDistance(it) }
        check(batch.calories, "calories records") { api.uploadCalories(it) }
        check(batch.events, "events") { api.uploadEvents(it) }
        // Foods before the saved meals and meal entries that mention them.
        check(batch.foods, "foods") { api.uploadDocuments("/api/foods", it) }
        check(batch.savedMeals, "saved meals") { api.uploadDocuments("/api/saved-meals", it) }
        check(batch.mealEntries, "meal entries") { api.uploadDocuments("/api/meal-entries", it) }
        // Deletions last, after any changes in the same batch.
        check(batch.deletions, "deletions") { api.uploadDeletions(it) }
        return mapOf(
            MeasurementType.HEART_RATE.id to batch.heart.sumOf { it.samples.size },
            MeasurementType.STEPS.id to batch.steps.size,
            MeasurementType.SLEEP.id to batch.sleep.size,
            MeasurementType.EXERCISE.id to batch.exercise.size,
            MeasurementType.HYDRATION.id to batch.hydration.size,
            MeasurementType.DISTANCE.id to batch.distance.size,
            MeasurementType.CALORIES.id to batch.calories.size,
            "deletions" to batch.deletions.size,
            "events" to batch.events.size,
            "foods" to batch.foods.size,
            "saved meals" to batch.savedMeals.size,
            "meals" to batch.mealEntries.size,
        ).filterValues { it > 0 }
    }

    /** Takes the batch off the queue; an entry re-queued since it was read (a newer version) stays. */
    private suspend fun acknowledge(entries: List<QueuedUpload>) = withContext(Dispatchers.IO) {
        database.withTransaction {
            for (e in entries) dao.acknowledgeUpload(e.kind, e.packageName, e.recordId, e.seq)
        }
    }

    /** What /api/events expects: the type's value in [EventUpload.amount], or its mood, phase or text. */
    private fun toUpload(event: LoggedEvent): EventUpload? = with(event) {
        val name = type.name
        when (this) {
            // Meals go to /api/meal-entries with their nutrition snapshot, never through /api/events.
            is MealEvent -> null
            is InsulinEvent -> EventUpload(id, name, time, units, note, null, null)
            is MedicationEvent -> EventUpload(id, name, time, dose.amount, note, null, null, dose, deletedAt)
            is KetoneEvent -> EventUpload(id, name, time, mmolPerLiter, note, null, null)
            is MoodEvent -> EventUpload(id, name, time, null, note, mood.name, null)
            is IllnessEvent -> EventUpload(id, name, time, null, note, null, phase.name)
            is NoteEvent -> EventUpload(id, name, time, null, text, null, null)
        }
    }

    companion object {
        /** Measurements per batch. */
        const val BATCH_SIZE = 100
        /** Queue entries read when making a batch: enough to fill one even if every record holds one measurement. */
        private const val QUEUE_PAGE = BATCH_SIZE
        /** A safety stop for one press of Sync to Server (about 50,000 measurements); pressing again continues. */
        private const val MAX_BATCHES_PER_SYNC = 500
        /** One upload at a time, so two runs can't acknowledge each other's entries. */
        private val lock = Mutex()
    }
}

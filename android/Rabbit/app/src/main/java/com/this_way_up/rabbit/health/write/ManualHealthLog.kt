package com.this_way_up.rabbit.health.write

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.data.remote.ServerUploadScheduler
import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HydrationRecord
import com.this_way_up.rabbit.events.EventDraft
import com.this_way_up.rabbit.events.EventType
import com.this_way_up.rabbit.health.HealthAvailability
import com.this_way_up.rabbit.health.HealthRepository
import com.this_way_up.rabbit.health.MeasurementType
import com.this_way_up.rabbit.health.local.RabbitDatabase
import com.this_way_up.rabbit.health.sync.HealthSynchronizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * A drink or activity logged in Rabbit, waiting to be saved to Health Connect. [id] is also the Health Connect
 * clientRecordId, so a retried write updates the same record. [kind] is a MeasurementType ID (hydration or
 * exercise). Rows are removed once Health Connect has the record; sync then brings it back into health_records.
 */
@Entity(tableName = "health_writes")
data class PendingHealthWrite(
    @PrimaryKey val id: String,
    val kind: String,
    val startMillis: Long,
    val endMillis: Long,
    /** Drinks only. */
    val volumeMilliliters: Double? = null,
    /** Activity only. */
    val title: String? = null,
    val notes: String? = null,
    /** Activity only: Health Connect's EXERCISE_TYPE_* (null for entries from before it was chosen: other workout). */
    val exerciseType: Int? = null,
) {
    val start: Instant get() = Instant.ofEpochMilli(startMillis)
    val end: Instant get() = Instant.ofEpochMilli(endMillis)
}

@Dao
interface HealthWriteDao {
    @Query("SELECT * FROM health_writes ORDER BY endMillis") suspend fun all(): List<PendingHealthWrite>
    @Query("SELECT * FROM health_writes ORDER BY endMillis") fun observe(): Flow<List<PendingHealthWrite>>
    @Upsert suspend fun upsert(write: PendingHealthWrite)
    @Query("DELETE FROM health_writes WHERE id = :id") suspend fun delete(id: String)
}

/**
 * Drinks and activity from the Log Event sheet. They're Health Connect data like the watch's and the bottle's, so
 * Rabbit writes them there (marked as manual entries from Rabbit) instead of keeping a separate log: they come back
 * through sync into the same health_records rows and server tables as everything else.
 *
 * Each entry is first saved to the [PendingHealthWrite] outbox, so nothing is lost while write permission is
 * missing or Health Connect is unavailable; [flush] writes what it can and then syncs.
 */
class ManualHealthLog private constructor(context: Context) {
    private val app = context.applicationContext
    private val database = RabbitDatabase.getInstance(app)
    private val dao = database.healthWrites()
    private val repository = HealthRepository(app)
    private val mutex = Mutex()

    /** Entries not yet in Health Connect, oldest first. */
    val pending: Flow<List<PendingHealthWrite>> = dao.observe()

    /** True for the sheet types that go to Health Connect rather than the event log. */
    fun handles(type: EventType) = type == EventType.WATER || type == EventType.ACTIVITY

    /** Saves a drink (amount in mL) or activity (amount in minutes, ending at [time]), then tries to write it. */
    suspend fun add(draft: EventDraft, time: Instant) {
        val amount = draft.amount?.takeIf { it > 0 && it.isFinite() } ?: return
        val note = draft.note?.trim()?.takeIf { it.isNotEmpty() }
        val id = UUID.randomUUID().toString()
        val write = when (draft.type) {
            // Health Connect drinks are intervals; a logged drink is the minute before it was logged.
            EventType.WATER -> PendingHealthWrite(id, MeasurementType.HYDRATION.id,
                time.minus(DRINK_SPAN).toEpochMilli(), time.toEpochMilli(), volumeMilliliters = amount, notes = note)
            EventType.ACTIVITY -> {
                val type = draft.exerciseType ?: ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
                PendingHealthWrite(id, MeasurementType.EXERCISE.id,
                    time.minusSeconds((amount * 60).toLong()).toEpochMilli(), time.toEpochMilli(),
                    // Named types get their own name ("Swimming"); only "other" needs a title.
                    title = if (type == ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT) app.getString(R.string.health_connect_activity_title) else null,
                    notes = note, exerciseType = type)
            }
            else -> return
        }
        dao.upsert(write)
        flush()
    }

    /** Whether writing any waiting entry needs a permission that hasn't been granted. */
    suspend fun needsPermission(): Boolean =
        dao.all().isNotEmpty() && !granted().containsAll(repository.writePermissions)

    /**
     * Writes every waiting entry whose permission is granted, removing each once Health Connect has it, then syncs
     * so the new records show up. Entries that fail stay waiting for the next try. Returns how many were written.
     */
    suspend fun flush(): Int = mutex.withLock {
        val waiting = dao.all()
        if (waiting.isEmpty() || repository.availability != HealthAvailability.AVAILABLE) return@withLock 0
        val granted = try { granted() } catch (e: CancellationException) { throw e } catch (_: Exception) { return@withLock 0 }
        var written = 0
        for (w in waiting) {
            try {
                when (w.kind) {
                    MeasurementType.HYDRATION.id -> if (HYDRATION_WRITE in granted) {
                        repository.writeHydration(w.id, w.start, w.end, w.volumeMilliliters ?: continue)
                    } else continue
                    MeasurementType.EXERCISE.id -> if (EXERCISE_WRITE in granted) {
                        repository.writeExercise(w.id, w.start, w.end, w.title, w.notes,
                            w.exerciseType ?: ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT)
                    } else continue
                    else -> { dao.delete(w.id); continue } // Not something this version can write.
                }
                dao.delete(w.id)
                written++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Left waiting; the next flush retries with the same clientRecordId, so no duplicate.
            }
        }
        if (written > 0) {
            try {
                HealthSynchronizer(database, repository).sync()
                ServerUploadScheduler.uploadSoon(app)
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { } // The next sync picks them up.
        }
        written
    }

    private suspend fun granted(): Set<String> = repository.grantedPermissions()

    companion object {
        private val DRINK_SPAN: Duration = Duration.ofMinutes(1)
        private val HYDRATION_WRITE = HealthPermission.getWritePermission(HydrationRecord::class)
        private val EXERCISE_WRITE = HealthPermission.getWritePermission(ExerciseSessionRecord::class)

        @Volatile private var instance: ManualHealthLog? = null

        fun getInstance(context: Context): ManualHealthLog =
            instance ?: synchronized(this) {
                instance ?: ManualHealthLog(context.applicationContext).also { instance = it }
            }
    }
}

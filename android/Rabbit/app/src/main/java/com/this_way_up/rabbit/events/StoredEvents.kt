package com.this_way_up.rabbit.events

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import java.time.Instant

/*
 * Log Event entries in Room, one table per type, matching Rabbit.Api's tables. [id] is the event's own ID (also its
 * server ID) and [timeMillis] when it happened. A type can gain columns later without touching the others.
 * Water and activity aren't here: they're written to Health Connect (see ManualHealthLog). Meals aren't either:
 * they're meal entries with their nutrition snapshot (food/FoodStorage.kt).
 */


@Entity(tableName = "event_insulin", indices = [Index("timeMillis")])
data class StoredInsulin(@PrimaryKey val id: String, val timeMillis: Long, val units: Double, val note: String?)



/**
 * [amount] of [unit] (a [DoseUnit] code) of [name] at [strength]. A deleted dose keeps its row, with [deletedAt], so the
 * deletion uploads and a restore can't bring it back.
 */
@Entity(tableName = "event_medication", indices = [Index("timeMillis")])
data class StoredMedication(
    @PrimaryKey val id: String,
    val timeMillis: Long,
    val name: String,
    val strength: String?,
    val amount: Double,
    val unit: String,
    val note: String?,
    val deletedAt: Long?,
)

@Entity(tableName = "event_ketones", indices = [Index("timeMillis")])
data class StoredKetones(@PrimaryKey val id: String, val timeMillis: Long, val mmolPerLiter: Double, val note: String?)

/** [mood] is a [Mood] name. */
@Entity(tableName = "event_moods", indices = [Index("timeMillis")])
data class StoredMood(@PrimaryKey val id: String, val timeMillis: Long, val mood: String, val note: String?)

/** [phase] is an [IllnessPhase] name. */
@Entity(tableName = "event_illness", indices = [Index("timeMillis")])
data class StoredIllness(@PrimaryKey val id: String, val timeMillis: Long, val phase: String, val note: String?)

@Entity(tableName = "event_notes", indices = [Index("timeMillis")])
data class StoredNote(@PrimaryKey val id: String, val timeMillis: Long, val text: String)

/** An abstract class rather than an interface, so the helpers below are plain methods Room leaves alone. */
@Dao
abstract class EventDao {
    @Query("SELECT * FROM event_insulin") abstract suspend fun insulin(): List<StoredInsulin>
    @Query("SELECT * FROM event_medication WHERE deletedAt IS NULL") abstract suspend fun medication(): List<StoredMedication>
    @Query("SELECT id FROM event_medication WHERE deletedAt IS NOT NULL") abstract suspend fun deletedMedicationIds(): List<String>
    @Query("SELECT * FROM event_ketones") abstract suspend fun ketones(): List<StoredKetones>
    @Query("SELECT * FROM event_moods") abstract suspend fun moods(): List<StoredMood>
    @Query("SELECT * FROM event_illness") abstract suspend fun illness(): List<StoredIllness>
    @Query("SELECT * FROM event_notes") abstract suspend fun notes(): List<StoredNote>

    @Query("SELECT * FROM event_insulin WHERE id = :id") abstract suspend fun insulinById(id: String): StoredInsulin?
    @Query("SELECT * FROM event_medication WHERE id = :id") abstract suspend fun medicationById(id: String): StoredMedication?
    @Query("SELECT * FROM event_ketones WHERE id = :id") abstract suspend fun ketonesById(id: String): StoredKetones?
    @Query("SELECT * FROM event_moods WHERE id = :id") abstract suspend fun moodById(id: String): StoredMood?
    @Query("SELECT * FROM event_illness WHERE id = :id") abstract suspend fun illnessById(id: String): StoredIllness?
    @Query("SELECT * FROM event_notes WHERE id = :id") abstract suspend fun noteById(id: String): StoredNote?

    @Upsert abstract suspend fun upsert(row: StoredInsulin)
    @Upsert abstract suspend fun upsert(row: StoredMedication)
    @Upsert abstract suspend fun upsert(row: StoredKetones)
    @Upsert abstract suspend fun upsert(row: StoredMood)
    @Upsert abstract suspend fun upsert(row: StoredIllness)
    @Upsert abstract suspend fun upsert(row: StoredNote)

    /** Every event, any type (newest first is up to the caller), without deleted ones. */
    suspend fun all(): List<LoggedEvent> =
        insulin().map { it.event() } + medication().map { it.event() } + ketones().map { it.event() } + moods().mapNotNull { it.event() } +
            illness().mapNotNull { it.event() } + notes().map { it.event() }

    /** The event with [id] in whichever table holds it, deleted or not. */
    suspend fun find(id: String): LoggedEvent? =
        insulinById(id)?.event() ?: medicationById(id)?.event() ?: ketonesById(id)?.event()
            ?: moodById(id)?.event() ?: illnessById(id)?.event() ?: noteById(id)?.event()

    /** Saves [event] in its type's table. */
    suspend fun save(event: LoggedEvent) {
        val t = event.time.toEpochMilli()
        when (event) {
            // Meals have their own table and snapshot (food/), saved by EventLog.saveMeal.
            is MealEvent -> throw IllegalArgumentException("Meals are saved with EventLog.saveMeal")
            is InsulinEvent -> upsert(StoredInsulin(event.id, t, event.units, event.note))
            is MedicationEvent -> upsert(StoredMedication(event.id, t, event.dose.name, event.dose.strength, event.dose.amount,
                event.dose.unit.code, event.note, event.deletedAt?.toEpochMilli()))
            is KetoneEvent -> upsert(StoredKetones(event.id, t, event.mmolPerLiter, event.note))
            is MoodEvent -> upsert(StoredMood(event.id, t, event.mood.name, event.note))
            is IllnessEvent -> upsert(StoredIllness(event.id, t, event.phase.name, event.note))
            is NoteEvent -> upsert(StoredNote(event.id, t, event.text))
        }
    }
}

private fun time(millis: Long): Instant = Instant.ofEpochMilli(millis)
private fun StoredInsulin.event() = InsulinEvent(id, time(timeMillis), units, note)
private fun StoredMedication.event() =
    MedicationEvent(id, time(timeMillis), MedicationDose(name, strength, amount, DoseUnit.fromCode(unit)), note, deletedAt?.let(::time))
private fun StoredKetones.event() = KetoneEvent(id, time(timeMillis), mmolPerLiter, note)
/** Null for a mood name this version doesn't know. */
private fun StoredMood.event() = Mood.entries.firstOrNull { it.name == mood }?.let { MoodEvent(id, time(timeMillis), it, note) }
private fun StoredIllness.event() =
    IllnessPhase.entries.firstOrNull { it.name == phase }?.let { IllnessEvent(id, time(timeMillis), it, note) }
private fun StoredNote.event() = NoteEvent(id, time(timeMillis), text)

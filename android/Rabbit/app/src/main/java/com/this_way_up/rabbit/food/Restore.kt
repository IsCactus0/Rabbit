package com.this_way_up.rabbit.food

import com.this_way_up.rabbit.events.DoseUnit
import com.this_way_up.rabbit.events.IllnessEvent
import com.this_way_up.rabbit.events.IllnessPhase
import com.this_way_up.rabbit.events.InsulinEvent
import com.this_way_up.rabbit.events.KetoneEvent
import com.this_way_up.rabbit.events.LoggedEvent
import com.this_way_up.rabbit.events.MedicationDose
import com.this_way_up.rabbit.events.MedicationEvent
import com.this_way_up.rabbit.events.Mood
import com.this_way_up.rabbit.events.MoodEvent
import com.this_way_up.rabbit.events.NoteEvent
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime

/*
 * Restoring from the server (Settings → Rabbit Server → Restore from Server). The server sends records back in the
 * shape the app uploads them (FoodUploads), deletions included, and each is applied by the upload rule: the newer
 * updatedAt wins, so nothing newer on the phone is overwritten. Restored records aren't queued for upload, since the
 * server already has them.
 */

/** A record's version, for comparing the phone's copy with the server's. */
data class RecordVersion(val updatedAt: Instant, val deleted: Boolean)

/** What restoring one record did. */
enum class RestoreOutcome {
    /** New on this phone. */
    ADDED,
    /** The server's copy was newer. */
    UPDATED,
    /** Deleted on the server since this phone's copy. */
    REMOVED,
    /** This phone's copy is as new or newer, so it stays. */
    UNCHANGED,
    /** Only deleted copies were involved (kept so saved meals still resolve, but not worth a mention). */
    QUIET,
}

/** Whether the server's copy replaces the phone's: when there's none here, or the server's is newer. */
fun restoreApplies(local: RecordVersion?, server: RecordVersion): Boolean = local == null || server.updatedAt > local.updatedAt

fun restoreOutcome(local: RecordVersion?, server: RecordVersion): RestoreOutcome = when {
    local == null -> if (server.deleted) RestoreOutcome.QUIET else RestoreOutcome.ADDED
    server.updatedAt <= local.updatedAt -> if (local.deleted) RestoreOutcome.QUIET else RestoreOutcome.UNCHANGED
    server.deleted -> if (local.deleted) RestoreOutcome.QUIET else RestoreOutcome.REMOVED
    else -> RestoreOutcome.UPDATED
}

/** How many records of one kind each outcome had, and how many the server sent that this version can't read. */
data class RestoreCounts(
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
    val unchanged: Int = 0,
    val unreadable: Int = 0,
) {
    operator fun plus(outcome: RestoreOutcome): RestoreCounts = when (outcome) {
        RestoreOutcome.ADDED -> copy(added = added + 1)
        RestoreOutcome.UPDATED -> copy(updated = updated + 1)
        RestoreOutcome.REMOVED -> copy(removed = removed + 1)
        RestoreOutcome.UNCHANGED -> copy(unchanged = unchanged + 1)
        RestoreOutcome.QUIET -> this
    }

    val changed: Int get() = added + updated + removed
}

val Food.version get() = RecordVersion(updatedAt, deletedAt != null)
val SavedMeal.version get() = RecordVersion(updatedAt, deletedAt != null)
val MealEntry.version get() = RecordVersion(updatedAt, deletedAt != null)

/**
 * The server's documents back into records: the reverse of [FoodUploads] (and of the uploader's events). Each returns
 * null for a document this version can't use (missing fields, a mood it doesn't know), which is counted, not fatal.
 */
object RestoreDocuments {
    fun food(o: JSONObject): Food? = read {
        val source = o.optJSONObject("source")
        Food(
            id = o.id(),
            name = o.text("name") ?: return@read null,
            brand = o.text("brand"),
            facts = FoodJson.facts(o.getJSONObject("facts")),
            servings = FoodJson.servings(o.optJSONArray("servings")),
            source = FoodSource(
                FoodSourceType.fromCode(source?.text("type")), source?.text("provider"), source?.text("externalId"), source?.text("note")),
            pinned = o.optBoolean("favourite"),
            createdAt = o.time("createdAt"),
            updatedAt = o.time("updatedAt"),
            deletedAt = o.timeOrNull("deletedAt"),
        )
    }

    fun savedMeal(o: JSONObject): SavedMeal? = read {
        SavedMeal(
            id = o.id(),
            name = o.text("name") ?: return@read null,
            notes = o.text("notes"),
            pinned = o.optBoolean("favourite"),
            yieldServings = o.getDouble("yieldServings").takeIf { it.isFinite() && it > 0 } ?: 1.0,
            items = FoodJson.savedItems(o.optJSONArray("items")),
            lastUsedAt = o.timeOrNull("lastUsedAt"),
            createdAt = o.time("createdAt"),
            updatedAt = o.time("updatedAt"),
            deletedAt = o.timeOrNull("deletedAt"),
        )
    }

    fun mealEntry(o: JSONObject): MealEntry? = read {
        MealEntry(
            id = o.id(),
            time = o.time("timestamp"),
            category = MealCategory.fromCode(o.text("category")),
            name = o.text("name"),
            notes = o.text("notes"),
            method = MealMethod.fromCode(o.text("method")),
            items = FoodJson.items(o.optJSONArray("items")),
            totals = FoodJson.totals(o.optJSONObject("totals")),
            savedMealId = o.text("savedMealId"),
            servings = if (o.isNull("servings")) null else o.getDouble("servings").takeIf { it.isFinite() },
            revision = o.optInt("revision", 1),
            createdAt = o.time("createdAt"),
            updatedAt = o.time("updatedAt"),
            deletedAt = o.timeOrNull("deletedAt"),
        )
    }

    /** A Log Event entry, as the uploader sends it (EventUpload): id, type, timestamp, amount, note, mood, illness, medication, deletedAt. */
    fun event(o: JSONObject): LoggedEvent? = read {
        val id = o.id()
        val time = o.time("timestamp")
        val note = o.text("note")
        when (o.getString("type")) {
            "INSULIN" -> InsulinEvent(id, time, o.amount() ?: return@read null, note)
            "MEDICATION" -> {
                val medication = o.getJSONObject("medication")
                val amount = o.amount()?.takeIf { it > 0 } ?: return@read null
                MedicationEvent(id, time, MedicationDose(medication.text("name") ?: return@read null, medication.text("strength"),
                    amount, DoseUnit.fromCode(medication.text("unit"))), note, o.timeOrNull("deletedAt"))
            }
            "KETONES" -> KetoneEvent(id, time, o.amount() ?: return@read null, note)
            "MOOD" -> Mood.entries.firstOrNull { it.name == o.text("mood") }?.let { MoodEvent(id, time, it, note) }
            "ILLNESS" -> IllnessPhase.entries.firstOrNull { it.name == o.text("illness") }?.let { IllnessEvent(id, time, it, note) }
            "NOTE" -> note?.let { NoteEvent(id, time, it) }
            else -> null
        }
    }

    /** Anything malformed (a missing field, a bad time) makes the document unreadable rather than failing the restore. */
    private inline fun <T> read(block: () -> T?): T? = try { block() } catch (_: Exception) { null }

    private fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }
    private fun JSONObject.id(): String = text("id") ?: throw IllegalArgumentException("no id")
    private fun JSONObject.amount(): Double? = if (isNull("amount")) null else getDouble("amount").takeIf { it.isFinite() && it >= 0 }
    /** OffsetDateTime, not Instant.parse: the server writes "+00:00", which older Androids' Instant.parse rejects. */
    private fun JSONObject.time(name: String): Instant = OffsetDateTime.parse(getString(name)).toInstant()
    private fun JSONObject.timeOrNull(name: String): Instant? = if (isNull(name)) null else time(name)
}

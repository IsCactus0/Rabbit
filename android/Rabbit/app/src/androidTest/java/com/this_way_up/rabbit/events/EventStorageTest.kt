package com.this_way_up.rabbit.events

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

/** Each event type round-trips through its own table, and IDs are found whichever table holds them. */
@RunWith(AndroidJUnit4::class)
class EventStorageTest {
    private lateinit var db: RabbitDatabase
    private val t = Instant.parse("2026-10-17T01:02:03.456Z")

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), RabbitDatabase::class.java).build()
    }

    @After fun close() = db.close()

    @Test fun everyTypeRoundTrips() = runBlocking {
        val events = listOf(
            InsulinEvent("insulin", t, 4.5, "Before lunch"),
            MedicationEvent("medication", t, MedicationDose("Example", "200 mg", 0.5, DoseUnit.TABLET), "With food"),
            KetoneEvent("ketones", t, 0.4),
            MoodEvent("mood", t, Mood.CALM, "After a walk"),
            IllnessEvent("illness", t, IllnessPhase.STARTED, "Sore throat"),
            NoteEvent("note", t, "Felt shaky"),
        )
        for (e in events) db.events().save(e)

        assertEquals(events.toSet(), db.events().all().toSet())
        for (e in events) assertEquals(e, db.events().find(e.id))
        assertNull(db.events().find("missing"))
    }

    @Test fun savingAgainUpdatesInPlace() = runBlocking {
        db.events().save(KetoneEvent("k", t, 0.4))
        db.events().save(KetoneEvent("k", t, 1.2))
        assertEquals(listOf(KetoneEvent("k", t, 1.2)), db.events().all())
    }

    @Test fun aDeletedDoseIsHiddenButStillFoundForUpload() = runBlocking {
        val dose = MedicationEvent("m", t, MedicationDose("Example", null, 1.0, DoseUnit.PUFF))
        db.events().save(dose)
        db.events().save(dose.copy(deletedAt = t.plusSeconds(60)))
        assertEquals(emptyList<LoggedEvent>(), db.events().all())
        assertEquals(t.plusSeconds(60), (db.events().find("m") as MedicationEvent).deletedAt)
        assertEquals(listOf("m"), db.events().deletedMedicationIds())
    }

    @Test fun waterAndActivityAreNotEvents() {
        // They're written to Health Connect instead (ManualHealthLog).
        assertNull(EventDraft(EventType.WATER, amount = 250.0).toEvent("w", t))
        assertNull(EventDraft(EventType.ACTIVITY, amount = 25.0).toEvent("a", t))
    }

    @Test fun draftsNeedTheirTypesValue() {
        assertNull(EventDraft(EventType.MEAL).toEvent("a", t))
        assertNull(EventDraft(EventType.NOTE, note = "  ").toEvent("b", t))
        assertEquals(MoodEvent("c", t, Mood.HAPPY), EventDraft(EventType.MOOD, mood = Mood.HAPPY, note = " ").toEvent("c", t))
    }
}

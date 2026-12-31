package com.this_way_up.rabbit.events

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.food.RestoreDocuments
import com.this_way_up.rabbit.text.plural
import com.this_way_up.rabbit.text.raw
import com.this_way_up.rabbit.text.text
import com.this_way_up.rabbit.ui.home.HomeState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/** Medication doses: what the form accepts, the list it offers, timeline rows and restoring. All doses are invented. */
class MedicationTest {
    private val t = Instant.parse("2026-12-31T05:00:00.123Z")
    private val dose = MedicationDose("Example", "200 mg", 2.0, DoseUnit.TABLET)

    @Test fun formNeedsANameAndAnAmountAboveZero() {
        assertEquals(dose, medicationDose("  Example ", "200  mg", "2", DoseUnit.TABLET))
        assertEquals(0.5, medicationDose("Example", "", "0,5", DoseUnit.TABLET)!!.amount, 0.0)
        assertNull(medicationDose("Example", " ", "1", DoseUnit.PUFF)!!.strength)
        for ((name, amount) in listOf(" " to "1", "Example" to "", "Example" to "0", "Example" to "-1", "Example" to "two"))
            assertNull(medicationDose(name, "", amount, DoseUnit.TABLET))
    }

    @Test fun draftKeepsTheDoseAndNeedsOne() {
        assertEquals(MedicationEvent("a", t, dose, "With food"),
            EventDraft(EventType.MEDICATION, note = " With food ", medication = dose).toEvent("a", t))
        assertNull(EventDraft(EventType.MEDICATION).toEvent("a", t))
    }

    @Test fun listOffersEachMedicationOnceWithItsLatestDose() {
        fun at(minutes: Long, dose: MedicationDose, deleted: Boolean = false) =
            MedicationEvent("$minutes", t.plusSeconds(minutes * 60), dose, deletedAt = t.takeIf { deleted })
        val stronger = dose.copy(strength = "400 mg")
        val latest = MedicationDose("example", "200mg", 1.0, DoseUnit.TABLET)
        val events = listOf(at(1, dose), at(2, stronger), at(3, latest), at(4, dose.copy(name = "Typo"), deleted = true), NoteEvent("n", t, "x"))
        assertEquals(listOf(latest, stronger), recentMedications(events))
        assertEquals(1, recentMedications(events, limit = 1).size)
    }

    @Test fun rowShowsTheAmountAndStrengthAndMarksTheChart() {
        val row = MedicationEvent("a", t, dose, "With food").toTimeline()
        assertEquals(TimelineKind.MEDICATION, row.kind)
        assertEquals(raw("Example"), row.title)
        assertEquals(plural(R.plurals.dose_tablets, 2, "2"), row.detail)
        assertEquals(plural(R.plurals.dose_tablets, 1, "1"), dose.copy(amount = 1.0).amountText())
        assertEquals(plural(R.plurals.dose_tablets, 2, "0.5"), dose.copy(amount = 0.5).amountText())
        assertEquals(text(R.string.timeline_medication_subtitle), MedicationEvent("b", t, dose.copy(strength = null)).toTimeline().subtitle)
        assertEquals(listOf("a"), HomeState(loggedEvents = listOf(row)).glucoseMarkers.map { it.id })
    }

    @Test fun dosesAreRestoredWithTheirDeletion() {
        fun document() = JSONObject("""{"id":"a","type":"MEDICATION","timestamp":"2026-12-31T05:00:00.123+00:00","amount":2,"note":null,
            "mood":null,"illness":null,"medication":{"name":"Example","strength":"200 mg","unit":"tablet"},"deletedAt":null}""")
        assertEquals(MedicationEvent("a", t, dose), RestoreDocuments.event(document()))
        assertEquals(t, (RestoreDocuments.event(document().put("deletedAt", "2026-12-31T05:00:00.123+00:00")) as MedicationEvent).deletedAt)
        assertNull(RestoreDocuments.event(document().put("medication", JSONObject.NULL)))
        assertNull(RestoreDocuments.event(document().put("amount", 0)))
        assertEquals(DoseUnit.OTHER, DoseUnit.fromCode("something new"))
    }

    @Test fun unitCodesAreFixed() = assertEquals(
        listOf("tablet", "capsule", "ml", "mg", "mcg", "g", "puff", "drop", "patch", "dose"), DoseUnit.entries.map { it.code })
}

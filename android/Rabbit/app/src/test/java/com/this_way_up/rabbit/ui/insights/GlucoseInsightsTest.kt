package com.this_way_up.rabbit.ui.insights

import com.this_way_up.rabbit.health.glucose.GlucoseReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class GlucoseInsightsTest {
    private val zone = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 10, 16)
    private fun at(minutes: Long, mmol: Double) =
        GlucoseReading(day.atStartOfDay(zone).toInstant().plusSeconds(minutes * 60), mmol, "test")

    @Test fun sharesAreWeightedByTimeNotCount() {
        // 45 minutes at 5.0 (three 15-minute readings), then eleven one-minute readings at 12.0 (10 minutes, plus
        // 5 for the last): 45 minutes in range against 15 above, though most readings are above.
        val readings = listOf(at(0, 5.0), at(15, 5.0), at(30, 5.0)) + (45L..55L).map { at(it, 12.0) }
        val g = glucoseInsights(readings, listOf(day), 3.9, 10.0, zone)
        assertEquals(0.75, g.inRange!!, 1e-9)
        assertEquals(0.25, g.above!!, 1e-9)
        assertEquals(0.0, g.below!!, 1e-9)
        assertEquals(14, g.readings)
        assertEquals(5.0, g.days.single().minimum!!, 0.0)
        assertEquals(12.0, g.days.single().maximum!!, 0.0)
    }

    @Test fun daysWithoutReadingsAreEmpty() {
        val g = glucoseInsights(listOf(at(60, 6.0)), listOf(day.minusDays(1), day), 3.9, 10.0, zone)
        assertNull(g.days.first().average)
        assertEquals(6.0, g.days.last().average!!, 1e-9)
        assertEquals(0.0, g.variability!!, 1e-9)
    }

    @Test fun nothingToShow() {
        val g = glucoseInsights(emptyList(), listOf(day), 3.9, 10.0, zone)
        assertNull(g.average)
        assertEquals(1, g.days.size)
    }
}

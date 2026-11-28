package com.this_way_up.rabbit.health.glucose

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class GlucoseTest {
    private val now = Instant.parse("2026-10-15T06:00:00Z")
    private fun at(minutesAgo: Long, value: Double) = GlucoseReading(now.minusSeconds(minutesAgo * 60), value, "test")

    @Test fun trendUsesRateOverTheLastFifteenMinutes() {
        assertEquals(GlucoseTrend.STEADY, glucoseTrend(listOf(at(15, 6.0), at(0, 6.3))))
        assertEquals(GlucoseTrend.RISING, glucoseTrend(listOf(at(15, 6.0), at(0, 7.2))))
        assertEquals(GlucoseTrend.RISING_FAST, glucoseTrend(listOf(at(15, 6.0), at(0, 8.0))))
        assertEquals(GlucoseTrend.FALLING, glucoseTrend(listOf(at(15, 7.2), at(0, 6.0))))
        assertEquals(GlucoseTrend.FALLING_FAST, glucoseTrend(listOf(at(15, 8.0), at(0, 6.0))))
    }

    @Test fun trendNeedsARecentEarlierReading() {
        assertNull(glucoseTrend(emptyList()))
        assertNull(glucoseTrend(listOf(at(0, 6.0))))
        assertNull(glucoseTrend(listOf(at(2, 5.0), at(0, 6.0)))) // Too close together.
        assertNull(glucoseTrend(listOf(at(45, 5.0), at(0, 6.0)))) // Too old.
    }
}

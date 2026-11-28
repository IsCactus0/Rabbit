package com.this_way_up.rabbit.health

import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.Instant

class DailySummariesTest {
    private val now = Instant.parse("2026-10-15T00:00:00Z")
    private val source = MeasurementSource("id", "watch", now, null, 0, 0, null)

    @Test fun restingEstimateIsTheTenthPercentileAndNeedsEnoughSamples() {
        val samples = (1..100L).map { HeartRateSample(now.minusSeconds(it * 60), 50 + it) } // 51..150 bpm
        assertEquals(60L, restingHeartRateEstimate(samples))
        assertNull(restingHeartRateEstimate(samples.take(19)))
    }

    @Test fun mainSleepIsTheLongestSessionEndingInThePastDay() {
        fun session(id: String, endHoursAgo: Long, hours: Long) = SleepMeasurement(source.copy(recordId = id),
            now.minus(Duration.ofHours(endHoursAgo + hours)), now.minus(Duration.ofHours(endHoursAgo)), null, null, null, null, emptyList())
        val night = session("night", endHoursAgo = 16, hours = 7)
        val nap = session("nap", endHoursAgo = 3, hours = 1)
        val oldNight = session("old", endHoursAgo = 30, hours = 9)
        assertEquals(night, mainSleep(listOf(nap, night, oldNight), now))
        assertNull(mainSleep(listOf(oldNight), now))
    }
}

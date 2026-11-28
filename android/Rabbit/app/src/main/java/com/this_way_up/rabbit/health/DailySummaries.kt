package com.this_way_up.rabbit.health

import java.time.Duration
import java.time.Instant
import kotlin.math.ceil

/**
 * Estimated resting heart rate: the 10th percentile (nearest rank) of the given samples, or null with
 * fewer than [minimumSamples]. Samsung Health does not share its own resting heart rate through
 * Health Connect, so Rabbit estimates it from stored samples, typically the past 24 hours.
 */
fun restingHeartRateEstimate(samples: List<HeartRateSample>, minimumSamples: Int = 20): Long? {
    if (samples.size < minimumSamples) return null
    val sorted = samples.map { it.beatsPerMinute }.sorted()
    val rank = ceil(sorted.size * 0.10).toInt().coerceAtLeast(1)
    return sorted[rank - 1]
}

/**
 * Last night's main sleep: the longest session that ended within the 24 hours before [now].
 * Taking the longest skips naps, and picks one session when several apps recorded the same night.
 */
fun mainSleep(sessions: List<SleepMeasurement>, now: Instant): SleepMeasurement? =
    sessions
        .filter { it.end.isAfter(now.minus(Duration.ofHours(24))) && !it.end.isAfter(now) }
        .maxByOrNull { Duration.between(it.start, it.end) }

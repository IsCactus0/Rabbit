package com.this_way_up.rabbit.health.glucose

import com.this_way_up.rabbit.health.MeasurementRange
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * A processed glucose reading in mmol/L.
 *
 * Nothing supplies readings yet. Planned sources are LibreView or Glooko exports and the Rabbit backend;
 * Samsung Health can also write BloodGlucoseRecord to Health Connect. Each becomes a [GlucoseSource].
 */
data class GlucoseReading(
    val time: Instant,
    val mmolPerLitre: Double,
    val source: String,
)

/** A model's predicted glucose at [time]. [lower] and [upper] optionally bound its uncertainty. */
data class GlucosePrediction(
    val time: Instant,
    val mmolPerLitre: Double,
    val lower: Double? = null,
    val upper: Double? = null,
)

enum class GlucoseTrend { RISING_FAST, RISING, STEADY, FALLING, FALLING_FAST }

/** Read-only access to glucose history and predictions. Rabbit never writes to or controls medical devices. */
interface GlucoseSource {
    suspend fun readings(range: MeasurementRange): List<GlucoseReading>
    suspend fun predictions(from: Instant, horizon: Duration): List<GlucosePrediction>
}

/** Used until a real source exists: the home screen then shows its empty state. */
object NoGlucoseSource : GlucoseSource {
    override suspend fun readings(range: MeasurementRange): List<GlucoseReading> = emptyList()
    override suspend fun predictions(from: Instant, horizon: Duration): List<GlucosePrediction> = emptyList()
}

/** mmol/L per minute. CGM trend arrows commonly use 1 and 2 mg/dL per minute (0.055 and 0.11 mmol/L). */
private const val TREND = 0.055
private const val FAST_TREND = 0.11

/**
 * Direction of change between the latest reading and the one nearest [lookBack] earlier
 * (at least five minutes and at most twice [lookBack] before it). Null without enough recent readings.
 */
fun glucoseTrend(readings: List<GlucoseReading>, lookBack: Duration = Duration.ofMinutes(15)): GlucoseTrend? {
    val latest = readings.maxByOrNull { it.time } ?: return null
    val target = latest.time.minus(lookBack)
    val reference = readings
        .filter { !it.time.isAfter(latest.time.minusSeconds(300)) && !it.time.isBefore(latest.time.minus(lookBack.multipliedBy(2))) }
        .minByOrNull { abs(Duration.between(it.time, target).seconds) } ?: return null
    val minutes = Duration.between(reference.time, latest.time).seconds / 60.0
    val rate = (latest.mmolPerLitre - reference.mmolPerLitre) / minutes
    return when {
        rate >= FAST_TREND -> GlucoseTrend.RISING_FAST
        rate >= TREND -> GlucoseTrend.RISING
        rate <= -FAST_TREND -> GlucoseTrend.FALLING_FAST
        rate <= -TREND -> GlucoseTrend.FALLING
        else -> GlucoseTrend.STEADY
    }
}

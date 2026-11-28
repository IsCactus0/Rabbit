package com.this_way_up.rabbit.health

import androidx.annotation.StringRes
import com.this_way_up.rabbit.R
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * Every record type Rabbit collects. [id] is the value stored in the database and sync tables:
 * never change an existing one. Adding a type here makes the compiler point at each place that must handle it.
 */
enum class MeasurementType(
    val id: String,
    @StringRes val label: Int,
    /**
     * Sync needs read access to every required type. Optional types (newer additions) sync once granted and are
     * skipped until then, so declining one doesn't stop the rest.
     */
    val required: Boolean = true,
) {
    HEART_RATE("heart", R.string.measurement_heart_rate),
    STEPS("steps", R.string.measurement_steps),
    SLEEP("sleep", R.string.measurement_sleep),
    /** Workouts recorded by the watch or a fitness app. */
    EXERCISE("exercise", R.string.measurement_exercise, required = false),
    /** Drinks, e.g. from a smart water bottle. */
    HYDRATION("hydration", R.string.measurement_hydration, required = false),
    /** Distance covered. Samsung Health writes it for workouts only (not all-day walking). */
    DISTANCE("distance", R.string.measurement_distance, required = false),
    /** Total energy burned. Samsung Health writes it for workouts only. */
    CALORIES("calories", R.string.measurement_calories, required = false);

    companion object {
        fun fromId(id: String): MeasurementType? = entries.firstOrNull { it.id == id }
    }
}

/** Absolute, half-open query interval: [start, end). */
data class MeasurementRange(val start: Instant, val end: Instant) {
    init { require(start < end) { "Start must be before end." } }
    operator fun contains(time: Instant) = time >= start && time < end
}

data class SourceDevice(
    val manufacturer: String?,
    val model: String?,
    val type: Int)

data class MeasurementSource(
    val recordId: String,
    val packageName: String,
    val lastModifiedTime: Instant,
    val clientRecordId: String?,
    val clientRecordVersion: Long,
    val recordingMethod: Int,
    val device: SourceDevice?,
) {
    /** Typed in by hand (Health Connect's RECORDING_METHOD_MANUAL_ENTRY), e.g. a drink or activity logged in Rabbit. */
    val manual: Boolean get() = recordingMethod == RECORDING_METHOD_MANUAL_ENTRY
    /** Written by Rabbit itself (from the Log Event sheet). */
    val fromRabbit: Boolean get() = packageName == RABBIT_PACKAGE

    companion object {
        const val RECORDING_METHOD_MANUAL_ENTRY = 3
        const val RABBIT_PACKAGE = "com.this_way_up.rabbit"
    }
}

data class HeartRateSample(
    val time: Instant,
    val beatsPerMinute: Long)

/** Keeps the original record and every sample, including samples outside the query boundary. */
data class HeartRateMeasurement(
    val source: MeasurementSource,
    val start: Instant,
    val end: Instant,
    val startZoneOffset: ZoneOffset?,
    val endZoneOffset: ZoneOffset?,
    val samples: List<HeartRateSample>,
)

/** Count belongs to the whole original interval; never clip or prorate it. */
data class StepMeasurement(
    val source: MeasurementSource,
    val start: Instant,
    val end: Instant,
    val startZoneOffset: ZoneOffset?,
    val endZoneOffset: ZoneOffset?,
    val count: Long,
)

/** Stage types use Health Connect's SleepSessionRecord.STAGE_TYPE_* values, stored as-is. */
object SleepStageType {
    const val UNKNOWN = 0
    const val AWAKE = 1
    const val SLEEPING = 2
    const val OUT_OF_BED = 3
    const val LIGHT = 4
    const val DEEP = 5
    const val REM = 6
    const val AWAKE_IN_BED = 7

    val asleep = setOf(SLEEPING, LIGHT, DEEP, REM)
}

data class SleepStage(
    val start: Instant,
    val end: Instant,
    val stage: Int,
)

/** A whole sleep session with every stage the source recorded, in original order. */
data class SleepMeasurement(
    val source: MeasurementSource,
    val start: Instant,
    val end: Instant,
    val startZoneOffset: ZoneOffset?,
    val endZoneOffset: ZoneOffset?,
    val title: String?,
    val notes: String?,
    val stages: List<SleepStage>,
) {
    /** Time asleep: the asleep stages when the source recorded any, otherwise the whole session. */
    val asleepDuration: Duration
        get() {
            val asleep = stages.filter { it.stage in SleepStageType.asleep }
            return if (asleep.isEmpty()) Duration.between(start, end)
            else asleep.fold(Duration.ZERO) { total, stage -> total.plus(Duration.between(stage.start, stage.end)) }
        }
}

/**
 * A workout. [exerciseType] is Health Connect's ExerciseSessionRecord.EXERCISE_TYPE_* value (see exerciseLabel).
 * Calories, distance and heart rate during it are separate Health Connect records and aren't read yet.
 */
data class ExerciseMeasurement(
    val source: MeasurementSource,
    val start: Instant,
    val end: Instant,
    val startZoneOffset: ZoneOffset?,
    val endZoneOffset: ZoneOffset?,
    val exerciseType: Int,
    val title: String?,
    val notes: String?,
    /** Distance recorded during the session by the same app, when there is any. Filled in when read back. */
    val distanceMeters: Double? = null,
    /** Energy burned during the session by the same app, when there is any. Filled in when read back. */
    val energyKilocalories: Double? = null,
) {
    val duration: Duration get() = Duration.between(start, end)
}

/** Distance covered over [start]..[end]. */
data class DistanceMeasurement(
    val source: MeasurementSource,
    val start: Instant,
    val end: Instant,
    val startZoneOffset: ZoneOffset?,
    val endZoneOffset: ZoneOffset?,
    val meters: Double,
)

/** Total energy (active plus resting) burned over [start]..[end]. */
data class CaloriesMeasurement(
    val source: MeasurementSource,
    val start: Instant,
    val end: Instant,
    val startZoneOffset: ZoneOffset?,
    val endZoneOffset: ZoneOffset?,
    val kilocalories: Double,
)

/** One drink over [start]..[end] (a smart bottle may report sips as short intervals). */
data class HydrationMeasurement(
    val source: MeasurementSource,
    val start: Instant,
    val end: Instant,
    val startZoneOffset: ZoneOffset?,
    val endZoneOffset: ZoneOffset?,
    val volumeMilliliters: Double,
)

data class MeasurementHistory(
    val range: MeasurementRange,
    val heartRates: List<HeartRateMeasurement>,
    val steps: List<StepMeasurement>,
    val extendedHistoryGranted: Boolean,
    val sleep: List<SleepMeasurement> = emptyList(),
    val exercise: List<ExerciseMeasurement> = emptyList(),
    val hydration: List<HydrationMeasurement> = emptyList(),
    val distance: List<DistanceMeasurement> = emptyList(),
    val calories: List<CaloriesMeasurement> = emptyList(),
) {
    val samplesInRange: List<HeartRateSample>
        get() = heartRates.flatMap { it.samples }.filter { it.time in range }.sortedBy { it.time }
}

package com.this_way_up.rabbit.health.local

import androidx.room.*
import com.this_way_up.rabbit.health.*
import java.time.Instant
import java.time.ZoneOffset

/**
 * Source IDs are only unique within their provider and record type.
 *
 * A record deleted at its source is kept with [deletedAt] set (when Rabbit learned of the deletion)
 * rather than removed, so the deletion can be uploaded later and the original values are preserved.
 * Normal reads exclude deleted records.
 */
@Entity(
    tableName = "health_records",
    primaryKeys = ["kind", "packageName", "recordId"],
    indices = [
        Index(value = ["startSeconds", "startNanos"]),
        Index(value = ["endSeconds", "endNanos"]),
        // Health Connect deletion changes carry only the record ID.
        Index(value = ["kind", "recordId"])])
data class StoredRecord(
    val kind: String,
    val packageName: String,
    val recordId: String,
    val lastModified: String,
    val clientRecordId: String?,
    val clientRecordVersion: Long,
    val recordingMethod: Int,
    val manufacturer: String?,
    val model: String?,
    val deviceType: Int?,
    val startSeconds: Long,
    val startNanos: Int,
    val endSeconds: Long,
    val endNanos: Int,
    val startOffsetSeconds: Int?,
    val endOffsetSeconds: Int?,
    val stepCount: Long?,
    val deletedAt: String? = null,
    /** Hydration records only: the drink's volume. */
    val volumeMilliliters: Double? = null,
    /** Distance records only. */
    val distanceMeters: Double? = null,
    /** Calories-burned records only. */
    val energyKilocalories: Double? = null,
) {
    fun source() = MeasurementSource(
        recordId,
        packageName,
        Instant.parse(lastModified),
        clientRecordId,
        clientRecordVersion,
        recordingMethod,
        deviceType?.let { SourceDevice(manufacturer, model, it) })

    fun start(): Instant = Instant.ofEpochSecond(startSeconds, startNanos.toLong())
    fun end(): Instant = Instant.ofEpochSecond(endSeconds, endNanos.toLong())
    fun heartRate(samples: List<StoredSample>) = HeartRateMeasurement(source(), start(), end(),
        startOffsetSeconds?.let(ZoneOffset::ofTotalSeconds), endOffsetSeconds?.let(ZoneOffset::ofTotalSeconds),
        samples.sortedBy { it.ordinal }.map { HeartRateSample(Instant.ofEpochSecond(it.seconds, it.nanos.toLong()), it.bpm) })
    fun steps() = StepMeasurement(source(), start(), end(), startOffsetSeconds?.let(ZoneOffset::ofTotalSeconds),
        endOffsetSeconds?.let(ZoneOffset::ofTotalSeconds), requireNotNull(stepCount))
    fun exercise(details: StoredExerciseSession?) = ExerciseMeasurement(source(), start(), end(),
        startOffsetSeconds?.let(ZoneOffset::ofTotalSeconds), endOffsetSeconds?.let(ZoneOffset::ofTotalSeconds),
        details?.exerciseType ?: 0, details?.title, details?.notes)
    fun distance() = DistanceMeasurement(source(), start(), end(), startOffsetSeconds?.let(ZoneOffset::ofTotalSeconds),
        endOffsetSeconds?.let(ZoneOffset::ofTotalSeconds), distanceMeters ?: 0.0)
    fun calories() = CaloriesMeasurement(source(), start(), end(), startOffsetSeconds?.let(ZoneOffset::ofTotalSeconds),
        endOffsetSeconds?.let(ZoneOffset::ofTotalSeconds), energyKilocalories ?: 0.0)
    fun hydration() = HydrationMeasurement(source(), start(), end(), startOffsetSeconds?.let(ZoneOffset::ofTotalSeconds),
        endOffsetSeconds?.let(ZoneOffset::ofTotalSeconds), volumeMilliliters ?: 0.0)
    fun sleep(details: StoredSleepSession?, stages: List<StoredSleepStage>) = SleepMeasurement(source(), start(), end(),
        startOffsetSeconds?.let(ZoneOffset::ofTotalSeconds), endOffsetSeconds?.let(ZoneOffset::ofTotalSeconds),
        details?.title, details?.notes,
        stages.sortedBy { it.ordinal }.map {
            SleepStage(Instant.ofEpochSecond(it.startSeconds, it.startNanos.toLong()),
                Instant.ofEpochSecond(it.endSeconds, it.endNanos.toLong()), it.stage)
        })
}

@Entity(
    tableName = "heart_rate_samples",
    primaryKeys = ["kind", "packageName", "recordId", "ordinal"],
    foreignKeys = [
        ForeignKey(
            entity = StoredRecord::class,
            parentColumns = ["kind", "packageName", "recordId"],
            childColumns = ["kind", "packageName", "recordId"],
            onDelete = ForeignKey.CASCADE)])
data class StoredSample(
    val kind: String,
    val packageName: String,
    val recordId: String,
    val ordinal: Int,
    val seconds: Long,
    val nanos: Int,
    val bpm: Long,
)

/** Sleep-session fields that other record types do not have (one row per sleep record). */
@Entity(
    tableName = "sleep_sessions",
    primaryKeys = ["kind", "packageName", "recordId"],
    foreignKeys = [
        ForeignKey(
            entity = StoredRecord::class,
            parentColumns = ["kind", "packageName", "recordId"],
            childColumns = ["kind", "packageName", "recordId"],
            onDelete = ForeignKey.CASCADE)])
data class StoredSleepSession(
    val kind: String,
    val packageName: String,
    val recordId: String,
    val title: String?,
    val notes: String?,
)

/** Exercise-session fields that other record types do not have (one row per exercise record). */
@Entity(
    tableName = "exercise_sessions",
    primaryKeys = ["kind", "packageName", "recordId"],
    foreignKeys = [
        ForeignKey(
            entity = StoredRecord::class,
            parentColumns = ["kind", "packageName", "recordId"],
            childColumns = ["kind", "packageName", "recordId"],
            onDelete = ForeignKey.CASCADE)])
data class StoredExerciseSession(
    val kind: String,
    val packageName: String,
    val recordId: String,
    /** Health Connect's ExerciseSessionRecord.EXERCISE_TYPE_* value. */
    val exerciseType: Int,
    val title: String?,
    val notes: String?,
)

/** Every stage of a sleep session, in the source's order. [stage] is a SleepStageType value. */
@Entity(
    tableName = "sleep_stages",
    primaryKeys = ["kind", "packageName", "recordId", "ordinal"],
    foreignKeys = [
        ForeignKey(
            entity = StoredRecord::class,
            parentColumns = ["kind", "packageName", "recordId"],
            childColumns = ["kind", "packageName", "recordId"],
            onDelete = ForeignKey.CASCADE)])
data class StoredSleepStage(
    val kind: String,
    val packageName: String,
    val recordId: String,
    val ordinal: Int,
    val startSeconds: Long,
    val startNanos: Int,
    val endSeconds: Long,
    val endNanos: Int,
    val stage: Int,
)

/** A completed import receipt, not a claim that the provider returned all data in the range. */
@Entity(tableName = "imports")
data class StoredImport(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val start: String,
    val end: String,
    val completedAt: String,
    val extendedHistoryGranted: Boolean,
    val heartRateRecords: Int,
    val stepRecords: Int,
    @ColumnInfo(defaultValue = "0") val sleepRecords: Int = 0,
)

/**
 * A record whose current local state (including a deletion) has not yet been uploaded.
 *
 * Each re-queue gives the record a higher [seq]. An uploader reads a batch, sends the current state of each
 * record, then acknowledges with the [seq] it read; a change made in the meantime has a newer [seq] and stays queued.
 */
@Entity(tableName = "upload_queue", primaryKeys = ["kind", "packageName", "recordId"])
data class QueuedUpload(
    val kind: String,
    val packageName: String,
    val recordId: String,
    val seq: Long,
)

internal fun storedRecord(kind: String, source: MeasurementSource, start: Instant, end: Instant,
    startOffset: ZoneOffset?, endOffset: ZoneOffset?, steps: Long? = null, volumeMilliliters: Double? = null,
    distanceMeters: Double? = null, energyKilocalories: Double? = null) = StoredRecord(
    kind, source.packageName, source.recordId, source.lastModifiedTime.toString(), source.clientRecordId,
    source.clientRecordVersion, source.recordingMethod, source.device?.manufacturer, source.device?.model,
    source.device?.type, start.epochSecond, start.nano, end.epochSecond, end.nano,
    startOffset?.totalSeconds, endOffset?.totalSeconds, steps, volumeMilliliters = volumeMilliliters,
    distanceMeters = distanceMeters, energyKilocalories = energyKilocalories,
)

internal fun HeartRateMeasurement.stored() = storedRecord(MeasurementType.HEART_RATE.id, source, start, end, startZoneOffset, endZoneOffset)
internal fun StepMeasurement.stored() = storedRecord(MeasurementType.STEPS.id, source, start, end, startZoneOffset, endZoneOffset, count)
internal fun SleepMeasurement.stored() = storedRecord(MeasurementType.SLEEP.id, source, start, end, startZoneOffset, endZoneOffset)
internal fun ExerciseMeasurement.stored() = storedRecord(MeasurementType.EXERCISE.id, source, start, end, startZoneOffset, endZoneOffset)
internal fun DistanceMeasurement.stored() = storedRecord(MeasurementType.DISTANCE.id, source, start, end, startZoneOffset, endZoneOffset,
    distanceMeters = meters)
internal fun CaloriesMeasurement.stored() = storedRecord(MeasurementType.CALORIES.id, source, start, end, startZoneOffset, endZoneOffset,
    energyKilocalories = kilocalories)
internal fun HydrationMeasurement.stored() = storedRecord(MeasurementType.HYDRATION.id, source, start, end, startZoneOffset, endZoneOffset,
    volumeMilliliters = volumeMilliliters)

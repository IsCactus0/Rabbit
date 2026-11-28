package com.this_way_up.rabbit.health

import com.this_way_up.rabbit.R
import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.units.Volume
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.reflect.KClass
import java.time.LocalDate
import java.time.Period
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.request.ChangesTokenRequest
import com.this_way_up.rabbit.health.sync.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner

enum class HealthAvailability { AVAILABLE, UPDATE_REQUIRED, UNAVAILABLE }

/**
 * Foreground access. Reads every collected type; writes only drinks and activity logged in Rabbit (see
 * ManualHealthLog). Returned models have no Health Connect dependencies.
 */
class HealthRepository(context: Context) : SyncSource {
    private val context = context.applicationContext
    val availability: HealthAvailability
        get() = when (HealthConnectClient.getSdkStatus(context)) {
            HealthConnectClient.SDK_AVAILABLE -> HealthAvailability.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthAvailability.UPDATE_REQUIRED
            else -> HealthAvailability.UNAVAILABLE
        }
    private val client get() = HealthConnectClient.getOrCreate(context)
    /** Read access for every collected type: what Rabbit asks for. */
    val readPermissions = MeasurementType.entries.map { it.readPermission }.toSet()
    /** The types sync can't run without; optional ones (exercise, water) are synced once granted. */
    val requiredPermissions = MeasurementType.entries.filter { it.required }.map { it.readPermission }.toSet()
    val historyPermission = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY
    val backgroundPermission = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
    val supportsBackground: Boolean
        get() = availability == HealthAvailability.AVAILABLE && client.features.getFeatureStatus(
            HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND
        ) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE

    override suspend fun hasHistoryAccess() = historyPermission in client.permissionController.getGrantedPermissions()
    suspend fun hasBackgroundAccess() = supportsBackground && backgroundPermission in client.permissionController.getGrantedPermissions()

    override suspend fun checkAccess(background: Boolean) {
        if (availability != HealthAvailability.AVAILABLE) throw SyncAccessException(context.getString(R.string.access_install_health_connect))
        if (!hasReadPermissions()) throw SyncAccessException(context.getString(R.string.access_grant_read,
            MeasurementType.entries.filter { it.required }.joinToString { context.getString(it.label).lowercase() }))
        if (background && !hasBackgroundAccess()) throw SyncAccessException(context.getString(R.string.access_background_needed))
        if (!background && !ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            && !hasBackgroundAccess()) throw SyncAccessException(context.getString(R.string.access_left_foreground))
    }

    override suspend fun newToken(type: MeasurementType) = client.getChangesToken(ChangesTokenRequest(setOf(type.recordClass)))

    private fun change(record: Record): MeasurementChange = when (record) {
        is HeartRateRecord -> MeasurementChange.Heart(record.toMeasurement())
        is StepsRecord -> MeasurementChange.Steps(record.toMeasurement())
        is SleepSessionRecord -> MeasurementChange.Sleep(record.toMeasurement())
        is ExerciseSessionRecord -> MeasurementChange.Exercise(record.toMeasurement())
        is HydrationRecord -> MeasurementChange.Hydration(record.toMeasurement())
        is DistanceRecord -> MeasurementChange.Distance(record.toMeasurement())
        is TotalCaloriesBurnedRecord -> MeasurementChange.Calories(record.toMeasurement())
        else -> error("Unexpected record type in change stream")
    }

    override suspend fun snapshot(type: MeasurementType, range: MeasurementRange, pageToken: String?): SnapshotPage {
        val response = client.readRecords(ReadRecordsRequest(type.recordClass,
            TimeRangeFilter.between(range.start, range.end), pageSize = 500, pageToken = pageToken))
        return SnapshotPage(response.records.map(::change), response.pageToken?.takeIf { it.isNotEmpty() })
    }

    override suspend fun changes(type: MeasurementType, token: String): ChangePage {
        val response = client.getChanges(token)
        return ChangePage(response.changes.map {
            when (it) {
                is UpsertionChange -> change(it.record)
                is DeletionChange -> MeasurementChange.Delete(it.recordId)
                else -> error("Unexpected change type")
            }
        }, response.nextChangesToken, response.hasMore, response.changesTokenExpired)
    }
    val supportsExtendedHistory: Boolean
        get() = availability == HealthAvailability.AVAILABLE && client.features.getFeatureStatus(
            HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY
        ) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE

    /** True when every required type can be read; optional types may still be missing. */
    suspend fun hasReadPermissions() = client.permissionController.getGrantedPermissions().containsAll(requiredPermissions)

    /** Optional permissions (exercise, water, distance, calories, and writing drinks and activity) not yet granted. */
    suspend fun missingOptionalPermissions(): Set<String> = requestedPermissions - client.permissionController.getGrantedPermissions()

    /** Saving drinks and activity logged in Rabbit. */
    val writePermissions = setOf(
        HealthPermission.getWritePermission(HydrationRecord::class),
        HealthPermission.getWritePermission(ExerciseSessionRecord::class))
    /** Everything Rabbit asks for together: reading every type, and writing logged drinks and activity. */
    val requestedPermissions get() = readPermissions + writePermissions

    suspend fun grantedPermissions(): Set<String> = client.permissionController.getGrantedPermissions()

    /**
     * Saves a drink logged in Rabbit. [clientRecordId] makes this an upsert: writing the same ID again (a retry)
     * updates the existing record rather than adding a second one.
     */
    suspend fun writeHydration(clientRecordId: String, start: Instant, end: Instant, milliliters: Double) =
        withContext(Dispatchers.IO) {
            client.insertRecords(listOf(HydrationRecord(
                startTime = start, startZoneOffset = offsetAt(start),
                endTime = end, endZoneOffset = offsetAt(end),
                volume = Volume.milliliters(milliliters),
                metadata = Metadata.manualEntry(clientRecordId = clientRecordId))))
        }

    /** Saves activity logged in Rabbit as a workout; [clientRecordId] makes retries update rather than duplicate. */
    suspend fun writeExercise(clientRecordId: String, start: Instant, end: Instant, title: String?, notes: String?,
        exerciseType: Int = ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT) =
        withContext(Dispatchers.IO) {
            client.insertRecords(listOf(ExerciseSessionRecord(
                startTime = start, startZoneOffset = offsetAt(start),
                endTime = end, endZoneOffset = offsetAt(end),
                metadata = Metadata.manualEntry(clientRecordId = clientRecordId),
                exerciseType = exerciseType,
                title = title, notes = notes)))
        }

    private fun offsetAt(time: Instant): ZoneOffset = ZoneId.systemDefault().rules.getOffset(time)

    override suspend fun canRead(type: MeasurementType) = type.readPermission in client.permissionController.getGrantedPermissions()

    /** Use provider aggregation for totals: summing raw records can double-count sources. */
    suspend fun totalSteps(range: MeasurementRange): Long = withContext(Dispatchers.IO) {
        client.aggregate(AggregateRequest(
            metrics = setOf(StepsRecord.COUNT_TOTAL),
            timeRangeFilter = TimeRangeFilter.between(range.start, range.end),
        ))[StepsRecord.COUNT_TOTAL] ?: 0L
    }

    /**
     * Steps for each local day from [first] to [last] inclusive, de-duplicated like [totalSteps] but in a single
     * Health Connect call. Days without steps are missing from the map.
     */
    suspend fun dailySteps(first: LocalDate, last: LocalDate): Map<LocalDate, Long> = withContext(Dispatchers.IO) {
        client.aggregateGroupByPeriod(AggregateGroupByPeriodRequest(
            metrics = setOf(StepsRecord.COUNT_TOTAL),
            timeRangeFilter = TimeRangeFilter.between(first.atStartOfDay(), last.plusDays(1).atStartOfDay()),
            timeRangeSlicer = Period.ofDays(1),
        )).associate { it.startTime.toLocalDate() to (it.result[StepsRecord.COUNT_TOTAL] ?: 0L) }
    }
}

/** The Health Connect record class for each type. A new MeasurementType will not compile until it is added here. */
private val MeasurementType.recordClass: KClass<out Record>
    get() = when (this) {
        MeasurementType.HEART_RATE -> HeartRateRecord::class
        MeasurementType.STEPS -> StepsRecord::class
        MeasurementType.SLEEP -> SleepSessionRecord::class
        MeasurementType.EXERCISE -> ExerciseSessionRecord::class
        MeasurementType.HYDRATION -> HydrationRecord::class
        MeasurementType.DISTANCE -> DistanceRecord::class
        MeasurementType.CALORIES -> TotalCaloriesBurnedRecord::class
    }

private val MeasurementType.readPermission: String get() = HealthPermission.getReadPermission(recordClass)

internal fun Metadata.toSource() = MeasurementSource(
    id, dataOrigin.packageName, lastModifiedTime, clientRecordId, clientRecordVersion,
    recordingMethod, device?.let { SourceDevice(it.manufacturer, it.model, it.type) },
)

internal fun HeartRateRecord.toMeasurement() = HeartRateMeasurement(
    metadata.toSource(), startTime, endTime, startZoneOffset, endZoneOffset,
    samples.map { HeartRateSample(it.time, it.beatsPerMinute) },
)

internal fun StepsRecord.toMeasurement() = StepMeasurement(
    metadata.toSource(), startTime, endTime, startZoneOffset, endZoneOffset, count,
)

internal fun ExerciseSessionRecord.toMeasurement() = ExerciseMeasurement(
    metadata.toSource(), startTime, endTime, startZoneOffset, endZoneOffset, exerciseType, title, notes,
)

internal fun HydrationRecord.toMeasurement() = HydrationMeasurement(
    metadata.toSource(), startTime, endTime, startZoneOffset, endZoneOffset, volume.inMilliliters,
)

internal fun DistanceRecord.toMeasurement() = DistanceMeasurement(
    metadata.toSource(), startTime, endTime, startZoneOffset, endZoneOffset, distance.inMeters,
)

internal fun TotalCaloriesBurnedRecord.toMeasurement() = CaloriesMeasurement(
    metadata.toSource(), startTime, endTime, startZoneOffset, endZoneOffset, energy.inKilocalories,
)

internal fun SleepSessionRecord.toMeasurement() = SleepMeasurement(
    metadata.toSource(), startTime, endTime, startZoneOffset, endZoneOffset, title, notes,
    stages.map { SleepStage(it.startTime, it.endTime, it.stage) },
)

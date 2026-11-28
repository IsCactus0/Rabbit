package com.this_way_up.rabbit.health.sync

import com.this_way_up.rabbit.health.*

/** The only provider boundary needed to exercise sync failures without real health data. */
interface SyncSource {
    suspend fun checkAccess(background: Boolean)
    suspend fun hasHistoryAccess(): Boolean
    suspend fun newToken(type: MeasurementType): String
    suspend fun snapshot(type: MeasurementType, range: MeasurementRange, pageToken: String?): SnapshotPage
    suspend fun changes(type: MeasurementType, token: String): ChangePage
    /** Whether [type] can be read now. Optional types without permission are skipped rather than failing sync. */
    suspend fun canRead(type: MeasurementType): Boolean = true
}

sealed interface MeasurementChange {
    data class Heart(val record: HeartRateMeasurement) : MeasurementChange
    data class Steps(val record: StepMeasurement) : MeasurementChange
    data class Sleep(val record: SleepMeasurement) : MeasurementChange
    data class Exercise(val record: ExerciseMeasurement) : MeasurementChange
    data class Hydration(val record: HydrationMeasurement) : MeasurementChange
    data class Distance(val record: DistanceMeasurement) : MeasurementChange
    data class Calories(val record: CaloriesMeasurement) : MeasurementChange
    data class Delete(val recordId: String) : MeasurementChange
}

data class SnapshotPage(
    val records: List<MeasurementChange>,
    val nextPage: String?)

data class ChangePage(
    val changes: List<MeasurementChange>,
    val nextToken: String,
    val hasMore: Boolean,
    val expired: Boolean = false)

class SyncAccessException(message: String) : IllegalStateException(message)

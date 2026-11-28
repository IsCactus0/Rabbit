package com.this_way_up.rabbit.health.local

import androidx.room.withTransaction
import com.this_way_up.rabbit.health.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/** Local archive. Missing records in a provider read are not evidence of deletion. */
class LocalMeasurementStore(private val database: RabbitDatabase) {
    private val dao = database.measurements()

    suspend fun save(history: MeasurementHistory) = withContext(Dispatchers.IO) {
        database.withTransaction {
            for (record in history.heartRates) {
                saveHeart(record)
            }
            for (record in history.steps) {
                saveSteps(record)
            }
            for (record in history.sleep) {
                saveSleep(record)
            }
            for (record in history.exercise) {
                saveExercise(record)
            }
            for (record in history.hydration) {
                saveHydration(record)
            }
            for (record in history.distance) {
                saveDistance(record)
            }
            for (record in history.calories) {
                saveCalories(record)
            }
            dao.insertImport(StoredImport(start = history.range.start.toString(), end = history.range.end.toString(),
                completedAt = Instant.now().toString(), extendedHistoryGranted = history.extendedHistoryGranted,
                heartRateRecords = history.heartRates.size, stepRecords = history.steps.size, sleepRecords = history.sleep.size))
        }
    }

    // Call only inside a database transaction, including when applying a change page.
    internal suspend fun saveHeart(record: HeartRateMeasurement) {
        val stored = record.stored()
        if (shouldUpdate(stored)) {
            dao.upsert(stored)
            dao.deleteSamples(stored.kind, stored.packageName, stored.recordId)
            dao.insertSamples(record.samples.mapIndexed { index, sample ->
                StoredSample(stored.kind, stored.packageName, stored.recordId, index,
                    sample.time.epochSecond, sample.time.nano, sample.beatsPerMinute)
            })
            dao.queueUpload(stored.kind, stored.packageName, stored.recordId)
        }
    }

    internal suspend fun saveSteps(record: StepMeasurement) {
        val stored = record.stored()
        if (shouldUpdate(stored)) {
            dao.upsert(stored)
            dao.queueUpload(stored.kind, stored.packageName, stored.recordId)
        }
    }

    internal suspend fun saveSleep(record: SleepMeasurement) {
        val stored = record.stored()
        if (shouldUpdate(stored)) {
            dao.upsert(stored)
            dao.upsertSleepSession(StoredSleepSession(stored.kind, stored.packageName, stored.recordId, record.title, record.notes))
            dao.deleteSleepStages(stored.kind, stored.packageName, stored.recordId)
            dao.insertSleepStages(record.stages.mapIndexed { index, stage ->
                StoredSleepStage(stored.kind, stored.packageName, stored.recordId, index,
                    stage.start.epochSecond, stage.start.nano, stage.end.epochSecond, stage.end.nano, stage.stage)
            })
            dao.queueUpload(stored.kind, stored.packageName, stored.recordId)
        }
    }

    internal suspend fun saveExercise(record: ExerciseMeasurement) {
        val stored = record.stored()
        if (shouldUpdate(stored)) {
            dao.upsert(stored)
            dao.upsertExerciseSession(StoredExerciseSession(stored.kind, stored.packageName, stored.recordId,
                record.exerciseType, record.title, record.notes))
            dao.queueUpload(stored.kind, stored.packageName, stored.recordId)
        }
    }

    internal suspend fun saveHydration(record: HydrationMeasurement) = saveSimple(record.stored())
    internal suspend fun saveDistance(record: DistanceMeasurement) = saveSimple(record.stored())
    internal suspend fun saveCalories(record: CaloriesMeasurement) = saveSimple(record.stored())

    /** Records whose values all live in health_records. */
    private suspend fun saveSimple(stored: StoredRecord) {
        if (shouldUpdate(stored)) {
            dao.upsert(stored)
            dao.queueUpload(stored.kind, stored.packageName, stored.recordId)
        }
    }

    /**
     * New records and strictly newer versions are written; an identical version is skipped, so repeated
     * imports do not re-queue unchanged records. A record marked deleted is restored by the same or a newer
     * version, which happens when a reconciliation sweep is followed by the replayed change that created it.
     */
    internal suspend fun shouldUpdate(record: StoredRecord): Boolean {
        require(record.recordId.isNotEmpty()) { "Cannot store a record without a source ID." }
        val previous = dao.record(record.kind, record.packageName, record.recordId) ?: return true
        val incoming = Instant.parse(record.lastModified)
        val saved = Instant.parse(previous.lastModified)
        return incoming > saved || (previous.deletedAt != null && incoming >= saved)
    }

    suspend fun read(range: MeasurementRange): MeasurementHistory = withContext(Dispatchers.IO) {
        database.withTransaction {
            val records = dao.records(range.start.epochSecond, range.start.nano, range.end.epochSecond, range.end.nano)
            val samples = dao.samples(range.start.epochSecond, range.start.nano, range.end.epochSecond, range.end.nano)
                .groupBy { it.packageName to it.recordId }
            val sleepDetails = dao.sleepSessions(range.start.epochSecond, range.start.nano, range.end.epochSecond, range.end.nano)
                .associateBy { it.packageName to it.recordId }
            val sleepStages = dao.sleepStages(range.start.epochSecond, range.start.nano, range.end.epochSecond, range.end.nano)
                .groupBy { it.packageName to it.recordId }
            val distance = records.filter { it.kind == MeasurementType.DISTANCE.id }.map { it.distance() }
            val calories = records.filter { it.kind == MeasurementType.CALORIES.id }.map { it.calories() }
            val exerciseDetails = dao.exerciseSessions(range.start.epochSecond, range.start.nano, range.end.epochSecond, range.end.nano)
                .associateBy { it.packageName to it.recordId }
            MeasurementHistory(range,
                records.filter { it.kind == MeasurementType.HEART_RATE.id }.map { it.heartRate(samples[it.packageName to it.recordId].orEmpty()) },
                records.filter { it.kind == MeasurementType.STEPS.id }.map { it.steps() },
                // Current provider permissions cannot be inferred from a local archive.
                extendedHistoryGranted = false,
                sleep = records.filter { it.kind == MeasurementType.SLEEP.id }.map {
                    val key = it.packageName to it.recordId
                    it.sleep(sleepDetails[key], sleepStages[key].orEmpty())
                },
                exercise = withTotals(
                    records.filter { it.kind == MeasurementType.EXERCISE.id }.map { it.exercise(exerciseDetails[it.packageName to it.recordId]) },
                    distance, calories),
                hydration = records.filter { it.kind == MeasurementType.HYDRATION.id }.map { it.hydration() },
                distance = distance,
                calories = calories)
        }
    }

    /**
     * Gives each workout the distance and calories its app recorded during it: records from the same app whose
     * midpoint falls inside the session. Samsung Health writes these for workouts only, so this doesn't pick up
     * all-day walking. Sessions with nothing recorded keep null.
     */
    private fun withTotals(sessions: List<ExerciseMeasurement>, distance: List<DistanceMeasurement>,
                           calories: List<CaloriesMeasurement>): List<ExerciseMeasurement> = sessions.map { session ->
        fun inside(packageName: String, start: Instant, end: Instant): Boolean {
            val mid = start.plus(java.time.Duration.between(start, end).dividedBy(2))
            return packageName == session.source.packageName && mid >= session.start && mid <= session.end
        }
        val meters = distance.filter { inside(it.source.packageName, it.start, it.end) }.takeIf { it.isNotEmpty() }?.sumOf { it.meters }
        val kcal = calories.filter { inside(it.source.packageName, it.start, it.end) }.takeIf { it.isNotEmpty() }?.sumOf { it.kilocalories }
        session.copy(distanceMeters = meters, energyKilocalories = kcal)
    }

    suspend fun lastImport(): StoredImport? = dao.lastImport()

    suspend fun clear() = database.withTransaction {
        dao.deleteRecords() // Foreign keys also remove samples.
        dao.deleteImports()
        dao.clearHealthUploads() // Logged events aren't part of the archive, so theirs stay queued.
    }
}

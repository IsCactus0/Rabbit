package com.this_way_up.rabbit.health.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import com.this_way_up.rabbit.health.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LocalMeasurementStoreTest {
    private lateinit var database: RabbitDatabase
    private lateinit var store: LocalMeasurementStore
    private val start = Instant.parse("2026-10-01T00:00:00.123456789Z")
    private val range = MeasurementRange(start, start.plusSeconds(60))
    private val source = MeasurementSource("id-1", "watch.app", start, "client-1", 42, 2,
        SourceDevice("Samsung", "Watch", 1))
    private val heart = HeartRateMeasurement(source, start, range.end, ZoneOffset.ofHours(8), null,
        listOf(HeartRateSample(start.plusNanos(1), 70), HeartRateSample(start.plusNanos(1), 71)))
    private val steps = StepMeasurement(source, start, range.end, null, ZoneOffset.UTC, 123)
    private fun history(hr: List<HeartRateMeasurement> = listOf(heart), st: List<StepMeasurement> = listOf(steps)) =
        MeasurementHistory(range, hr, st, true)

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), RabbitDatabase::class.java).build()
        store = LocalMeasurementStore(database)
    }
    @After fun tearDown() { database.close() }

    @Test fun roundTripPreservesMetadataNanosecondsAndDuplicateTimestampSamples() = runBlocking {
        store.save(history())
        store.save(history())
        val loaded = store.read(range)
        assertEquals(listOf(heart), loaded.heartRates)
        assertEquals(listOf(steps), loaded.steps)
        assertEquals(2, loaded.heartRates.single().samples.size)
        assertTrue(store.lastImport()!!.extendedHistoryGranted)
    }

    @Test fun newerRecordReplacesSamplesAndOlderImportCannotRevertIt() = runBlocking {
        store.save(history())
        val updated = heart.copy(source = source.copy(lastModifiedTime = start.plusSeconds(1)),
            samples = listOf(HeartRateSample(start.plusSeconds(2), 99)))
        store.save(history(listOf(updated)))
        store.save(history())
        assertEquals(listOf(updated), store.read(range).heartRates)
    }

    @Test fun distinctSourcesAreRetainedAndEmptyImportsDoNotDeleteTheArchive() = runBlocking {
        val phone = heart.copy(source = source.copy(packageName = "phone.app"))
        store.save(history(listOf(heart, phone)))
        store.save(history(emptyList(), emptyList()))
        assertEquals(setOf(heart, phone), store.read(range).heartRates.toSet())
        assertEquals(listOf(steps), store.read(range).steps)
    }

    @Test fun halfOpenOverlapIncludesCrossingIntervalsWithoutClipping() = runBlocking {
        store.save(history())
        assertTrue(store.read(MeasurementRange(range.end, range.end.plusSeconds(1))).heartRates.isEmpty())
        assertTrue(store.read(MeasurementRange(start.minusSeconds(1), start)).steps.isEmpty())
        val inside = MeasurementRange(start.plusNanos(1), start.plusNanos(2))
        assertEquals(listOf(heart), store.read(inside).heartRates)
        assertEquals(listOf(steps), store.read(inside).steps)
    }

    @Test fun failedImportRollsBackRecordsSamplesAndReceipt() = runBlocking {
        try {
            store.save(history(st = listOf(steps.copy(source = source.copy(recordId = "")))))
            fail("Invalid identity must fail")
        } catch (_: IllegalArgumentException) { }
        assertTrue(store.read(range).heartRates.isEmpty())
        assertTrue(database.measurements().samples(start.epochSecond, start.nano, range.end.epochSecond, range.end.nano).isEmpty())
        assertNull(store.lastImport())
    }

    @Test fun clearRemovesSamplesAndImportHistory() = runBlocking {
        store.save(history())
        store.clear()
        assertTrue(store.read(range).heartRates.isEmpty())
        assertTrue(store.read(range).steps.isEmpty())
        assertTrue(database.measurements().samples(start.epochSecond, start.nano, range.end.epochSecond, range.end.nano).isEmpty())
        assertNull(store.lastImport())
        assertTrue(database.measurements().pendingUploads(10).isEmpty())
    }

    @Test fun uploadQueueSkipsUnchangedRecordsAndKeepsChangesMadeAfterARead() = runBlocking {
        store.save(history())
        val first = database.measurements().pendingUploads(10)
        assertEquals(setOf("heart", "steps"), first.map { it.kind }.toSet())
        store.save(history())
        assertEquals(first, database.measurements().pendingUploads(10))

        val read = first.single { it.kind == "heart" }
        store.save(history(listOf(heart.copy(source = source.copy(lastModifiedTime = start.plusSeconds(1)))), emptyList()))
        val requeued = database.measurements().pendingUploads(10).single { it.kind == "heart" }
        assertTrue(requeued.seq > read.seq)

        // Acknowledging the older read must not drop the newer change.
        database.measurements().acknowledgeUpload(read.kind, read.packageName, read.recordId, read.seq)
        assertEquals(requeued, database.measurements().pendingUploads(10).single { it.kind == "heart" })
        database.measurements().acknowledgeUpload(requeued.kind, requeued.packageName, requeued.recordId, requeued.seq)
        assertTrue(database.measurements().pendingUploads(10).none { it.kind == "heart" })
    }

    @Test fun sleepRoundTripPreservesStagesInOrderAndReplacesThemOnUpdate() = runBlocking {
        val night = SleepMeasurement(source.copy(recordId = "sleep-1"), start, range.end, ZoneOffset.ofHours(8), null,
            "Night", "notes", listOf(
                SleepStage(start, start.plusSeconds(20), SleepStageType.LIGHT),
                SleepStage(start.plusSeconds(20), start.plusSeconds(40), SleepStageType.AWAKE),
                SleepStage(start.plusSeconds(40), range.end, SleepStageType.REM)))
        store.save(MeasurementHistory(range, emptyList(), emptyList(), true, sleep = listOf(night)))
        assertEquals(listOf(night), store.read(range).sleep)
        assertEquals(1, store.lastImport()!!.sleepRecords)

        val updated = night.copy(source = night.source.copy(lastModifiedTime = start.plusSeconds(1)),
            stages = listOf(SleepStage(start, range.end, SleepStageType.DEEP)))
        store.save(MeasurementHistory(range, emptyList(), emptyList(), true, sleep = listOf(updated)))
        assertEquals(listOf(updated), store.read(range).sleep)
    }

    @Test fun recordsSurviveClosingAndReopeningDatabase() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "rabbit-test-${UUID.randomUUID()}.db"
        try {
            val first = Room.databaseBuilder(context, RabbitDatabase::class.java, name).build()
            try { LocalMeasurementStore(first).save(history()) } finally { first.close() }
            val reopened = Room.databaseBuilder(context, RabbitDatabase::class.java, name).build()
            try {
                assertEquals(listOf(heart), LocalMeasurementStore(reopened).read(range).heartRates)
                assertEquals(listOf(steps), LocalMeasurementStore(reopened).read(range).steps)
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }
}

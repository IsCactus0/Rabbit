package com.this_way_up.rabbit.health.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.this_way_up.rabbit.health.*
import com.this_way_up.rabbit.health.local.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.IOException
import java.time.Instant
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class HealthSynchronizerTest {
    private val now = Instant.parse("2026-10-14T12:00:00Z")
    private val range = MeasurementRange(now.minusSeconds(3600), now)
    private lateinit var db: RabbitDatabase
    private lateinit var provider: FakeSource
    private lateinit var store: LocalMeasurementStore
    private fun engine() = HealthSynchronizer(db, provider) { now }
    private fun heart(id: String = "h", bpm: Long = 70, modified: Long = 0) = HeartRateMeasurement(
        MeasurementSource(id, "watch", now.plusSeconds(modified), null, 0, 2, null),
        range.start, range.end.minusSeconds(1), null, null,
        listOf(HeartRateSample(range.start, bpm)))
    private fun steps(id: String = "h") = StepMeasurement(heart(id).source, range.start, range.end.minusSeconds(1), null, null, 123)
    private suspend fun seedChanges() {
        for (kind in listOf("heart", "steps")) db.sync().save(SyncState(kind, "$kind-0", "changes",
            range.start.toString(), range.end.toString(), historyAccess = false))
    }
    private suspend fun save(vararg hearts: HeartRateMeasurement) = store.save(MeasurementHistory(range, hearts.toList(), emptyList(), false))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), RabbitDatabase::class.java).build()
        store = LocalMeasurementStore(db)
        provider = FakeSource()
    }
    @After fun tearDown() { db.close() }

    @Test fun initialImportCapturesBothTokensBeforeReadAndReplaysConcurrentChanges() = runBlocking {
        val original = heart()
        val updated = heart(bpm = 91, modified = 1)
        provider.snapshot = { kind, _, _ ->
            assertEquals(listOf("heart", "steps", "sleep"), provider.newTokens)
            SnapshotPage(if (kind == "heart") listOf(MeasurementChange.Heart(original)) else emptyList(), null)
        }
        provider.changes = { kind, token -> ChangePage(if (kind == "heart") listOf(MeasurementChange.Heart(updated)) else emptyList(), "$token-next", false) }
        val receipt = engine().importHistory(range)
        assertEquals(1, receipt.heartRateRecords)
        assertEquals(0, receipt.stepRecords)
        assertEquals(range.start.toString(), store.lastImport()!!.start)
        assertEquals(listOf(updated), store.read(range).heartRates)
        assertEquals("changes", db.sync().state("heart")!!.phase)
        assertEquals(now.toString(), db.sync().state("heart")!!.lastSuccess)
    }

    @Test fun importCommitsEachPageSoALaterFailureKeepsEarlierPages() = runBlocking {
        provider.snapshot = { kind, snapshotRange, token ->
            when {
                kind != "heart" || snapshotRange != range -> SnapshotPage(emptyList(), null)
                token == null -> SnapshotPage(listOf(MeasurementChange.Heart(heart("p1"))), "p2")
                else -> throw IOException("Disconnected")
            }
        }
        try { engine().importHistory(range); fail("Expected interruption") } catch (_: IOException) { }
        assertEquals(listOf(heart("p1")), store.read(range).heartRates)
        assertNull(store.lastImport())
    }

    @Test fun importFailsVisiblyOnRepeatedPageToken() = runBlocking {
        provider.snapshot = { kind, snapshotRange, _ ->
            if (kind == "heart" && snapshotRange == range) SnapshotPage(listOf(MeasurementChange.Heart(heart())), "loop")
            else SnapshotPage(emptyList(), null)
        }
        try { engine().importHistory(range); fail("Expected repeated-token failure") } catch (_: IllegalStateException) { }
        assertEquals(listOf(heart()), store.read(range).heartRates)
    }

    @Test fun repeatedSyncUpdatesReplacesSamplesAndDeletesOnlyCorrectType() = runBlocking {
        seedChanges()
        save(heart())
        store.save(MeasurementHistory(range, emptyList(), listOf(steps()), false))
        provider.changes = { kind, token ->
            ChangePage(if (kind == "heart" && token == "heart-0") listOf(
                MeasurementChange.Heart(heart(bpm = 80, modified = 1)),
                MeasurementChange.Delete("h"), MeasurementChange.Delete("already-gone")) else emptyList(), "$kind-final", false)
        }
        engine().sync()
        engine().sync()
        assertTrue(store.read(range).heartRates.isEmpty())
        assertEquals(listOf(steps()), store.read(range).steps)
        assertTrue(db.measurements().samples(range.start.epochSecond, 0, range.end.epochSecond, 0).isEmpty())
        // The deleted record is kept, marked with when Rabbit saw the deletion, and queued for upload.
        val deleted = db.measurements().record("heart", "watch", "h")!!
        assertEquals(now.toString(), deleted.deletedAt)
        assertEquals(now.plusSeconds(1).toString(), deleted.lastModified)
        assertTrue(db.measurements().pendingUploads(10).any { it.kind == "heart" && it.recordId == "h" })
        assertNull(db.measurements().record("steps", "watch", "h")!!.deletedAt)
    }

    @Test fun recordMarkedDeletedBySweepIsRestoredByReplayedChange() = runBlocking {
        // Written to Health Connect after its snapshot page was read: absent from the snapshot, present in the changes.
        save(heart("late"))
        provider.changes = { kind, _ ->
            ChangePage(if (kind == "heart") listOf(MeasurementChange.Heart(heart("late"))) else emptyList(), "$kind-done", false)
        }
        engine().sync()
        assertEquals(listOf(heart("late")), store.read(range).heartRates)
        assertNull(db.measurements().record("heart", "watch", "late")!!.deletedAt)
    }

    @Test fun interruptedChangePaginationResumesFromCommittedPageWithFreshEngine() = runBlocking {
        seedChanges()
        provider.changes = { kind, token ->
            if (kind == "heart" && token == "heart-0") ChangePage(listOf(MeasurementChange.Heart(heart())), "heart-1", true)
            else throw IOException("Disconnected")
        }
        try { engine().sync(); fail("Expected interruption") } catch (_: IOException) { }
        assertEquals("heart-1", db.sync().state("heart")!!.token)
        assertNull(db.sync().state("heart")!!.lastSuccess)
        assertEquals(listOf(heart()), store.read(range).heartRates)
        provider.changes = { kind, token ->
            if (kind == "heart") assertEquals("heart-1", token)
            ChangePage(if (kind == "heart") listOf(MeasurementChange.Heart(heart(bpm = 99, modified = 1))) else emptyList(), "$kind-done", false)
        }
        engine().sync()
        assertEquals(99L, store.read(range).heartRates.single().samples.single().beatsPerMinute)
        assertNull(db.sync().settings()!!.lastError)
    }

    @Test fun sleepSessionsSyncWithStagesAndDeletionsKeepThem() = runBlocking {
        val night = SleepMeasurement(MeasurementSource("night", "watch", now, null, 0, 2, null),
            range.start, range.end.minusSeconds(1), null, null, "Night", null,
            listOf(SleepStage(range.start, range.start.plusSeconds(600), SleepStageType.LIGHT),
                SleepStage(range.start.plusSeconds(600), range.start.plusSeconds(1200), SleepStageType.DEEP)))
        provider.snapshot = { kind, _, _ -> SnapshotPage(if (kind == "sleep") listOf(MeasurementChange.Sleep(night)) else emptyList(), null) }
        engine().sync()
        assertEquals(listOf(night), store.read(range).sleep)
        assertEquals(2, db.measurements().sleepStages(range.start.epochSecond, range.start.nano, range.end.epochSecond, range.end.nano).size)
        provider.changes = { kind, token -> ChangePage(if (kind == "sleep") listOf(MeasurementChange.Delete("night")) else emptyList(), "$token-next", false) }
        engine().sync()
        assertTrue(store.read(range).sleep.isEmpty())
        assertNotNull(db.measurements().record("sleep", "watch", "night")!!.deletedAt)
    }

    @Test fun failingTypeDoesNotStopTheOthers() = runBlocking {
        seedChanges()
        provider.changes = { kind, token ->
            if (kind == "heart") throw IOException("Heart provider failed")
            ChangePage(emptyList(), "$token-done", false)
        }
        try { engine().sync(); fail("Expected heart failure") }
        catch (e: IOException) { assertEquals("Heart provider failed", e.message) }
        assertEquals("steps-0-done", db.sync().state("steps")!!.token)
        assertEquals(now.toString(), db.sync().state("steps")!!.lastSuccess)
        assertEquals("Heart provider failed", db.sync().state("heart")!!.lastError)
        assertNull(db.sync().state("heart")!!.lastSuccess)
        assertEquals("Heart provider failed", db.sync().settings()!!.lastError)
    }

    @Test fun failedDatabasePageRollsBackDeletionUpsertsAndCheckpoint() = runBlocking {
        seedChanges()
        save(heart())
        provider.changes = { _, _ -> ChangePage(listOf(MeasurementChange.Delete("h"), MeasurementChange.Heart(heart(""))), "bad", false) }
        try { engine().sync(); fail("Expected invalid identity") } catch (_: IllegalArgumentException) { }
        assertEquals(listOf(heart()), store.read(range).heartRates)
        assertEquals("heart-0", db.sync().state("heart")!!.token)
        assertNull(db.sync().state("heart")!!.lastSuccess)
    }

    @Test fun expiredTokenReconcilesAccessibleDeletionRetainsOldArchiveAndCatchesNewChange() = runBlocking {
        seedChanges()
        val old = heart("old").copy(start = now.minusSeconds(86400L * 60), end = now.minusSeconds(86400L * 60 - 60))
        save(heart("deleted"), old)
        provider.changes = { kind, token ->
            if (token == "heart-0") ChangePage(emptyList(), "ignored", false, expired = true)
            else ChangePage(if (kind == "heart") listOf(MeasurementChange.Heart(heart("new"))) else emptyList(), "$kind-done", false)
        }
        engine().sync()
        assertEquals(listOf(heart("new")), store.read(range).heartRates)
        assertEquals(listOf(old), store.read(MeasurementRange(old.start, old.end)).heartRates)
        assertNotNull(db.measurements().record("heart", "watch", "deleted")!!.deletedAt)
        assertTrue(db.sync().state("heart")!!.warning!!.contains("expired"))
        assertTrue(db.sync().state("heart")!!.warning!!.contains("Older archived"))
    }

    @Test fun snapshotCheckpointResumesAndDoesNotSweepUntilSnapshotFinishes() = runBlocking {
        save(heart("stale"))
        provider.snapshot = { kind, _, token ->
            if (kind == "heart" && token == null) SnapshotPage(listOf(MeasurementChange.Heart(heart("first"))), "page2")
            else throw IOException("Interrupted snapshot")
        }
        try { engine().sync(); fail("Expected interruption") } catch (_: IOException) { }
        assertEquals("page2", db.sync().state("heart")!!.pageToken)
        assertEquals(2, store.read(range).heartRates.size)
        provider.snapshot = { kind, _, token ->
            if (kind == "heart") assertEquals("page2", token)
            SnapshotPage(emptyList(), null)
        }
        engine().sync()
        assertEquals(listOf(heart("first")), store.read(range).heartRates)
        assertEquals(1, provider.newTokens.count { it == "heart" })
    }

    @Test fun emptyChangePageWithMoreContinuesAndCancelledReadKeepsToken() = runBlocking {
        seedChanges()
        provider.changes = { _, token ->
            if (token == "heart-0") ChangePage(emptyList(), "heart-1", true)
            else throw CancellationException("Stopped")
        }
        try { engine().sync(); fail("Expected cancellation") } catch (_: CancellationException) { }
        assertEquals("heart-1", db.sync().state("heart")!!.token)
        assertTrue(db.sync().settings()!!.lastError!!.contains("interrupted"))
    }

    @Test fun revokedPermissionAndDisabledBackgroundDoNotAdvanceCheckpoints() = runBlocking {
        seedChanges()
        provider.allowed = false
        engine().sync(background = true) // Disabled: no provider access at all.
        assertEquals(0, provider.accessCalls)
        try { engine().sync(); fail("Expected permission failure") } catch (_: SyncAccessException) { }
        assertEquals("heart-0", db.sync().state("heart")!!.token)
        assertNotNull(db.sync().settings()!!.lastError)
    }

    @Test fun clearResetsTokensAndDisablesBackground() = runBlocking {
        seedChanges()
        save(heart())
        db.sync().settings(SyncSettings(backgroundEnabled = true))
        engine().clear()
        assertNull(db.sync().state("heart"))
        assertFalse(db.sync().settings()!!.backgroundEnabled)
        assertTrue(store.read(range).heartRates.isEmpty())
    }

    @Test fun enabledBackgroundSyncRequiresBackgroundAccessAndResumesAfterGrant() = runBlocking {
        seedChanges()
        db.sync().settings(SyncSettings(backgroundEnabled = true))
        provider.backgroundAllowed = false
        try { engine().sync(background = true); fail("Expected background permission failure") }
        catch (_: SyncAccessException) { }
        assertEquals("heart-0", db.sync().state("heart")!!.token)
        assertNotNull(db.sync().settings()!!.lastError)
        provider.backgroundAllowed = true
        engine().sync(background = true)
        assertEquals(now.toString(), db.sync().state("heart")!!.lastSuccess)
        assertNull(db.sync().settings()!!.lastError)
    }

    @Test fun checkpointAndMeasurementsSurviveDatabaseReopen() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "sync-reopen-test.db"
        context.deleteDatabase(name)
        try {
            val first = Room.databaseBuilder(context, RabbitDatabase::class.java, name).build()
            try {
                provider.snapshot = { kind, _, _ -> SnapshotPage(if (kind == "heart") listOf(MeasurementChange.Heart(heart())) else emptyList(), null) }
                HealthSynchronizer(first, provider) { now }.sync()
            } finally { first.close() }
            val second = Room.databaseBuilder(context, RabbitDatabase::class.java, name).build()
            try {
                assertEquals("heart-token-1", second.sync().state("heart")!!.token)
                assertEquals(listOf(heart()), LocalMeasurementStore(second).read(range).heartRates)
                provider.snapshot = { _, _, _ -> error("Completed snapshot must not repeat") }
                HealthSynchronizer(second, provider) { now }.sync()
            } finally { second.close() }
        } finally { context.deleteDatabase(name) }
    }

    private class FakeSource : SyncSource {
        var allowed = true
        var backgroundAllowed = true
        var accessCalls = 0
        val newTokens = mutableListOf<String>()
        var snapshot: suspend (String, MeasurementRange, String?) -> SnapshotPage = { _, _, _ -> SnapshotPage(emptyList(), null) }
        var changes: suspend (String, String) -> ChangePage = { _, token -> ChangePage(emptyList(), token, false) }
        override suspend fun checkAccess(background: Boolean) {
            accessCalls++
            if (!allowed || (background && !backgroundAllowed)) throw SyncAccessException("Permission revoked")
        }
        override suspend fun hasHistoryAccess() = false
        // Test lambdas and assertions use the stored type ids ("heart", "steps").
        override suspend fun newToken(type: MeasurementType): String { newTokens += type.id; return "${type.id}-token-${newTokens.count { it == type.id }}" }
        override suspend fun snapshot(type: MeasurementType, range: MeasurementRange, pageToken: String?) = snapshot.invoke(type.id, range, pageToken)
        override suspend fun changes(type: MeasurementType, token: String) = changes.invoke(type.id, token)
    }
}

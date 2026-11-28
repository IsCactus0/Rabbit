package com.this_way_up.rabbit.health.sync

import androidx.room.withTransaction
import com.this_way_up.rabbit.health.*
import com.this_way_up.rabbit.health.local.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Manual import, clear, and WorkManager all share this single-process writer lock. */
class HealthSynchronizer(
    private val database: RabbitDatabase,
    private val source: SyncSource,
    private val now: () -> Instant = Instant::now,
) {
    private val dao = database.sync()
    private val store = LocalMeasurementStore(database)

    suspend fun sync(background: Boolean = false) = writer.withLock {
        if (background && dao.settings()?.backgroundEnabled != true) return@withLock
        runChecked {
            source.checkAccess(background)
            syncAll(background)
        }
    }

    /**
     * Imports a date range page by page, then catches up with changes.
     *
     * BOTH change tokens are captured before the first read, even on the very first import, so changes made
     * while the import runs are replayed afterwards. Each page commits on its own: an interrupted import keeps
     * what it saved, and re-running it is cheap because unchanged records are skipped. An import never marks
     * records deleted; only a full sync snapshot can show that a record is gone.
     */
    suspend fun importHistory(range: MeasurementRange): StoredImport = writer.withLock {
        runChecked {
            source.checkAccess(false)
            val readable = readableTypes()
            for (type in readable) ensureState(type)
            val historyAccess = source.hasHistoryAccess()
            val counts = readable.associateWith { importRange(it, range) }
            val receipt = StoredImport(start = range.start.toString(), end = range.end.toString(),
                completedAt = now().toString(), extendedHistoryGranted = historyAccess,
                heartRateRecords = counts[MeasurementType.HEART_RATE] ?: 0, stepRecords = counts[MeasurementType.STEPS] ?: 0,
                sleepRecords = counts[MeasurementType.SLEEP] ?: 0)
            database.measurements().insertImport(receipt)
            syncAll(false)
            receipt
        }
    }

    /**
     * Each type syncs independently, so one failing type does not stop the others. Access problems apply to
     * every type and stop at once. Otherwise the first failure is rethrown after all types have run, with any
     * later ones attached as suppressed exceptions; each type also records its own error in sync_state.
     */
    private suspend fun syncAll(background: Boolean) {
        var failure: Exception? = null
        for (type in readableTypes()) {
            try {
                syncKind(type, background)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncAccessException) {
                throw e
            } catch (e: Exception) {
                val first = failure
                if (first == null) failure = e else first.addSuppressed(e)
            }
        }
        failure?.let { throw it }
    }

    /**
     * Required types always (checkAccess has confirmed them); optional types only once their permission is granted.
     * A skipped type keeps its saved records and sync state, and resumes from them when access returns.
     */
    private suspend fun readableTypes(): List<MeasurementType> = types.filter { it.required || source.canRead(it) }

    private suspend fun importRange(type: MeasurementType, range: MeasurementRange): Int {
        var pageToken: String? = null
        val visited = mutableSetOf<String>()
        var count = 0
        do {
            currentCoroutineContext().ensureActive()
            source.checkAccess(false)
            val page = source.snapshot(type, range, pageToken)
            database.withTransaction {
                for (record in page.records) apply(type, record, snapshot = true, markSeen = false)
            }
            count += page.records.size
            val next = page.nextPage?.takeIf { it.isNotEmpty() }
            check(next == null || visited.add(next)) { "Health Connect repeated a page token. Please retry." }
            pageToken = next
        } while (pageToken != null)
        return count
    }

    suspend fun clear() = writer.withLock {
        database.withTransaction {
            store.clear()
            dao.clearStates()
            dao.clearSeen()
            dao.settings(SyncSettings(backgroundEnabled = false))
        }
    }

    private suspend fun <T> runChecked(block: suspend () -> T): T {
        try {
            val result = block()
            recordError(null)
            return result
        } catch (e: CancellationException) {
            withContext(NonCancellable) { recordError("Sync interrupted; committed pages are saved and will resume on the next run.") }
            throw e
        } catch (e: Exception) {
            recordError(e.localizedMessage ?: e.javaClass.simpleName)
            throw e
        }
    }

    private suspend fun recordError(message: String?) = database.withTransaction {
        dao.settings((dao.settings() ?: SyncSettings()).copy(lastError = message))
    }

    private suspend fun ensureState(type: MeasurementType): SyncState {
        val old = dao.state(type.id)
        val historyAccess = source.hasHistoryAccess()
        return if (old == null || old.historyAccess != historyAccess) restart(type, old, historyAccess,
            if (old != null) "History permission changed; rebuilding accessible coverage." else null) else old
    }

    private suspend fun restart(type: MeasurementType, old: SyncState?, historyAccess: Boolean, reason: String?): SyncState {
        // Token first, then snapshot bounds. Changes during every snapshot page are replayed afterwards.
        val token = source.newToken(type)
        require(token.isNotEmpty()) { "Health Connect returned an empty changes token." }
        val end = now()
        val start = if (historyAccess) Instant.EPOCH else end.minus(29, ChronoUnit.DAYS)
        val state = SyncState(type.id, token, "snapshot", start.toString(), end.toString(),
            historyAccess = historyAccess, lastSuccess = old?.lastSuccess,
            warning = listOfNotNull(reason, if (!historyAccess)
                "Recovery covers the recent 29 days. Older archived records are retained; deletions outside accessible coverage cannot be verified." else null).joinToString(" ").ifEmpty { null })
        database.withTransaction {
            dao.clearSeen(type.id)
            dao.save(state)
        }
        return state
    }

    private suspend fun syncKind(type: MeasurementType, background: Boolean) {
        val kind = type.id
        var state = ensureState(type)
        var recoveries = 0
        val visited = mutableSetOf<String>()
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                source.checkAccess(background)
                if (state.historyAccess != source.hasHistoryAccess()) {
                    check(recoveries++ < 2) { "Permissions keep changing; retry when access is stable." }
                    state = restart(type, state, source.hasHistoryAccess(), "History permission changed during sync.")
                    visited.clear()
                }
                if (state.phase == "snapshot") {
                    val range = MeasurementRange(Instant.parse(state.start), Instant.parse(state.end))
                    val page = try { source.snapshot(type, range, state.pageToken) }
                    catch (e: IllegalArgumentException) {
                        if (state.pageToken == null || recoveries++ >= 2) throw e
                        state = restart(type, state, source.hasHistoryAccess(), "Snapshot cursor invalid; restarting the snapshot safely.")
                        visited.clear()
                        continue
                    }
                    val next = page.nextPage?.takeIf { it.isNotEmpty() }
                    check(next == null || (next != state.pageToken && visited.add("snapshot:$next"))) { "Health Connect repeated a snapshot page token." }
                    // Recheck after the provider read, before any absence-based reconciliation.
                    source.checkAccess(background)
                    if (state.historyAccess != source.hasHistoryAccess()) continue
                    val updated = state.copy(pageToken = next, phase = if (next == null) "changes" else "snapshot", lastError = null)
                    database.withTransaction {
                        for (record in page.records) apply(type, record, snapshot = true)
                        if (next == null) {
                            // A restarted permission grant can shorten accessibility. Never sweep older data on that assumption.
                            val safeStart = if (state.historyAccess) range.start else maxOf(range.start, now().minus(29, ChronoUnit.DAYS))
                            if (safeStart < range.end) {
                                // Absent records are marked deleted (and queued for upload), not removed.
                                dao.queueReconciled(kind, safeStart.epochSecond, safeStart.nano, range.end.epochSecond, range.end.nano)
                                dao.reconcile(kind, safeStart.epochSecond, safeStart.nano, range.end.epochSecond, range.end.nano, now().toString())
                            }
                            dao.clearSeen(kind)
                        }
                        dao.save(updated)
                    }
                    state = updated
                } else {
                    val page = try { source.changes(type, state.token) }
                    catch (_: IllegalArgumentException) { ChangePage(emptyList(), "", false, expired = true) }
                    if (page.expired) {
                        check(recoveries++ < 2) { "Health Connect repeatedly expired its changes token. Retry later." }
                        state = restart(type, state, source.hasHistoryAccess(), "Changes token expired or invalid; recovery uses a new accessible snapshot.")
                        visited.clear()
                        continue
                    }
                    require(page.nextToken.isNotEmpty()) { "Health Connect returned an empty next changes token." }
                    check(!page.hasMore || (page.nextToken != state.token && visited.add("changes:${page.nextToken}"))) { "Health Connect repeated a changes page token." }
                    val updated = state.copy(token = page.nextToken, lastError = null,
                        lastSuccess = if (!page.hasMore) now().toString() else state.lastSuccess)
                    database.withTransaction {
                        // Ordered upserts and deletions, samples, and checkpoint form ONE commit.
                        for (change in page.changes) apply(type, change, snapshot = false)
                        dao.save(updated)
                    }
                    state = updated
                    if (!page.hasMore) return
                }
                yield()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            dao.save(state.copy(lastError = e.localizedMessage ?: e.javaClass.simpleName))
            throw e
        }
    }

    /** Snapshot (and import) pages never contain deletions; only a sync snapshot marks records as seen. */
    private suspend fun apply(type: MeasurementType, change: MeasurementChange, snapshot: Boolean, markSeen: Boolean = snapshot) {
        val kind = type.id
        val source = when (change) {
            is MeasurementChange.Heart -> { require(type == MeasurementType.HEART_RATE); store.saveHeart(change.record); change.record.source }
            is MeasurementChange.Steps -> { require(type == MeasurementType.STEPS); store.saveSteps(change.record); change.record.source }
            is MeasurementChange.Sleep -> { require(type == MeasurementType.SLEEP); store.saveSleep(change.record); change.record.source }
            is MeasurementChange.Exercise -> { require(type == MeasurementType.EXERCISE); store.saveExercise(change.record); change.record.source }
            is MeasurementChange.Hydration -> { require(type == MeasurementType.HYDRATION); store.saveHydration(change.record); change.record.source }
            is MeasurementChange.Distance -> { require(type == MeasurementType.DISTANCE); store.saveDistance(change.record); change.record.source }
            is MeasurementChange.Calories -> { require(type == MeasurementType.CALORIES); store.saveCalories(change.record); change.record.source }
            is MeasurementChange.Delete -> {
                check(!snapshot) { "Unexpected deletion in snapshot." }
                require(change.recordId.isNotEmpty()) { "Deletion change has no record ID." }
                dao.queueDeletion(kind, change.recordId)
                dao.markDeleted(kind, change.recordId, now().toString())
                null
            }
        }
        if (markSeen && source != null) dao.seen(listOf(SyncSeen(kind, source.packageName, source.recordId)))
    }

    companion object {
        private val writer = Mutex()
        private val types = MeasurementType.entries
    }
}

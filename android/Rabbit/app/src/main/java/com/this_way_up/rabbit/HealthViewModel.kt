package com.this_way_up.rabbit

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.data.remote.ServerUploadScheduler
import com.this_way_up.rabbit.health.write.ManualHealthLog
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.this_way_up.rabbit.health.*
import com.this_way_up.rabbit.health.local.LocalMeasurementStore
import com.this_way_up.rabbit.health.local.RabbitDatabase
import com.this_way_up.rabbit.health.sync.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

enum class PermissionAction { IMPORT, SYNC, BACKGROUND, WRITE }

/**
 * Owns the health screen's state and foreground work.
 *
 * Work runs in [viewModelScope], so rotation, theme changes and resizing no longer cancel an import
 * or lose the loaded history. Work is cancelled only when the screen is finished for good (e.g. Back).
 * The date range and the pending permission action are also kept in [SavedStateHandle], so they
 * survive the process being killed while the Health Connect permission screen is open.
 */
class HealthViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val app = application
    private val repository = HealthRepository(application)
    private val database = RabbitDatabase.getInstance(application)
    private val localStore = LocalMeasurementStore(database)
    private val synchronizer = HealthSynchronizer(database, repository)
    private val manualHealth = ManualHealthLog.getInstance(application)

    val syncStates: StateFlow<List<SyncState>> = database.sync().observeStates()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val syncCounts: StateFlow<SyncCounts> = database.sync().observeCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncCounts(0, 0, 0))
    val syncSettings: StateFlow<SyncSettings?> = database.sync().observeSettings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    var startDate by mutableStateOf(savedState.get<String>(START_DATE) ?: LocalDate.now().minusDays(6).toString())
        private set
    var endDate by mutableStateOf(savedState.get<String>(END_DATE) ?: LocalDate.now().toString())
        private set
    var status by mutableStateOf(application.getString(R.string.status_not_connected))
        private set
    var busy by mutableStateOf(false)
        private set
    var history by mutableStateOf<MeasurementHistory?>(null)
        private set
    var todaySteps by mutableStateOf<Long?>(null)
        private set
    var latest by mutableStateOf<HeartRateSample?>(null)
        private set
    var lastImport by mutableStateOf<String?>(null)
        private set

    /** Permissions the screen should request next. The screen launches the request, then clears it. */
    var permissionRequest by mutableStateOf<Set<String>?>(null)
        private set

    // All mutations happen on the main thread (viewModelScope and UI callbacks), so plain fields are safe.
    /** The start and end dates of the history currently shown, re-read whenever saved records change. */
    private var displayedDates: Pair<String, String>? = null
    private var running = 0
    private var awaitingPermission = false
    private var permissionAction: PermissionAction
        get() = savedState.get<String>(PERMISSION_ACTION)?.let { PermissionAction.valueOf(it) } ?: PermissionAction.IMPORT
        set(value) { savedState[PERMISSION_ACTION] = value.name }

    val supportsExtendedHistory: Boolean get() = repository.supportsExtendedHistory
    val supportsBackground: Boolean get() = repository.supportsBackground

    init {
        start {
            loadSavedHistory()
            try { SyncScheduler.restore(app) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = app.getString(R.string.status_restore_scheduling_failed, e.localizedMessage.orEmpty()) }
        }
        // Keep the shown history current when saved records change (background sync, imports, deletions).
        viewModelScope.launch {
            database.measurements().observeLastChange()
                .distinctUntilChanged()
                .conflate()
                .catch { } // Refreshing is a convenience; Load saved still reports errors.
                .collect {
                    refreshDisplayedHistory()
                    delay(1_000) // At most one re-read per second while an import commits pages.
                }
        }
    }

    fun updateStartDate(value: String) { startDate = value; savedState[START_DATE] = value }
    fun updateEndDate(value: String) { endDate = value; savedState[END_DATE] = value }

    fun loadSaved() = start { loadSavedHistory() }

    fun connect() = start {
        try {
            when (repository.availability) {
                HealthAvailability.UPDATE_REQUIRED -> { status = app.getString(R.string.status_update_health_connect) }
                HealthAvailability.UNAVAILABLE -> { status = app.getString(R.string.status_health_connect_unavailable) }
                HealthAvailability.AVAILABLE ->
                    if (repository.hasReadPermissions()) importSelectedRange()
                    else requestPermissions(PermissionAction.IMPORT, repository.requestedPermissions)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = app.getString(R.string.status_connection_failed, e.localizedMessage.orEmpty()) }
    }

    fun syncNow() = start {
        try {
            if (repository.availability != HealthAvailability.AVAILABLE) { status = app.getString(R.string.status_install_to_sync) }
            else if (!repository.hasReadPermissions()) requestPermissions(PermissionAction.SYNC, repository.requestedPermissions)
            // Newer optional types (exercise, water, distance, calories): each is asked for once, so existing
            // installs get the chance to share them.
            // Declining is fine; sync carries on without them and they can be granted later in Health Connect.
            else if (repository.missingOptionalPermissions().let { missing -> missing.isNotEmpty() && !askedForOptional().containsAll(missing) }) {
                markAskedForOptional(repository.requestedPermissions)
                requestPermissions(PermissionAction.SYNC, repository.requestedPermissions)
            }
            else synchroniseChanges()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = app.getString(R.string.status_start_sync_failed, e.localizedMessage.orEmpty()) }
    }

    fun requestOlderHistory() = start {
        requestPermissions(PermissionAction.IMPORT, repository.requestedPermissions + repository.historyPermission)
    }

    fun enableBackgroundSync() = start {
        requestPermissions(PermissionAction.BACKGROUND, repository.requestedPermissions + repository.backgroundPermission)
    }

    fun disableBackgroundSync() = start {
        try { SyncScheduler.disable(app); status = app.getString(R.string.status_background_disabled) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = app.getString(R.string.status_disable_background_failed, e.localizedMessage.orEmpty()) }
    }

    fun clearSavedData() = start {
        try {
            SyncScheduler.disable(app)
            synchronizer.clear()
            history = null
            displayedDates = null
            lastImport = null
            todaySteps = null
            latest = null
            status = app.getString(R.string.status_data_deleted)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = app.getString(R.string.status_clear_failed, e.localizedMessage.orEmpty()) }
    }

    fun onPermissionRequestLaunched() { permissionRequest = null }
    fun onPermissionLaunchFailed(e: Exception) {
        permissionRequest = null
        awaitingPermission = false
        updateBusy()
        status = app.getString(R.string.status_permissions_failed, (e.localizedMessage ?: e.javaClass.simpleName))
    }
    /**
     * Called after a drink or activity is logged: asks for Health Connect write access if it's missing, then saves
     * anything waiting. Without it, entries stay waiting (shown as such on the timeline) until access is granted.
     */
    fun ensureWriteAccess() = start(allowWhileBusy = true) {
        try {
            if (repository.availability == HealthAvailability.AVAILABLE && manualHealth.needsPermission()) {
                requestPermissions(PermissionAction.WRITE, repository.writePermissions)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { } // Entries stay waiting; the next sync or launch retries.
    }

    fun onPermissionResult(granted: Set<String>) {
        awaitingPermission = false
        updateBusy()
        if (permissionAction == PermissionAction.WRITE) {
            start(allowWhileBusy = true) {
                val written = manualHealth.flush()
                if (written == 0 && !granted.containsAll(repository.writePermissions)) {
                    status = app.getString(R.string.status_write_access_needed)
                }
            }
            return
        }
        // Exercise and water are optional: declining them only skips those types.
        if (!granted.containsAll(repository.requiredPermissions)) {
            todaySteps = null
            latest = null
            val action = when (permissionAction) {
                PermissionAction.IMPORT -> app.getString(R.string.status_action_import)
                PermissionAction.SYNC -> app.getString(R.string.status_action_sync)
                PermissionAction.BACKGROUND -> app.getString(R.string.status_action_background)
                PermissionAction.WRITE -> app.getString(R.string.status_action_write)
            }
            val types = MeasurementType.entries.filter { it.required }.joinToString { app.getString(it.label).lowercase() }
            status = app.getString(R.string.status_read_access_needed, types, action)
            return
        }
        // After process death the initial load may still be running; the follow-up must not be dropped.
        start(allowWhileBusy = true) {
            when (permissionAction) {
                PermissionAction.SYNC -> synchroniseChanges()
                PermissionAction.WRITE -> manualHealth.flush()
                PermissionAction.BACKGROUND -> try {
                    SyncScheduler.enable(app)
                    status = app.getString(R.string.status_background_enabled)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { status = app.getString(R.string.status_background_failed, e.localizedMessage.orEmpty()) }
                PermissionAction.IMPORT -> importSelectedRange()
            }
        }
    }

    /** Runs one piece of screen work. Ignored while other work or a permission request is pending. */
    private fun start(allowWhileBusy: Boolean = false, block: suspend () -> Unit) {
        if (busy && !allowWhileBusy) return
        running++
        updateBusy()
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = app.getString(R.string.status_unexpected_error, (e.localizedMessage ?: e.javaClass.simpleName)) }
            finally {
                running--
                updateBusy()
            }
        }
    }

    private suspend fun refreshDisplayedHistory() {
        val (first, last) = displayedDates ?: return
        try { history = localStore.read(rangeFor(first, last)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { } // Keep the last good view.
    }

    private val permissionPrefs get() = app.getSharedPreferences("health_permissions", android.content.Context.MODE_PRIVATE)
    /** The optional permissions already asked for, so each new one is asked for once. */
    private fun askedForOptional(): Set<String> = permissionPrefs.getStringSet(ASKED_OPTIONAL, emptySet()).orEmpty()
    private fun markAskedForOptional(permissions: Set<String>) =
        permissionPrefs.edit().putStringSet(ASKED_OPTIONAL, askedForOptional() + permissions).apply()

    private fun updateBusy() { busy = running > 0 || awaitingPermission }

    private fun requestPermissions(action: PermissionAction, permissions: Set<String>) {
        permissionAction = action
        awaitingPermission = true
        permissionRequest = permissions
        updateBusy()
    }

    private fun selectedRange(now: Instant = Instant.now()) = rangeFor(startDate, endDate, now)

    private fun rangeFor(startText: String, endText: String, now: Instant = Instant.now()): MeasurementRange {
        val zone = ZoneId.systemDefault()
        val first = LocalDate.parse(startText)
        val last = LocalDate.parse(endText)
        require(!last.isBefore(first)) { app.getString(R.string.status_dates_order) }
        require(!last.isAfter(LocalDate.now(zone))) { app.getString(R.string.status_dates_future) }
        return MeasurementRange(first.atStartOfDay(zone).toInstant(),
            minOf(last.plusDays(1).atStartOfDay(zone).toInstant(), now))
    }

    private suspend fun loadSavedHistory() {
        todaySteps = null
        latest = null
        try {
            val dates = startDate to endDate
            history = localStore.read(rangeFor(dates.first, dates.second))
            displayedDates = dates
            lastImport = localStore.lastImport()?.completedAt
            status = app.getString(R.string.status_showing_saved)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = app.getString(R.string.status_load_failed, e.localizedMessage.orEmpty()) }
    }

    private suspend fun importSelectedRange() {
        todaySteps = null
        latest = null
        var saved = false
        try {
            status = app.getString(R.string.status_importing)
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            val dates = startDate to endDate
            val range = rangeFor(dates.first, dates.second, now)
            val receipt = synchronizer.importHistory(range)
            ServerUploadScheduler.uploadSoon(app)
            saved = true
            history = localStore.read(range)
            displayedDates = dates
            lastImport = receipt.completedAt
            val today = repository.totalSteps(MeasurementRange(LocalDate.now(zone).atStartOfDay(zone).toInstant(), now))
            // The import ends with a full catch-up sync, so the local archive already holds the past day.
            val recentRange = MeasurementRange(now.minusSeconds(86400), now)
            latest = localStore.read(recentRange).samplesInRange.maxByOrNull { it.time }
            todaySteps = today
            status = app.getString(R.string.status_import_done, app.getString(
                if (receipt.extendedHistoryGranted) R.string.status_import_history_granted else R.string.status_import_history_restricted))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = app.getString(if (saved) R.string.status_history_saved_read_failed else R.string.status_import_incomplete,
                e.localizedMessage ?: e.javaClass.simpleName)
        }
    }

    private suspend fun synchroniseChanges() {
        try {
            status = app.getString(R.string.status_synchronising)
            manualHealth.flush() // Logged drinks and activity first, so this sync brings them in.
            synchronizer.sync()
            ServerUploadScheduler.uploadSoon(app)
            val dates = startDate to endDate
            history = localStore.read(rangeFor(dates.first, dates.second))
            displayedDates = dates
            status = app.getString(R.string.status_sync_complete)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = app.getString(R.string.status_sync_failed, e.localizedMessage.orEmpty()) }
    }

    private companion object {
        const val START_DATE = "startDate"
        const val END_DATE = "endDate"
        const val PERMISSION_ACTION = "permissionAction"
        /** The optional permissions Rabbit has asked for. */
        const val ASKED_OPTIONAL = "askedOptionalPermissions"
    }
}

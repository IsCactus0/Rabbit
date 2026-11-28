package com.this_way_up.rabbit.data.remote

import com.this_way_up.rabbit.R
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.this_way_up.rabbit.food.RestoreCounts
import com.this_way_up.rabbit.health.local.RabbitDatabase
import com.this_way_up.rabbit.settings.AppSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import java.text.NumberFormat

/**
 * Settings' Sync to Server: uploads the local upload queue to the Rabbit server set up in Server Connection.
 * Lives as long as the activity, so leaving Settings doesn't cut a sync short.
 */
class ServerSyncViewModel(application: Application) : AndroidViewModel(application) {
    private val res = application.resources
    private val database = RabbitDatabase.getInstance(application)
    private val uploader = ServerUploader(application, database)
    private val settings = AppSettingsStore.getInstance(application).settings
    private val numbers = NumberFormat.getIntegerInstance()
    private val uploadStatus = ServerUploadStatusStore.getInstance(application)
    /** The latest upload outcome, manual or background. */
    val status = uploadStatus.status

    /** Null until first counted. */
    var pending by mutableStateOf<PendingUploads?>(null)
        private set
    var syncing by mutableStateOf(false)
        private set
    /** The last sync's progress or outcome. */
    var message by mutableStateOf<String?>(null)
        private set

    init {
        viewModelScope.launch {
            // Recount whenever records are saved or uploads acknowledged.
            database.measurements().observeLastChange()
                .conflate()
                .catch { }
                .collect { refreshPending() }
        }
    }

    fun syncNow() {
        if (syncing) return
        val current = settings.value
        if (!current.serverConfigured) {
            message = res.getString(R.string.server_set_up_first)
            return
        }
        syncing = true
        message = res.getString(R.string.server_connecting)
        viewModelScope.launch {
            try {
                val api = RabbitApiClient(baseUrl = current.serverUrl, apiKey = current.serverKey)
                val sent = uploader.uploadAll(api) { progress ->
                    message = res.getString(R.string.server_uploading, numbers.format(progress.measurements))
                }
                uploadStatus.recordSuccess(sent.measurements)
                val status = api.getStatus()
                message = if (sent.measurements == 0) res.getString(R.string.server_nothing_new, status.summary(res))
                    else res.getString(R.string.server_uploaded, numbers.format(sent.measurements), status.summary(res))
            } catch (e: CancellationException) {
                throw e
            } catch (e: UploadInProgressException) {
                message = res.getString(R.string.server_background_running)
            } catch (e: Exception) {
                uploadStatus.recordError(e.message ?: e.javaClass.simpleName)
                message = res.getString(R.string.server_sync_failed, e.message ?: e.javaClass.simpleName)
            } finally {
                syncing = false
                refreshPending()
            }
        }
    }

    /** The server's glucose collector, for Settings → Data & Sync. Null until first checked. */
    var glucoseStatus by mutableStateOf<GlucoseCollectionStatus?>(null)
        private set
    /** Why the last check failed (server unreachable, not set up), or null. */
    var glucoseStatusError by mutableStateOf<String?>(null)
        private set
    var checkingGlucose by mutableStateOf(false)
        private set

    /** Re-reads the glucose collector's status from the server. */
    fun refreshGlucoseStatus() {
        if (checkingGlucose) return
        val current = settings.value
        if (!current.serverConfigured) {
            glucoseStatus = null
            glucoseStatusError = res.getString(R.string.server_set_up_first)
            return
        }
        checkingGlucose = true
        viewModelScope.launch {
            try {
                glucoseStatus = RabbitApiClient(baseUrl = current.serverUrl, apiKey = current.serverKey).getGlucoseStatus()
                glucoseStatusError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                glucoseStatusError = e.message ?: e.javaClass.simpleName // Keeps the last status it read.
            } finally {
                checkingGlucose = false
            }
        }
    }

    /** The server's reference food data (the Australian Food Database), for Settings → Food. Null until first read. */
    var referenceStatus by mutableStateOf<ReferenceSourcesStatus?>(null)
        private set
    /** Why the last read failed, or null. */
    var referenceError by mutableStateOf<String?>(null)
        private set
    /** A check or activation is running. */
    var referenceBusy by mutableStateOf(false)
        private set
    /** What the last check or activation said, until the status is read again. */
    var referenceMessage by mutableStateOf<String?>(null)
        private set

    /** Re-reads the reference data's status (Settings → Food). */
    fun refreshReferenceStatus() = reference { api -> referenceStatus = api.getReferenceSources() }

    /** Has the server check FSANZ now, then reads the status again. */
    fun checkReference() = reference { api ->
        referenceMessage = res.getString(R.string.settings_food_database_checking)
        val check = api.checkReferenceSources()
        referenceStatus = api.getReferenceSources()
        referenceMessage = check.message.ifBlank { null }
    }

    /** Makes the server's pending build (a new release, or a big change) the active one. */
    fun activateReference() = reference { api ->
        val message = api.activateReference()
        referenceStatus = api.getReferenceSources()
        referenceMessage = message.ifBlank { null }
    }

    private fun reference(block: suspend (RabbitApiClient) -> Unit) {
        if (referenceBusy) return
        val current = settings.value
        if (!current.serverConfigured) {
            referenceError = res.getString(R.string.server_set_up_first)
            return
        }
        referenceBusy = true
        viewModelScope.launch {
            try {
                block(RabbitApiClient(baseUrl = current.serverUrl, apiKey = current.serverKey))
                referenceError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                referenceMessage = null
                referenceError = e.message ?: e.javaClass.simpleName // Keeps the last status it read.
            } finally {
                referenceBusy = false
            }
        }
    }

    /** The server's database backups, for Settings → Rabbit Server. Null until first read. */
    var backupStatus by mutableStateOf<BackupStatus?>(null)
        private set
    /** Why the last read failed, or null. */
    var backupError by mutableStateOf<String?>(null)
        private set
    /** A read or a backup is running. */
    var backupBusy by mutableStateOf(false)
        private set
    /** What the last manual backup said, until the status is read again. */
    var backupMessage by mutableStateOf<String?>(null)
        private set

    /** Re-reads the backups' status. */
    fun refreshBackupStatus() = backups { api -> backupStatus = api.getBackups() }

    /** Backs the server up now, then reads the status again. */
    fun runBackup() = backups { api ->
        backupMessage = res.getString(R.string.settings_backing_up)
        val run = api.runBackup()
        backupStatus = api.getBackups()
        backupMessage = run.message.ifBlank { null }
    }

    private fun backups(block: suspend (RabbitApiClient) -> Unit) {
        if (backupBusy) return
        val current = settings.value
        if (!current.serverConfigured) return
        backupBusy = true
        viewModelScope.launch {
            try {
                block(RabbitApiClient(baseUrl = current.serverUrl, apiKey = current.serverKey))
                backupError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                backupMessage = null
                backupError = if (e is RabbitHttpException && e.code == 404) res.getString(R.string.settings_backups_not_supported)
                    else e.message ?: e.javaClass.simpleName // Keeps the last status it read.
            } finally {
                backupBusy = false
            }
        }
    }

    /** What the server holds, for the Restore from Server popup. Null until read. */
    var restoreSource by mutableStateOf<RabbitServerStatus?>(null)
        private set
    var restoreSourceError by mutableStateOf<String?>(null)
        private set
    var restoring by mutableStateOf(false)
        private set
    /** The restore's progress or outcome. */
    var restoreMessage by mutableStateOf<String?>(null)
        private set

    /** Reads what the server holds, for the popup's counts. */
    fun refreshRestoreSource() {
        val current = settings.value
        if (!current.serverConfigured) return
        viewModelScope.launch {
            try {
                restoreSource = RabbitApiClient(baseUrl = current.serverUrl, apiKey = current.serverKey).getStatus()
                restoreSourceError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                restoreSourceError = e.message ?: e.javaClass.simpleName
            }
        }
    }

    /**
     * Restore from Server: downloads everything uploaded (ingredients, recipes, meals, events), then merges it in.
     * Nothing on this phone that's newer is replaced, and it's safe to run again.
     */
    fun restoreFromServer() {
        if (restoring) return
        val current = settings.value
        if (!current.serverConfigured) {
            restoreMessage = res.getString(R.string.server_set_up_first)
            return
        }
        restoring = true
        restoreMessage = res.getString(R.string.restore_downloading, numbers.format(0))
        viewModelScope.launch {
            try {
                val api = RabbitApiClient(baseUrl = current.serverUrl, apiKey = current.serverKey)
                val result = ServerRestore(getApplication<Application>()).restore(api) { downloaded ->
                    restoreMessage = res.getString(R.string.restore_downloading, numbers.format(downloaded))
                }
                restoreMessage = restoreSummary(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RabbitHttpException) {
                restoreMessage = if (e.code == 404) res.getString(R.string.restore_not_supported)
                    else res.getString(R.string.restore_failed, e.message ?: e.javaClass.simpleName)
            } catch (e: Exception) {
                restoreMessage = res.getString(R.string.restore_failed, e.message ?: e.javaClass.simpleName)
            } finally {
                restoring = false
            }
        }
    }

    /** "Restored from the server." and a line per kind: "Ingredients: 120 added, 2 updated". */
    private fun restoreSummary(result: RestoreResult): String {
        fun line(label: Int, c: RestoreCounts): String {
            val parts = listOfNotNull(
                res.getString(R.string.restore_added, numbers.format(c.added)).takeIf { c.added > 0 },
                res.getString(R.string.restore_updated, numbers.format(c.updated)).takeIf { c.updated > 0 },
                res.getString(R.string.restore_removed, numbers.format(c.removed)).takeIf { c.removed > 0 },
                res.getString(R.string.restore_unreadable, numbers.format(c.unreadable)).takeIf { c.unreadable > 0 },
            ).ifEmpty { listOf(res.getString(R.string.restore_up_to_date)) }
            return res.getString(R.string.restore_line, res.getString(label), parts.joinToString(", "))
        }
        val lines = listOf(
            line(R.string.server_count_ingredients, result.foods),
            line(R.string.server_count_recipes, result.savedMeals),
            line(R.string.server_count_meals, result.meals),
            line(R.string.restore_events, result.events),
        )
        val heading = res.getString(if (result.changed == 0) R.string.restore_done_nothing else R.string.restore_done)
        return (listOf(heading) + lines).joinToString("\n")
    }

    private suspend fun refreshPending() {
        pending = try { uploader.pending() } catch (e: CancellationException) { throw e } catch (_: Exception) { pending }
    }
}

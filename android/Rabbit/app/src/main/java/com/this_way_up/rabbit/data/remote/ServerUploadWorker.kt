package com.this_way_up.rabbit.data.remote

import com.this_way_up.rabbit.R
import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.this_way_up.rabbit.health.local.RabbitDatabase
import com.this_way_up.rabbit.health.write.ManualHealthLog
import com.this_way_up.rabbit.settings.AppSettings
import com.this_way_up.rabbit.settings.AppSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Background upload: the same [ServerUploader] run as Sync to Server, so batching, acknowledgement and retries
 * behave identically. Collection never waits on it: Health Connect sync and logging carry on into Room while the
 * server or VPN is unreachable, and everything stays queued until an upload gets through.
 */
class ServerUploadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val settings = AppSettingsStore.getInstance(app).settings.value
        if (!ServerUploadScheduler.enabled(settings)) return Result.success()
        // Drinks and activity that couldn't reach Health Connect yet. Health Connect may refuse background writes;
        // then they wait for the app to be opened, and are uploaded once they've synced back in.
        try { ManualHealthLog.getInstance(app).flush() } catch (e: CancellationException) { throw e } catch (_: Exception) { }

        val status = ServerUploadStatusStore.getInstance(app)
        return try {
            val api = RabbitApiClient(baseUrl = settings.serverUrl, apiKey = settings.serverKey)
            val sent = ServerUploader(app, RabbitDatabase.getInstance(app)).uploadAll(api)
            // An empty queue makes no request at all, so only a real upload counts as "last uploaded".
            if (sent.measurements > 0) status.recordSuccess(sent.measurements)
            Result.success()
        } catch (e: CancellationException) {
            throw e // Stopped by WorkManager (constraints lost, or replaced); acknowledged batches stay acknowledged.
        } catch (_: UploadInProgressException) {
            Result.success() // A manual sync is running; it empties the same queue.
        } catch (e: RabbitHttpException) {
            status.recordError(e.message)
            // A rejected key or rejected data won't fix itself by retrying; the next trigger or hourly run tries again.
            if (e.transient) Result.retry() else Result.failure()
        } catch (e: IOException) {
            status.recordError(e.message) // Offline, VPN down or server unreachable: back off and retry.
            Result.retry()
        } catch (e: Exception) {
            status.recordError(e.message ?: e.javaClass.simpleName)
            Result.failure()
        }
    }
}

/**
 * When background uploads run: hourly whenever there's a network, and [uploadSoon] after something new is saved
 * (each Health Connect sync, each logged entry). Only while Automatic Upload is on and the server is set up.
 */
object ServerUploadScheduler {
    private const val PERIODIC = "rabbit-server-upload-periodic"
    private const val SOON = "rabbit-server-upload-soon"
    /** Gathers a burst of changes (a sync committing pages, several entries logged) into one upload. */
    private const val SOON_DELAY_SECONDS = 60L

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun enabled(settings: AppSettings) = settings.autoUpload && settings.serverConfigured

    /** Reconciles WorkManager with the settings: call at launch and whenever the server or toggle changes. */
    fun restore(context: Context, settings: AppSettings) {
        val work = WorkManager.getInstance(context)
        if (enabled(settings)) {
            work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ServerUploadWorker>(1, TimeUnit.HOURS)
                    .setConstraints(network)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .build())
        } else {
            work.cancelUniqueWork(PERIODIC)
            work.cancelUniqueWork(SOON)
        }
    }

    /**
     * Uploads about a minute from now (once there's a network). If one is already waiting or running, that one is
     * kept: it uploads until the queue is empty, and anything saved after its last batch goes in the next run.
     */
    fun uploadSoon(context: Context) {
        val app = context.applicationContext
        if (!enabled(AppSettingsStore.getInstance(app).settings.value)) return
        WorkManager.getInstance(app).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<ServerUploadWorker>()
                .setConstraints(network)
                .setInitialDelay(SOON_DELAY_SECONDS, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build())
    }
}

/** The latest upload outcome, manual or background, for Settings. */
data class ServerUploadStatus(
    val lastSuccess: Instant? = null,
    /** Measurements sent by the last successful upload (0 when there was nothing new). */
    val lastSent: Int = 0,
    val lastError: String? = null,
    val lastErrorAt: Instant? = null,
) {
    /** True when the most recent attempt failed. */
    val failing: Boolean get() = lastErrorAt != null && (lastSuccess == null || lastErrorAt > lastSuccess)
}

/** [ServerUploadStatus] in SharedPreferences ("server_upload_status"), shared as a [StateFlow]. */
class ServerUploadStatusStore private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = context.getSharedPreferences("server_upload_status", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val status: StateFlow<ServerUploadStatus> = state.asStateFlow()

    fun recordSuccess(sent: Int) = save(state.value.copy(lastSuccess = Instant.now(), lastSent = sent))
    fun recordError(message: String?) =
        save(state.value.copy(lastError = message ?: appContext.getString(R.string.server_upload_failed), lastErrorAt = Instant.now()))

    @Synchronized private fun save(s: ServerUploadStatus) {
        prefs.edit()
            .putLong(SUCCESS, s.lastSuccess?.toEpochMilli() ?: -1)
            .putInt(SENT, s.lastSent)
            .putString(ERROR, s.lastError)
            .putLong(ERROR_AT, s.lastErrorAt?.toEpochMilli() ?: -1)
            .apply()
        state.value = s
    }

    private fun load() = ServerUploadStatus(
        lastSuccess = prefs.getLong(SUCCESS, -1).takeIf { it >= 0 }?.let(Instant::ofEpochMilli),
        lastSent = prefs.getInt(SENT, 0),
        lastError = prefs.getString(ERROR, null),
        lastErrorAt = prefs.getLong(ERROR_AT, -1).takeIf { it >= 0 }?.let(Instant::ofEpochMilli),
    )

    companion object {
        private const val SUCCESS = "lastSuccess"
        private const val SENT = "lastSent"
        private const val ERROR = "lastError"
        private const val ERROR_AT = "lastErrorAt"

        @Volatile private var instance: ServerUploadStatusStore? = null
        fun getInstance(context: Context): ServerUploadStatusStore =
            instance ?: synchronized(this) {
                instance ?: ServerUploadStatusStore(context.applicationContext).also { instance = it }
            }
    }
}

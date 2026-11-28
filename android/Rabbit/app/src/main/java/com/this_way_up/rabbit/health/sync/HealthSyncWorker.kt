package com.this_way_up.rabbit.health.sync

import com.this_way_up.rabbit.data.remote.ServerUploadScheduler
import android.content.Context
import androidx.room.withTransaction
import androidx.work.*
import com.this_way_up.rabbit.health.HealthRepository
import com.this_way_up.rabbit.health.local.RabbitDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

class HealthSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val database = RabbitDatabase.getInstance(applicationContext)
        if (database.sync().settings()?.backgroundEnabled != true) return Result.success()
        return try {
            withTimeout(TimeUnit.MINUTES.toMillis(8)) {
                HealthSynchronizer(database, HealthRepository(applicationContext)).sync(background = true)
            }
            ServerUploadScheduler.uploadSoon(applicationContext) // Send what this sync saved.
            Result.success()
        } catch (_: TimeoutCancellationException) {
            Result.retry() // Resume at the last committed page; stay below WorkManager's execution limit.
        } catch (_: SyncAccessException) {
            Result.success() // Persisted diagnostic; no permission dialogs or retry loop in background.
        } catch (_: SecurityException) {
            Result.success() // Permission revoked during a call. Periodic work will check again next run.
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

object SyncScheduler {
    private const val PERIODIC = "rabbit-health-periodic"
    private const val IMMEDIATE = "rabbit-health-catch-up"

    /** Reconcile persisted user intent with WorkManager whenever the app opens. */
    suspend fun restore(context: Context) {
        if (RabbitDatabase.getInstance(context).sync().settings()?.backgroundEnabled == true) schedule(context)
        else cancel(context)
    }

    suspend fun enable(context: Context) {
        HealthRepository(context).checkAccess(background = true)
        val database = RabbitDatabase.getInstance(context)
        database.withTransaction {
            database.sync().settings((database.sync().settings() ?: SyncSettings()).copy(backgroundEnabled = true, lastError = null))
        }
        schedule(context)
        WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<HealthSyncWorker>()
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
    }

    suspend fun disable(context: Context) {
        val database = RabbitDatabase.getInstance(context)
        database.withTransaction {
            database.sync().settings((database.sync().settings() ?: SyncSettings()).copy(backgroundEnabled = false))
        }
        cancel(context)
    }

    private fun schedule(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<HealthSyncWorker>(1, TimeUnit.HOURS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
    }

    private fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE)
    }
}

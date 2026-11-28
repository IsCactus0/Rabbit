package com.this_way_up.rabbit.notifications

import androidx.annotation.StringRes
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.events.EventLog
import com.this_way_up.rabbit.events.EventType
import com.this_way_up.rabbit.health.MeasurementRange
import com.this_way_up.rabbit.health.MeasurementType
import com.this_way_up.rabbit.health.local.LocalMeasurementStore
import com.this_way_up.rabbit.health.local.RabbitDatabase
import com.this_way_up.rabbit.settings.AppSettings
import com.this_way_up.rabbit.settings.AppSettingsStore
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * The Reminders on the Settings screen. Each one is a chain of one-off WorkManager jobs: a job waits until the next
 * reminder time, posts (unless you've already logged that kind of event recently), then queues the next. WorkManager
 * keeps them across restarts. Times can drift a few minutes, since Android batches background work.
 */
object Reminders {
    enum class Kind(
        val type: EventType,
        @DrawableRes val icon: Int,
        @StringRes val title: Int,
        @StringRes val text: Int,
        /** Skip the reminder if this kind was logged within this long (mood: since midnight). */
        val skipWithin: Duration?,
    ) {
        MOOD(EventType.MOOD, R.drawable.mood_neutral_icon, R.string.reminder_mood_title, R.string.reminder_mood_text, null),
        WATER(EventType.WATER, R.drawable.water_icon, R.string.reminder_water_title, R.string.reminder_water_text, Duration.ofMinutes(90)),
        MEAL(EventType.MEAL, R.drawable.meal_icon, R.string.reminder_meal_title, R.string.reminder_meal_text, Duration.ofHours(2)),
        ;

        val workName: String get() = "reminder-${name.lowercase()}"
        val notificationId: Int get() = 2_000 + ordinal

        fun enabled(settings: AppSettings): Boolean = when (this) {
            MOOD -> settings.moodReminder
            WATER -> settings.waterReminder
            MEAL -> settings.mealReminder
        }

        /** The times of day this reminder goes off. */
        fun times(settings: AppSettings): List<LocalTime> = when (this) {
            MOOD -> listOf(settings.moodReminderTime)
            WATER -> WATER_TIMES
            MEAL -> MEAL_TIMES
        }
    }

    /** Every two hours from 10am to 8pm. */
    val WATER_TIMES: List<LocalTime> = (10..20 step 2).map { LocalTime.of(it, 0) }
    /** Breakfast, lunch and dinner. */
    val MEAL_TIMES: List<LocalTime> = listOf(LocalTime.of(8, 0), LocalTime.of(12, 30), LocalTime.of(18, 30))

    /**
     * Queues each enabled reminder and cancels the rest. With [replace] (after a settings change) pending reminders
     * are rescheduled; without it (at app start) ones already queued are kept.
     */
    fun schedule(context: Context, settings: AppSettings, replace: Boolean) {
        val work = WorkManager.getInstance(context)
        for (kind in Kind.entries) {
            if (kind.enabled(settings)) {
                enqueue(context, kind, settings, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
            } else {
                work.cancelUniqueWork(kind.workName)
            }
        }
    }

    internal fun enqueue(context: Context, kind: Kind, settings: AppSettings, policy: ExistingWorkPolicy) {
        val now = ZonedDateTime.now()
        val delay = Duration.between(now, next(kind.times(settings), now)).toMillis().coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(ReminderWorker.KIND to kind.name))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(kind.workName, policy, request)
    }

    /** The first of [times] after [now], today or tomorrow. */
    internal fun next(times: List<LocalTime>, now: ZonedDateTime): ZonedDateTime {
        val today = times.sorted().map { now.toLocalDate().atTime(it).atZone(now.zone) }
        return today.firstOrNull { it.isAfter(now.plusSeconds(30)) } ?: today.first().plusDays(1)
    }
}

/** Posts one reminder, then queues the next. Stops if the reminder has been turned off meanwhile. */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val kind = Reminders.Kind.entries.firstOrNull { it.name == inputData.getString(KIND) } ?: return Result.success()
        val settings = AppSettingsStore.getInstance(applicationContext).settings.value
        if (!kind.enabled(settings)) return Result.success()

        if (!recentlyLogged(kind)) {
            Notifications.post(applicationContext, kind.notificationId, Notifications.REMINDERS, kind.icon, applicationContext.getString(kind.title), applicationContext.getString(kind.text), kind.type)
        }
        // Appending runs the next one after this job finishes, rather than cancelling this job.
        Reminders.enqueue(applicationContext, kind, settings, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    private suspend fun recentlyLogged(kind: Reminders.Kind): Boolean {
        val log = EventLog.getInstance(applicationContext)
        log.ensureLoaded()
        val now = ZonedDateTime.now()
        val since = kind.skipWithin?.let { now.minus(it) } ?: now.toLocalDate().atStartOfDay(now.zone)
        val from = since.toInstant()
        if (kind.type == EventType.WATER) {
            // Any drink counts, logged in Rabbit or from the bottle: they're Health Connect records (or still waiting).
            val db = RabbitDatabase.getInstance(applicationContext)
            val drinks = LocalMeasurementStore(db).read(MeasurementRange(from, now.toInstant())).hydration
            return drinks.isNotEmpty() || db.healthWrites().all().any { it.kind == MeasurementType.HYDRATION.id && it.end.isAfter(from) }
        }
        return log.events.value.any { it.type == kind.type && it.time.isAfter(from) }
    }

    companion object {
        const val KIND = "kind"
    }
}

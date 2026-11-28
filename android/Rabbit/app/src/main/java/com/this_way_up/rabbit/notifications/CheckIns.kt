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
import com.this_way_up.rabbit.settings.AppSettings
import com.this_way_up.rabbit.settings.AppSettingsStore
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Optional check-ins after logging (Settings → Reminders): a while after a meal with no insulin logged around it,
 * and after insulin with no meal. They only ask; meals and insulin don't always go together, so the wording never
 * says something was missed or should be done, and Rabbit never suggests a dose.
 *
 * Each is a one-off WorkManager job queued when the first event is logged. When it runs it checks again and stays
 * quiet if the other event has been logged since (or shortly before), if it's turned off, or in quiet hours.
 */
object CheckIns {
    enum class Kind(
        /** Logging this starts the check-in... */
        val after: EventType,
        /** ...which asks about this, and opens the Log Event sheet on it. */
        val asksAbout: EventType,
        @DrawableRes val icon: Int,
        @StringRes val title: Int,
        /** The message, with when the first event was logged. */
        @StringRes val message: Int,
    ) {
        INSULIN_AFTER_MEAL(EventType.MEAL, EventType.INSULIN, R.drawable.insulin_icon, R.string.check_in_title, R.string.check_in_insulin_after_meal),
        MEAL_AFTER_INSULIN(EventType.INSULIN, EventType.MEAL, R.drawable.meal_icon, R.string.check_in_title, R.string.check_in_meal_after_insulin),
        ;

        val workName: String get() = "check-in-${name.lowercase()}"
        val notificationId: Int get() = 2_100 + ordinal

        fun enabled(settings: AppSettings): Boolean = when (this) {
            INSULIN_AFTER_MEAL -> settings.insulinCheckIn
            MEAL_AFTER_INSULIN -> settings.mealCheckIn
        }
    }

    /** How long after the first event the check-in comes. */
    val DELAY: Duration = Duration.ofMinutes(20)
    /** The other event logged this soon before the first one counts too (insulin before a meal, say). */
    val LOOK_BACK: Duration = Duration.ofMinutes(45)

    /**
     * Call after an event is saved. Queues the check-in it starts (replacing an earlier one of the same kind), and
     * cancels a pending check-in that this event answers.
     */
    fun onLogged(context: Context, type: EventType, time: Instant) {
        val app = context.applicationContext
        val settings = AppSettingsStore.getInstance(app).settings.value
        val work = WorkManager.getInstance(app)
        for (kind in Kind.entries) {
            if (kind.asksAbout == type) work.cancelUniqueWork(kind.workName)
            if (kind.after == type && kind.enabled(settings)) {
                work.enqueueUniqueWork(kind.workName, ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<CheckInWorker>()
                        .setInitialDelay(DELAY.toMillis(), TimeUnit.MILLISECONDS)
                        .setInputData(workDataOf(CheckInWorker.KIND to kind.name, CheckInWorker.TIME to time.toEpochMilli()))
                        .build())
            }
        }
    }

    /** Cancels check-ins that have been turned off. */
    fun cancelDisabled(context: Context, settings: AppSettings) {
        val work = WorkManager.getInstance(context)
        for (kind in Kind.entries) if (!kind.enabled(settings)) work.cancelUniqueWork(kind.workName)
    }
}

/** Posts one check-in unless it's no longer needed (see [CheckIns]). */
class CheckInWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val kind = CheckIns.Kind.entries.firstOrNull { it.name == inputData.getString(KIND) } ?: return Result.success()
        val loggedAt = Instant.ofEpochMilli(inputData.getLong(TIME, 0))
        val settings = AppSettingsStore.getInstance(applicationContext).settings.value
        if (!kind.enabled(settings) || settings.isQuiet(LocalTime.now())) return Result.success()

        val log = EventLog.getInstance(applicationContext)
        log.ensureLoaded()
        val from = loggedAt.minus(CheckIns.LOOK_BACK)
        if (log.events.value.any { it.type == kind.asksAbout && !it.time.isBefore(from) }) return Result.success()

        val at = DateTimeFormatter.ofPattern("h:mm a").format(loggedAt.atZone(ZoneId.systemDefault()))
        Notifications.post(applicationContext, kind.notificationId, Notifications.REMINDERS, kind.icon,
            applicationContext.getString(kind.title), applicationContext.getString(kind.message, at), kind.asksAbout)
        return Result.success()
    }

    companion object {
        const val KIND = "kind"
        const val TIME = "time"
    }
}

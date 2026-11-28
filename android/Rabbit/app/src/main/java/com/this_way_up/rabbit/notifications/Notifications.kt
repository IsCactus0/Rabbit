package com.this_way_up.rabbit.notifications

import com.this_way_up.rabbit.R
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.this_way_up.rabbit.MainActivity
import com.this_way_up.rabbit.events.EventType

/**
 * Rabbit's two notification channels and the code that posts to them. Glucose alerts go to [ALERTS] (high
 * importance, so they make a sound and peek); reminders to log go to [REMINDERS] (default importance).
 */
object Notifications {
    const val ALERTS = "glucose_alerts"
    const val REMINDERS = "reminders"

    /** Extra on MainActivity's intent: the [EventType] name the Log Event sheet should open on. */
    const val EXTRA_LOG_TYPE = "com.this_way_up.rabbit.LOG_TYPE"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(ALERTS, context.getString(R.string.notification_channel_alerts), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = context.getString(R.string.notification_channel_alerts_description)
                },
                NotificationChannel(REMINDERS, context.getString(R.string.notification_channel_reminders), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = context.getString(R.string.notification_channel_reminders_description)
                },
            ),
        )
    }

    /** True when Rabbit may post: the Android 13+ permission is granted and notifications aren't turned off. */
    fun allowed(context: Context): Boolean {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return permitted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * Posts a notification that opens Rabbit when tapped; with [logType], straight into the Log Event sheet on that
     * type. Does nothing if notifications aren't allowed.
     */
    fun post(
        context: Context,
        id: Int,
        channel: String,
        @DrawableRes icon: Int,
        title: String,
        text: String,
        logType: EventType? = null,
    ) {
        ensureChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply { logType?.let { putExtra(EXTRA_LOG_TYPE, it.name) } }
        val tap = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setCategory(if (channel == ALERTS) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setPriority(if (channel == ALERTS) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            // Permission withdrawn between the check and the post.
        }
    }
}

package com.this_way_up.rabbit.notifications

import com.this_way_up.rabbit.text.resolve
import android.content.Context
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.health.glucose.GlucoseReading
import com.this_way_up.rabbit.health.glucose.GlucoseTrend
import com.this_way_up.rabbit.health.glucose.glucoseTrend
import com.this_way_up.rabbit.settings.AppSettings
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * The Alerts on the Settings screen, checked whenever new glucose readings arrive. Only a recent reading (the last
 * 15 minutes) can alert, each kind at most once per [REPEAT_AFTER], and quiet hours hold back everything except an
 * urgent low. Rabbit can only alert on readings it has, so alerts depend on a glucose source and on Rabbit running;
 * they're a convenience, not a replacement for your meter's or CGM's own alarms.
 */
object GlucoseAlerts {
    private enum class Kind(val icon: Int) { URGENT_LOW(R.drawable.urgent_icon), LOW(R.drawable.sugar_low_icon), HIGH(R.drawable.sugar_high_icon), RAPID(R.drawable.trending_up_icon) }

    private val FRESH: Duration = Duration.ofMinutes(15)
    private val REPEAT_AFTER: Duration = Duration.ofMinutes(30)
    private val URGENT_REPEAT_AFTER: Duration = Duration.ofMinutes(15)

    fun check(context: Context, readings: List<GlucoseReading>, settings: AppSettings, now: Instant = Instant.now()) {
        val latest = readings.maxByOrNull { it.time } ?: return
        if (Duration.between(latest.time, now) > FRESH) return
        val value = latest.mmolPerLitre
        val unit = settings.glucoseUnit
        val quiet = settings.isQuiet(now.atZone(ZoneId.systemDefault()).toLocalTime())
        val trend = glucoseTrend(readings)

        val reading = unit.withUnit(value).resolve(context)
        val alert: Triple<Kind, String, String>? = when {
            value < AppSettings.URGENT_LOW ->
                Triple(Kind.URGENT_LOW, context.getString(R.string.alert_urgent_low_title, reading), context.getString(R.string.alert_urgent_low_text))
            quiet -> null
            settings.lowAlert && value < settings.targetLow ->
                Triple(Kind.LOW, context.getString(R.string.alert_low_title, reading),
                    context.getString(R.string.alert_low_text, unit.withUnit(settings.targetLow).resolve(context)))
            settings.highAlert && value > settings.targetHigh ->
                Triple(Kind.HIGH, context.getString(R.string.alert_high_title, reading),
                    context.getString(R.string.alert_high_text, unit.withUnit(settings.targetHigh).resolve(context)))
            settings.rapidChangeAlert && trend == GlucoseTrend.RISING_FAST ->
                Triple(Kind.RAPID, context.getString(R.string.alert_rising_title), context.getString(R.string.alert_rising_text, reading))
            settings.rapidChangeAlert && trend == GlucoseTrend.FALLING_FAST ->
                Triple(Kind.RAPID, context.getString(R.string.alert_falling_title), context.getString(R.string.alert_falling_text, reading))
            else -> null
        }
        val (kind, title, text) = alert ?: return

        // Once per reading, and not again for a while.
        val prefs = context.getSharedPreferences("glucose_alerts", Context.MODE_PRIVATE)
        val lastReading = prefs.getLong("${kind.name}.reading", 0)
        val lastPosted = Instant.ofEpochMilli(prefs.getLong("${kind.name}.posted", 0))
        val gap = if (kind == Kind.URGENT_LOW) URGENT_REPEAT_AFTER else REPEAT_AFTER
        if (lastReading == latest.time.toEpochMilli() || Duration.between(lastPosted, now) < gap) return
        prefs.edit()
            .putLong("${kind.name}.reading", latest.time.toEpochMilli())
            .putLong("${kind.name}.posted", now.toEpochMilli())
            .apply()
        Notifications.post(context, 1_000 + kind.ordinal, Notifications.ALERTS, kind.icon, title, text)
    }
}

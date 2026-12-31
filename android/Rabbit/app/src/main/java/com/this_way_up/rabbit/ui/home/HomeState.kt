package com.this_way_up.rabbit.ui.home

import androidx.annotation.StringRes
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.events.IllnessEpisode
import com.this_way_up.rabbit.events.MedicationDose
import com.this_way_up.rabbit.events.TimelineEvent
import com.this_way_up.rabbit.events.TimelineKind
import com.this_way_up.rabbit.health.glucose.GlucosePrediction
import com.this_way_up.rabbit.health.glucose.GlucoseReading
import com.this_way_up.rabbit.health.glucose.GlucoseTrend
import com.this_way_up.rabbit.health.glucose.glucoseTrend
import com.this_way_up.rabbit.settings.AppSettings
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** History shown on the glucose chart. The chart always extends [PREDICTION_HORIZON] past now. */
enum class GlucoseWindow(val duration: Duration, @StringRes val label: Int) {
    THREE_HOURS(Duration.ofHours(3), R.string.window_3_hours),
    SIX_HOURS(Duration.ofHours(6), R.string.window_6_hours),
    TWELVE_HOURS(Duration.ofHours(12), R.string.window_12_hours),
    DAY(Duration.ofHours(24), R.string.window_24_hours),
}

val PREDICTION_HORIZON: Duration = Duration.ofHours(1)

/** The Feeling Better card was put off on [on] for the illness that started at [illnessStart]. */
data class IllnessDismissal(val illnessStart: Instant, val on: LocalDate)

private val GLUCOSE_MARKER_KINDS = setOf(TimelineKind.MEAL, TimelineKind.INSULIN, TimelineKind.MEDICATION, TimelineKind.KETONES,
    TimelineKind.MOOD, TimelineKind.ILLNESS, TimelineKind.NOTE)

/** How many rows Recent Events shows. */
const val RECENT_EVENTS = 4

data class HomeState(
    val today: LocalDate = LocalDate.now(),
    val window: GlucoseWindow = GlucoseWindow.SIX_HOURS,
    /**
     * The last 24 hours from the server, oldest first. Every [GlucoseWindow] is cut from this locally, so changing
     * the window never needs a request.
     */
    val glucoseDay: List<GlucoseReading> = emptyList(),
    /** When [glucoseDay] was last fetched; null until the first fetch succeeds. */
    val glucoseFetchedAt: Instant? = null,
    val glucosePredictions: List<GlucosePrediction> = emptyList(),
    val stepsToday: Long? = null,
    /** From Settings (Step Goal). */
    val stepGoal: Long = AppSettings.DEFAULT_STEP_GOAL,
    val restingHeartRate: Long? = null,
    val lastNightSleep: Duration? = null,
    /** Sleep, workouts and drinks from Health Connect in the last 36 hours, as timeline rows. */
    val sleepEvents: List<TimelineEvent> = emptyList(),
    /** Everything logged from the Log Event sheet, newest first. */
    val loggedEvents: List<TimelineEvent> = emptyList(),
    /** Medications logged before, to offer in the Log Event sheet. */
    val recentMedications: List<MedicationDose> = emptyList(),
    /** The insulin pump's boluses, from the Rabbit server. */
    val pumpEvents: List<TimelineEvent> = emptyList(),
    /** How far the pump's data reaches; it arrives hours late. Null without a pump. */
    val pumpDataUntil: Instant? = null,
    /** Workouts and sleep from Health Connect in the last 36 hours, shaded on the glucose chart. */
    val healthPeriods: List<GlucoseChartPeriod> = emptyList(),
    /** Illness periods from the Log Event sheet (an unresolved one has no end), shaded on the glucose chart. */
    val illnessPeriods: List<GlucoseChartPeriod> = emptyList(),
    /** The illness period that hasn't been resolved, so the Log Event sheet can offer to resolve it. */
    val activeIllness: IllnessEpisode? = null,
    /** "Not yet" on the Feeling Better card: which illness it was, and the day it was tapped. */
    val illnessDismissal: IllnessDismissal? = null,
    /** Health Connect is unavailable or Rabbit lacks read access: the home screen offers to connect. */
    val needsHealthConnect: Boolean = false,
) {
    /** The selected window's readings, up to now. */
    val glucoseReadings: List<GlucoseReading>
        get() {
            val from = Instant.now().minus(window.duration)
            return glucoseDay.filter { !it.time.isBefore(from) }
        }
    /** The newest reading, whichever window is selected. */
    val latestGlucose: GlucoseReading? get() = glucoseDay.lastOrNull()
    val glucoseTrend: GlucoseTrend? get() = glucoseTrend(glucoseDay)

    /**
     * Logged events marked on the glucose chart: meals, insulin (pump boluses too), medication, ketones, mood, illness and notes. Drinks are left
     * out (a smart bottle can log dozens a day) and activity is shown as its workout's shaded region instead.
     */
    val glucoseMarkers: List<TimelineEvent>
        get() = loggedEvents.filter { it.kind in GLUCOSE_MARKER_KINDS } + pumpEvents

    /**
     * The Feeling Better card shows while an illness is unresolved, unless "Not yet" was tapped for this same
     * illness today; it comes back the next day.
     */
    val showIllnessPrompt: Boolean
        get() {
            val illness = activeIllness ?: return false
            val dismissed = illnessDismissal ?: return true
            return dismissed.illnessStart != illness.start || dismissed.on != today
        }

    /** Everything shaded on the glucose chart: illness, sleep and workouts. */
    val chartPeriods: List<GlucoseChartPeriod> get() = illnessPeriods + healthPeriods

    /** Newest first: logged events, pump boluses and sleep together. */
    val recentEvents: List<TimelineEvent>
        get() = (loggedEvents + pumpEvents + sleepEvents).sortedByDescending { it.time }.take(RECENT_EVENTS)
}

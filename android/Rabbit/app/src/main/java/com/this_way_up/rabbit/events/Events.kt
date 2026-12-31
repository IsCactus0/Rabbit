package com.this_way_up.rabbit.events

import androidx.annotation.StringRes
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.food.amountText
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.food.MealCategory
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.health.ExerciseMeasurement
import com.this_way_up.rabbit.health.HydrationMeasurement
import com.this_way_up.rabbit.health.MeasurementHistory
import com.this_way_up.rabbit.health.MeasurementSource
import com.this_way_up.rabbit.health.MeasurementType
import com.this_way_up.rabbit.health.SleepMeasurement
import com.this_way_up.rabbit.health.exerciseLabel
import com.this_way_up.rabbit.health.write.PendingHealthWrite
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.joined
import com.this_way_up.rabbit.text.plural
import com.this_way_up.rabbit.text.raw
import com.this_way_up.rabbit.text.text
import java.time.Duration
import java.time.Instant
import java.util.Locale

/** What the Log Event sheet asks for under the type chips. */
enum class EventInput {
    /** A number (carbs, units, millilitres, minutes, mmol/L). */
    NUMBER,
    /** Free text. */
    TEXT,
    /** One of the [Mood]s, plus an optional description. */
    MOOD,
    /** A medication or supplement: its name, strength, amount, unit and time. */
    MEDICATION,
    /** Starts an illness period (with an optional description), or resolves the active one. */
    ILLNESS,
}

/** What the Log Event sheet can record, in the order of its list. Wording in strings.xml (event_*). */
enum class EventType(
    @StringRes val chip: Int,
    /** Shown under the input. */
    @StringRes val hint: Int,
    @StringRes val placeholder: Int,
    val input: EventInput,
) {
    MEAL(R.string.event_meal, R.string.event_meal_hint, R.string.event_meal_placeholder, EventInput.NUMBER),
    INSULIN(R.string.event_insulin, R.string.event_insulin_hint, R.string.event_insulin_placeholder, EventInput.NUMBER),
    MEDICATION(R.string.event_medication, R.string.event_medication_hint, R.string.medication_name_placeholder, EventInput.MEDICATION),
    WATER(R.string.event_water, R.string.event_water_hint, R.string.event_water_placeholder, EventInput.NUMBER),
    ACTIVITY(R.string.event_activity, R.string.event_activity_hint, R.string.event_activity_placeholder, EventInput.NUMBER),
    KETONES(R.string.event_ketones, R.string.event_ketones_hint, R.string.event_ketones_placeholder, EventInput.NUMBER),
    MOOD(R.string.event_mood, R.string.event_mood_hint, R.string.event_mood_placeholder, EventInput.MOOD),
    ILLNESS(R.string.event_illness, R.string.event_illness_hint, R.string.event_illness_placeholder, EventInput.ILLNESS),
    NOTE(R.string.event_note, R.string.event_note_hint, R.string.event_note_placeholder, EventInput.TEXT),
    ;

    val numeric: Boolean get() = input == EventInput.NUMBER
}

/** The moods a check-in can record, from most to least positive (the order the sheet shows them in). */
enum class Mood(@StringRes val label: Int) {
    HAPPY(R.string.mood_happy),
    CONTENT(R.string.mood_content),
    CALM(R.string.mood_calm),
    NEUTRAL(R.string.mood_neutral),
    TIRED(R.string.mood_tired),
    SAD(R.string.mood_sad),
    FRUSTRATED(R.string.mood_frustrated),
    ANGRY(R.string.mood_angry),
}

/** An illness event either starts a period or resolves the one that's active. */
enum class IllnessPhase { STARTED, RESOLVED }

/** What the sheet hands over to save: [amount] for numeric types, [note] for text, [mood] and [illness] for theirs. */
data class EventDraft(
    val type: EventType,
    val amount: Double? = null,
    val note: String? = null,
    val mood: Mood? = null,
    val illness: IllnessPhase? = null,
    /** Activity only: the Health Connect exercise type it's saved as (see ExerciseCategory.loggedExerciseType). */
    val exerciseType: Int? = null,
    /** Medication only: what was taken. */
    val medication: MedicationDose? = null,
    /** When it happened, for types that ask. Null means when it's saved. */
    val time: Instant? = null,
)

/**
 * One entry from the Log Event sheet. Each type is its own class with its own fields (and its own Room table, see
 * StoredEvents.kt), so a type can gain fields without affecting the others.
 *
 * Water and activity aren't events: they're saved to Health Connect (ManualHealthLog) and come back as hydration and
 * exercise records, marked as manual entries from Rabbit.
 */
sealed interface LoggedEvent {
    val id: String
    val time: Instant
    val type: EventType
}

/** An estimated meal. */
data class MealEvent(val entry: MealEntry) : LoggedEvent {
    override val id: String get() = entry.id
    override val time: Instant get() = entry.time
    override val type get() = EventType.MEAL
}

/** Insulin entered by hand. */
data class InsulinEvent(override val id: String, override val time: Instant, val units: Double, val note: String? = null) :
    LoggedEvent { override val type get() = EventType.INSULIN }

/** A blood ketone reading. */
data class KetoneEvent(override val id: String, override val time: Instant, val mmolPerLiter: Double, val note: String? = null) :
    LoggedEvent { override val type get() = EventType.KETONES }

/** A mood check-in, with optional words. */
data class MoodEvent(override val id: String, override val time: Instant, val mood: Mood, val note: String? = null) :
    LoggedEvent { override val type get() = EventType.MOOD }

/** The start or end of an illness period; a start's [note] describes the symptoms. */
data class IllnessEvent(override val id: String, override val time: Instant, val phase: IllnessPhase, val note: String? = null) :
    LoggedEvent { override val type get() = EventType.ILLNESS }

/** A free-text timeline note. */
data class NoteEvent(override val id: String, override val time: Instant, val text: String) :
    LoggedEvent { override val type get() = EventType.NOTE }

/**
 * The event this draft describes, or null when it's missing its type's value (the sheet doesn't allow that) or isn't
 * an event (water and activity go to Health Connect).
 */
fun EventDraft.toEvent(id: String, time: Instant): LoggedEvent? {
    val words = note?.trim()?.takeIf { it.isNotEmpty() }
    return when (type) {
        // Meals are meal entries with their own nutrition snapshot (food/), built by the meal composer.
        EventType.MEAL -> null
        EventType.INSULIN -> amount?.let { InsulinEvent(id, time, it, words) }
        EventType.MEDICATION -> medication?.let { MedicationEvent(id, time, it, words) }
        EventType.KETONES -> amount?.let { KetoneEvent(id, time, it, words) }
        EventType.MOOD -> mood?.let { MoodEvent(id, time, it, words) }
        EventType.ILLNESS -> illness?.let { IllnessEvent(id, time, it, words) }
        EventType.NOTE -> words?.let { NoteEvent(id, time, it) }
        EventType.WATER, EventType.ACTIVITY -> null
    }
}

/** Everything that can appear on the timeline: logged events plus sleep from Health Connect. */
enum class TimelineKind { MEAL, INSULIN, MEDICATION, WATER, ACTIVITY, KETONES, MOOD, ILLNESS, NOTE, SLEEP }

/**
 * One timeline row: "Lunch • 45g carbs", "Manual meal entry.", at [time]. Mood rows carry their [mood]'s icon. The
 * text is [UiText] (resolved on screen), so rows can be built without a context.
 */
data class TimelineEvent(
    val id: String,
    val kind: TimelineKind,
    val title: UiText,
    val detail: UiText?,
    val subtitle: UiText,
    val time: Instant,
    val mood: Mood? = null,
    /** Meals: the category it was logged as, which picks its icon (breakfast, lunch, dinner, snack). */
    val mealCategory: MealCategory? = null,
    /** Meals: the recorded nutrition beyond carbs, for the chart's marker ("12g protein · 8g fat"). */
    val nutrition: UiText? = null,
)

/** A period of illness from its start event to its resolve event; [end] is null while it's still active. */
data class IllnessEpisode(val start: Instant, val end: Instant?, val note: String?) {
    fun duration(now: Instant): Duration = Duration.between(start, end ?: now)
    fun overlaps(from: Instant, to: Instant): Boolean = start < to && (end ?: to) > from
}

/** Illness periods, oldest first, pairing each start with the next resolve. A second start while one is active is ignored. */
fun illnessEpisodes(events: List<LoggedEvent>): List<IllnessEpisode> {
    val episodes = mutableListOf<IllnessEpisode>()
    var open: IllnessEvent? = null
    for (e in events.filterIsInstance<IllnessEvent>().sortedBy { it.time }) {
        val started = open
        when (e.phase) {
            IllnessPhase.RESOLVED -> if (started != null) {
                episodes += IllnessEpisode(started.time, e.time, started.note)
                open = null
            }
            else -> if (started == null) open = e
        }
    }
    open?.let { episodes += IllnessEpisode(it.time, null, it.note) }
    return episodes
}

/** The illness period that hasn't been resolved yet, if any. */
fun activeIllness(events: List<LoggedEvent>): IllnessEpisode? = illnessEpisodes(events).lastOrNull { it.end == null }

/** Logged events as timeline rows, newest first. A resolved illness says how long it lasted. */
fun timeline(events: List<LoggedEvent>): List<TimelineEvent> {
    val episodes = illnessEpisodes(events)
    return events.sortedByDescending { it.time }.map { e ->
        if (e is IllnessEvent && e.phase == IllnessPhase.RESOLVED) {
            val episode = episodes.firstOrNull { it.end == e.time }
            TimelineEvent(e.id, TimelineKind.ILLNESS, text(R.string.timeline_illness_resolved),
                episode?.let { text(R.string.timeline_illness_lasted, spanText(it.duration(e.time))) },
                episode?.note?.let(::raw) ?: text(R.string.timeline_illness_resolved_subtitle), e.time)
        } else e.toTimeline()
    }
}

fun LoggedEvent.toTimeline(): TimelineEvent = when (this) {
    is MealEvent -> TimelineEvent(id, TimelineKind.MEAL, entry.title,
        amountText(entry.carbohydrate, Nutrient.CARBOHYDRATE, entry.totals.isIncomplete(Nutrient.CARBOHYDRATE))
            ?.let { text(R.string.timeline_carbs, it) },
        mealSubtitle(entry), time,
        nutrition = listOf(Nutrient.PROTEIN, Nutrient.FAT)
            .mapNotNull { n -> amountText(entry.totals[n], n, entry.totals.isIncomplete(n))?.let { text(R.string.timeline_nutrient, it, text(n.inline)) } }
            .joined(),
        mealCategory = entry.category)
    is InsulinEvent -> TimelineEvent(id, TimelineKind.INSULIN, text(R.string.timeline_insulin),
        plural(R.plurals.timeline_insulin_units, if (units == 1.0) 1 else 2, formatAmount(units)),
        note?.let(::raw) ?: text(R.string.timeline_insulin_subtitle), time)
    is MedicationEvent -> TimelineEvent(id, TimelineKind.MEDICATION, raw(dose.name), dose.amountText(),
        listOfNotNull(dose.strength?.let { text(R.string.timeline_medication_strength, it) }, note?.let(::raw)).joined()
            ?: text(R.string.timeline_medication_subtitle), time)
    is KetoneEvent -> TimelineEvent(id, TimelineKind.KETONES, text(R.string.timeline_ketones),
        text(R.string.timeline_ketones_value, ketoneText(mmolPerLiter)),
        note?.let(::raw) ?: text(R.string.timeline_ketones_subtitle), time)
    is MoodEvent -> TimelineEvent(id, TimelineKind.MOOD, text(R.string.timeline_mood), text(mood.label),
        note?.let(::raw) ?: text(R.string.timeline_mood_subtitle), time, mood = mood)
    is IllnessEvent ->
        if (phase == IllnessPhase.RESOLVED) TimelineEvent(id, TimelineKind.ILLNESS, text(R.string.timeline_illness_resolved), null,
            text(R.string.timeline_illness_resolved_subtitle), time)
        else TimelineEvent(id, TimelineKind.ILLNESS, text(R.string.timeline_illness_started), null,
            note?.let(::raw) ?: text(R.string.timeline_illness_started_subtitle), time)
    is NoteEvent -> TimelineEvent(id, TimelineKind.NOTE, text(R.string.timeline_note), null, raw(text), time)
}

/** What a meal was: its foods ("Toast, Butter"), else its notes, else how it was entered. */
fun mealSubtitle(entry: MealEntry): UiText = when {
    entry.items.isNotEmpty() -> raw(entry.items.joinToString(", ") { it.name }.let { if (it.length > 60) it.take(57) + "…" else it })
    !entry.notes.isNullOrBlank() -> raw(entry.notes)
    else -> text(R.string.timeline_meal_quick)
}

/** Ketone readings to one decimal place, or two under 0.1: "0.4", "1.2", "0.05". */
fun ketoneText(value: Double): String =
    String.format(Locale.getDefault(), if (value > 0 && value < 0.1) "%.2f" else "%.1f", value)

/** "3 days", "1 day", or "5h 20m" under a day. */
fun spanText(duration: Duration): UiText {
    val days = duration.toDays()
    return if (days >= 1) plural(R.plurals.duration_days, days.toInt()) else durationText(duration)
}

/**
 * Sleep sessions as timeline rows, at the time they ended. When several apps recorded the same night, only the
 * longest of the overlapping sessions is kept.
 */
fun sleepTimeline(sessions: List<SleepMeasurement>, now: Instant): List<TimelineEvent> {
    val kept = mutableListOf<SleepMeasurement>()
    for (session in sessions.filter { !it.end.isAfter(now) }.sortedByDescending { Duration.between(it.start, it.end) }) {
        if (kept.none { it.start < session.end && session.start < it.end }) kept += session
    }
    return kept.map {
        TimelineEvent("sleep-${it.source.packageName}-${it.source.recordId}", TimelineKind.SLEEP, text(R.string.timeline_sleep),
            durationText(it.asleepDuration), text(R.string.timeline_sleep_subtitle), it.end)
    }
}

/**
 * Everything from Health Connect that belongs on the timeline: sleep (see [sleepTimeline]), workouts and drinks.
 * Nothing that hasn't finished by [now] is shown.
 */
fun healthTimeline(history: MeasurementHistory, now: Instant): List<TimelineEvent> =
    sleepTimeline(history.sleep, now) + exerciseTimeline(history.exercise, now) + hydrationTimeline(history.hydration, now)

/** Workouts at the time they ended: "Running • 32m · 5.2 km · 310 kcal", "Recorded by Samsung Health." */
fun exerciseTimeline(sessions: List<ExerciseMeasurement>, now: Instant): List<TimelineEvent> =
    sessions.filter { !it.end.isAfter(now) }.map {
        TimelineEvent("exercise-${it.source.packageName}-${it.source.recordId}", TimelineKind.ACTIVITY,
            exerciseLabel(it.exerciseType, it.title),
            listOfNotNull(durationText(it.duration), it.distanceMeters?.let(::distanceText), it.energyKilocalories?.let(::energyText))
                .joined(),
            it.notes?.takeIf { n -> n.isNotBlank() }?.let(::raw)
                ?: if (it.source.fromRabbit) text(R.string.timeline_logged_in_rabbit)
                else text(R.string.timeline_recorded_by, sourceName(it.source.packageName)), it.end)
    }

/**
 * Drinks from Health Connect: "Hydration • 350ml". A smart bottle can report every sip, so drinks from the same app
 * less than [DRINK_GAP] apart are shown as one row, at the last one's time.
 */
fun hydrationTimeline(drinks: List<HydrationMeasurement>, now: Instant): List<TimelineEvent> {
    val rows = mutableListOf<TimelineEvent>()
    for ((app, fromApp) in drinks.filter { !it.end.isAfter(now) }.groupBy { it.source.packageName }) {
        var group = mutableListOf<HydrationMeasurement>()
        fun flush() {
            val last = group.lastOrNull() ?: return
            val total = group.sumOf { it.volumeMilliliters }
            rows += TimelineEvent("hydration-$app-${last.source.recordId}", TimelineKind.WATER, text(R.string.timeline_hydration),
                text(R.string.timeline_hydration_volume, formatAmount(Math.round(total).toDouble())),
                when {
                    app == MeasurementSource.RABBIT_PACKAGE ->
                        if (group.size > 1) plural(R.plurals.timeline_drinks_logged_in_rabbit, group.size)
                        else text(R.string.timeline_logged_in_rabbit)
                    group.size > 1 -> plural(R.plurals.timeline_drinks_from, group.size, group.size, sourceName(app))
                    else -> text(R.string.timeline_drink_from, sourceName(app))
                }, last.end)
            group = mutableListOf()
        }
        for (drink in fromApp.sortedBy { it.end }) {
            val previous = group.lastOrNull()
            if (previous != null && Duration.between(previous.end, drink.start) > DRINK_GAP) flush()
            group += drink
        }
        flush()
    }
    return rows
}

private val DRINK_GAP: Duration = Duration.ofMinutes(30)

/** Drinks and activity logged in Rabbit that Health Connect doesn't have yet (no write permission, or offline). */
fun pendingTimeline(writes: List<PendingHealthWrite>): List<TimelineEvent> = writes.mapNotNull { w ->
    val waiting = text(R.string.timeline_waiting_for_health_connect)
    when (w.kind) {
        MeasurementType.HYDRATION.id -> TimelineEvent("pending-${w.id}", TimelineKind.WATER, text(R.string.timeline_hydration),
            w.volumeMilliliters?.let { text(R.string.timeline_hydration_volume, formatAmount(Math.round(it).toDouble())) }, waiting, w.end)
        MeasurementType.EXERCISE.id -> TimelineEvent("pending-${w.id}", TimelineKind.ACTIVITY,
            w.title?.let(::raw) ?: text(R.string.timeline_activity), durationText(Duration.between(w.start, w.end)), waiting, w.end)
        else -> null
    }
}

/** A friendly name for the app that wrote a record (its package name's last part for apps Rabbit doesn't know). */
private fun sourceName(packageName: String): UiText = when (packageName) {
    "com.sec.android.app.shealth" -> text(R.string.source_samsung_health)
    "com.google.android.apps.fitness" -> text(R.string.source_google_fit)
    "com.google.android.apps.healthdata" -> text(R.string.source_health_connect)
    MeasurementSource.RABBIT_PACKAGE -> text(R.string.source_rabbit)
    else -> raw(packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() })
}

/** "5.2 km", or "850 m" under a kilometre. */
fun distanceText(meters: Double): UiText =
    if (meters < 1_000) text(R.string.distance_metres, Math.round(meters).toInt())
    else text(R.string.distance_kilometres, String.format(Locale.getDefault(), "%.1f", meters / 1_000))

/** "310 kcal". */
fun energyText(kilocalories: Double): UiText = text(R.string.energy_kilocalories, Math.round(kilocalories).toInt())

/** "7h 20m", or "45m" under an hour. */
fun durationText(duration: Duration): UiText {
    val minutes = duration.toMinutes().coerceAtLeast(0).toInt()
    return if (minutes < 60) text(R.string.duration_minutes, minutes) else text(R.string.duration_hours_minutes, minutes / 60, minutes % 60)
}

/** "45", "4.5": whole numbers without a decimal point. */
private fun formatAmount(value: Double): String =
    if (value == Math.floor(value) && !value.isInfinite()) value.toLong().toString()
    else String.format(Locale.getDefault(), "%.1f", value)

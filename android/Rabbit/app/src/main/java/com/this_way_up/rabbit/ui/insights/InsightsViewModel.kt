package com.this_way_up.rabbit.ui.insights

import com.this_way_up.rabbit.settings.UiPreferences
import com.this_way_up.rabbit.data.remote.MAX_GLUCOSE_HOURS
import com.this_way_up.rabbit.health.glucose.GlucoseReading
import com.this_way_up.rabbit.health.glucose.RabbitGlucoseRepository
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.this_way_up.rabbit.events.EventLog
import com.this_way_up.rabbit.events.IllnessEpisode
import com.this_way_up.rabbit.events.LoggedEvent
import com.this_way_up.rabbit.events.KetoneEvent
import com.this_way_up.rabbit.events.MealEvent
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.events.Mood
import com.this_way_up.rabbit.events.MoodEvent
import com.this_way_up.rabbit.events.illnessEpisodes
import com.this_way_up.rabbit.health.*
import com.this_way_up.rabbit.health.local.LocalMeasurementStore
import com.this_way_up.rabbit.health.local.RabbitDatabase
import com.this_way_up.rabbit.ui.charts.lttb
import com.this_way_up.rabbit.settings.AppSettings
import com.this_way_up.rabbit.settings.AppSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The range chips at the top of Insights. */
enum class InsightsRange(val days: Int, @androidx.annotation.StringRes val label: Int) {
    WEEK(7, com.this_way_up.rabbit.R.string.window_7_days),
    FORTNIGHT(14, com.this_way_up.rabbit.R.string.window_14_days),
    MONTH(30, com.this_way_up.rabbit.R.string.window_30_days),
}

/**
 * The Heart Rate card's timescale, and how many points its line keeps: about one every 4 dp across the chart,
 * which keeps the shape (LTTB keeps the peaks and dips) without the jagged look of every sample.
 */
enum class HeartRateWindow(
    @androidx.annotation.StringRes val label: Int,
    val span: Duration,
    val points: Int,
    @androidx.annotation.StringRes val rangeLabel: Int,
) {
    THREE_HOURS(com.this_way_up.rabbit.R.string.window_3_hours, Duration.ofHours(3), 60, com.this_way_up.rabbit.R.string.heart_rate_ranges_5_minutes),
    DAY(com.this_way_up.rabbit.R.string.window_24_hours, Duration.ofHours(24), 48, com.this_way_up.rabbit.R.string.heart_rate_ranges_30_minutes),
    WEEK(com.this_way_up.rabbit.R.string.window_7_days, Duration.ofDays(7), 24, com.this_way_up.rabbit.R.string.heart_rate_ranges_daily),
}

/** One bar of the heart-rate range view: the lowest, highest and mean beats per minute in [start]..[end]. */
data class HeartRateRange(val start: Instant, val end: Instant, val minimum: Long?, val maximum: Long?, val average: Long?)

/** A workout on the Exercise card: from Health Connect, or an Activity entry logged in the sheet ([logged]). */
data class Workout(
    val start: Instant,
    val end: Instant,
    val label: com.this_way_up.rabbit.text.UiText,
    val category: ExerciseCategory,
    val kilocalories: Double?,
    val meters: Double?,
    val logged: Boolean,
) {
    val minutes: Long get() = Duration.between(start, end).toMinutes()
}

/** A drink on the Water card: from Health Connect (e.g. a smart bottle) or logged in the sheet ([logged]). */
data class Drink(val time: Instant, val milliliters: Double, val logged: Boolean)

/** One day of the Exercise and Water cards. */
data class ActivityDay(val date: LocalDate, val workouts: List<Workout>, val drinks: List<Drink>) {
    val exerciseMinutes: Long get() = workouts.sumOf { it.minutes }
    val waterMilliliters: Double get() = drinks.sumOf { it.milliliters }
}

/** One night's main sleep, split into the design's four stages. */
data class NightSleep(val asleep: Duration, val deep: Duration, val light: Duration, val rem: Duration, val awake: Duration)

/** One full day's figures. Null where there's no data (or Health Connect can't be read, for steps). */
data class DayFigures(
    val date: LocalDate,
    val steps: Long?,
    /** The main sleep that ended this morning. */
    val sleep: NightSleep?,
    val restingHeartRate: Long?,
)

/** A heart rate chart's line, already thinned for drawing, plus figures from every sample. */
data class HeartRateSeries(
    val start: Instant,
    val end: Instant,
    val points: List<HeartRateSample> = emptyList(),
    val minimum: Long? = null,
    val maximum: Long? = null,
    /** Every bucket of the window in order (5 minutes, 30 minutes or a day); empty buckets have null figures. */
    val ranges: List<HeartRateRange> = emptyList(),
)

/** One blood ketone reading from the Log Event sheet, in mmol/L. */
data class KetoneReading(val time: Instant, val value: Double)

/** One mood check-in from the Log Event sheet. */
data class MoodCheckIn(val time: Instant, val mood: Mood, val note: String?)

/**
 * Ketones, mood and illness from the Log Event sheet, over the selected range: from the start of its first day
 * up to [end] (now, when worked out), so today's entries count too. Lists are oldest first.
 */
data class EventInsights(
    val start: Instant = Instant.EPOCH,
    val end: Instant = Instant.EPOCH,
    val ketones: List<KetoneReading> = emptyList(),
    /** The most recent reading, from any time. */
    val latestKetone: KetoneReading? = null,
    val moods: List<MoodCheckIn> = emptyList(),
    /** Illness periods that overlap the range, including one still active. */
    val illness: List<IllnessEpisode> = emptyList(),
) {
    val moodCounts: Map<Mood, Int> get() = moods.groupingBy { it.mood }.eachCount()
}

/** Picks the range's ketone readings, mood check-ins and illness periods out of everything logged. */
fun eventInsights(events: List<LoggedEvent>, range: InsightsRange, today: LocalDate, now: Instant, zone: ZoneId): EventInsights {
    val start = today.minusDays(range.days.toLong()).atStartOfDay(zone).toInstant()
    val ketones = events.filterIsInstance<KetoneEvent>()
        .map { KetoneReading(it.time, it.mmolPerLiter) }
        .sortedBy { it.time }
    return EventInsights(
        start = start,
        end = now,
        ketones = ketones.filter { it.time >= start && !it.time.isAfter(now) },
        latestKetone = ketones.lastOrNull { !it.time.isAfter(now) },
        moods = events.filterIsInstance<MoodEvent>().filter { it.time >= start && !it.time.isAfter(now) }
            .map { MoodCheckIn(it.time, it.mood, it.note) }
            .sortedBy { it.time },
        illness = illnessEpisodes(events).filter { it.overlaps(start, now) },
    )
}

data class InsightsState(
    val today: LocalDate = LocalDate.now(),
    val range: InsightsRange = InsightsRange.WEEK,
    val heartRateWindow: HeartRateWindow = HeartRateWindow.DAY,
    /** The range's full days, oldest first (today is left out; its totals aren't complete). */
    val days: List<DayFigures> = emptyList(),
    /** The heart rate line for each timescale, all worked out together so switching is instant. */
    val heartRateSeries: Map<HeartRateWindow, HeartRateSeries> = emptyMap(),
    /** The mean of every heart rate sample in the range. */
    val averageHeartRate: Long? = null,
    /** Ketones, mood and illness logged from the Log Event sheet. */
    val events: EventInsights = EventInsights(),
    /** The range's days including today, oldest first, for the Exercise and Water cards. */
    val activityDays: List<ActivityDay> = emptyList(),
    /** From Settings (Water Goal), in millilitres. */
    val waterGoal: Long = AppSettings.DEFAULT_WATER_GOAL,
    /** From Settings (Step Goal). */
    val stepGoal: Long = AppSettings.DEFAULT_STEP_GOAL,
    /** Glucose Trends, from the Rabbit server's readings for the range (days including today). */
    val glucose: GlucoseInsights = GlucoseInsights(),
    /** Logged meals over the range (days including today), with glucose after each from [glucose]'s readings. */
    val food: FoodInsights = FoodInsights(),
    /** False when no Rabbit server is set up, so the card can say where glucose comes from. */
    val glucoseConfigured: Boolean = true,
    /** From Settings (Target Range), in mmol/L. */
    val targetLow: Double = AppSettings.DEFAULT_TARGET_LOW,
    val targetHigh: Double = AppSettings.DEFAULT_TARGET_HIGH,
    val loaded: Boolean = false,
) {
    val heartRate: HeartRateSeries?
        get() = heartRateSeries[heartRateWindow]

    val averageSleep: Duration?
        get() = days.mapNotNull { it.sleep?.asleep }.takeIf { it.isNotEmpty() }
            ?.let { nights -> nights.fold(Duration.ZERO, Duration::plus).dividedBy(nights.size.toLong()) }

    val averageSteps: Long?
        get() = days.mapNotNull { it.steps }.takeIf { it.isNotEmpty() }?.let { it.sum() / it.size }

    val totalSteps: Long? get() = days.mapNotNull { it.steps }.takeIf { it.isNotEmpty() }?.sum()

    val daysAtGoal: Int get() = days.count { (it.steps ?: 0) >= stepGoal }

    /** The most recent day with a resting estimate. */
    val latestResting: Long? get() = days.lastOrNull { it.restingHeartRate != null }?.restingHeartRate
}

/** Opening Insights again within this long reuses what's already shown. */
private val FRESH_FOR: Duration = Duration.ofMinutes(1)

/**
 * Insights over 7, 14 or 30 days: daily steps from one Health Connect aggregate call, sleep stages and heart rate
 * from the local archive. The work runs off the main thread and the charts get pre-thinned lines, so the screen
 * only draws. Ketones, mood and illness come from events logged on the device. Glucose comes from the Rabbit server
 * (one request per refresh for the whole range).
 */
class InsightsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = HealthRepository(application)
    private val database = RabbitDatabase.getInstance(application)
    private val localStore = LocalMeasurementStore(database)
    private var job: Job? = null
    private var lastRefresh: Instant? = null
    private val eventLog = EventLog.getInstance(application)
    private var logged: List<LoggedEvent> = emptyList()
    private val settings = AppSettingsStore.getInstance(application).settings
    // Workouts and drinks from Health Connect, kept so logged entries can be merged in when they change.
    private var healthWorkouts: List<ExerciseMeasurement> = emptyList()
    private var healthDrinks: List<HydrationMeasurement> = emptyList()
    private val glucoseSource = RabbitGlucoseRepository(settings)
    // The last glucose readings fetched, kept so a target range change recomputes without a request.
    private var glucoseReadings: List<GlucoseReading> = emptyList()

    private val uiPrefs = UiPreferences.getInstance(application)
    var state by mutableStateOf(InsightsState(
        range = uiPrefs.get(UiPreferences.INSIGHTS_RANGE, InsightsRange.WEEK),
        heartRateWindow = uiPrefs.get(UiPreferences.HEART_RATE_WINDOW, HeartRateWindow.DAY)))
        private set

    init {
        viewModelScope.launch {
            settings.collect {
                val targetsChanged = it.targetLow != state.targetLow || it.targetHigh != state.targetHigh
                state = state.copy(stepGoal = it.stepGoal, waterGoal = it.waterGoal, targetLow = it.targetLow,
                    targetHigh = it.targetHigh, glucoseConfigured = it.serverConfigured)
                if (targetsChanged) state = state.copy(glucose = glucoseFor(state.range, LocalDate.now()))
            }
        }
        viewModelScope.launch {
            eventLog.ensureLoaded()
            eventLog.events.collect { events ->
                logged = events
                state = state.copy(events = eventsFor(state.range, LocalDate.now()), activityDays = activityFor(state.range, LocalDate.now()),
                    food = foodFor(state.range, LocalDate.now()))
            }
        }
        viewModelScope.launch {
            database.measurements().observeLastChange()
                .distinctUntilChanged()
                .conflate()
                .catch { }
                .collect {
                    refresh()
                    delay(1_000)
                }
        }
    }

    /** Call when Insights opens. Skips the work if the figures are under a minute old and still for today. */
    fun refreshNow() {
        val last = lastRefresh
        if (last != null && Duration.between(last, Instant.now()) < FRESH_FOR && state.today == LocalDate.now()) return
        restart()
    }

    fun selectRange(range: InsightsRange) {
        if (range == state.range) return
        uiPrefs.put(UiPreferences.INSIGHTS_RANGE, range)
        state = state.copy(range = range, events = eventsFor(range, LocalDate.now()), activityDays = activityFor(range, LocalDate.now()),
            glucose = glucoseFor(range, LocalDate.now()), food = foodFor(range, LocalDate.now()))
        restart()
    }

    fun selectHeartRateWindow(window: HeartRateWindow) {
        uiPrefs.put(UiPreferences.HEART_RATE_WINDOW, window)
        state = state.copy(heartRateWindow = window)
    }

    /** Glucose Trends for the range's days including today, from the readings last fetched. */
    private fun glucoseFor(range: InsightsRange, today: LocalDate): GlucoseInsights {
        val dates = (range.days - 1 downTo 0).map { today.minusDays(it.toLong()) }
        val s = settings.value
        return glucoseInsights(glucoseReadings, dates, s.targetLow, s.targetHigh, ZoneId.systemDefault())
    }

    /** The Food card's daily totals: logged meals over the range's days including today (After Meals comes from the server). */
    private fun foodFor(range: InsightsRange, today: LocalDate): FoodInsights {
        val dates = (range.days - 1 downTo 0).map { today.minusDays(it.toLong()) }
        val meals = logged.filterIsInstance<MealEvent>().map { it.entry }.filter { it.deletedAt == null }.map { entry ->
            FoodMeal(
                id = entry.id,
                time = entry.time,
                title = entry.title,
                carbohydrate = entry.totals[Nutrient.CARBOHYDRATE],
                carbohydrateIncomplete = entry.totals.isIncomplete(Nutrient.CARBOHYDRATE),
                caffeine = entry.totals[Nutrient.CAFFEINE],
                caffeineIncomplete = entry.totals.isIncomplete(Nutrient.CAFFEINE),
            )
        }
        return foodInsights(meals, dates, Instant.now(), ZoneId.systemDefault())
    }

    private fun eventsFor(range: InsightsRange, today: LocalDate): EventInsights =
        eventInsights(logged, range, today, Instant.now(), ZoneId.systemDefault())

    /** The range's days up to today, with Health Connect workouts and drinks merged with logged ones. */
    private fun activityFor(range: InsightsRange, today: LocalDate): List<ActivityDay> {
        val zone = ZoneId.systemDefault()
        val dates = (range.days - 1 downTo 0).map { today.minusDays(it.toLong()) }
        val workouts = healthWorkouts.map {
            Workout(it.start, it.end, exerciseLabel(it.exerciseType, it.title), exerciseCategory(it.exerciseType),
                it.energyKilocalories, it.distanceMeters, logged = it.source.manual)
        }
        // Drinks and activity logged in Rabbit are Health Connect records too, marked as manual entries.
        val drinks = healthDrinks.map { Drink(it.end, it.volumeMilliliters, logged = it.source.manual) }
        val workoutsByDay = workouts.groupBy { it.start.atZone(zone).toLocalDate() }
        val drinksByDay = drinks.groupBy { it.time.atZone(zone).toLocalDate() }
        return dates.map { date ->
            ActivityDay(date, workoutsByDay[date].orEmpty().sortedBy { it.start }, drinksByDay[date].orEmpty().sortedBy { it.time })
        }
    }

    private fun restart() {
        job?.cancel()
        job = viewModelScope.launch { refresh() }
    }

    private suspend fun refresh() {
        val range = state.range
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val today = LocalDate.now(zone)
        val dates = (range.days downTo 1).map { today.minusDays(it.toLong()) }
        // Heart rate covers the range and, for the 7-day chart, at least a week.
        val weekAgo = today.minusDays(7)
        val first = (if (dates.first().isBefore(weekAgo)) dates.first() else weekAgo).atStartOfDay(zone).toInstant()

        val result = coroutineScope {
            val steps = async {
                try {
                    val ready = repository.availability == HealthAvailability.AVAILABLE && repository.hasReadPermissions()
                    if (ready) repository.dailySteps(dates.first(), dates.last()) else null
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            }
            // Noon the day before, so the first night is read whole.
            val history = async {
                try { localStore.read(MeasurementRange(first.minus(Duration.ofHours(12)), now)) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            }
            // The whole range in one request; null if the server can't be reached (the last figures stay).
            val glucose = async {
                try { glucoseSource.lastHours(glucoseHoursSince(today.minusDays(range.days - 1L), now, zone).coerceAtMost(MAX_GLUCOSE_HOURS)) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            }
            val dailySteps = steps.await()
            val records = history.await()
            glucose.await()?.let { glucoseReadings = it }
            if (records != null) {
                healthWorkouts = records.exercise
                healthDrinks = records.hydration
            }
            withContext(Dispatchers.Default) { compute(dates, dailySteps, records, first, now, zone) }
        }
        if (state.range == range) {
            state = state.copy(
                today = today,
                days = result.days,
                heartRateSeries = result.heartRate,
                averageHeartRate = result.average,
                events = eventsFor(range, today),
                activityDays = activityFor(range, today),
                glucose = glucoseFor(range, today),
                food = foodFor(range, today),
                glucoseConfigured = glucoseSource.configured,
                loaded = true,
            )
            lastRefresh = now
        }
    }

    private class Computed(val days: List<DayFigures>, val heartRate: Map<HeartRateWindow, HeartRateSeries>, val average: Long?)

    private fun compute(
        dates: List<LocalDate>,
        dailySteps: Map<LocalDate, Long>?,
        records: MeasurementHistory?,
        first: Instant,
        now: Instant,
        zone: ZoneId,
    ): Computed {
        val samples = records?.heartRates.orEmpty().flatMap { it.samples }
            .filter { it.time >= first && !it.time.isAfter(now) }
            .sortedBy { it.time }
            .distinctBy { it.time to it.beatsPerMinute }
        // Group once by local day instead of filtering every sample for every day.
        val samplesByDay = samples.groupBy { it.time.atZone(zone).toLocalDate() }
        val sleepByDay = records?.sleep.orEmpty()
            .groupBy { it.end.atZone(zone).toLocalDate() }
            .mapValues { (_, sessions) -> sessions.maxByOrNull { Duration.between(it.start, it.end) } }

        val days = dates.map { date ->
            DayFigures(
                date = date,
                steps = dailySteps?.let { it[date] ?: 0L },
                sleep = sleepByDay[date]?.let(::nightSleep),
                restingHeartRate = restingHeartRateEstimate(samplesByDay[date].orEmpty()),
            )
        }
        val rangeStart = dates.first().atStartOfDay(zone).toInstant()
        val inRange = samples.filter { it.time >= rangeStart }
        return Computed(
            days = days,
            heartRate = HeartRateWindow.entries.associateWith { series(samples, it, now, zone) },
            average = inRange.takeIf { it.isNotEmpty() }?.let { s -> s.sumOf { it.beatsPerMinute } / s.size },
        )
    }

    private fun series(samples: List<HeartRateSample>, timescale: HeartRateWindow, end: Instant, zone: ZoneId): HeartRateSeries {
        val start = end.minus(timescale.span)
        val window = samples.filter { it.time >= start }
        return HeartRateSeries(
            ranges = ranges(samples, timescale, end, zone),
            start = start,
            end = end,
            points = lttb(window, timescale.points, { it.time.toEpochMilli().toDouble() }, { it.beatsPerMinute.toDouble() }),
            minimum = window.minOfOrNull { it.beatsPerMinute },
            maximum = window.maxOfOrNull { it.beatsPerMinute },
        )
    }
}

/**
 * The range view's buckets, aligned to the clock so they read naturally: 5-minute blocks over the last 3 hours,
 * 30-minute blocks over 24 hours, and local days for the last 7 days (today included). Figures come from every
 * sample, not the thinned line.
 */
private fun ranges(samples: List<HeartRateSample>, timescale: HeartRateWindow, end: Instant, zone: ZoneId): List<HeartRateRange> {
    val bounds: List<Pair<Instant, Instant>> = when (timescale) {
        HeartRateWindow.WEEK -> {
            val today = end.atZone(zone).toLocalDate()
            (6 downTo 0).map { back ->
                val day = today.minusDays(back.toLong())
                day.atStartOfDay(zone).toInstant() to day.plusDays(1).atStartOfDay(zone).toInstant()
            }
        }
        else -> {
            val step = if (timescale == HeartRateWindow.THREE_HOURS) Duration.ofMinutes(5) else Duration.ofMinutes(30)
            val stepMillis = step.toMillis()
            var cursor = Instant.ofEpochMilli(end.minus(timescale.span).toEpochMilli() / stepMillis * stepMillis)
            buildList {
                while (cursor < end) {
                    add(cursor to cursor.plus(step))
                    cursor = cursor.plus(step)
                }
            }
        }
    }
    // Samples arrive sorted by time (see compute), so one pass fills every bucket.
    var index = 0
    return bounds.map { (from, to) ->
        while (index < samples.size && samples[index].time < from) index++
        var count = 0
        var sum = 0L
        var low = Long.MAX_VALUE
        var high = Long.MIN_VALUE
        var i = index
        while (i < samples.size && samples[i].time < to) {
            val bpm = samples[i].beatsPerMinute
            count++
            sum += bpm
            if (bpm < low) low = bpm
            if (bpm > high) high = bpm
            i++
        }
        if (count == 0) HeartRateRange(from, to, null, null, null)
        else HeartRateRange(from, to, low, high, Math.round(sum.toDouble() / count))
    }
}

/** Splits a session into the design's stages. Sessions without stages count as light sleep. */
private fun nightSleep(session: SleepMeasurement): NightSleep {
    fun total(types: Set<Int>) = session.stages.filter { it.stage in types }
        .fold(Duration.ZERO) { sum, s -> sum.plus(Duration.between(s.start, s.end)) }
    if (session.stages.isEmpty()) {
        val all = Duration.between(session.start, session.end)
        return NightSleep(all, Duration.ZERO, all, Duration.ZERO, Duration.ZERO)
    }
    return NightSleep(
        asleep = session.asleepDuration,
        deep = total(setOf(SleepStageType.DEEP)),
        light = total(setOf(SleepStageType.LIGHT, SleepStageType.SLEEPING)),
        rem = total(setOf(SleepStageType.REM)),
        awake = total(setOf(SleepStageType.AWAKE, SleepStageType.AWAKE_IN_BED, SleepStageType.OUT_OF_BED)),
    )
}

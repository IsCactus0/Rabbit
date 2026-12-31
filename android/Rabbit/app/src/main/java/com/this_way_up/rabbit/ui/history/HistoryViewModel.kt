package com.this_way_up.rabbit.ui.history

import com.this_way_up.rabbit.settings.UiPreferences
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.this_way_up.rabbit.events.EventLog
import com.this_way_up.rabbit.events.TimelineEvent
import com.this_way_up.rabbit.events.TimelineKind
import com.this_way_up.rabbit.events.healthTimeline
import com.this_way_up.rabbit.events.timeline
import com.this_way_up.rabbit.health.MeasurementRange
import com.this_way_up.rabbit.health.local.LocalMeasurementStore
import com.this_way_up.rabbit.health.local.RabbitDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.this_way_up.rabbit.events.pendingTimeline
import com.this_way_up.rabbit.health.write.ManualHealthLog
import com.this_way_up.rabbit.pump.PUMP_DAYS
import com.this_way_up.rabbit.pump.untilText
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.text
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import androidx.annotation.StringRes
import com.this_way_up.rabbit.R
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The History filter chips, in the design's order. [kinds] null means everything. */
enum class HistoryFilter(@StringRes val label: Int, val kinds: Set<TimelineKind>?) {
    ALL(R.string.history_filter_all, null),
    MEALS(R.string.history_filter_meals, setOf(TimelineKind.MEAL)),
    INSULIN(R.string.history_filter_insulin, setOf(TimelineKind.INSULIN)),
    MEDICATION(R.string.history_filter_medication, setOf(TimelineKind.MEDICATION)),
    ACTIVITY(R.string.history_filter_activity, setOf(TimelineKind.ACTIVITY)),
    WATER(R.string.history_filter_water, setOf(TimelineKind.WATER)),
    KETONES(R.string.history_filter_ketones, setOf(TimelineKind.KETONES)),
    MOOD(R.string.history_filter_mood, setOf(TimelineKind.MOOD)),
    SLEEP(R.string.history_filter_sleep, setOf(TimelineKind.SLEEP)),
    ILLNESS(R.string.history_filter_illness, setOf(TimelineKind.ILLNESS)),
    NOTES(R.string.history_filter_notes, setOf(TimelineKind.NOTE)),
}

data class HistoryState(
    val today: LocalDate = LocalDate.now(),
    val date: LocalDate = LocalDate.now(),
    val filter: HistoryFilter = HistoryFilter.ALL,
    /** Every logged event, newest first; [events] picks out the selected day. */
    val logged: List<TimelineEvent> = emptyList(),
    /** Sleep sessions that ended on [date]. */
    val sleep: List<TimelineEvent> = emptyList(),
    /** The insulin pump's boluses for the last [PUMP_DAYS] days, from the Rabbit server. */
    val pump: List<TimelineEvent> = emptyList(),
    /** How far the pump's data reaches; it arrives hours late. Null without a pump. */
    val pumpDataUntil: Instant? = null,
) {
    val canGoForward: Boolean get() = date < today

    /** The selected day's events through the selected filter, newest first. */
    val events: List<TimelineEvent>
        get() {
            val zone = ZoneId.systemDefault()
            val day = (logged + pump).filter { it.time.atZone(zone).toLocalDate() == date } + sleep
            val kinds = filter.kinds
            return day.filter { kinds == null || it.kind in kinds }.sortedByDescending { it.time }
        }

    /**
     * What the selected day can't show of the pump: doses after its data runs out, or everything on a day further
     * back than Rabbit fetches. Null when the day is complete, or insulin isn't what's being looked at.
     */
    val pumpNote: UiText?
        get() {
            val until = pumpDataUntil ?: return null
            if (filter != HistoryFilter.ALL && filter != HistoryFilter.INSULIN) return null
            return when {
                date < today.minusDays(PUMP_DAYS - 1L) -> text(R.string.pump_history_limit, PUMP_DAYS)
                date >= until.atZone(ZoneId.systemDefault()).toLocalDate() -> text(R.string.pump_data_until, untilText(until, today))
                else -> null
            }
        }
}

/**
 * The History tab: one day at a time, with events logged from the Log Event sheet and sleep from the local
 * archive. Refreshes when saved records or logged events change.
 */
class HistoryViewModel(application: Application) : AndroidViewModel(application) {
    private val database = RabbitDatabase.getInstance(application)
    private val localStore = LocalMeasurementStore(database)
    private val eventLog = EventLog.getInstance(application)

    private val uiPrefs = UiPreferences.getInstance(application)
    var state by mutableStateOf(HistoryState(filter = uiPrefs.get(UiPreferences.HISTORY_FILTER, HistoryFilter.ALL)))
        private set

    init {
        viewModelScope.launch {
            eventLog.ensureLoaded()
            combine(eventLog.events, ManualHealthLog.getInstance(getApplication()).pending) { events, pending ->
                (timeline(events) + pendingTimeline(pending)).sortedByDescending { it.time }
            }.collect { rows -> state = state.copy(logged = rows) }
        }
        viewModelScope.launch {
            database.measurements().observeLastChange()
                .distinctUntilChanged()
                .conflate()
                .catch { } // A convenience; opening the tab refreshes again.
                .collect {
                    refreshSleep()
                    delay(1_000)
                }
        }
    }

    /** Call when History opens, so "today" is current. */
    fun refreshNow() {
        val today = LocalDate.now()
        if (state.today != today) state = state.copy(today = today, date = if (state.date > today) today else state.date)
        viewModelScope.launch { refreshSleep() }
    }

    fun previousDay() = showDate(state.date.minusDays(1))

    fun nextDay() {
        if (state.canGoForward) showDate(state.date.plusDays(1))
    }

    /** Jumps to [date] from the calendar; days after today show today. */
    fun selectDate(date: LocalDate) {
        val day = minOf(date, state.today)
        if (day != state.date) showDate(day)
    }

    fun selectFilter(filter: HistoryFilter) {
        uiPrefs.put(UiPreferences.HISTORY_FILTER, filter)
        state = state.copy(filter = filter)
    }

    private fun showDate(date: LocalDate) {
        state = state.copy(date = date, sleep = emptyList())
        viewModelScope.launch { refreshSleep() }
    }

    private suspend fun refreshSleep() {
        val zone = ZoneId.systemDefault()
        val date = state.date
        val start = date.atStartOfDay(zone).toInstant()
        val end = minOf(date.plusDays(1).atStartOfDay(zone).toInstant(), Instant.now())
        if (start >= end) return
        // From noon the day before, so a night that began the evening before is read whole.
        val history = try { localStore.read(MeasurementRange(start.minus(Duration.ofHours(12)), end)) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { return }
        val range = MeasurementRange(start, end)
        // Sleep, workouts and drinks from Health Connect, placed on the day they ended.
        val sleep = healthTimeline(history, Instant.now()).filter { it.time in range }
        if (state.date == date) state = state.copy(sleep = sleep)
    }
}

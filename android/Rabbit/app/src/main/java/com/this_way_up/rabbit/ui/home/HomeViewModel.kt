package com.this_way_up.rabbit.ui.home

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.text.text
import com.this_way_up.rabbit.events.illnessEpisodes
import com.this_way_up.rabbit.settings.UiPreferences
import com.this_way_up.rabbit.events.IllnessPhase
import com.this_way_up.rabbit.events.EventType
import com.this_way_up.rabbit.health.exerciseLabel
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.this_way_up.rabbit.events.EventLog
import com.this_way_up.rabbit.events.EventDraft
import com.this_way_up.rabbit.events.MedicationEvent
import com.this_way_up.rabbit.events.recentMedications
import com.this_way_up.rabbit.events.activeIllness
import com.this_way_up.rabbit.events.healthTimeline
import com.this_way_up.rabbit.events.timeline
import com.this_way_up.rabbit.health.*
import com.this_way_up.rabbit.health.glucose.RabbitGlucoseRepository
import com.this_way_up.rabbit.health.local.LocalMeasurementStore
import com.this_way_up.rabbit.health.local.RabbitDatabase
import com.this_way_up.rabbit.health.sync.HealthSynchronizer
import com.this_way_up.rabbit.notifications.GlucoseAlerts
import com.this_way_up.rabbit.settings.AppSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import com.this_way_up.rabbit.events.pendingTimeline
import com.this_way_up.rabbit.health.write.ManualHealthLog
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The home dashboard: today's summaries from the local archive (plus Health Connect's de-duplicated
 * step total) and glucose from the Rabbit server ([glucoseSource]). Refreshes whenever saved records change;
 * glucose refreshes while the Today tab is on screen.
 */
class HomeViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val repository = HealthRepository(application)
    private val database = RabbitDatabase.getInstance(application)
    private val localStore = LocalMeasurementStore(database)
    private val synchronizer = HealthSynchronizer(database, repository)
    private val settings = AppSettingsStore.getInstance(application).settings
    /** The Rabbit server's LibreLinkUp readings (Settings → Rabbit Server). */
    private val glucoseSource = RabbitGlucoseRepository(settings)
    private var appForeground = false
    /** Today is the first tab, so it's showing when the app opens. */
    private var homeVisible = true
    private var glucoseJob: Job? = null
    private val eventLog = EventLog.getInstance(application)
    private val manualHealth = ManualHealthLog.getInstance(application)

    private val homePrefs = application.getSharedPreferences("home", android.content.Context.MODE_PRIVATE)
    private val uiPrefs = UiPreferences.getInstance(application)

    var state by mutableStateOf(HomeState(window = savedWindow(), stepGoal = settings.value.stepGoal,
        illnessDismissal = savedIllnessDismissal()))
        private set

    /** The 5-minute catch-up loop and midnight timer; runs only while Rabbit is on screen. */
    private var liveJob: Job? = null
    /** The current quiet sync. Kept separate from [liveJob] so leaving the app doesn't cut a run short. */
    private var catchUpJob: Job? = null
    private var lastCatchUp: Instant? = null

    init {
        viewModelScope.launch {
            settings.collect { state = state.copy(stepGoal = it.stepGoal) }
        }
        viewModelScope.launch {
            eventLog.ensureLoaded()
            // Drinks and activity not yet in Health Connect show as waiting rows until they are.
            combine(eventLog.events, manualHealth.pending) { events, pending -> events to pending }.collect { (events, pending) ->
                state = state.copy(loggedEvents = (timeline(events) + pendingTimeline(pending)).sortedByDescending { it.time },
                    recentMedications = recentMedications(events),
                    activeIllness = activeIllness(events),
                    illnessPeriods = illnessEpisodes(events).map { GlucoseChartPeriod(it.start, it.end, text(R.string.chart_period_unwell), PeriodKind.ILLNESS) })
            }
        }
        // Retry anything still waiting for Health Connect (e.g. after permission was granted elsewhere).
        viewModelScope.launch { manualHealth.flush() }
        viewModelScope.launch {
            database.measurements().observeLastChange()
                .distinctUntilChanged()
                .conflate()
                .catch { } // A convenience; the next foreground refresh retries.
                .collect {
                    refresh()
                    delay(1_000) // At most one refresh per second while a sync commits pages.
                }
        }
    }

    /** Saves an event from the Log Event sheet, timed now unless it says when. Recent Events and History update from [EventLog]. */
    fun addEvent(draft: EventDraft) {
        viewModelScope.launch { eventLog.add(draft, draft.time ?: Instant.now()) }
    }

    /** A logged medication dose, for its detail sheet (null once deleted). */
    fun medication(id: String): MedicationEvent? = eventLog.medication(id)

    fun deleteMedication(id: String) {
        viewModelScope.launch { eventLog.deleteMedication(id) }
    }

    /** Feeling Better → "Yes, I'm better": resolves the active illness, as the Log Event sheet's Resolve does. */
    fun resolveIllness() {
        if (state.activeIllness == null) return
        addEvent(EventDraft(EventType.ILLNESS, illness = IllnessPhase.RESOLVED))
    }

    /** Feeling Better → "Not yet": hides the card for the rest of today; it returns tomorrow while unresolved. */
    fun dismissIllnessPrompt() {
        val illness = state.activeIllness ?: return
        val dismissal = IllnessDismissal(illness.start, LocalDate.now())
        homePrefs.edit()
            .putLong(DISMISSED_ILLNESS_START, dismissal.illnessStart.toEpochMilli())
            .putString(DISMISSED_ILLNESS_ON, dismissal.on.toString())
            .apply()
        state = state.copy(illnessDismissal = dismissal)
    }

    private fun savedIllnessDismissal(): IllnessDismissal? {
        val start = homePrefs.getLong(DISMISSED_ILLNESS_START, -1).takeIf { it >= 0 } ?: return null
        val on = homePrefs.getString(DISMISSED_ILLNESS_ON, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        return IllnessDismissal(Instant.ofEpochMilli(start), on)
    }

    fun selectWindow(window: GlucoseWindow) {
        savedState[WINDOW] = window.name
        uiPrefs.put(UiPreferences.GLUCOSE_WINDOW, window)
        state = state.copy(window = window) // Cut from the 24 hours already loaded: no request.
    }

    /**
     * Whether the Today tab is what's on screen (not another tab, Settings or Data & sync). Glucose is fetched
     * when it appears and refreshed every [GLUCOSE_REFRESH] while it stays, and only while the app is open.
     */
    fun setHomeVisible(visible: Boolean) {
        homeVisible = visible
        updateGlucoseRefresh()
    }

    private fun updateGlucoseRefresh() {
        if (!appForeground || !homeVisible) {
            glucoseJob?.cancel()
            glucoseJob = null
            return
        }
        if (glucoseJob?.isActive == true) return
        glucoseJob = viewModelScope.launch {
            // Swiping away and straight back shouldn't refetch; anything older is fetched now.
            val last = state.glucoseFetchedAt
            if (last != null) {
                val wait = MIN_GLUCOSE_GAP.minus(Duration.between(last, Instant.now()))
                if (!wait.isNegative) delay(wait.toMillis())
            }
            while (true) {
                refreshGlucose()
                delay(GLUCOSE_REFRESH.toMillis())
            }
        }
    }

    /**
     * Call when Rabbit comes to the foreground. Catches up with Health Connect now (unless it did within the
     * last minute, e.g. after a rotation), then every [LIVE_SYNC_INTERVAL] while on screen, and refreshes just
     * after midnight so the date and today's steps roll over.
     */
    fun onAppForeground() {
        appForeground = true
        updateGlucoseRefresh()
        if (liveJob?.isActive == true) return
        liveJob = viewModelScope.launch {
            yield() // Let the process reach the started state before Health Connect's foreground check.
            launch {
                while (true) {
                    delay(untilNextMidnightMillis())
                    refresh()
                }
            }
            val last = lastCatchUp
            if (last != null && Duration.between(last, Instant.now()) < MIN_CATCH_UP_GAP) {
                refresh()
                delay(LIVE_SYNC_INTERVAL.toMillis())
            }
            while (true) {
                catchUp().join()
                delay(LIVE_SYNC_INTERVAL.toMillis())
            }
        }
    }

    /** Call when Rabbit leaves the foreground: stops the periodic catch-up (a sync already running finishes). */
    fun onAppBackground() {
        appForeground = false
        updateGlucoseRefresh()
        liveJob?.cancel()
        liveJob = null
    }

    /** Refresh, quietly sync with Health Connect, refresh again. Only one runs at a time. */
    private fun catchUp(): Job {
        catchUpJob?.takeIf { it.isActive }?.let { return it }
        lastCatchUp = Instant.now()
        return viewModelScope.launch {
            refresh()
            if (healthConnectReady()) {
                try { synchronizer.sync() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { } // Errors are recorded and shown on the Data & sync screen.
                refresh()
            }
        }.also { catchUpJob = it }
    }

    private fun untilNextMidnightMillis(): Long {
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.now(zone)
        val midnight = now.toLocalDate().plusDays(1).atStartOfDay(zone)
        return Duration.between(now, midnight).toMillis() + 1_000 // Just past midnight.
    }

    private suspend fun healthConnectReady(): Boolean = try {
        repository.availability == HealthAvailability.AVAILABLE && repository.hasReadPermissions()
    } catch (e: CancellationException) { throw e } catch (_: Exception) { false }

    private suspend fun refresh() {
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val today = LocalDate.now(zone)
        val ready = healthConnectReady()
        val recent = try { localStore.read(MeasurementRange(now.minus(Duration.ofHours(36)), now)) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val dayAgo = MeasurementRange(now.minus(Duration.ofHours(24)), now)
        // Health Connect's aggregate de-duplicates overlapping sources; local step intervals are never summed.
        val steps = if (!ready) null else try {
            repository.totalSteps(MeasurementRange(today.atStartOfDay(zone).toInstant(), now))
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val previous = state
        state = previous.copy(
            today = today,
            needsHealthConnect = !ready,
            // Keep today's last known total if Health Connect cannot be read right now (e.g. in the background).
            stepsToday = steps ?: previous.stepsToday.takeIf { previous.today == today },
            // If the local read failed, keep showing the previous values.
            restingHeartRate = if (recent == null) previous.restingHeartRate
                else restingHeartRateEstimate(recent.heartRates.flatMap { it.samples }.filter { it.time in dayAgo }),
            lastNightSleep = if (recent == null) previous.lastNightSleep
                else mainSleep(recent.sleep, now)?.asleepDuration,
            sleepEvents = if (recent == null) previous.sleepEvents else healthTimeline(recent, now),
            healthPeriods = if (recent == null) previous.healthPeriods else
                recent.sleep.filter { it.end > it.start }.map { GlucoseChartPeriod(it.start, it.end, text(R.string.chart_period_asleep), PeriodKind.SLEEP) } +
                    recent.exercise.filter { it.end > it.start }
                        .map { GlucoseChartPeriod(it.start, it.end, exerciseLabel(it.exerciseType, it.title), PeriodKind.EXERCISE) },
        )
        // Glucose has its own schedule (updateGlucoseRefresh): a Health Connect change doesn't refetch it.
    }

    /**
     * Fetches the last 24 hours from the server. If it can't be reached, the readings already shown stay (the card
     * says how old the latest is); without a server set up, the card shows its empty state.
     */
    private suspend fun refreshGlucose(now: Instant = Instant.now()) {
        if (!glucoseSource.configured) {
            state = state.copy(glucoseDay = emptyList(), glucosePredictions = emptyList(), glucoseFetchedAt = null)
            return
        }
        val day = try { glucoseSource.lastHours(24) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { return }
        val predictions = try { glucoseSource.predictions(now, PREDICTION_HORIZON) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        state = state.copy(glucoseDay = day, glucosePredictions = predictions, glucoseFetchedAt = now)
        // High, low and rapid-change alerts, from the latest readings (see the Alerts settings).
        GlucoseAlerts.check(getApplication<Application>(), day, settings.value, now)
    }

    private fun savedWindow(): GlucoseWindow =
        savedState.get<String>(WINDOW)?.let { name -> GlucoseWindow.entries.firstOrNull { it.name == name } }
            ?: uiPrefs.get(UiPreferences.GLUCOSE_WINDOW, GlucoseWindow.SIX_HOURS)

    private companion object {
        const val WINDOW = "glucoseWindow"
        private const val DISMISSED_ILLNESS_START = "dismissedIllnessStart"
        private const val DISMISSED_ILLNESS_ON = "dismissedIllnessOn"
        /** How often the Today tab re-reads glucose while it's on screen (the server collects every few minutes). */
        val GLUCOSE_REFRESH: Duration = Duration.ofMinutes(1)
        /** Coming back to Today sooner than this reuses the last fetch. */
        val MIN_GLUCOSE_GAP: Duration = Duration.ofSeconds(15)
        /** How often to catch up with Health Connect while the home screen is visible. */
        val LIVE_SYNC_INTERVAL: Duration = Duration.ofMinutes(1)
        val MIN_CATCH_UP_GAP: Duration = Duration.ofMinutes(1)
    }
}

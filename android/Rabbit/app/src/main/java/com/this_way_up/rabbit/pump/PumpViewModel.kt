package com.this_way_up.rabbit.pump

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.this_way_up.rabbit.data.remote.PumpDailyTotal
import com.this_way_up.rabbit.data.remote.PumpInsulin
import com.this_way_up.rabbit.data.remote.RabbitApiClient
import com.this_way_up.rabbit.events.TimelineEvent
import com.this_way_up.rabbit.settings.AppSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

/** The pump's insulin as last fetched. Everything is empty, and nothing about a pump is shown, without pump data. */
data class PumpState(
    /** Boluses as timeline rows. */
    val events: List<TimelineEvent> = emptyList(),
    val dailyTotals: List<PumpDailyTotal> = emptyList(),
    /** How far the data reaches. Null when the server has none. */
    val dataUntil: Instant? = null,
) {
    constructor(insulin: PumpInsulin) : this(
        insulin.boluses.map { it.toTimeline() }, insulin.dailyTotals, insulin.latestRecordAt)
}

/**
 * The insulin pump's records from the Rabbit server, shared by Today, History and Insights. Read-only and kept only
 * in memory. Refreshes while Rabbit is on screen. If the server can't be reached, or is too old to have pump data,
 * what's shown stays: its [PumpState.dataUntil] says how far it reaches.
 */
class PumpViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = AppSettingsStore.getInstance(application).settings
    private var job: Job? = null
    private var connection: Pair<String, String>? = null

    var state by mutableStateOf(PumpState())
        private set

    /** Call when Rabbit comes to the foreground. */
    fun onAppForeground() {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            settings.map { Triple(it.serverConfigured, it.serverUrl, it.serverKey) }.distinctUntilChanged()
                .collectLatest { (configured, url, key) ->
                    // Another server's data mustn't stay on screen.
                    if (connection != url to key) state = PumpState()
                    connection = url to key
                    while (configured) {
                        refresh(url, key)
                        delay(REFRESH.toMillis())
                    }
                }
        }
    }

    /** Call when Rabbit leaves the foreground. */
    fun onAppBackground() {
        job?.cancel()
        job = null
    }

    private suspend fun refresh(url: String, key: String) {
        try {
            state = PumpState(RabbitApiClient(baseUrl = url, apiKey = key).getPumpInsulin(PUMP_DAYS))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep what's shown. The next refresh tries again.
        }
    }

    private companion object {
        /** The server reads Glooko every half hour or so; this picks up what it finds soon after. */
        val REFRESH: Duration = Duration.ofMinutes(5)
    }
}

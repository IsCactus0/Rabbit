package com.this_way_up.rabbit.ui.insights

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.this_way_up.rabbit.data.remote.AnalyticsComparison
import com.this_way_up.rabbit.data.remote.RabbitApiClient
import com.this_way_up.rabbit.data.remote.RabbitHttpException
import com.this_way_up.rabbit.settings.AppSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

/** Why the server's after-meal figures couldn't be loaded. */
enum class MealResponsesError {
    /** The server didn't accept the API key. */
    KEY,
    /** The server is older than the session analysis (no analytics routes). */
    UNAVAILABLE,
    /** Anything else: offline, unreachable, or an unexpected reply. */
    FAILED,
}

/** The Food card's After Meals, as last fetched from Rabbit.Api's session analysis. */
data class MealResponsesState(
    val configured: Boolean = false,
    val loading: Boolean = false,
    val comparison: AnalyticsComparison? = null,
    val error: MealResponsesError? = null,
    /** The Insights range this was fetched for. */
    val days: Int = 7,
)

/**
 * Loads the server's sessions and their glucose responses for the Insights range ([afterMeals] turns them into the
 * Food card's figures). Only Rabbit.Api calculates these, so the app and server can't disagree about a meal.
 */
class MealResponsesViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = AppSettingsStore.getInstance(application).settings
    private var job: Job? = null
    private var lastLoaded: Instant? = null
    private var lastConnection: Pair<String, String>? = null

    var state by mutableStateOf(MealResponsesState())
        private set

    /** Fetch for a range of [days] days, unless the same was fetched under a minute ago (or [force]). */
    fun refresh(days: Int, force: Boolean = false) {
        val server = settings.value
        val connection = server.serverUrl to server.serverKey
        if (!server.serverConfigured) {
            job?.cancel()
            lastLoaded = null
            lastConnection = null
            state = MealResponsesState(configured = false, days = days)
            return
        }
        val fresh = lastLoaded?.let { Duration.between(it, Instant.now()) < Duration.ofMinutes(1) } == true
        if (!force && lastConnection == connection && state.days == days && state.error == null && (state.loading || fresh)) return

        job?.cancel()
        lastLoaded = null
        // Keep showing the last figures for the same range while they refresh.
        val keep = state.comparison.takeIf { lastConnection == connection && state.days == days }
        lastConnection = connection
        state = MealResponsesState(configured = true, loading = true, comparison = keep, days = days)
        job = viewModelScope.launch {
            state = try {
                // A day more than the range: the server counts back whole 24 hours from now, and the range's first
                // day starts at local midnight.
                val comparison = RabbitApiClient(server.serverUrl, server.serverKey).getAnalyticsComparison(minOf(days + 1, 31))
                lastLoaded = Instant.now()
                state.copy(loading = false, comparison = comparison, error = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.copy(loading = false, error = when ((e as? RabbitHttpException)?.code) {
                    401 -> MealResponsesError.KEY
                    404 -> MealResponsesError.UNAVAILABLE
                    else -> MealResponsesError.FAILED
                })
            }
        }
    }
}

package com.this_way_up.rabbit.ui.insights

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.this_way_up.rabbit.data.remote.AnalyticsSession
import com.this_way_up.rabbit.data.remote.AnalyticsSessionEpisode
import com.this_way_up.rabbit.data.remote.RabbitApiClient
import com.this_way_up.rabbit.data.remote.RabbitHttpException
import com.this_way_up.rabbit.settings.AppSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

/** Independent of the local Food card: all calculations here are performed by Rabbit.Api. */
data class SessionExplorerState(
    val configured: Boolean = false,
    val loading: Boolean = false,
    val detailLoading: Boolean = false,
    val sessions: List<AnalyticsSession> = emptyList(),
    val selectedID: String? = null,
    val episode: AnalyticsSessionEpisode? = null,
    val error: String? = null,
    val detailError: String? = null,
    val days: Int = 7,
)

class SessionExplorerViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = AppSettingsStore.getInstance(application).settings
    private var loadJob: Job? = null
    private var detailJob: Job? = null
    private var lastLoaded: Instant? = null
    private var lastConnection: Pair<String, String>? = null

    var state by mutableStateOf(SessionExplorerState())
        private set

    fun refresh(days: Int, force: Boolean = false) {
        require(days in 1..31)
        val server = settings.value
        val connection = server.serverUrl to server.serverKey
        if (!server.serverConfigured) {
            loadJob?.cancel()
            detailJob?.cancel()
            lastLoaded = null
            lastConnection = null
            state = SessionExplorerState(configured = false, days = days)
            return
        }
        if (!force && lastConnection == connection && state.days == days && state.error == null &&
            (state.loading || (lastLoaded != null && Duration.between(lastLoaded, Instant.now()) < Duration.ofMinutes(1)))) return

        loadJob?.cancel()
        detailJob?.cancel()
        lastLoaded = null
        state = SessionExplorerState(configured = true, loading = true, days = days)
        lastConnection = connection
        loadJob = viewModelScope.launch {
            try {
                val api = RabbitApiClient(server.serverUrl, server.serverKey)
                val sessions = api.getAnalyticsSessions(days).sessions.sortedByDescending { it.start }
                val selected = sessions.firstOrNull()?.sessionID
                state = state.copy(loading = false, sessions = sessions, selectedID = selected)
                lastLoaded = Instant.now()
                if (selected != null) loadDetail(selected, days, api)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(loading = false, error = messageFor(e))
            }
        }
    }

    fun selectSession(sessionID: String) {
        if (state.selectedID == sessionID && state.episode?.session?.sessionID == sessionID) return
        if (state.sessions.none { it.sessionID == sessionID }) return
        val server = settings.value
        if (!server.serverConfigured) return
        detailJob?.cancel()
        val days = state.days
        state = state.copy(selectedID = sessionID, episode = null, detailError = null)
        detailJob = viewModelScope.launch {
            loadDetail(sessionID, days, RabbitApiClient(server.serverUrl, server.serverKey))
        }
    }

    private suspend fun loadDetail(sessionID: String, days: Int, api: RabbitApiClient) {
        state = state.copy(detailLoading = true, detailError = null)
        try {
            val episode = api.getAnalyticsSession(sessionID, days)
            if (state.selectedID == sessionID && state.days == days)
                state = state.copy(detailLoading = false, episode = episode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (state.selectedID == sessionID && state.days == days)
                state = state.copy(detailLoading = false, detailError = messageFor(e))
        }
    }

    private fun messageFor(e: Exception): String = when (e) {
        is RabbitHttpException -> when (e.code) {
            401 -> "The server did not accept the configured API key."
            404 -> "Eating-session analytics are not available on this server."
            400 -> "The server rejected the session query."
            else -> "The server returned HTTP ${e.code}."
        }
        else -> "Could not load analytics from the Rabbit server."
    }
}

package com.this_way_up.rabbit.health.glucose

import com.this_way_up.rabbit.data.remote.MAX_GLUCOSE_HOURS
import com.this_way_up.rabbit.data.remote.RabbitApiClient
import com.this_way_up.rabbit.data.remote.RabbitHttpException
import com.this_way_up.rabbit.health.MeasurementRange
import com.this_way_up.rabbit.settings.AppSettings
import com.this_way_up.rabbit.settings.MGDL_PER_MMOL
import kotlinx.coroutines.flow.StateFlow
import java.time.Duration
import java.time.Instant

/**
 * Glucose from the Rabbit server, which collects it from LibreLinkUp (GET /api/glucose?hours=N), using the
 * address and key from Settings → Rabbit Server. Read-only, like every [GlucoseSource].
 *
 * Values arrive in mg/dL and are converted with [MGDL_PER_MMOL], the same factor the mg/dL display setting uses,
 * so showing them in mg/dL gives back the sensor's own numbers.
 */
class RabbitGlucoseRepository(private val settings: StateFlow<AppSettings>) : GlucoseSource {
    /** Whether there's a server to ask; without one, the home screen shows its empty state. */
    val configured: Boolean get() = settings.value.serverConfigured

    /**
     * Readings from the last [hours] (1–744), oldest first. Empty when no server is set up; throws when the server
     * can't be reached or refuses, so callers can keep what they already have.
     *
     * A server that hasn't been redeployed since 17 Oct only allows 7 days; asking it for more gets a 400, so this
     * falls back to the 7 days it can give.
     */
    suspend fun lastHours(hours: Int = 24): List<GlucoseReading> {
        val s = settings.value
        if (!s.serverConfigured) return emptyList()
        val api = RabbitApiClient(baseUrl = s.serverUrl, apiKey = s.serverKey)
        val readings = try {
            api.getGlucose(hours)
        } catch (e: RabbitHttpException) {
            if (e.code != 400 || hours <= OLD_SERVER_HOURS) throw e
            api.getGlucose(OLD_SERVER_HOURS)
        }
        return readings.map { GlucoseReading(it.time, it.mgDl / MGDL_PER_MMOL, it.source) }
    }

    override suspend fun readings(range: MeasurementRange): List<GlucoseReading> {
        // The API counts back from now, so ask for enough hours to reach the range's start.
        val hours = Duration.between(range.start, Instant.now()).toHours().plus(1).coerceIn(1, MAX_GLUCOSE_HOURS.toLong()).toInt()
        return lastHours(hours).filter { it.time in range }
    }

    /** The server doesn't predict yet. */
    override suspend fun predictions(from: Instant, horizon: Duration): List<GlucosePrediction> = emptyList()

    private companion object {
        const val OLD_SERVER_HOURS = 168
    }
}

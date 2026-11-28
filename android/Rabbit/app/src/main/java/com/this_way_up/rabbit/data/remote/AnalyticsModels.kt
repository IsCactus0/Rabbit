package com.this_way_up.rabbit.data.remote

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime

/** Data returned by Rabbit.Api's read-only session-v7.0 analytics endpoints. */
data class AnalyticsFoodEntry(
    val mealID: String,
    val name: String,
    val time: Instant,
    val minute: Double,
    val carbohydrateGrams: Double?,
)

data class AnalyticsSession(
    val sessionID: String,
    val start: Instant,
    val end: Instant,
    val entries: List<AnalyticsFoodEntry>,
    val knownCarbohydrateGrams: Double,
    val carbohydrateGrams: Double?,
    val unknownCarbohydrateEntries: Int,
    val inferred: Boolean,
) {
    val name: String get() = entries.joinToString(" + ") { it.name }
}

data class AnalyticsGlucosePoint(val minute: Int, val changeMmolL: Double?)

data class AnalyticsInsulinEvent(val minute: Double, val units: Double)

data class AnalyticsExerciseEvent(val startMinute: Double, val endMinute: Double, val exerciseType: Int)

data class AnalyticsSessionEpisode(
    val session: AnalyticsSession,
    val baselineMmolL: Double?,
    val peakChangeMmolL: Double?,
    val complete: Boolean,
    val measurementFlags: List<String>,
    val contextFlags: List<String>,
    val glucose: List<AnalyticsGlucosePoint>,
    val insulinPrevious6h: List<AnalyticsInsulinEvent>,
    val insulinNext3h: List<AnalyticsInsulinEvent>,
    val exercisePrevious3h: List<AnalyticsExerciseEvent>,
    val exerciseNext3h: List<AnalyticsExerciseEvent>,
    val precedingSessions: Int,
    val followingSessions: Int,
    val selectedForCurrentFilters: Boolean,
    val exclusionReasons: List<String>,
    /** Minutes from the session's start to its highest reading; null from servers that don't report it. */
    val peakMinute: Double? = null,
    /** When each later session within 3 hours began. */
    val followingSessionStarts: List<Instant> = emptyList(),
)

/** One 5-minute step of a comparison: how many sessions had a value there, and their median and quartiles. */
data class AnalyticsAggregatePoint(
    val minute: Int,
    val n: Int,
    val medianMmolL: Double?,
    val p25MmolL: Double?,
    val p75MmolL: Double?,
)

/**
 * GET /api/analytics/sessions/compare: every session in the range with its glucose response, which of them the
 * server's default filters keep for comparison, and the pointwise summary of those.
 */
data class AnalyticsComparison(
    val candidateCount: Int,
    val completeGlucoseEpisodes: Int,
    val selectedForCurrentFilters: Int,
    val episodes: List<AnalyticsSessionEpisode>,
    val aggregate: List<AnalyticsAggregatePoint>,
)

data class AnalyticsSessionsResult(val contractVersion: String, val sessions: List<AnalyticsSession>)

private const val SESSION_CONTRACT = "session-v7.0"

/** Throw rather than silently plotting an incompatible server contract. */
private fun JSONObject.checkContract() {
    val version = getString("contractVersion")
    require(version == SESSION_CONTRACT) { "Unsupported analytics contract: $version" }
}

private fun JSONObject.iso(name: String): Instant = OffsetDateTime.parse(getString(name)).toInstant()
private fun JSONObject.nullableNumber(name: String): Double? =
    if (isNull(name)) null else getDouble(name).takeIf(Double::isFinite)
private fun JSONObject.strings(name: String): List<String> = optJSONArray(name).orEmptyObjects { getString(it) }
private fun <T> JSONArray?.orEmptyObjects(getter: JSONArray.(Int) -> T): List<T> =
    if (this == null) emptyList() else (0 until length()).map { getter(it) }

/** The API uses C#'s SessionID naming under camel-case JSON (sessionID). */
fun parseAnalyticsSession(json: JSONObject): AnalyticsSession = AnalyticsSession(
    sessionID = json.getString("sessionID"),
    start = json.iso("startUtc"),
    end = json.iso("endUtc"),
    entries = json.getJSONArray("entries").orEmptyObjects { index ->
        val item = getJSONObject(index)
        AnalyticsFoodEntry(
            mealID = item.getString("mealID"),
            name = item.getString("name"),
            time = item.iso("timestampUtc"),
            minute = item.getDouble("minutesSinceSessionStart"),
            carbohydrateGrams = item.nullableNumber("carbohydrateGrams"),
        )
    },
    knownCarbohydrateGrams = json.getDouble("knownCarbohydrateGrams"),
    carbohydrateGrams = json.nullableNumber("carbohydrateGrams"),
    unknownCarbohydrateEntries = json.getInt("unknownCarbohydrateEntries"),
    inferred = json.getBoolean("inferred"),
)

fun parseAnalyticsSessions(json: JSONObject): AnalyticsSessionsResult {
    json.checkContract()
    return AnalyticsSessionsResult(json.getString("contractVersion"),
        json.getJSONArray("sessions").orEmptyObjects { parseAnalyticsSession(getJSONObject(it)) })
}

/** GET /api/analytics/sessions/{sessionID} returns one SessionEpisode directly (no envelope). */
fun parseAnalyticsEpisode(json: JSONObject): AnalyticsSessionEpisode {
    val response = json.getJSONObject("response")
    val context = json.getJSONObject("context")
    fun events(name: String) = context.optJSONArray(name).orEmptyObjects {
        val item = getJSONObject(it)
        AnalyticsInsulinEvent(item.getDouble("minutesRelativeToSession"), item.getDouble("units"))
    }
    fun exercise(name: String) = context.optJSONArray(name).orEmptyObjects {
        val item = getJSONObject(it)
        AnalyticsExerciseEvent(item.getDouble("startMinutesRelativeToSession"),
            item.getDouble("endMinutesRelativeToSession"), item.getInt("exerciseTypeCode"))
    }
    return AnalyticsSessionEpisode(
        session = parseAnalyticsSession(json.getJSONObject("session")),
        baselineMmolL = response.nullableNumber("baselineMmolL"),
        peakChangeMmolL = response.nullableNumber("peakChangeMmolL"),
        complete = response.getBoolean("measurementComplete"),
        measurementFlags = response.strings("measurementFlags"),
        contextFlags = context.strings("contextFlags"),
        glucose = response.getJSONArray("alignedChange").orEmptyObjects {
            val point = getJSONObject(it)
            AnalyticsGlucosePoint(point.getInt("minute"), point.nullableNumber("changeMmolL"))
        },
        insulinPrevious6h = events("recordedInsulinPrevious6h"),
        insulinNext3h = events("recordedInsulinNext3h"),
        exercisePrevious3h = exercise("recordedExercisePrevious3h"),
        exerciseNext3h = exercise("recordedExerciseNext3h"),
        precedingSessions = context.optJSONArray("previousSessions")?.length() ?: 0,
        followingSessions = context.optJSONArray("followingSessions")?.length() ?: 0,
        selectedForCurrentFilters = json.getBoolean("selectedForCurrentFilters"),
        exclusionReasons = json.strings("exclusionReasons"),
        peakMinute = response.nullableNumber("peakMinute"),
        followingSessionStarts = context.optJSONArray("followingSessions").orEmptyObjects {
            getJSONObject(it).optString("startUtc").takeIf(String::isNotEmpty)?.let { time -> OffsetDateTime.parse(time).toInstant() }
        }.filterNotNull(),
    )
}

fun parseAnalyticsComparison(json: JSONObject): AnalyticsComparison {
    json.checkContract()
    return AnalyticsComparison(
        candidateCount = json.getInt("candidateCount"),
        completeGlucoseEpisodes = json.getInt("completeGlucoseEpisodes"),
        selectedForCurrentFilters = json.getInt("selectedForCurrentFilters"),
        episodes = json.getJSONArray("episodes").orEmptyObjects { parseAnalyticsEpisode(getJSONObject(it)) },
        aggregate = json.optJSONArray("aggregate").orEmptyObjects {
            val point = getJSONObject(it)
            AnalyticsAggregatePoint(point.getInt("minute"), point.getInt("n"), point.nullableNumber("medianMmolL"),
                point.nullableNumber("p25MmolL"), point.nullableNumber("p75MmolL"))
        },
    )
}

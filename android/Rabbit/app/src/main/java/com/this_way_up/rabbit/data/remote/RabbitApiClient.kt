package com.this_way_up.rabbit.data.remote

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.events.MedicationDose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

/** The most GET /api/glucose returns at once (31 days). Older servers allow only 168 (7 days). */
const val MAX_GLUCOSE_HOURS = 744

/** One stored glucose reading from GET /api/glucose, in mg/dL as the sensor reports it. */
data class ServerGlucoseReading(val source: String, val time: Instant, val mgDl: Double)

/** The server's glucose collector, from GET /api/glucose/status. Times are null until they've happened. */
data class GlucoseCollectionStatus(
    val collectorEnabled: Boolean,
    val intervalMinutes: Int?,
    val lastAttemptAt: Instant?,
    val lastAttemptSucceeded: Boolean?,
    val lastSuccessAt: Instant?,
    val lastFailureAt: Instant?,
    /** When the newest stored reading was measured. */
    val latestMeasurementAt: Instant?,
    val consecutiveFailures: Int,
    val lastHttpStatusCode: Int?,
    /** The exception type of the last failure, e.g. HttpRequestException. */
    val lastErrorType: String?,
    /** From the last successful collection. */
    val lastFetched: Int?,
    val lastInserted: Int?,
) {
    /** The most recent attempt failed (and nothing has succeeded since). */
    val failing: Boolean get() = lastAttemptSucceeded == false || consecutiveFailures > 0
}

/**
 * A match from GET /api/reference-foods: a published food (AUSNUT 2023, from FSANZ) and its carbohydrate per 100
 * [referenceUnit]; or from GET /api/reference-foods/off, a packaged food from Open Food Facts ([key] is its barcode,
 * with its [brand]). [provider] and [key] fetch it in full; [providerLabel] names the dataset and release.
 */
data class ReferenceFoodMatch(
    val provider: String,
    val key: String,
    val name: String,
    val foodGroup: String?,
    val carbohydratePer100: Double?,
    val referenceUnit: String,
    val providerLabel: String,
    val brand: String? = null,
)

/**
 * GET /api/reference-foods/{provider}/{key}: [food] is the document the app saves as a Food (FoodJson's shape:
 * name, brand, facts, servings, source), and [attribution] the credit the data must carry.
 */
data class ReferenceFoodDocument(
    val name: String,
    val description: String?,
    val food: JSONObject,
    val attribution: String,
    val foodGroup: String? = null,
)

/** GET /api/reference-foods/off/{barcode}: what Open Food Facts (through the Rabbit server) knows of a barcode. */
sealed interface BarcodeAnswer {
    data class Found(val document: ReferenceFoodDocument) : BarcodeAnswer
    /** Not in Open Food Facts, or there without nutrition: then its [name] and [brand] as Open Food Facts has them. */
    data class NotFound(val name: String?, val brand: String?) : BarcodeAnswer
    /** The server says it isn't a product barcode. */
    data object Invalid : BarcodeAnswer
}

/** A built reference database on the server: its release, when it was built and how many foods it holds. */
data class ReferenceBuildInfo(val release: String, val builtAt: Instant?, val foodCount: Int)

/** One check of FSANZ for new data. [outcome] is unchanged, installed, pending-review or failed. */
data class ReferenceCheckInfo(val at: Instant?, val outcome: String, val message: String, val release: String?)

/**
 * The server's reference food data, from GET /api/reference-sources: whether search is [available], whether it checks
 * FSANZ by itself ([enabled]), the [active] build, a [pending] one waiting to be activated (a new release, or a
 * revision that changed a lot), the [lastCheck], and the credit the data must carry.
 */
data class ReferenceSourcesStatus(
    val available: Boolean,
    val enabled: Boolean,
    val active: ReferenceBuildInfo?,
    val pending: ReferenceBuildInfo?,
    val lastCheck: ReferenceCheckInfo?,
    val attribution: String?,
) {
    val lastCheckFailed: Boolean get() = lastCheck?.outcome == "failed"
}

/** One nightly (or manual) backup of the server's database, from GET /api/backups. */
data class BackupRunInfo(
    val at: Instant?,
    val succeeded: Boolean,
    val message: String,
    val file: String?,
    val bytes: Long?,
    /** E.g. a table that shrank since the last backup. */
    val warnings: List<String>,
)

/**
 * The server's backups (GET /api/backups): whether they're [configured] (a folder on the backup drive), whether that
 * [folder] is there now ([folderAvailable]; false when the drive isn't mounted), the last attempt and the last success,
 * how many backups are kept and their size, the drive's free space, and when the next one runs.
 */
data class BackupStatus(
    val configured: Boolean,
    val folder: String?,
    val folderAvailable: Boolean,
    val running: Boolean,
    val nextRunAt: Instant?,
    val lastRun: BackupRunInfo?,
    val lastSuccess: BackupRunInfo?,
    val fileCount: Int,
    val totalBytes: Long,
    val freeBytes: Long?,
)

/** One page of GET /api/restore/{kind}: records in the shape the app uploads them, and the cursor for the next page (null on the last). */
data class RestorePage(val items: List<JSONObject>, val next: String?)

/** The server answered with an error status ([code]); still an IOException, like a network failure. */
class RabbitHttpException(val code: Int, message: String) : IOException(message) {
    /** Worth retrying later: the server or something in front of it is struggling, rather than refusing the data. */
    val transient: Boolean get() = code == 408 || code == 429 || code >= 500
}

data class RabbitServerStatus(
    val heartRateSamples: Int,
    val stepRecords: Int,
    // Newer servers also report these; older ones leave them at 0.
    val sleepSessions: Int = 0,
    val exerciseSessions: Int = 0,
    val hydrationRecords: Int = 0,
    val distanceRecords: Int = 0,
    val caloriesRecords: Int = 0,
    /** Every logged event, across the per-type tables below. */
    val events: Int = 0,
    val meals: Int = 0,
    val insulinDoses: Int = 0,
    val medications: Int = 0,
    val ketones: Int = 0,
    val moods: Int = 0,
    val illnesses: Int = 0,
    val notes: Int = 0,
    val foods: Int = 0,
    val savedMeals: Int = 0,
) {
    /** One "label: count" line per table, for the connection test. */
    fun summary(resources: android.content.res.Resources): String = listOf(
        R.string.server_count_heart_rate to heartRateSamples,
        R.string.server_count_steps to stepRecords,
        R.string.server_count_sleep to sleepSessions,
        R.string.server_count_workouts to exerciseSessions,
        R.string.server_count_drinks to hydrationRecords,
        R.string.server_count_distance to distanceRecords,
        R.string.server_count_calories to caloriesRecords,
        R.string.server_count_meals to meals,
        R.string.server_count_insulin to insulinDoses,
        R.string.server_count_medications to medications,
        R.string.server_count_ketones to ketones,
        R.string.server_count_moods to moods,
        R.string.server_count_illness to illnesses,
        R.string.server_count_notes to notes,
        R.string.server_count_ingredients to foods,
        R.string.server_count_recipes to savedMeals,
    ).joinToString("\n") { (label, count) -> resources.getString(R.string.server_summary_line, resources.getString(label), count) }
}

/**
 * One heart-rate sample, as Rabbit.Api's HeartRateInput: (source, recordID, sampleIndex) identifies it, so sending
 * it again updates the same row instead of adding a duplicate.
 */
data class HeartRateUpload(
    val source: String,
    val recordId: String,
    val sampleIndex: Int,
    val timestamp: Instant,
    val beatsPerMinute: Long
)

/** A whole heart-rate record, as Rabbit.Api's HeartRateRecordInput: replaces all its stored samples. */
data class HeartRateRecordUpload(
    val source: String,
    val recordId: String,
    val samples: List<Pair<Instant, Long>>
)

/** A sleep session with its stages (Health Connect STAGE_TYPE values), as SleepInput. */
data class SleepUpload(
    val source: String,
    val recordId: String,
    val startTime: Instant,
    val endTime: Instant,
    val title: String?,
    val notes: String?,
    val stages: List<Triple<Instant, Instant, Int>>
)

/** A workout (Health Connect EXERCISE_TYPE value), as ExerciseInput. */
data class ExerciseUpload(
    val source: String,
    val recordId: String,
    val startTime: Instant,
    val endTime: Instant,
    val exerciseType: Int,
    val title: String?,
    val notes: String?,
    /** Health Connect's recording method; 3 is a manual entry (e.g. activity logged in Rabbit). */
    val recordingMethod: Int = 0
)

/** Hydration, distance or calories: an interval and one value, as their *Input records. */
data class ValueUpload(
    val source: String,
    val recordId: String,
    val startTime: Instant,
    val endTime: Instant,
    val value: Double,
    /** Health Connect's recording method; 3 is a manual entry. Sent for hydration (the server keeps it there). */
    val recordingMethod: Int = 0
)

/** A record deleted at its source, as DeletionInput. [kind] is the MeasurementType id. */
data class DeletionUpload(
    val kind: String,
    val source: String,
    val recordId: String
)

/** A Log Event entry, as EventInput; [id] is the app's event ID. */
data class EventUpload(
    val id: String,
    val type: String,
    val timestamp: Instant,
    val amount: Double?,
    val note: String?,
    val mood: String?,
    val illness: String?,
    val medication: MedicationDose? = null,
    val deletedAt: Instant? = null,
)

/** One step-count interval, as Rabbit.Api's StepInput; (source, recordID) identifies it. */
data class StepUpload(
    val source: String,
    val recordId: String,
    val startTime: Instant,
    val endTime: Instant,
    val count: Long
)

/**
 * Rabbit.Api over HTTPS. Every /api call carries the X-Rabbit-Key header.
 *
 * JSON follows the server's C# records (Models/MeasurementRequests.cs) with ASP.NET Core's web (camelCase) naming,
 * e.g. HeartRateRecordInput(Source, RecordID, Samples[Timestamp, BeatsPerMinute]) and StepInput(Source, RecordID,
 * StartTime, EndTime, Count).
 * Times are ISO 8601 in UTC to the millisecond, which DateTimeOffset reads and the server stores as Unix ms.
 */
class RabbitApiClient(
    private val baseUrl: String,
    private val apiKey: String
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** For a reference data check, which downloads and builds on the server before it answers. */
    private val slowClient = client.newBuilder().readTimeout(3, TimeUnit.MINUTES).build()

    init {
        require(baseUrl.startsWith("https://")) {
            "Rabbit API requires HTTPS"
        }
    }

    /** GET /api/analytics/sessions: inferred food groupings for the selected Insights range. */
    suspend fun getAnalyticsSessions(days: Int): AnalyticsSessionsResult = withContext(Dispatchers.IO) {
        require(days in 1..31)
        val url = "${baseUrl.trimEnd('/')}/api/analytics/sessions".toHttpUrl().newBuilder()
            .addQueryParameter("days", days.toString()).build()
        val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).get().build()
        client.newCall(request).execute().use { response -> parseAnalyticsSessions(JSONObject(successBody(response))) }
    }

    /**
     * GET /api/analytics/sessions/compare: every session in the last [days] days with its glucose response, under
     * the server's default filters. The Food card's After Meals comes from this.
     */
    suspend fun getAnalyticsComparison(days: Int): AnalyticsComparison = withContext(Dispatchers.IO) {
        require(days in 1..31)
        val url = "${baseUrl.trimEnd('/')}/api/analytics/sessions/compare".toHttpUrl().newBuilder()
            .addQueryParameter("days", days.toString()).build()
        val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).get().build()
        client.newCall(request).execute().use { response -> parseAnalyticsComparison(JSONObject(successBody(response))) }
    }

    /** GET /api/analytics/sessions/{sessionID}: one observed glucose response and recorded event context. */
    suspend fun getAnalyticsSession(sessionID: String, days: Int): AnalyticsSessionEpisode = withContext(Dispatchers.IO) {
        require(days in 1..31)
        val url = "${baseUrl.trimEnd('/')}/api/analytics/sessions".toHttpUrl().newBuilder()
            .addPathSegment(sessionID)
            .addQueryParameter("days", days.toString()).build()
        val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).get().build()
        client.newCall(request).execute().use { response -> parseAnalyticsEpisode(JSONObject(successBody(response))) }
    }

    /** GET /api/pump/insulin: the insulin pump's boluses and daily totals from the last [days] days. A server without it gives a 404. */
    suspend fun getPumpInsulin(days: Int): PumpInsulin = withContext(Dispatchers.IO) {
        require(days in 1..31)
        val url = "${baseUrl.trimEnd('/')}/api/pump/insulin".toHttpUrl().newBuilder()
            .addQueryParameter("days", days.toString()).build()
        val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).get().build()
        client.newCall(request).execute().use { response -> parsePumpInsulin(JSONObject(successBody(response))) }
    }

    /** GET /api/pump/status: how the server's pump collector (Glooko) is doing. */
    suspend fun getPumpStatus(): PumpCollectionStatus = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/api/pump/status").header("X-Rabbit-Key", apiKey).get().build()
        client.newCall(request).execute().use { response -> parsePumpCollectionStatus(JSONObject(successBody(response))) }
    }

    /**
     * POST /api/pump/collect: has the server read Glooko now, which can take a minute or more. Throws if it couldn't;
     * [getPumpStatus] then says why.
     */
    suspend fun collectPump(): Unit = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/api/pump/collect").header("X-Rabbit-Key", apiKey).post(EMPTY).build()
        slowClient.newCall(request).execute().use { response -> successBody(response) }
    }

    /**
     * GET /api/glucose?hours=[hours] (1–744, i.e. up to 31 days): the server's stored glucose readings from the last [hours], oldest
     * first. Readings without a usable value are skipped.
     */
    suspend fun getGlucose(hours: Int): List<ServerGlucoseReading> =
        withContext(Dispatchers.IO) {
            require(hours in 1..MAX_GLUCOSE_HOURS) { "hours must be between 1 and $MAX_GLUCOSE_HOURS" }
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/glucose?hours=$hours")
                .header("X-Rabbit-Key", apiKey)
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val readings = JSONObject(successBody(response)).getJSONArray("readings")
                buildList {
                    for (i in 0 until readings.length()) {
                        val item = readings.getJSONObject(i)
                        val mgDl = item.optDouble("glucoseMgDl")
                        if (!mgDl.isFinite() || mgDl <= 0.0) continue
                        // OffsetDateTime, not Instant.parse: the server writes "+00:00", which older Androids'
                        // Instant.parse rejects.
                        add(ServerGlucoseReading(
                            source = item.optString("source"),
                            time = OffsetDateTime.parse(item.getString("timestamp")).toInstant(),
                            mgDl = mgDl))
                    }
                }.sortedBy { it.time }
            }
        }

    /**
     * GET /api/reference-foods?q=[query]&limit=[limit]: published foods matching every word typed, best first. A 503
     * means the server hasn't built its reference database yet.
     */
    suspend fun searchReferenceFoods(query: String, limit: Int): List<ReferenceFoodMatch> =
        withContext(Dispatchers.IO) {
            val url = "${baseUrl.trimEnd('/')}/api/reference-foods".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("limit", limit.toString())
                .build()
            val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).get().build()
            client.newCall(request).execute().use { response -> matches(successBody(response)) }
        }

    /**
     * GET /api/reference-foods/off?q=[query]&limit=[limit]: packaged foods from Open Food Facts (sold in Australia,
     * with nutrition) whose names match, best first. The server caches searches and spaces them out; a 409 means a
     * newer search replaced this one, and a 502 that Open Food Facts couldn't be searched.
     */
    suspend fun searchPackagedFoods(query: String, limit: Int): List<ReferenceFoodMatch> =
        withContext(Dispatchers.IO) {
            val url = "${baseUrl.trimEnd('/')}/api/reference-foods/off".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("limit", limit.toString())
                .build()
            val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).get().build()
            client.newCall(request).execute().use { response -> matches(successBody(response)) }
        }

    private fun matches(body: String): List<ReferenceFoodMatch> {
        val items = JSONObject(body).getJSONArray("items")
        return (0 until items.length()).map { i ->
            val o = items.getJSONObject(i)
            ReferenceFoodMatch(
                provider = o.getString("provider"),
                key = o.getString("key"),
                name = o.getString("name"),
                foodGroup = o.textOrNull("foodGroup"),
                carbohydratePer100 = if (o.isNull("carbohydratePer100")) null else o.optDouble("carbohydratePer100").takeIf { it.isFinite() },
                referenceUnit = o.textOrNull("referenceUnit") ?: "g",
                providerLabel = o.textOrNull("providerLabel") ?: o.getString("provider"),
                brand = o.textOrNull("brand"),
            )
        }
    }

    /** GET /api/reference-foods/{provider}/{key}: one published food in full, ready to save as a Food. */
    suspend fun getReferenceFood(provider: String, key: String): ReferenceFoodDocument =
        withContext(Dispatchers.IO) {
            val url = "${baseUrl.trimEnd('/')}/api/reference-foods".toHttpUrl().newBuilder()
                .addPathSegment(provider)
                .addPathSegment(key)
                .build()
            val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).get().build()
            client.newCall(request).execute().use { response ->
                val json = JSONObject(successBody(response))
                ReferenceFoodDocument(
                    name = json.getString("name"),
                    description = json.textOrNull("description"),
                    food = json.getJSONObject("food"),
                    attribution = json.textOrNull("attribution").orEmpty(),
                )
            }
        }

    /**
     * GET /api/reference-foods/off/[code]: a packaged food by barcode, from Open Food Facts through the server (which
     * caches it). A 404 with "notFound" is an answer (not there, or there without nutrition); a 502 means Open Food
     * Facts couldn't be reached and is thrown like any other failure.
     */
    suspend fun lookupBarcode(code: String): BarcodeAnswer =
        withContext(Dispatchers.IO) {
            val url = "${baseUrl.trimEnd('/')}/api/reference-foods".toHttpUrl().newBuilder()
                .addPathSegment("off")
                .addPathSegment(code)
                .build()
            val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).get().build()
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    404 -> {
                        val text = response.body.string()
                        val json = runCatching { JSONObject(text) }.getOrNull()
                        if (json == null || !json.optBoolean("notFound"))
                            throw RabbitHttpException(404, "Rabbit API returned HTTP 404: ${text.trim().take(200)}")
                        BarcodeAnswer.NotFound(json.textOrNull("name"), json.textOrNull("brand"))
                    }
                    400 -> BarcodeAnswer.Invalid
                    else -> {
                        val json = JSONObject(successBody(response))
                        BarcodeAnswer.Found(ReferenceFoodDocument(
                            name = json.getString("name"),
                            description = json.textOrNull("description"),
                            food = json.getJSONObject("food"),
                            attribution = json.textOrNull("attribution").orEmpty(),
                            foodGroup = json.textOrNull("foodGroup"),
                        ))
                    }
                }
            }
        }

    /**
     * GET /api/restore/[kind]?after=[after]&limit=[limit]: one page of everything uploaded of [kind] (foods,
     * saved-meals, meal-entries or events), deletions included, oldest stored first. A 404 means the server is older
     * than restoring.
     */
    suspend fun getRestorePage(kind: String, after: String?, limit: Int = RESTORE_PAGE): RestorePage =
        withContext(Dispatchers.IO) {
            val url = "${baseUrl.trimEnd('/')}/api/restore".toHttpUrl().newBuilder()
                .addPathSegment(kind)
                .apply { if (after != null) addQueryParameter("after", after) }
                .addQueryParameter("limit", limit.toString())
                .build()
            val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).get().build()
            client.newCall(request).execute().use { response ->
                val json = JSONObject(successBody(response))
                val items = json.getJSONArray("items")
                RestorePage((0 until items.length()).map { items.getJSONObject(it) }, json.textOrNull("next"))
            }
        }

    /** GET /api/reference-sources: the reference food data's builds and checks. */
    suspend fun getReferenceSources(): ReferenceSourcesStatus =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/reference-sources")
                .header("X-Rabbit-Key", apiKey)
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val json = JSONObject(successBody(response))
                val updates = json.optJSONObject("updates")
                ReferenceSourcesStatus(
                    available = json.optBoolean("available"),
                    enabled = updates?.optBoolean("enabled", true) ?: false,
                    active = updates?.optJSONObject("active")?.let { referenceBuild(it) },
                    pending = updates?.optJSONObject("pending")?.let { referenceBuild(it) },
                    lastCheck = updates?.optJSONObject("lastCheck")?.let { referenceCheck(it) },
                    attribution = json.optJSONArray("providers")?.optJSONObject(0)?.textOrNull("attribution"),
                )
            }
        }

    /**
     * POST /api/reference-sources/check: has the server check FSANZ now, downloading only what changed and installing
     * (or holding for review) what it builds. Can take a minute, so it waits longer than other calls.
     */
    suspend fun checkReferenceSources(): ReferenceCheckInfo =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/reference-sources/check")
                .header("X-Rabbit-Key", apiKey)
                .post(EMPTY)
                .build()
            slowClient.newCall(request).execute().use { response -> referenceCheck(JSONObject(successBody(response))) }
        }

    /** POST /api/reference-sources/{provider}/activate: makes the pending build active. Returns the server's message. */
    suspend fun activateReference(provider: String = "ausnut"): String =
        withContext(Dispatchers.IO) {
            val url = "${baseUrl.trimEnd('/')}/api/reference-sources".toHttpUrl().newBuilder()
                .addPathSegment(provider)
                .addPathSegment("activate")
                .build()
            val request = Request.Builder().url(url).header("X-Rabbit-Key", apiKey).post(EMPTY).build()
            client.newCall(request).execute().use { response -> JSONObject(successBody(response)).textOrNull("message").orEmpty() }
        }

    /** GET /api/backups: the server's database backups. A 404 means the server is older than backups. */
    suspend fun getBackups(): BackupStatus =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url("${baseUrl.trimEnd('/')}/api/backups").header("X-Rabbit-Key", apiKey).get().build()
            client.newCall(request).execute().use { response ->
                val o = JSONObject(successBody(response))
                val drive = o.optJSONObject("drive")
                BackupStatus(
                    configured = o.optBoolean("configured"),
                    folder = o.textOrNull("folder"),
                    folderAvailable = o.optBoolean("folderAvailable"),
                    running = o.optBoolean("running"),
                    nextRunAt = o.time("nextRunAt"),
                    lastRun = o.optJSONObject("lastRun")?.let(::backupRun),
                    lastSuccess = o.optJSONObject("lastSuccess")?.let(::backupRun),
                    fileCount = o.optJSONArray("files")?.length() ?: 0,
                    totalBytes = o.optLong("totalBytes"),
                    freeBytes = drive?.optLong("freeBytes"),
                )
            }
        }

    /** POST /api/backups/run: backs the server's database up now and checks it (a few seconds). 409 while one is running. */
    suspend fun runBackup(): BackupRunInfo =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url("${baseUrl.trimEnd('/')}/api/backups/run").header("X-Rabbit-Key", apiKey).post(EMPTY).build()
            slowClient.newCall(request).execute().use { response -> backupRun(JSONObject(successBody(response))) }
        }

    /** GET /api/glucose/status: how the server's glucose collector (LibreLinkUp) is doing. */
    suspend fun getGlucoseStatus(): GlucoseCollectionStatus =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/glucose/status")
                .header("X-Rabbit-Key", apiKey)
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val json = JSONObject(successBody(response))
                fun time(name: String): Instant? =
                    if (json.isNull(name)) null else OffsetDateTime.parse(json.getString(name)).toInstant()
                fun int(name: String): Int? = if (json.isNull(name)) null else json.getInt(name)
                fun text(name: String): String? = if (json.isNull(name)) null else json.getString(name)
                val last = json.optJSONObject("lastSuccessfulCollection")
                GlucoseCollectionStatus(
                    collectorEnabled = json.optBoolean("collectorEnabled"),
                    intervalMinutes = int("intervalMinutes"),
                    lastAttemptAt = time("lastAttemptAt"),
                    lastAttemptSucceeded = if (json.isNull("lastAttemptSucceeded")) null else json.getBoolean("lastAttemptSucceeded"),
                    lastSuccessAt = time("lastSuccessAt"),
                    lastFailureAt = time("lastFailureAt"),
                    latestMeasurementAt = time("latestMeasurementAt"),
                    consecutiveFailures = json.optInt("consecutiveFailures"),
                    lastHttpStatusCode = int("lastHttpStatusCode"),
                    lastErrorType = text("lastErrorType"),
                    lastFetched = last?.optInt("fetched"),
                    lastInserted = last?.optInt("inserted"),
                )
            }
        }

    suspend fun getStatus(): RabbitServerStatus =
        withContext(Dispatchers.IO) {

            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/status")
                .header("X-Rabbit-Key", apiKey)
                .get()
                .build()

            client.newCall(request).execute().use { response ->

                val json = JSONObject(successBody(response))

                RabbitServerStatus(
                    heartRateSamples =
                        json.getInt("heartRateSamples"),

                    stepRecords =
                        json.getInt("stepRecords"),

                    sleepSessions = json.optInt("sleepSessions"),
                    exerciseSessions = json.optInt("exerciseSessions"),
                    hydrationRecords = json.optInt("hydrationRecords"),
                    distanceRecords = json.optInt("distanceRecords"),
                    caloriesRecords = json.optInt("caloriesRecords"),
                    events = json.optInt("events"),
                    meals = json.optInt("meals"),
                    insulinDoses = json.optInt("insulinDoses"),
                    medications = json.optInt("medications"),
                    ketones = json.optInt("ketones"),
                    moods = json.optInt("moods"),
                    illnesses = json.optInt("illnesses"),
                    notes = json.optInt("notes"),
                    foods = json.optInt("foods"),
                    savedMeals = json.optInt("savedMeals"),
                )
            }
        }

    /** POST /api/heart-rate. Returns how many samples the server says it received. */
    suspend fun uploadHeartRate(samples: List<HeartRateUpload>): Int {
        val body = JSONArray()
        for (sample in samples) {
            body.put(JSONObject().apply {
                put("source", sample.source)
                put("recordID", sample.recordId)
                put("sampleIndex", sample.sampleIndex)
                put("timestamp", iso(sample.timestamp))
                put("beatsPerMinute", sample.beatsPerMinute)
            })
        }
        return post("/api/heart-rate", body, samples.size)
    }

    /** POST /api/steps. Returns how many records the server says it received. */
    suspend fun uploadSteps(records: List<StepUpload>): Int {
        val body = JSONArray()
        for (record in records) {
            body.put(JSONObject().apply {
                put("source", record.source)
                put("recordID", record.recordId)
                put("startTime", iso(record.startTime))
                put("endTime", iso(record.endTime))
                put("count", record.count)
            })
        }
        return post("/api/steps", body, records.size)
    }

    /** POST /api/heart-rate/records. Returns how many records the server says it received. */
    suspend fun uploadHeartRateRecords(records: List<HeartRateRecordUpload>): Int {
        val body = JSONArray()
        for (record in records) {
            body.put(JSONObject().apply {
                put("source", record.source)
                put("recordID", record.recordId)
                put("samples", JSONArray().apply {
                    for ((time, bpm) in record.samples) {
                        put(JSONObject().put("timestamp", iso(time)).put("beatsPerMinute", bpm))
                    }
                })
            })
        }
        return post("/api/heart-rate/records", body, records.size)
    }

    /** POST /api/sleep. */
    suspend fun uploadSleep(sessions: List<SleepUpload>): Int {
        val body = JSONArray()
        for (session in sessions) {
            body.put(JSONObject().apply {
                put("source", session.source)
                put("recordID", session.recordId)
                put("startTime", iso(session.startTime))
                put("endTime", iso(session.endTime))
                put("title", session.title ?: JSONObject.NULL)
                put("notes", session.notes ?: JSONObject.NULL)
                put("stages", JSONArray().apply {
                    for ((start, end, stage) in session.stages) {
                        put(JSONObject().put("startTime", iso(start)).put("endTime", iso(end)).put("stage", stage))
                    }
                })
            })
        }
        return post("/api/sleep", body, sessions.size)
    }

    /** POST /api/exercise. */
    suspend fun uploadExercise(sessions: List<ExerciseUpload>): Int {
        val body = JSONArray()
        for (session in sessions) {
            body.put(JSONObject().apply {
                put("source", session.source)
                put("recordID", session.recordId)
                put("startTime", iso(session.startTime))
                put("endTime", iso(session.endTime))
                put("exerciseType", session.exerciseType)
                put("title", session.title ?: JSONObject.NULL)
                put("notes", session.notes ?: JSONObject.NULL)
                put("recordingMethod", session.recordingMethod)
            })
        }
        return post("/api/exercise", body, sessions.size)
    }

    /** POST /api/hydration (millilitres). */
    suspend fun uploadHydration(records: List<ValueUpload>): Int = postValues("/api/hydration", "volumeMilliliters", records)

    /** POST /api/distance (metres). */
    suspend fun uploadDistance(records: List<ValueUpload>): Int = postValues("/api/distance", "meters", records)

    /** POST /api/calories (kilocalories). */
    suspend fun uploadCalories(records: List<ValueUpload>): Int = postValues("/api/calories", "kilocalories", records)

    /** POST /api/deletions. */
    suspend fun uploadDeletions(deletions: List<DeletionUpload>): Int {
        val body = JSONArray()
        for (d in deletions) {
            body.put(JSONObject().put("kind", d.kind).put("source", d.source).put("recordID", d.recordId))
        }
        return post("/api/deletions", body, deletions.size)
    }

    /**
     * POST [path] (/api/foods, /api/saved-meals or /api/meal-entries) with whole documents (FoodUploads). Returns
     * how many the server says it received.
     */
    suspend fun uploadDocuments(path: String, documents: List<JSONObject>): Int =
        post(path, JSONArray().apply { documents.forEach { put(it) } }, documents.size)

    /** POST /api/events. */
    suspend fun uploadEvents(events: List<EventUpload>): Int {
        val body = JSONArray()
        for (e in events) {
            body.put(JSONObject().apply {
                put("id", e.id)
                put("type", e.type)
                put("timestamp", iso(e.timestamp))
                put("amount", e.amount ?: JSONObject.NULL)
                put("note", e.note ?: JSONObject.NULL)
                put("mood", e.mood ?: JSONObject.NULL)
                put("illness", e.illness ?: JSONObject.NULL)
                e.medication?.let {
                    put("medication", JSONObject().put("name", it.name).put("strength", it.strength ?: JSONObject.NULL).put("unit", it.unit.code))
                }
                e.deletedAt?.let { put("deletedAt", iso(it)) }
            })
        }
        return post("/api/events", body, events.size)
    }

    private suspend fun postValues(path: String, field: String, records: List<ValueUpload>): Int {
        val body = JSONArray()
        for (r in records) {
            body.put(JSONObject().apply {
                put("source", r.source)
                put("recordID", r.recordId)
                put("startTime", iso(r.startTime))
                put("endTime", iso(r.endTime))
                put(field, r.value)
                put("recordingMethod", r.recordingMethod)
            })
        }
        return post(path, body, records.size)
    }

    private suspend fun post(path: String, body: JSONArray, count: Int): Int =
        withContext(Dispatchers.IO) {
            // The server takes 1 to 1,000 items per request.
            require(count in 1..MAX_BATCH) { "Batches must hold 1 to $MAX_BATCH items." }

            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}$path")
                .header("X-Rabbit-Key", apiKey)
                .post(body.toString().toRequestBody(JSON))
                .build()

            client.newCall(request).execute().use { response ->
                JSONObject(successBody(response)).getInt("received")
            }
        }

    /** The response text, or an IOException that says why the server refused. */
    private fun successBody(response: Response): String {
        val text = response.body.string()
        if (!response.isSuccessful) {
            val detail = when (response.code) {
                401 -> "the API key was rejected"
                400 -> text.trim().trim('"').ifBlank { "the server rejected the data" }
                else -> text.trim().take(200).ifBlank { response.message }
            }
            throw RabbitHttpException(response.code, "Rabbit API returned HTTP ${response.code}: $detail")
        }
        if (text.isBlank()) throw IOException("Empty response")
        return text
    }

    companion object {
        const val MAX_BATCH = 1_000
        /** Records per restore page (the server allows up to 1,000). */
        const val RESTORE_PAGE = 500
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX").withZone(ZoneOffset.UTC)

        private fun iso(time: Instant): String = ISO.format(time.truncatedTo(ChronoUnit.MILLIS))

        private val EMPTY = ByteArray(0).toRequestBody(null)

        private fun JSONObject.time(name: String): Instant? =
            textOrNull(name)?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

        private fun referenceBuild(o: JSONObject) =
            ReferenceBuildInfo(release = o.textOrNull("release") ?: "—", builtAt = o.time("builtAt"), foodCount = o.optInt("foodCount"))

        private fun backupRun(o: JSONObject) = BackupRunInfo(
            at = o.time("at"),
            succeeded = o.optBoolean("succeeded"),
            message = o.textOrNull("message").orEmpty(),
            file = o.textOrNull("file"),
            bytes = if (o.isNull("bytes")) null else o.optLong("bytes"),
            warnings = o.optJSONArray("warnings")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
        )

        private fun referenceCheck(o: JSONObject) = ReferenceCheckInfo(
            at = o.time("at"),
            outcome = o.textOrNull("outcome") ?: "failed",
            message = o.textOrNull("message").orEmpty(),
            release = o.textOrNull("release"),
        )

        /** A string field, or null when it's missing, null or blank (optString would give "null"). */
        private fun JSONObject.textOrNull(name: String): String? = if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }
    }
}

package com.this_way_up.rabbit.data.remote

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

/** A bolus the insulin pump delivered. [carbohydrateGrams] is what was entered on the pump, or null for none. */
data class PumpBolus(val id: String, val time: Instant, val units: Double, val carbohydrateGrams: Double?)

/** One whole day's insulin as Glooko calculated it. The split is null when Glooko didn't give it. */
data class PumpDailyTotal(val date: LocalDate, val total: Double, val basal: Double?, val bolus: Double?)

/**
 * The pump's insulin from GET /api/pump/insulin, oldest first. It reaches the server hours late, so nothing after
 * [latestRecordAt] is known: a missing recent dose doesn't mean none was given. [latestRecordAt] is null when the
 * server has no pump data at all.
 */
data class PumpInsulin(
    val boluses: List<PumpBolus>,
    val dailyTotals: List<PumpDailyTotal>,
    val latestRecordAt: Instant?,
)

/** Reads the server's reply. A bolus or day without a usable amount is left out, never counted as zero. */
fun parsePumpInsulin(json: JSONObject): PumpInsulin = PumpInsulin(
    boluses = json.optJSONArray("boluses").objects().mapNotNull { o ->
        val units = o.amount("units") ?: return@mapNotNull null
        PumpBolus(o.getString("recordID"), o.time("timestamp") ?: return@mapNotNull null, units,
            o.amount("carbohydrateGrams")?.takeIf { it > 0 })
    }.sortedBy { it.time },
    dailyTotals = json.optJSONArray("dailyTotals").objects().mapNotNull { o ->
        val total = o.amount("totalUnits") ?: return@mapNotNull null
        PumpDailyTotal(LocalDate.parse(o.getString("localDate")), total, o.amount("basalUnits"), o.amount("bolusUnits"))
    }.sortedBy { it.date },
    latestRecordAt = json.time("latestRecordAt"),
)

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

private fun JSONObject.amount(name: String): Double? =
    if (isNull(name)) null else optDouble(name).takeIf { it.isFinite() && it >= 0 }

private fun JSONObject.time(name: String): Instant? =
    if (isNull(name)) null else OffsetDateTime.parse(getString(name)).toInstant()

package com.this_way_up.rabbit.ui.insights

import com.this_way_up.rabbit.health.glucose.GlucoseReading
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.sqrt

/** One day of glucose, in mmol/L. Every figure is null on a day without readings. */
data class GlucoseDay(
    val date: LocalDate,
    val average: Double? = null,
    val minimum: Double? = null,
    val maximum: Double? = null,
    /** Share of the day's time within the target range, 0–1. */
    val inRange: Double? = null,
)

/** Glucose Trends over the Insights range, in mmol/L (converted for display). */
data class GlucoseInsights(
    /** The range's days including today, oldest first. */
    val days: List<GlucoseDay> = emptyList(),
    val average: Double? = null,
    /** Coefficient of variation: standard deviation over mean, as a percentage. */
    val variability: Double? = null,
    /** Shares of the period's time below, within and above the target range, 0–1 (they add up to 1). */
    val below: Double? = null,
    val inRange: Double? = null,
    val above: Double? = null,
    val readings: Int = 0,
)

/**
 * The longest gap a reading speaks for. LibreLinkUp gives a reading every 15 minutes for history and every minute
 * for the latest, so each reading is weighted by the time until the next one (up to this), rather than counted:
 * otherwise the minute-by-minute recent readings would outweigh the rest of the day.
 */
private val MAX_WEIGHT: Duration = Duration.ofMinutes(15)
/** The weight of the last reading, which has nothing after it. */
private val LAST_WEIGHT: Duration = Duration.ofMinutes(5)

/**
 * Daily and period figures from [readings] (any order) for [dates], against the target range
 * [targetLow]..[targetHigh] (mmol/L, inclusive). Days are local to [zone].
 */
fun glucoseInsights(
    readings: List<GlucoseReading>,
    dates: List<LocalDate>,
    targetLow: Double,
    targetHigh: Double,
    zone: ZoneId,
): GlucoseInsights {
    if (dates.isEmpty()) return GlucoseInsights()
    val start = dates.first().atStartOfDay(zone).toInstant()
    val end = dates.last().plusDays(1).atStartOfDay(zone).toInstant()
    val sorted = readings.filter { it.time >= start && it.time < end }.sortedBy { it.time }.distinctBy { it.time }
    if (sorted.isEmpty()) return GlucoseInsights(days = dates.map { GlucoseDay(it) })

    val weighted = sorted.mapIndexed { i, r ->
        val next = sorted.getOrNull(i + 1)?.time
        val weight = if (next == null) LAST_WEIGHT else minOf(Duration.between(r.time, next), MAX_WEIGHT)
        r to weight.seconds.toDouble().coerceAtLeast(1.0)
    }

    class Totals(val items: List<Pair<GlucoseReading, Double>>) {
        val weight = items.sumOf { it.second }
        val mean = items.sumOf { it.first.mmolPerLitre * it.second } / weight
        fun share(test: (Double) -> Boolean) = items.filter { test(it.first.mmolPerLitre) }.sumOf { it.second } / weight
        val sd: Double get() = sqrt(items.sumOf { (r, w) -> w * (r.mmolPerLitre - mean).let { it * it } } / weight)
    }

    val byDay = weighted.groupBy { it.first.time.atZone(zone).toLocalDate() }
    val days = dates.map { date ->
        val items = byDay[date] ?: return@map GlucoseDay(date)
        val t = Totals(items)
        GlucoseDay(date, t.mean, items.minOf { it.first.mmolPerLitre }, items.maxOf { it.first.mmolPerLitre },
            t.share { it in targetLow..targetHigh })
    }
    val all = Totals(weighted)
    val below = all.share { it < targetLow }
    val above = all.share { it > targetHigh }
    return GlucoseInsights(
        days = days,
        average = all.mean,
        variability = if (all.mean > 0) all.sd / all.mean * 100 else null,
        below = below,
        inRange = (1 - below - above).coerceIn(0.0, 1.0),
        above = above,
        readings = sorted.size,
    )
}

/** How many hours back from [now] reach the start of [first] (local to [zone]), for GET /api/glucose. */
fun glucoseHoursSince(first: LocalDate, now: Instant, zone: ZoneId): Int =
    Duration.between(first.atStartOfDay(zone).toInstant(), now).toHours().toInt() + 1

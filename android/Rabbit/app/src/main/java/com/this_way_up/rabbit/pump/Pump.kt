package com.this_way_up.rabbit.pump

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.data.remote.PumpBolus
import com.this_way_up.rabbit.data.remote.PumpDailyTotal
import com.this_way_up.rabbit.events.TimelineEvent
import com.this_way_up.rabbit.events.TimelineKind
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.text.plural
import com.this_way_up.rabbit.text.text
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How many days of pump data the app asks for: the most the server gives at once. */
const val PUMP_DAYS = 31

/**
 * A pump bolus as a timeline row and chart marker: "Pump bolus • 4.25 units", "From the pump, 40g carbs entered.".
 * It's named apart from insulin logged by hand, which may describe the same dose. The two are never merged.
 */
fun PumpBolus.toTimeline(): TimelineEvent = TimelineEvent(
    "pump-$id", TimelineKind.INSULIN, text(R.string.timeline_pump_bolus), unitsText(units),
    carbohydrateGrams?.let { text(R.string.timeline_pump_bolus_carbs, amount(it, 0)) } ?: text(R.string.timeline_pump_bolus_subtitle),
    time,
)

/** "4.25 units", "1 unit": pumps deliver in twentieths of a unit, so two decimals are kept. */
fun unitsText(units: Double): UiText =
    plural(R.plurals.timeline_insulin_units, if (units == 1.0) 1 else 2, amount(units, 2))

/** [value] with at most [decimals] decimals and no trailing zeros. */
fun amount(value: Double, decimals: Int): String = NumberFormat.getNumberInstance(Locale.getDefault()).run {
    maximumFractionDigits = decimals
    isGroupingUsed = false
    format(BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP))
}

/** When the pump's data runs out: "1:26 pm" today, "Wed 1:26 pm" this week, "3 Dec 1:26 pm" before that. */
fun untilText(until: Instant, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
    val local = until.atZone(zone)
    val date = local.toLocalDate()
    val pattern = when {
        date == today -> "h:mm a"
        date > today.minusDays(7) -> "EEE h:mm a"
        else -> "d MMM h:mm a"
    }
    return DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(local)
}

/** One day on the Insulin card. The amounts are null when Glooko has no total for it. */
data class InsulinDay(val date: LocalDate, val total: Double?, val basal: Double?, val bolus: Double?)

/** The Insulin card's figures. Averages cover only the days that have the figure. */
data class InsulinInsights(
    val days: List<InsulinDay>,
    val averageTotal: Double?,
    val averageBasal: Double?,
    val averageBolus: Double?,
) {
    val daysWithTotals: Int get() = days.count { it.total != null }
}

/** [totals] laid out over [dates] (whole days, oldest first). A day without a total stays unknown, not zero. */
fun insulinInsights(totals: List<PumpDailyTotal>, dates: List<LocalDate>): InsulinInsights {
    val byDate = totals.associateBy { it.date }
    val days = dates.map { date -> byDate[date].let { InsulinDay(date, it?.total, it?.basal, it?.bolus) } }
    fun average(value: (InsulinDay) -> Double?) = days.mapNotNull(value).takeIf { it.isNotEmpty() }?.average()
    return InsulinInsights(days, average { it.total }, average { it.basal }, average { it.bolus })
}

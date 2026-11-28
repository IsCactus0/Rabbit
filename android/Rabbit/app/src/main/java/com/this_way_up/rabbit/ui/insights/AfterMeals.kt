package com.this_way_up.rabbit.ui.insights

import com.this_way_up.rabbit.data.remote.AnalyticsComparison
import com.this_way_up.rabbit.data.remote.AnalyticsSession
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Whether a meal's three hours after can be described yet. */
enum class ResponseStatus {
    COMPLETE,
    /** Less than three hours since the meal began. */
    IN_PROGRESS,
    /** Too few readings before or after it, or gaps in them. */
    NOT_ENOUGH_READINGS,
}

/** How long after the start of a meal is described. */
const val AFTER_MINUTES = 180

/**
 * Glucose after one meal, in mmol/L, as Rabbit.Api's session analysis describes it. A meal here is a [session]:
 * foods logged within 45 minutes of each other (over at most 90 minutes) count as one. [baseline] is the middle of
 * the readings in the 20 minutes before its first food; [curve] is glucose every 5 minutes for 3 hours from then,
 * null across gaps in the readings (the server never bridges a gap of more than 15 minutes).
 */
data class SessionResponse(
    val session: AnalyticsSession,
    val baseline: Double?,
    /** Highest reading in the 3 hours after, minus [baseline] (negative when glucose only fell). */
    val rise: Double?,
    /** Minutes from the first food to the highest reading. */
    val peakMinute: Double?,
    val curve: List<Pair<Int, Double?>>,
    val status: ResponseStatus,
    /** Kept for the typical figures by the server: complete, and no meal with carbohydrate in the 3 hours after. */
    val comparable: Boolean,
    /** How soon the next meal began, when it was within the 3 hours (so the readings reflect both). */
    val nextMealAfter: Duration?,
) {
    val start: Instant get() = session.start
    val peak: Double? get() = if (baseline != null && rise != null) baseline + rise else null
    val timeToPeak: Duration? get() = peakMinute?.let { Duration.ofSeconds(Math.round(it * 60)) }
}

/** The Food card's After Meals over the Insights range. */
data class AfterMeals(
    /** Every meal that began in the range, oldest first. */
    val responses: List<SessionResponse> = emptyList(),
) {
    val meals: Int get() = responses.size
    val withGlucose: Int get() = responses.count { it.status == ResponseStatus.COMPLETE }

    /** The middle rise of the comparable meals ([SessionResponse.comparable]). */
    val typicalRise: Double? get() = median(responses.filter { it.comparable }.mapNotNull { it.rise })

    /** The middle time to the highest reading, of the comparable meals. */
    val typicalTimeToPeak: Duration? get() =
        median(responses.filter { it.comparable }.mapNotNull { it.peakMinute })?.let { Duration.ofSeconds(Math.round(it * 60)) }
}

/**
 * After Meals from the server's [comparison], keeping the meals that began on [dates] (local to [zone]). [now] decides
 * which incomplete ones are still in progress.
 */
fun afterMeals(comparison: AnalyticsComparison, dates: List<LocalDate>, now: Instant, zone: ZoneId): AfterMeals {
    if (dates.isEmpty()) return AfterMeals()
    val from = dates.first().atStartOfDay(zone).toInstant()
    val to = dates.last().plusDays(1).atStartOfDay(zone).toInstant()
    val after = Duration.ofMinutes(AFTER_MINUTES.toLong())
    return AfterMeals(comparison.episodes
        .filter { !it.session.start.isBefore(from) && it.session.start.isBefore(to) }
        .sortedBy { it.session.start }
        .map { e ->
            val start = e.session.start
            SessionResponse(
                session = e.session,
                baseline = e.baselineMmolL,
                rise = e.peakChangeMmolL,
                peakMinute = e.peakMinute,
                curve = e.glucose.sortedBy { it.minute }.map { p ->
                    p.minute to e.baselineMmolL?.let { b -> p.changeMmolL?.plus(b) }
                },
                status = when {
                    e.complete -> ResponseStatus.COMPLETE
                    now.isBefore(start.plus(after)) -> ResponseStatus.IN_PROGRESS
                    else -> ResponseStatus.NOT_ENOUGH_READINGS
                },
                comparable = e.complete && e.selectedForCurrentFilters,
                nextMealAfter = e.followingSessionStarts.filter { it.isAfter(start) && !it.isAfter(start.plus(after)) }
                    .minOrNull()?.let { Duration.between(start, it) },
            )
        })
}

private fun median(values: List<Double>): Double? {
    if (values.isEmpty()) return null
    val s = values.sorted()
    return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
}

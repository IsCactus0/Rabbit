package com.this_way_up.rabbit.ui.insights

import com.this_way_up.rabbit.data.remote.AnalyticsComparison
import com.this_way_up.rabbit.data.remote.AnalyticsFoodEntry
import com.this_way_up.rabbit.data.remote.AnalyticsGlucosePoint
import com.this_way_up.rabbit.data.remote.AnalyticsSession
import com.this_way_up.rabbit.data.remote.AnalyticsSessionEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class AfterMealsTest {
    private val zone: ZoneId = ZoneOffset.ofHours(8)
    private val monday = LocalDate.of(2026, 10, 12)
    private val dates = (0L..6L).map { monday.plusDays(it) }
    private val later = monday.plusDays(7).atStartOfDay(zone).toInstant()

    private fun at(day: Int, hour: Int, minute: Int = 0): Instant =
        monday.plusDays(day.toLong()).atTime(hour, minute).atZone(zone).toInstant()

    private fun session(id: String, start: Instant) = AnalyticsSession(
        "session:$id", start, start, listOf(AnalyticsFoodEntry(id, id, start, 0.0, 30.0)), 30.0, 30.0, 0, true)

    /** A session whose change from [baseline] is [changes] at 0, 5, 10… minutes (null for a gap). */
    private fun episode(
        id: String, start: Instant, baseline: Double? = 6.0, vararg changes: Double?,
        complete: Boolean = true, selected: Boolean = complete, peakMinute: Double? = null,
        following: List<Instant> = emptyList(),
    ) = AnalyticsSessionEpisode(
        session = session(id, start),
        baselineMmolL = baseline,
        peakChangeMmolL = changes.filterNotNull().maxOrNull()?.takeIf { baseline != null },
        complete = complete,
        measurementFlags = if (complete) emptyList() else listOf("short_postmeal_coverage"),
        contextFlags = emptyList(),
        glucose = changes.mapIndexed { i, c -> AnalyticsGlucosePoint(i * 5, c) },
        insulinPrevious6h = emptyList(), insulinNext3h = emptyList(),
        exercisePrevious3h = emptyList(), exerciseNext3h = emptyList(),
        precedingSessions = 0, followingSessions = following.size,
        selectedForCurrentFilters = selected,
        exclusionReasons = if (selected) emptyList() else listOf("following_session_positive_or_unknown_carbohydrate"),
        peakMinute = peakMinute,
        followingSessionStarts = following,
    )

    private fun comparison(vararg episodes: AnalyticsSessionEpisode) =
        AnalyticsComparison(episodes.size, episodes.count { it.complete }, episodes.count { it.selectedForCurrentFilters },
            episodes.toList(), emptyList())

    @Test
    fun aMealsFiguresAreTheServersBaselineRiseAndTimeToTheHighest() {
        val r = afterMeals(comparison(episode("breakfast", at(0, 8), 6.0, 0.2, 1.0, 2.5, 3.1, 2.0, peakMinute = 17.5)),
            dates, later, zone).responses.single()
        assertEquals(ResponseStatus.COMPLETE, r.status)
        assertEquals(6.0, r.baseline!!, 0.0)
        assertEquals(3.1, r.rise!!, 1e-9)
        assertEquals(9.1, r.peak!!, 1e-9)
        assertEquals(Duration.ofSeconds(1050), r.timeToPeak)
        // Glucose itself, not the change: baseline plus each change.
        assertEquals(listOf(0 to 6.2, 5 to 7.0, 10 to 8.5), r.curve.take(3).map { (m, v) -> m to Math.round(v!! * 10) / 10.0 })
        assertTrue(r.comparable)
        assertNull(r.nextMealAfter)
    }

    @Test
    fun gapsStayGapsAndNoBaselineMeansNoCurve() {
        val gap = afterMeals(comparison(episode("lunch", at(0, 12), 6.0, 0.5, null, 1.0)), dates, later, zone).responses.single()
        assertNull(gap.curve[1].second)
        assertEquals(7.0, gap.curve[2].second!!, 1e-9)

        val none = afterMeals(comparison(episode("lunch", at(0, 12), null, 0.5, 1.0, complete = false)), dates, later, zone)
            .responses.single()
        assertTrue(none.curve.all { it.second == null })
        assertNull(none.peak)
        assertEquals(ResponseStatus.NOT_ENOUGH_READINGS, none.status)
    }

    @Test
    fun anIncompleteMealIsInProgressForItsFirstThreeHours() {
        val e = episode("dinner", at(2, 18), 6.0, 0.5, complete = false)
        assertEquals(ResponseStatus.IN_PROGRESS, afterMeals(comparison(e), dates, at(2, 20, 59), zone).responses.single().status)
        assertEquals(ResponseStatus.NOT_ENOUGH_READINGS, afterMeals(comparison(e), dates, at(2, 21), zone).responses.single().status)
        // A complete one is complete whenever it's looked at.
        assertEquals(ResponseStatus.COMPLETE,
            afterMeals(comparison(episode("dinner", at(2, 18), 6.0, 0.5)), dates, at(2, 20), zone).responses.single().status)
    }

    @Test
    fun onlyMealsThatBeganOnTheRangesLocalDaysAreKeptOldestFirst() {
        val food = afterMeals(comparison(
            episode("late", at(3, 19), 6.0, 1.0),
            episode("before", at(-1, 23, 59), 6.0, 1.0),
            episode("early", at(0, 0), 6.0, 1.0),
            episode("after", at(7, 0), 6.0, 1.0),
        ), dates, later, zone)
        assertEquals(listOf("session:early", "session:late"), food.responses.map { it.session.sessionID })
        assertEquals(2, food.meals)
    }

    @Test
    fun aMealSoonAfterIsNotedAndTheServersSelectionDecidesTheTypicalFigures() {
        val food = afterMeals(comparison(
            episode("a", at(0, 8), 6.0, 1.0, peakMinute = 30.0),
            episode("b", at(1, 8), 6.0, 4.0, peakMinute = 60.0, selected = false, following = listOf(at(1, 9))),
            episode("c", at(2, 8), 6.0, 2.0, peakMinute = 45.0),
            episode("d", at(3, 8), 6.0, 3.0, peakMinute = 50.0),
            episode("e", at(4, 8), 6.0, 0.5, complete = false),
        ), dates, later, zone)
        assertEquals(Duration.ofHours(1), food.responses[1].nextMealAfter)
        assertFalse(food.responses[1].comparable)
        assertFalse(food.responses[4].comparable)
        // The middle of a, c and d.
        assertEquals(2.0, food.typicalRise!!, 1e-9)
        assertEquals(Duration.ofMinutes(45), food.typicalTimeToPeak)
        assertEquals(4, food.withGlucose)
        assertEquals(5, food.meals)
    }

    @Test
    fun aFollowingSessionMoreThanThreeHoursLaterIsNotAnOverlap() {
        val r = afterMeals(comparison(episode("a", at(0, 8), 6.0, 1.0, following = listOf(at(0, 11, 1)))), dates, later, zone)
            .responses.single()
        assertNull(r.nextMealAfter)
    }

    @Test
    fun noDatesMeansNothing() {
        assertTrue(afterMeals(comparison(episode("a", at(0, 8), 6.0, 1.0)), emptyList(), later, zone).responses.isEmpty())
    }
}

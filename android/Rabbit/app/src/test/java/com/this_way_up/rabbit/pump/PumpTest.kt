package com.this_way_up.rabbit.pump

import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.data.remote.PumpBolus
import com.this_way_up.rabbit.data.remote.PumpCollectionStatus
import com.this_way_up.rabbit.data.remote.PumpDailyTotal
import com.this_way_up.rabbit.data.remote.parsePumpCollectionStatus
import com.this_way_up.rabbit.data.remote.parsePumpInsulin
import com.this_way_up.rabbit.events.TimelineKind
import com.this_way_up.rabbit.text.text
import com.this_way_up.rabbit.ui.history.HistoryFilter
import com.this_way_up.rabbit.ui.history.HistoryState
import com.this_way_up.rabbit.ui.home.HomeState
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** The pump's insulin: the server's reply, timeline rows, daily figures and how far the data reaches. Invented data. */
class PumpTest {
    private val original = Locale.getDefault()
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 12, 31)

    @Before fun useOneLocale() = Locale.setDefault(Locale.UK)
    @After fun restoreLocale() = Locale.setDefault(original)

    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant = date.atTime(hour, minute).atZone(zone).toInstant()

    @Test fun readsTheServersReplyWithoutTurningUnknownIntoZero() {
        val insulin = parsePumpInsulin(JSONObject("""
            {"start":"2026-12-30T00:00:00+00:00","latestRecordAt":"2026-12-31T05:26:37+00:00","notice":"n",
             "boluses":[
               {"recordID":"b","timestamp":"2026-12-30T04:00:00+00:00","units":4.25,"carbohydrateGrams":40,"type":"suggested"},
               {"recordID":"a","timestamp":"2026-12-29T04:00:00+00:00","units":2,"carbohydrateGrams":0,"type":null},
               {"recordID":"c","timestamp":"2026-12-30T05:00:00+00:00","units":null,"carbohydrateGrams":null}],
             "manualBasals":[],"intervals":[],
             "dailyTotals":[
               {"localDate":"2026-12-30","totalUnits":40.5,"basalUnits":null,"bolusUnits":null},
               {"localDate":"2026-12-29","totalUnits":38,"basalUnits":30.4,"bolusUnits":7.6}]}
        """))
        assertEquals(listOf("a", "b"), insulin.boluses.map { it.id })
        assertNull(insulin.boluses.first().carbohydrateGrams)
        assertEquals(4.25, insulin.boluses.last().units, 1e-9)
        assertEquals(LocalDate.of(2026, 12, 29), insulin.dailyTotals.first().date)
        assertNull(insulin.dailyTotals.last().basal)
        assertEquals(Instant.parse("2026-12-31T05:26:37Z"), insulin.latestRecordAt)
    }

    @Test fun aServerWithoutPumpDataShowsNothing() {
        val state = PumpState(parsePumpInsulin(JSONObject("""{"latestRecordAt":null,"boluses":[],"dailyTotals":[]}""")))
        assertEquals(PumpState(), state)
        assertNull(HistoryState(today = today, date = today, pumpDataUntil = state.dataUntil).pumpNote)
    }

    @Test fun bolusRowsKeepTwoDecimalsAndSayTheyreFromThePump() {
        val row = PumpBolus("x", at(today, 12), 4.25, 40.0).toTimeline()
        assertEquals("pump-x", row.id)
        assertEquals(TimelineKind.INSULIN, row.kind)
        assertEquals(text(R.string.timeline_pump_bolus), row.title)
        assertEquals(text(R.string.timeline_pump_bolus_carbs, "40"), row.subtitle)
        assertEquals(unitsText(4.25), row.detail)
        assertEquals("4.25", amount(4.25, 2))
        assertEquals("0.05", amount(0.05, 2))
        assertEquals("6", amount(6.0, 2))
        assertEquals("39.3", amount(39.25, 1))
    }

    @Test fun bolusesAppearOnTodayBesideLoggedInsulinWithoutMerging() {
        val bolus = PumpBolus("x", at(today, 12), 4.0, null).toTimeline()
        val logged = bolus.copy(id = "logged", title = text(R.string.timeline_insulin))
        val state = HomeState(today = today, loggedEvents = listOf(logged), pumpEvents = listOf(bolus))
        assertEquals(setOf("logged", "pump-x"), state.glucoseMarkers.map { it.id }.toSet())
        assertEquals(2, state.recentEvents.size)
    }

    @Test fun historyFiltersPumpBolusesByDayAndKind() {
        val rows = listOf(PumpBolus("x", at(today, 9), 4.0, null), PumpBolus("y", at(today.minusDays(1), 9), 3.0, null)).map { it.toTimeline() }
        val state = HistoryState(today = today, date = today, pump = rows)
        assertEquals(listOf("pump-x"), state.events.map { it.id })
        assertEquals(1, state.copy(filter = HistoryFilter.INSULIN).events.size)
        assertTrue(state.copy(filter = HistoryFilter.MEALS).events.isEmpty())
    }

    @Test fun historySaysWhereThePumpsDataEnds() {
        val until = at(today.minusDays(1), 13, 26)
        fun note(date: LocalDate, filter: HistoryFilter = HistoryFilter.ALL) =
            HistoryState(today = today, date = date, filter = filter, pumpDataUntil = until).pumpNote
        val ends = text(R.string.pump_data_until, untilText(until, today))
        assertEquals(ends, note(today))
        assertEquals(ends, note(today.minusDays(1)))
        assertNull(note(today.minusDays(2)))
        assertNull(note(today, HistoryFilter.WATER))
        assertNotNull(note(today, HistoryFilter.INSULIN))
        assertNull(note(today.minusDays(30)))
        assertEquals(text(R.string.pump_history_limit, PUMP_DAYS), note(today.minusDays(31)))
    }

    @Test fun untilNamesTheDayUnlessItsToday() {
        assertEquals("1:26 pm", untilText(at(today, 13, 26), today).lowercase())
        assertEquals("wed 1:26 pm", untilText(at(today.minusDays(1), 13, 26), today).lowercase())
        assertEquals("3 dec 1:26 pm", untilText(at(LocalDate.of(2026, 12, 3), 13, 26), today).lowercase())
    }

    @Test fun settingsSaysHowGlookoIsDoing() {
        val checked = at(today, 18, 10)
        val until = at(today, 13, 26)
        val working = parsePumpCollectionStatus(JSONObject("""
            {"collectorEnabled":true,"intervalMinutes":30,"lastSuccessAt":"$checked","latestRecordAt":"$until",
             "lastFailureAt":null,"consecutiveFailures":0,"lastHttpStatusCode":null,"lastErrorType":null,"unavailable":[]}
        """))
        val failing = working.copy(consecutiveFailures = 2, lastErrorType = "HttpRequestException")
        val connected = GlookoConnection(serverConfigured = true, status = working)
        fun check(expected: Int, connection: GlookoConnection, vararg args: Any) =
            assertEquals(text(expected, *args), connection.summary(today))
        val checkedText = untilText(checked, today)

        check(R.string.settings_glooko_working, connected, checkedText, untilText(until, today))
        check(R.string.settings_glooko_empty, connected.copy(status = working.copy(latestRecordAt = null)), checkedText)
        check(R.string.settings_glooko_waiting, connected.copy(status = working.copy(lastSuccessAt = null, latestRecordAt = null)))
        check(R.string.settings_glooko_failing, connected.copy(status = failing), checkedText)
        check(R.string.settings_glooko_never_worked, connected.copy(status = failing.copy(lastSuccessAt = null)))
        check(R.string.settings_glooko_sign_in, connected.copy(status = failing.copy(lastErrorType = "GlookoSignInException")))
        check(R.string.settings_glooko_off, connected.copy(status = working.copy(collectorEnabled = false)))
        check(R.string.settings_glooko_unknown, connected.copy(statusFailed = true))
        check(R.string.settings_glooko_loading, GlookoConnection(serverConfigured = true))
        check(R.string.settings_glooko_unfinished, connected.copy(checkUnfinished = true))
        check(R.string.settings_glooko_refused, connected.copy(status = failing.copy(lastHttpStatusCode = 403)))
        check(R.string.server_set_up_first, GlookoConnection())
    }

    @Test fun glookoOffersToTryAgainOnlyAfterAFailure() {
        val status = PumpCollectionStatus(true, at(today, 18), at(today, 13), 0, null, null)
        val connected = GlookoConnection(serverConfigured = true, status = status)
        assertTrue(connected.canCheck)
        assertFalse(connected.failing)
        assertTrue(connected.copy(statusFailed = true).failing)
        assertTrue(connected.copy(checkUnfinished = true).failing)
        assertTrue(connected.copy(status = status.copy(consecutiveFailures = 1)).failing)
        assertFalse(connected.copy(status = status.copy(collectorEnabled = false)).canCheck)
        assertFalse(GlookoConnection().canCheck)
    }

    @Test fun averagesCoverOnlyDaysWithTotals() {
        val dates = (3L downTo 1L).map { today.minusDays(it) }
        val insights = insulinInsights(listOf(
            PumpDailyTotal(dates[0], 40.0, 32.0, 8.0),
            PumpDailyTotal(dates[2], 50.0, null, null),
            PumpDailyTotal(today.minusDays(20), 99.0, 99.0, 0.0),
        ), dates)
        assertEquals(45.0, insights.averageTotal!!, 1e-9)
        assertEquals(32.0, insights.averageBasal!!, 1e-9)
        assertEquals(2, insights.daysWithTotals)
        assertNull(insights.days[1].total)
        assertNull(insulinInsights(emptyList(), dates).averageTotal)
    }
}

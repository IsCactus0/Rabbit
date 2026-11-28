package com.this_way_up.rabbit.data.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contract-shape tests against ASP.NET Core's camelCase serialization of session-v7.0 records. */
class AnalyticsModelsTest {
    private val session = """
        {
          "sessionID":"session:pie", "startUtc":"2026-10-20T06:46:36.157+00:00",
          "endUtc":"2026-10-20T07:19:21.534+00:00", "inferred":true,
          "knownCarbohydrateGrams":80.55,"carbohydrateGrams":80.55,"unknownCarbohydrateEntries":0,
          "entries":[
            {"mealID":"pie", "name":"Meat pie", "timestampUtc":"2026-10-20T06:46:36.157+00:00",
             "minutesSinceSessionStart":0.0, "carbohydrateGrams":43.75,"savedMealID":null},
            {"mealID":"coffee", "name":"Iced coffee", "timestampUtc":"2026-10-20T07:19:21.534+00:00",
             "minutesSinceSessionStart":32.756,"carbohydrateGrams":36.8,"savedMealID":null}
          ]
        }
    """.trimIndent()

    @Test fun parsesSessionListAndMembership() {
        val result = parseAnalyticsSessions(JSONObject("""{"contractVersion":"session-v7.0","sessions":[$session]}"""))
        assertEquals(1, result.sessions.size)
        val s = result.sessions.single()
        assertTrue(s.inferred)
        assertEquals("session:pie", s.sessionID)
        assertEquals("Meat pie + Iced coffee", s.name)
        assertEquals(80.55, s.knownCarbohydrateGrams, 1e-9)
        assertEquals(32.756, s.entries.last().minute, 1e-9)
        assertEquals("coffee", s.entries.last().mealID)
    }

    @Test fun parsesDetailAndPreservesMissingGlucosePoints() {
        val detail = JSONObject("""
        {
            "session": $session,
            "response": {
                "baselineMmolL": 20.1492, "peakChangeMmolL": 2.7754,
                "measurementComplete": true, "measurementFlags": [],
                "alignedChange": [
                    {"minute":0,"changeMmolL":1.29},
                    {"minute":5,"changeMmolL":null},
                    {"minute":10,"changeMmolL":2.32}]
            },
            "context": {
                "previousSessions": [], "followingSessions": [{"sessionID":"session:tea"}],
                "recordedInsulinPrevious6h": [{"eventID":"dose", "minutesRelativeToSession":-6.93,"units":22}],
                "recordedInsulinNext3h":[],
                "recordedExercisePrevious3h":[],"recordedExerciseNext3h":[],
                "contextFlags":["changing_premeal_glucose"]
            },
            "selectedForCurrentFilters":true,"exclusionReasons":[]
        }
        """.trimIndent())
        val result = parseAnalyticsEpisode(detail)
        assertEquals(20.1492, result.baselineMmolL!!, 1e-8)
        assertEquals(2.7754, result.peakChangeMmolL!!, 1e-8)
        assertNull(result.glucose[1].changeMmolL)
        assertEquals(1, result.followingSessions)
        assertEquals(-6.93, result.insulinPrevious6h.single().minute, 1e-8)
        assertTrue(result.selectedForCurrentFilters)
        assertTrue(result.complete)
    }

    @Test fun partialCarbohydrateIsNotSilentlyReadAsZero() {
        val s = JSONObject(session)
        s.put("carbohydrateGrams", JSONObject.NULL)
        s.put("unknownCarbohydrateEntries", 1)
        s.getJSONArray("entries").getJSONObject(0).put("carbohydrateGrams", JSONObject.NULL)
        val result = parseAnalyticsSession(s)
        assertNull(result.carbohydrateGrams)
        assertNull(result.entries.first().carbohydrateGrams)
        assertEquals(1, result.unknownCarbohydrateEntries)
    }

    @Test fun parsesAComparisonWithPeakTimesAndFollowingSessions() {
        val episode = """{
            "session": $session,
            "response": {"baselineMmolL":6.1,"peakChangeMmolL":3.2,"peakMinute":47.5,
                "measurementComplete":true,"measurementFlags":[],"alignedChange":[{"minute":0,"changeMmolL":0.1}]},
            "context": {"previousSessions":[],
                "followingSessions":[{"sessionID":"session:tea","startUtc":"2026-10-20T08:05:00+00:00"}],
                "contextFlags":["other_session_in_following_3h"],
                "recordedInsulinPrevious6h":[],"recordedInsulinNext3h":[],
                "recordedExercisePrevious3h":[],"recordedExerciseNext3h":[]},
            "selectedForCurrentFilters":false,"exclusionReasons":["following_session_positive_or_unknown_carbohydrate"]
        }"""
        val result = parseAnalyticsComparison(JSONObject("""{
            "contractVersion":"session-v7.0","analysisLabel":"Eating sessions","candidateCount":1,
            "completeGlucoseEpisodes":1,"selectedForCurrentFilters":0,
            "exclusionReasonCounts":{"following_session_positive_or_unknown_carbohydrate":1},
            "episodes":[$episode],
            "aggregate":[{"minute":0,"n":1,"medianMmolL":null,"p25MmolL":null,"p75MmolL":null}],
            "notes":"Exploratory."
        }"""))
        assertEquals(1, result.candidateCount)
        assertEquals(0, result.selectedForCurrentFilters)
        val e = result.episodes.single()
        assertEquals(47.5, e.peakMinute!!, 1e-9)
        assertEquals(listOf(java.time.Instant.parse("2026-10-20T08:05:00Z")), e.followingSessionStarts)
        assertFalse(e.selectedForCurrentFilters)
        assertEquals(1, result.aggregate.single().n)
        assertNull(result.aggregate.single().medianMmolL)
    }

    @Test fun anOlderServerWithoutPeakTimesStillParses() {
        val detail = JSONObject("""{
            "session": $session,
            "response": {"baselineMmolL":6.0,"peakChangeMmolL":1.0,
                "measurementComplete":true,"measurementFlags":[],"alignedChange":[]},
            "context": {"previousSessions":[],"followingSessions":[{"sessionID":"session:tea"}],"contextFlags":[],
                "recordedInsulinPrevious6h":[],"recordedInsulinNext3h":[],
                "recordedExercisePrevious3h":[],"recordedExerciseNext3h":[]},
            "selectedForCurrentFilters":true,"exclusionReasons":[]
        }""")
        val result = parseAnalyticsEpisode(detail)
        assertNull(result.peakMinute)
        assertTrue(result.followingSessionStarts.isEmpty())
        assertEquals(1, result.followingSessions)
    }

    @Test fun rejectsUnsupportedContract() {
        val result = runCatching { parseAnalyticsSessions(JSONObject("""{"contractVersion":"session-v8.0","sessions":[]}""")) }
        assertTrue(result.isFailure)
    }

    @Test fun readsIncompleteResponseWithoutFabricatingGlucose() {
        val detail = JSONObject("""{
            "session": $session,
            "response": {"baselineMmolL":null,"peakChangeMmolL":null,
                "measurementComplete":false,"measurementFlags":["missing_baseline"],"alignedChange":[]},
            "context": {"previousSessions":[],"followingSessions":[],"contextFlags":[],
                "recordedInsulinPrevious6h":[],"recordedInsulinNext3h":[],
                "recordedExercisePrevious3h":[],"recordedExerciseNext3h":[]},
            "selectedForCurrentFilters":false,"exclusionReasons":["missing_baseline"]
        }""")
        val result = parseAnalyticsEpisode(detail)
        assertFalse(result.complete)
        assertNull(result.baselineMmolL)
        assertTrue(result.glucose.isEmpty())
        assertEquals(listOf("missing_baseline"), result.exclusionReasons)
    }
}

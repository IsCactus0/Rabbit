using System.Text.Json;
using Rabbit.Api.Services.Analytics;
using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Tests.Analytics;

/// <summary>
/// Runs synthetic scenarios through the C# services and compares every episode with the V7 Python reference's
/// results for the same inputs (<c>Fixtures/Analytics/v7_golden_scenarios.json</c>, written by
/// <c>ml/analytics/m7/tests/make_csharp_golden.py</c>). Regenerate the fixture whenever the V7 rules change.
/// </summary>
public sealed class V7GoldenScenarioTests {
    private const double Tolerance = 1e-6;

    [Fact]
    public void Csharp_port_reproduces_the_python_reference() {
        string path = Path.Combine(AppContext.BaseDirectory, "Fixtures", "Analytics", "v7_golden_scenarios.json");
        using JsonDocument document = JsonDocument.Parse(File.ReadAllText(path));
        List<string> problems = [];
        int episodes = 0;
        foreach (JsonElement scenario in document.RootElement.GetProperty("scenarios").EnumerateArray()) {
            int seed = scenario.GetProperty("seed").GetInt32();
            AnalyticsData data = ReadInput(scenario.GetProperty("input"));
            IReadOnlyList<EatingSession> sessions = EatingSessionBuilder.Build(data.Meals);
            foreach (JsonProperty variant in scenario.GetProperty("variants").EnumerateObject()) {
                JsonElement value = variant.Value;
                SessionComparisonReport actual = SessionComparisonService.Compare(data, sessions,
                    ReadOptions(value.GetProperty("options")), value.GetProperty("contains_name").GetString());
                episodes += CompareReport($"seed {seed}, {variant.Name}", value.GetProperty("report"), actual, problems);
            }
        }
        Assert.True(episodes > 0, "The fixture has no episodes.");
        Assert.True(problems.Count == 0,
            $"{problems.Count} differences from the Python reference:\n" + string.Join("\n", problems.Take(50)));
    }

    private static AnalyticsData ReadInput(JsonElement input) {
        List<MealObservation> meals = input.GetProperty("meals").EnumerateArray().Select(x => new MealObservation(
            x[0].GetString()!, x[1].GetInt64(), x[2].GetString()!, x[3].GetString(), OptionalDouble(x[4]))).ToList();
        List<GlucoseSample> glucose = input.GetProperty("glucose").EnumerateArray().Select(x => new GlucoseSample(
            x[0].GetInt64(), x[1].GetInt64(), x[2].GetDouble(), x[3].GetString()!, x[4].GetInt64())).ToList();
        List<InsulinEvent> insulin = input.GetProperty("insulin").EnumerateArray().Select(x => new InsulinEvent(
            x[0].GetString()!, x[1].GetInt64(), x[2].GetDouble())).ToList();
        List<ExerciseEvent> exercise = input.GetProperty("exercise").EnumerateArray().Select(x => new ExerciseEvent(
            x[0].GetString()!, x[1].GetString()!, x[2].GetInt64(), x[3].GetInt64(), x[4].GetInt32())).ToList();
        return new AnalyticsData(meals, glucose, insulin, exercise);
    }

    private static AnalysisOptions ReadOptions(JsonElement options) {
        bool Flag(string name) => options.TryGetProperty(name, out JsonElement value) && value.GetBoolean();
        return new AnalysisOptions {
            ExcludeAllFollowups = Flag("exclude_all_followups"),
            ExcludePriorSessions = Flag("exclude_prior"),
            ExcludeChangingBaseline = Flag("exclude_changing"),
            ExcludeRecordedInsulin = Flag("exclude_recorded_insulin"),
            ExcludeRecordedExercise = Flag("exclude_recorded_exercise"),
        };
    }

    /// <summary>Adds each difference to <paramref name="problems"/> and returns the number of episodes compared.</summary>
    private static int CompareReport(string where, JsonElement expected, SessionComparisonReport actual, List<string> problems) {
        Same(problems, where, "candidates", expected.GetProperty("candidate_count").GetInt32(), actual.CandidateCount);
        Same(problems, where, "complete", expected.GetProperty("complete_glucose_episodes").GetInt32(), actual.CompleteGlucoseEpisodes);
        Same(problems, where, "selected", expected.GetProperty("selected_for_current_filters").GetInt32(), actual.SelectedForCurrentFilters);
        string reasons = string.Join(",", expected.GetProperty("exclusion_reason_counts").EnumerateObject()
            .Select(x => $"{x.Name}={x.Value.GetInt32()}").Order(StringComparer.Ordinal));
        Same(problems, where, "reason counts", reasons, string.Join(",", actual.ExclusionReasonCounts
            .Select(x => $"{x.Key}={x.Value}").Order(StringComparer.Ordinal)));

        JsonElement[] episodes = expected.GetProperty("episodes").EnumerateArray().ToArray();
        Same(problems, where, "episodes", episodes.Length, actual.Episodes.Count);
        for (int i = 0; i < Math.Min(episodes.Length, actual.Episodes.Count); i++) {
            JsonElement e = episodes[i];
            SessionEpisode a = actual.Episodes[i];
            GlucoseResponse r = a.Response;
            string at = $"{where}, {e.GetProperty("session_id").GetString()}";
            Same(problems, at, "session", e.GetProperty("session_id").GetString(), a.Session.SessionID);
            Same(problems, at, "members", Strings(e, "member_ids"), string.Join(",", a.Session.MemberIDs));
            Near(problems, at, "carbohydrate", e.GetProperty("carbohydrate_grams"), a.Session.CarbohydrateGrams);
            Near(problems, at, "known carbohydrate", e.GetProperty("known_carbohydrate_grams"), a.Session.KnownCarbohydrateGrams);
            Same(problems, at, "source", e.GetProperty("glucose_source").GetString(), r.GlucoseSource);
            Near(problems, at, "baseline", e.GetProperty("baseline_mmol_l"), r.BaselineMmolL);
            Near(problems, at, "peak", e.GetProperty("peak_change_mmol_l"), r.PeakChangeMmolL);
            Near(problems, at, "trend", e.GetProperty("trend_mmol_l_per_min"), r.PreSessionTrendMmolLPerMin);
            Same(problems, at, "readings", e.GetProperty("readings_in_window").GetInt32(), r.ReadingsInWindow);
            Same(problems, at, "baseline readings", e.GetProperty("baseline_readings").GetInt32(), r.BaselineReadings);
            Same(problems, at, "post readings", e.GetProperty("post_readings").GetInt32(), r.PostSessionReadings);
            Near(problems, at, "first post", e.GetProperty("first_post_minute"), r.FirstPostSessionMinute);
            Near(problems, at, "last post", e.GetProperty("last_post_minute"), r.LastPostSessionMinute);
            Near(problems, at, "largest gap", e.GetProperty("max_gap_minutes"), r.MaxSampleGapMinutes);
            Same(problems, at, "measurement flags", Strings(e, "measurement_flags"), string.Join(",", r.MeasurementFlags));
            Same(problems, at, "context flags", Strings(e, "context_flags"), string.Join(",", a.Context.ContextFlags));
            Same(problems, at, "insulin before", Strings(e, "insulin_previous_6h", sort: true),
                Sorted(a.Context.RecordedInsulinPrevious6h.Select(x => x.EventID)));
            Same(problems, at, "insulin after", Strings(e, "insulin_next_3h", sort: true),
                Sorted(a.Context.RecordedInsulinNext3h.Select(x => x.EventID)));
            Same(problems, at, "exercise before", Strings(e, "exercise_previous_3h", sort: true),
                Sorted(a.Context.RecordedExercisePrevious3h.Select(x => x.RecordID)));
            Same(problems, at, "exercise after", Strings(e, "exercise_next_3h", sort: true),
                Sorted(a.Context.RecordedExerciseNext3h.Select(x => x.RecordID)));
            Same(problems, at, "previous sessions", Strings(e, "previous_sessions"),
                string.Join(",", a.Context.PreviousSessions.Select(x => x.SessionID)));
            Same(problems, at, "following sessions", Strings(e, "following_sessions"),
                string.Join(",", a.Context.FollowingSessions.Select(x => x.SessionID)));
            Same(problems, at, "selected", e.GetProperty("selected").GetBoolean(), a.SelectedForCurrentFilters);
            Same(problems, at, "exclusion reasons", Strings(e, "exclusion_reasons"), string.Join(",", a.ExclusionReasons));
            JsonElement[] curve = e.GetProperty("aligned_change").EnumerateArray().ToArray();
            Same(problems, at, "curve length", curve.Length, r.AlignedChange.Count);
            for (int k = 0; k < Math.Min(curve.Length, r.AlignedChange.Count); k++)
                Near(problems, at, $"change at {r.AlignedChange[k].Minute} min", curve[k], r.AlignedChange[k].ChangeMmolL);
        }

        JsonElement[] aggregate = expected.GetProperty("aggregate").EnumerateArray().ToArray();
        Same(problems, where, "aggregate length", aggregate.Length, actual.Aggregate.Count);
        for (int k = 0; k < Math.Min(aggregate.Length, actual.Aggregate.Count); k++) {
            JsonElement row = aggregate[k];
            AggregatePoint point = actual.Aggregate[k];
            string at = $"{where}, aggregate at {row[0].GetInt32()} min";
            Same(problems, at, "minute", row[0].GetInt32(), point.Minute);
            Same(problems, at, "n", row[1].GetInt32(), point.N);
            Near(problems, at, "median", row[2], point.MedianMmolL);
            Near(problems, at, "25th percentile", row[3], point.P25MmolL);
            Near(problems, at, "75th percentile", row[4], point.P75MmolL);
        }
        return Math.Min(episodes.Length, actual.Episodes.Count);
    }

    private static double? OptionalDouble(JsonElement value) =>
        value.ValueKind == JsonValueKind.Null ? null : value.GetDouble();

    private static string Strings(JsonElement parent, string name, bool sort = false) {
        IEnumerable<string> values = parent.GetProperty(name).EnumerateArray().Select(x => x.GetString() ?? "<null>");
        return sort ? Sorted(values) : string.Join(",", values);
    }

    private static string Sorted(IEnumerable<string> values) => string.Join(",", values.Order(StringComparer.Ordinal));

    private static void Same<T>(List<string> problems, string where, string field, T expected, T actual) {
        if (!EqualityComparer<T>.Default.Equals(expected, actual))
            problems.Add($"{where}: {field} is {actual}, expected {expected}");
    }

    private static void Near(List<string> problems, string where, string field, JsonElement expected, double? actual) {
        double? value = OptionalDouble(expected);
        bool same = value is null ? actual is null : actual is double a && Math.Abs(a - value.Value) <= Tolerance;
        if (!same)
            problems.Add($"{where}: {field} is {actual?.ToString("R") ?? "null"}, expected {value?.ToString("R") ?? "null"}");
    }
}

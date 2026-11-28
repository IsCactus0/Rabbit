using System.Text.Json;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Analytics;
using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Tests.Analytics;

public sealed class SessionAnalyticsTests {
    private static readonly DateTimeOffset Origin = new(2026, 10, 20, 9, 0, 0, TimeSpan.Zero);
    private static long Ms(double minute) => Origin.AddMinutes(minute).ToUnixTimeMilliseconds();
    private static MealObservation Meal(string id, double minute, double? carbohydrates) =>
        new(id, Ms(minute), id, null, carbohydrates);

    [Fact]
    public void Python_v7_session_fixture_matches() {
        string path = Path.Combine(AppContext.BaseDirectory, "Fixtures", "Analytics", "csharp_parity_fixture.json");
        using JsonDocument document = JsonDocument.Parse(File.ReadAllText(path));
        List<MealObservation> entries = [];
        foreach (JsonElement item in document.RootElement.GetProperty("input_meals").EnumerateArray()) {
            double? carbs = item.GetProperty("carbohydrate_grams").ValueKind == JsonValueKind.Null
                ? null : item.GetProperty("carbohydrate_grams").GetDouble();
            entries.Add(new MealObservation(item.GetProperty("meal_id").GetString()!,
                DateTimeOffset.Parse(item.GetProperty("timestamp_utc").GetString()!).ToUnixTimeMilliseconds(),
                item.GetProperty("name").GetString()!, null, carbs));
        }
        IReadOnlyList<EatingSession> actual = EatingSessionBuilder.Build(entries);
        JsonElement expected = document.RootElement.GetProperty("expected_sessions");
        Assert.Equal(expected.GetArrayLength(), actual.Count);
        for (int i = 0; i < actual.Count; i++) {
            JsonElement item = expected[i];
            Assert.Equal(item.GetProperty("session_id").GetString(), actual[i].SessionID);
            Assert.Equal(item.GetProperty("member_ids").EnumerateArray().Select(x => x.GetString()), actual[i].MemberIDs);
            Assert.Equal(DateTimeOffset.Parse(item.GetProperty("start_utc").GetString()!), actual[i].StartUtc);
            Assert.Equal(DateTimeOffset.Parse(item.GetProperty("end_utc").GetString()!), actual[i].EndUtc);
            Assert.Equal(item.GetProperty("unknown_carbohydrate_entries").GetInt32(), actual[i].UnknownCarbohydrateEntries);
            Assert.Equal(item.GetProperty("known_carbohydrate_grams").GetDouble(), actual[i].KnownCarbohydrateGrams, 6);
            JsonElement carb = item.GetProperty("carbohydrate_grams");
            if (carb.ValueKind == JsonValueKind.Null)
                Assert.Null(actual[i].CarbohydrateGrams);
            else
                Assert.Equal(carb.GetDouble(), actual[i].CarbohydrateGrams!.Value, 6);
        }
    }

    [Fact]
    public void Timestamp_ties_and_maximum_span_are_deterministic() {
        IReadOnlyList<EatingSession> result = EatingSessionBuilder.Build([
            Meal("b", 0, 1), Meal("a", 0, 2), Meal("c", 45, 3), Meal("d", 90, 4), Meal("e", 100, 5)
        ]);
        Assert.Equal(2, result.Count);
        Assert.Equal(new[] { "a", "b", "c", "d" }, result[0].MemberIDs);
        Assert.Equal(new[] { "e" }, result[1].MemberIDs);
        Assert.Throws<ArgumentException>(() => EatingSessionBuilder.Build([Meal("a", 0, 1), Meal("a", 5, 3)]));
    }

    [Fact]
    public void Glucose_alignment_baseline_and_interpolation_match_v7() {
        EatingSession session = EatingSessionBuilder.Build([Meal("meal", 0, 10)])[0];
        List<GlucoseSample> glucose = [];
        // A linear curve +.1 mmol/L per minute, sampled every five minutes.
        for (int minute = -30, id = 1; minute <= 180; minute += 5, id++)
            glucose.Add(new GlucoseSample(id, Ms(minute), (7 + 0.1 * minute) * 18.01559,
                "LibreLinkUp", Ms(minute)));
        GlucoseResponse result = GlucoseResponseAnalyser.Analyse(session, glucose);
        Assert.True(result.MeasurementComplete);
        Assert.Equal(5.75, result.BaselineMmolL!.Value, 6); // median: -20,-15,-10,-5 -> 5.75
        Assert.Equal(19.25, result.PeakChangeMmolL!.Value, 6);
        Assert.Equal(180, result.PeakMinute!.Value, 6);
        Assert.Equal(0.1, result.PreSessionTrendMmolLPerMin!.Value, 6);
        Assert.Equal(1.25, result.AlignedChange.Single(x => x.Minute == 0).ChangeMmolL!.Value, 6);
        Assert.Equal(19.25, result.AlignedChange.Single(x => x.Minute == 180).ChangeMmolL!.Value, 6);
    }

    [Fact]
    public void Large_CGM_gaps_do_not_interpolate() {
        EatingSession session = EatingSessionBuilder.Build([Meal("m", 0, 10)])[0];
        GlucoseSample[] points = [
            new(1, Ms(-20), 180, "a", 1), new(2, Ms(-15), 180, "a", 1),
            new(3, Ms(0), 180, "a", 1), new(4, Ms(25), 190, "a", 1),
            new(5, Ms(30), 200, "a", 1)
        ];
        GlucoseResponse response = GlucoseResponseAnalyser.Analyse(session, points);
        Assert.Null(response.AlignedChange.Single(x => x.Minute == 5).ChangeMmolL);
        Assert.Contains("sampling_gap_over_15min", response.MeasurementFlags);
        Assert.Equal(30, response.PeakMinute!.Value, 6);
    }

    [Fact]
    public void Following_zero_carb_session_is_flagged_but_not_excluded_by_default() {
        IReadOnlyList<EatingSession> sessions = EatingSessionBuilder.Build([
            Meal("pie", 0, 43.75), Meal("coffee", 33, 36.8), Meal("tea", 79, 0)
        ]);
        Assert.Equal(2, sessions.Count);
        Assert.Equal("session:pie", sessions[0].SessionID);
        Assert.Equal(80.55, sessions[0].CarbohydrateGrams!.Value, 6);
        SessionContext context = ContextExtractor.Extract(sessions[0], sessions, [], [], null);
        GlucoseResponse response = GlucoseResponseAnalyser.Analyse(sessions[0], []);
        // Incomplete coverage will still exclude; isolate the context selection reason.
        List<string> defaultReasons = SessionComparisonService.SelectReasons(response, context, new AnalysisOptions());
        Assert.DoesNotContain("following_session_positive_or_unknown_carbohydrate", defaultReasons);
        List<string> strictReasons = SessionComparisonService.SelectReasons(response, context,
            new AnalysisOptions { ExcludeAllFollowups = true });
        Assert.Contains("following_session_any_recorded_carbohydrate", strictReasons);
    }

    [Fact]
    public async Task EF_repository_uses_existing_schema_and_skips_deleted_meals() {
        using SqliteConnection connection = new("DataSource=:memory:");
        connection.Open();
        DbContextOptions<RabbitDatabaseContext> options =
            new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options;
        await using RabbitDatabaseContext database = new(options);
        await database.Database.EnsureCreatedAsync();
        database.MealEntries.AddRange(
            new MealEntry { MealEntryID = "pie", TimestampUnixMs = Ms(0), Name = "Pie", CarbohydrateGrams = 43.75 },
            new MealEntry { MealEntryID = "coffee", TimestampUnixMs = Ms(33), Name = "Coffee", CarbohydrateGrams = 36.8 },
            new MealEntry { MealEntryID = "deleted", TimestampUnixMs = Ms(35), Name = "Deleted", DeletedAtUnixMs = Ms(36) });
        database.InsulinDoses.Add(new InsulinLog { EventID = "i", TimestampUnixMs = Ms(-7), Units = 2 });
        database.GlucoseMeasurements.Add(new GlucoseMeasurement {
            Source = "LibreLinkUp", Stream = GlucoseStreams.Realtime, TimestampUnixMs = Ms(-20), GlucoseMgDl = 120,
            ReceivedAtUnixMs = Ms(-19)
        });
        await database.SaveChangesAsync();
        AnalyticsData data = await new AnalyticsRepository(database).LoadAsync(Ms(-1), Ms(60), 90, CancellationToken.None);
        Assert.Equal(new[] { "pie", "coffee" }, data.Meals.Select(x => x.MealID));
        Assert.Single(data.Insulin);
        Assert.Single(data.Glucose);
        Assert.Equal("session:pie", EatingSessionBuilder.Build(data.Meals)[0].SessionID);
    }

    [Fact]
    public void Percentiles_are_pointwise_and_require_two_samples() {
        IReadOnlyList<EatingSession> sessions = EatingSessionBuilder.Build([
            Meal("x", 0, 1), Meal("y", 240, 2)
        ]);
        List<GlucoseSample> readings = [];
        for (int m = -30; m <= 180; m += 5)
            readings.Add(new GlucoseSample(m + 100, Ms(m), 180.1559 + m / 10.0, "LibreLinkUp", Ms(m)));
        for (int m = 210; m <= 420; m += 5)
            readings.Add(new GlucoseSample(m + 100, Ms(m), 180.1559 + m / 20.0, "LibreLinkUp", Ms(m)));
        AnalyticsData data = new([Meal("x", 0, 1), Meal("y", 240, 2)], readings, [], []);
        SessionComparisonReport report = SessionComparisonService.Compare(data, sessions, new AnalysisOptions());
        Assert.Equal(2, report.SelectedForCurrentFilters);
        Assert.Equal(37, report.Aggregate.Count);
        Assert.Equal(2, report.Aggregate[6].N);
        Assert.NotNull(report.Aggregate[^1].MedianMmolL);
    }
}

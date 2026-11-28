using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Analytics;
using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Tests.Analytics;

/// <summary>Logging coverage: rises with and without a meal, gaps, local days, CGM coverage and the loaded series.</summary>
public sealed class LoggingCoverageTests {
    private static readonly TimeZoneInfo Perth = TimeZoneInfo.FindSystemTimeZoneById("Australia/Perth");
    private static readonly DateOnly Day = new(2026, 10, 20);
    private static readonly long Midnight = LoggingCoverage.DayStart(Day, Perth);
    private static readonly CoverageOptions Options = new();

    private static long At(double hours) => Midnight + (long)(hours * 3_600_000);

    /// <summary>Readings every 15 minutes from <paramref name="from"/> to <paramref name="to"/> hours, at <paramref name="mmol"/>(hours).</summary>
    private static List<(long, double)> Series(double from, double to, Func<double, double> mmol) {
        List<(long, double)> readings = [];
        for (double h = from; h <= to + 1e-9; h += 0.25) readings.Add((At(h), mmol(h)));
        return readings;
    }

    private static MealObservation Meal(string id, double hours, double? carbs = 40) => new(id, At(hours), id, null, carbs);

    /// <summary>Flat at 6, climbing to 12 over an hour from <paramref name="start"/>, then falling back.</summary>
    private static Func<double, double> Bump(double start) => h =>
        h < start ? 6 : h < start + 1 ? 6 + 6 * (h - start) : Math.Max(6, 12 - 3 * (h - start - 1));

    [Fact]
    public void ARiseHasAMealWhenOneWasEatenFromAnHourBeforeItUntilItsPeak() {
        List<(long, double)> glucose = Series(0, 6, Bump(2));

        Assert.True(Assert.Single(LoggingCoverage.FindRises(glucose, [Meal("before", 1.25)], Options)).MealLogged);
        Assert.True(Assert.Single(LoggingCoverage.FindRises(glucose, [Meal("during", 2.75)], Options)).MealLogged);
        Assert.False(Assert.Single(LoggingCoverage.FindRises(glucose, [Meal("too early", 0.5)], Options)).MealLogged);
        Assert.False(Assert.Single(LoggingCoverage.FindRises(glucose, [Meal("after peak", 3.5)], Options)).MealLogged);
    }

    [Fact]
    public void ARiseRunsFromTheLowestReadingToTheHighestBeforeAFall() {
        GlucoseRise rise = Assert.Single(LoggingCoverage.FindRises(Series(0, 6, Bump(2)), [], Options));

        Assert.Equal((At(2), 6.0, At(3), 12.0, 6.0),
            (rise.StartUtc.ToUnixTimeMilliseconds(), rise.StartMmolL, rise.PeakUtc.ToUnixTimeMilliseconds(), rise.PeakMmolL, rise.RiseMmolL));
    }

    [Fact]
    public void SmallSlowOrGappedClimbsAreNotRises() {
        Assert.Empty(LoggingCoverage.FindRises(Series(0, 6, h => 6 + 0.4 * h), [], Options)); // 2.4 over 6 hours
        Assert.Empty(LoggingCoverage.FindRises(Series(0, 6, h => 6 + 2.8 * Math.Min(h, 1)), [], Options));
        // 6 before a 45-minute gap, 10 after it.
        List<(long, double)> gapped = [.. Series(0, 2, _ => 6), .. Series(2.75, 5, _ => 10)];
        Assert.Empty(LoggingCoverage.FindRises(gapped, [], Options));
    }

    [Fact]
    public void EachBumpIsOneRise() {
        Func<double, double> first = Bump(2), second = Bump(8);
        List<GlucoseRise> rises = LoggingCoverage.FindRises(Series(0, 12, h => h < 6 ? first(h) : second(h)), [Meal("dinner", 7.5)], Options);

        Assert.Equal([At(2), At(8)], rises.Select(x => x.StartUtc.ToUnixTimeMilliseconds()));
        Assert.Equal([false, true], rises.Select(x => x.MealLogged));
    }

    [Fact]
    public void DaysAreLocalAndTodayCountsOnlyTheTimeElapsed() {
        // A meal at 01:00 Perth on the 21st is 17:00 UTC on the 20th.
        List<MealObservation> meals = [Meal("late", 25)];
        List<(long, double)> glucose = Series(0, 26, _ => 6);

        CoverageReport report = LoggingCoverage.Compute(meals, [], glucose, Perth, Day, At(26), Options, "test");

        Assert.Equal([Day, Day.AddDays(1)], report.Days.Select(x => x.Date));
        Assert.Equal([0, 1], report.Days.Select(x => x.MealEntries));
        Assert.Equal(2.0, report.Days[1].HoursCovered);
        Assert.Equal(1.0, report.Days[1].GlucoseCoverage);
        Assert.Equal("Australia/Perth", report.TimeZone);
    }

    [Fact]
    public void CoverageAndTheLongestGapCountMissingSlotsAndEdges() {
        // Readings every 15 minutes from 01:00 to 24:00, except none from 10:15 to 12:00.
        List<(long, double)> glucose = Series(1, 23.75, _ => 6).Where(x => x.Item1 <= At(10) || x.Item1 >= At(12.25)).ToList();

        CoverageDay day = LoggingCoverage.Compute([], [], glucose, Perth, Day, At(24), Options, "test").Days.Single();

        Assert.Equal(Math.Round((96 - 4 - 8) / 96.0, 3), day.GlucoseCoverage);
        Assert.Equal(135, day.LongestGlucoseGapMinutes);
    }

    [Fact]
    public void ADayLooksCompleteOnlyWithCgmKnownCarbsAndEveryRiseExplained() {
        List<(long, double)> glucose = Series(0, 23.75, Bump(12));
        CoverageDay complete(params MealObservation[] meals) =>
            LoggingCoverage.Compute(meals, [], glucose, Perth, Day, At(24), Options, "test").Days.Single();

        Assert.True(complete(Meal("lunch", 11.5)).LoggingLooksComplete);
        Assert.False(complete(Meal("lunch", 11.5, carbs: null)).LoggingLooksComplete);
        Assert.False(complete(Meal("breakfast", 8)).LoggingLooksComplete);
        Assert.False(complete().LoggingLooksComplete);
        Assert.Equal(1, complete(Meal("lunch", 11.5, carbs: null)).SessionsWithUnknownCarbohydrate);
    }

    [Fact]
    public void TheSummaryAddsUpTheDays() {
        List<(long, double)> glucose = Series(0, 47.75, h => h < 24 ? Bump(12)(h) : Bump(36)(h));
        List<MealObservation> meals = [Meal("lunch", 11.5), Meal("snack", 15, carbs: null), Meal("lunch 2", 35.5)];

        CoverageSummary summary = LoggingCoverage.Compute(meals, [At(11.4), At(35.4)], glucose, Perth, Day, At(48),
            Options, "test").Summary;

        Assert.Equal((2, 1.5, 2 / 3.0, 1.0, 2, 1.0, 1), (summary.Days, summary.MealSessionsPerDay,
            summary.KnownCarbohydrateShare!.Value, summary.InsulinDosesPerDay, summary.Rises, summary.RisesWithMealShare!.Value,
            summary.CompleteDays), new ToleranceComparer());
    }

    private sealed class ToleranceComparer : IEqualityComparer<(int, double, double, double, int, double, int)> {
        public bool Equals((int, double, double, double, int, double, int) a, (int, double, double, double, int, double, int) b) =>
            a.Item1 == b.Item1 && Math.Abs(a.Item2 - b.Item2) < 0.01 && Math.Abs(a.Item3 - b.Item3) < 0.01 &&
            Math.Abs(a.Item4 - b.Item4) < 0.01 && a.Item5 == b.Item5 && Math.Abs(a.Item6 - b.Item6) < 0.01 && a.Item7 == b.Item7;
        public int GetHashCode((int, double, double, double, int, double, int) obj) => 0;
    }

    [Fact]
    public async Task TheSeriesIsLibreViewAndHistoricLibreLinkUpWithoutDuplicatesOrDeletedMeals() {
        using SqliteConnection connection = new("DataSource=:memory:");
        connection.Open();
        using RabbitDatabaseContext database = new(new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options);
        database.Database.EnsureCreated();
        GlucoseMeasurement reading(string source, string? stream, double hours, double mgDl) => new() {
            Source = source, Stream = stream, TimestampUnixMs = At(hours), GlucoseMgDl = mgDl, ReceivedAtUnixMs = At(hours),
        };
        database.GlucoseMeasurements.AddRange(
            reading("LibreView", null, 1, 100),
            reading("LibreLinkUp", "historic", 1.01, 101),   // the same reading, 36 seconds later
            reading("LibreLinkUp", "historic", 1.25, 110),
            reading("LibreLinkUp", "realtime", 1.3, 150));
        database.MealEntries.AddRange(
            new MealEntry { MealEntryID = "kept", TimestampUnixMs = At(1), CarbohydrateGrams = 20 },
            new MealEntry { MealEntryID = "deleted", TimestampUnixMs = At(1), DeletedAtUnixMs = At(2) });
        database.InsulinDoses.Add(new InsulinLog { EventID = "i", TimestampUnixMs = At(1), Units = 4 });
        await database.SaveChangesAsync();

        var (meals, insulin, glucose) = await new AnalyticsRepository(database).LoadCoverageAsync(At(0), At(0), At(2), default);

        Assert.Equal([(At(1), 100 / 18.01559), (At(1.25), 110 / 18.01559)], glucose);
        Assert.Equal(["kept"], meals.Select(x => x.MealID));
        Assert.Equal([At(1)], insulin);
    }
}

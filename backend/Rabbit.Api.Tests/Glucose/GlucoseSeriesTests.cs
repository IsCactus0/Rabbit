using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Analytics;
using Rabbit.Api.Services.Analytics.Models;
using Rabbit.Api.Services.Glucose;

namespace Rabbit.Api.Tests.Glucose;

/// <summary>The display and 15-minute glucose series: no duplicates, and the two LibreLinkUp streams never mixed.</summary>
public sealed class GlucoseSeriesTests {
    private const long Minute = 60_000;
    private static readonly long T = 1_792_000_000_000;

    private static GlucoseSeries.Reading R(string source, string? stream, double minute, double mgDl = 100) =>
        new((long)(minute * 10), source, stream, T + (long)(minute * Minute), mgDl, T + (long)(minute * Minute));

    private static GlucoseSeries.Reading Realtime(double minute, double mgDl = 100) => R("LibreLinkUp", GlucoseStreams.Realtime, minute, mgDl);
    private static GlucoseSeries.Reading Historic(double minute, double mgDl = 100) => R("LibreLinkUp", GlucoseStreams.Historic, minute, mgDl);
    private static GlucoseSeries.Reading LibreView(double minute, double mgDl = 100) => R("LibreView", null, minute, mgDl);

    private static double[] Minutes(IEnumerable<GlucoseSeries.Reading> series) =>
        series.Select(x => (x.TimestampUnixMs - T) / (double)Minute).ToArray();

    [Fact]
    public void TheDisplaySeriesIsRealtimeWhereThereIsSome() {
        // Realtime every 5 minutes; historic points sit between them (and disagree) but aren't shown.
        List<GlucoseSeries.Reading> readings = [
            .. Enumerable.Range(0, 7).Select(i => Realtime(i * 5)),
            Historic(1, 130), Historic(16, 130), LibreView(16, 130),
        ];

        List<GlucoseSeries.Reading> display = GlucoseSeries.Display(readings);

        Assert.Equal([0, 5, 10, 15, 20, 25, 30], Minutes(display));
        Assert.All(display, x => Assert.Equal(GlucoseStreams.Realtime, x.Stream));
    }

    [Fact]
    public void GapsInTheRealtimeStreamAreFilledFromTheFifteenMinuteSeries() {
        // Realtime stops for an hour (the collector was down); the graph's history covers it.
        List<GlucoseSeries.Reading> readings = [
            Realtime(0), Realtime(5), Realtime(70), Realtime(75),
            Historic(-14), Historic(1), Historic(16), Historic(31), Historic(46), Historic(61), Historic(76),
        ];

        // -14 is before realtime began; 1 is in an ordinary 5-minute step; 76 is after the last realtime reading.
        Assert.Equal([-14, 0, 5, 16, 31, 46, 61, 70, 75, 76], Minutes(GlucoseSeries.Display(readings)));
    }

    [Fact]
    public void AGapOfOverTenMinutesIsFilledUpToItsEdges() {
        Assert.Equal([0, 9, 15], Minutes(GlucoseSeries.Display([Realtime(0), Historic(9), Realtime(15)])));
        Assert.Equal([0, 1, 16], Minutes(GlucoseSeries.Display([Realtime(0), Historic(1), Realtime(16)])));
        // Within 30 seconds of a realtime reading is the same moment; a 10-minute step is one missed reading at most.
        Assert.Equal([0, 16], Minutes(GlucoseSeries.Display([Realtime(0), Historic(0.25), Realtime(16)])));
        Assert.Equal([0, 10], Minutes(GlucoseSeries.Display([Realtime(0), Historic(4), Realtime(10)])));
    }

    [Fact]
    public void BeforeCollectionTheDisplaySeriesIsLibreViewHistory() {
        Assert.Equal([0, 15, 30], Minutes(GlucoseSeries.Display([LibreView(0), LibreView(15), LibreView(30)])));
    }

    [Fact]
    public void TheFifteenMinuteSeriesKeepsOneOfEachReadingAndNoRealtime() {
        List<GlucoseSeries.Reading> readings = [
            LibreView(0), Historic(0.6), LibreView(15), Historic(30.5), Realtime(32), R("LibreLinkUp", null, 40),
        ];

        List<GlucoseSeries.Reading> series = GlucoseSeries.FifteenMinute(readings);

        Assert.Equal([0, 15, 30.5], Minutes(series));
        Assert.Equal(["LibreView", "LibreView", "LibreLinkUp"], series.Select(x => x.Source));
    }

    [Fact]
    public async Task TheApiAndAnalyticsReadTheDisplaySeriesFromTheDatabase() {
        using SqliteConnection connection = new("DataSource=:memory:");
        connection.Open();
        using RabbitDatabaseContext database = new(new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options);
        database.Database.EnsureCreated();
        GlucoseMeasurement row(GlucoseSeries.Reading x) => new() {
            Source = x.Source, Stream = x.Stream, TimestampUnixMs = x.TimestampUnixMs, GlucoseMgDl = x.GlucoseMgDl,
            ReceivedAtUnixMs = x.ReceivedAtUnixMs,
        };
        database.GlucoseMeasurements.AddRange(
            row(Realtime(0)), row(Realtime(5)), row(Historic(1, 130)), row(Historic(31, 140)), row(Realtime(45)),
            row(Realtime(200)));
        await database.SaveChangesAsync();

        List<GlucoseSeries.Reading> display = await GlucoseSeries.DisplayAsync(database, T, T + 60 * Minute);
        Assert.Equal([0, 5, 31, 45], Minutes(display));

        AnalyticsData data = await new AnalyticsRepository(database).LoadAsync(T + 30 * Minute, T + 30 * Minute, 90, default);
        Assert.Equal([0, 5, 31, 45, 200], Minutes(data.Glucose.Select(x =>
            new GlucoseSeries.Reading(x.ID, x.Source, null, x.TimestampUnixMs, x.GlucoseMgDl, x.ReceivedAtUnixMs))));
        Assert.All(data.Glucose, x => Assert.Equal(GlucoseSeries.DisplayName, x.Source));
    }
}

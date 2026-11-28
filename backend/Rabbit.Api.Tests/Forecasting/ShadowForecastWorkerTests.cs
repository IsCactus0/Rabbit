using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.Extensions.Options;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Forecasting;

namespace Rabbit.Api.Tests.Forecasting;

/// <summary>Shadow forecasts are made from, and scored against, LibreLinkUp's realtime stream only.</summary>
public sealed class ShadowForecastWorkerTests : IDisposable {
    private const long Minute = 60_000;
    private readonly SqliteConnection connection = new("DataSource=:memory:");
    private readonly ServiceProvider services;

    public ShadowForecastWorkerTests() {
        connection.Open();
        services = new ServiceCollection()
            .AddDbContext<RabbitDatabaseContext>(options => options.UseSqlite(connection))
            .BuildServiceProvider();
        using IServiceScope scope = services.CreateScope();
        scope.ServiceProvider.GetRequiredService<RabbitDatabaseContext>().Database.EnsureCreated();
    }

    public void Dispose() {
        services.Dispose();
        connection.Dispose();
    }

    private ShadowForecastWorker<RabbitDatabaseContext> Worker() =>
        new(services.GetRequiredService<IServiceScopeFactory>(),
            NullLogger<ShadowForecastWorker<RabbitDatabaseContext>>.Instance,
            Options.Create(new ShadowForecastOptions { Enabled = true }));

    private RabbitDatabaseContext Database() =>
        services.CreateScope().ServiceProvider.GetRequiredService<RabbitDatabaseContext>();

    private static GlucoseMeasurement Reading(string stream, long timestamp, double mmolL, long received) => new() {
        Source = "LibreLinkUp",
        Stream = stream,
        TimestampUnixMs = timestamp,
        GlucoseMgDl = mmolL * DampedTrendForecast.MgDlPerMmolL,
        ReceivedAtUnixMs = received,
    };

    [Fact]
    public async Task BaselinesUseTheNewestRealtimeReadingAndOnlyRealtimeHistory() {
        long now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        RabbitDatabaseContext db = Database();
        List<ForecastGlucosePoint> realtime = [];
        double[] values = [8.0, 8.5, 9.0, 9.5, 10.0];
        for (int i = 0; i < values.Length; i++) {
            long timestamp = now - (21 - 5 * i) * Minute;
            db.Add(Reading(GlucoseStreams.Realtime, timestamp, values[i], timestamp + 30_000));
            realtime.Add(new ForecastGlucosePoint(timestamp, values[i]));
        }
        // Historic points inside the window, and one (artificially) newer than every realtime reading.
        db.Add(Reading(GlucoseStreams.Historic, now - 20 * Minute, 20.0, now - 2 * Minute));
        db.Add(Reading(GlucoseStreams.Historic, now - 5 * Minute, 20.0, now - 2 * Minute));
        db.Add(Reading(GlucoseStreams.Historic, now - 30_000, 3.0, now - 10_000));
        await db.SaveChangesAsync();

        await Worker().RunCycleAsync(now - 60 * Minute, CancellationToken.None);

        List<ShadowForecast> forecasts = await Database().Set<ShadowForecast>().AsNoTracking().ToListAsync();
        Assert.Equal(6, forecasts.Count);
        Assert.All(forecasts, forecast => {
            Assert.Equal("baseline-v2", forecast.ModelVersion);
            Assert.Equal("baseline-realtime-30m-v1", forecast.FeatureVersion);
            Assert.Equal(realtime[^1].TimestampUnixMs, forecast.OriginTimestampUnixMs);
        });
        foreach (int horizon in new[] { 15, 30, 60 }) {
            Assert.Equal(10.0, forecasts.Single(x => x.ModelID == "persistence" && x.HorizonMinutes == horizon)
                .PredictedGlucoseMmolL, 6);
            Assert.Equal(DampedTrendForecast.Predict(realtime, horizon),
                forecasts.Single(x => x.ModelID == "damped" && x.HorizonMinutes == horizon).PredictedGlucoseMmolL, 6);
        }
    }

    private async Task<ShadowForecastEvaluation> Evaluate(long origin, int horizon, params GlucoseMeasurement[] readings) {
        RabbitDatabaseContext db = Database();
        ShadowForecast forecast = new() {
            ModelID = "persistence", ModelVersion = "baseline-v2", FeatureVersion = "baseline-realtime-30m-v1",
            OriginTimestampUnixMs = origin, GeneratedAtUnixMs = origin + 30_000,
            InputMaxTimestampUnixMs = origin, TargetTimestampUnixMs = origin + horizon * Minute,
            HorizonMinutes = horizon, PredictedGlucoseMmolL = 6.0,
        };
        db.Add(forecast);
        db.AddRange(readings);
        await db.SaveChangesAsync();

        await Worker().EvaluateDueAsync(Database(), DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), CancellationToken.None);
        return await Database().Set<ShadowForecastEvaluation>().AsNoTracking().SingleAsync(x => x.ForecastID == forecast.ID);
    }

    [Fact]
    public async Task OutcomeIsTheRealtimeReadingEvenWhenAHistoricOneIsCloser() {
        long origin = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - 3 * 60 * Minute;
        long target = origin + 15 * Minute;

        ShadowForecastEvaluation result = await Evaluate(origin, 15,
            Reading(GlucoseStreams.Realtime, origin, 6.0, origin + 30_000),
            Reading(GlucoseStreams.Realtime, origin + 5 * Minute, 6.5, origin + 5 * Minute + 30_000),
            Reading(GlucoseStreams.Realtime, origin + 10 * Minute, 7.0, origin + 10 * Minute + 30_000),
            Reading(GlucoseStreams.Realtime, target + 60_000, 7.0, target + 90_000),
            Reading(GlucoseStreams.Historic, target, 12.0, target + 19 * Minute));

        Assert.Equal("matched", result.Status);
        Assert.Equal(target + 60_000, result.ActualTimestampUnixMs);
        Assert.Equal(7.0, result.ActualGlucoseMmolL!.Value, 6);
        Assert.Equal(-1.0, result.ErrorMmolL!.Value, 6);
    }

    [Fact]
    public async Task HistoricReadingsDoNotBridgeAGapInTheRealtimeStream() {
        long origin = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - 3 * 60 * Minute;
        long target = origin + 30 * Minute;

        ShadowForecastEvaluation result = await Evaluate(origin, 30,
            Reading(GlucoseStreams.Realtime, origin, 6.0, origin + 30_000),
            Reading(GlucoseStreams.Historic, origin + 15 * Minute, 7.0, origin + 34 * Minute),
            Reading(GlucoseStreams.Realtime, target, 8.0, target + 30_000));

        Assert.Equal("gap", result.Status);
        Assert.Null(result.ErrorMmolL);
    }

    [Fact]
    public async Task NoRealtimeReadingNearTheTargetIsMissing() {
        long origin = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - 3 * 60 * Minute;
        long target = origin + 15 * Minute;

        ShadowForecastEvaluation result = await Evaluate(origin, 15,
            Reading(GlucoseStreams.Realtime, origin, 6.0, origin + 30_000),
            Reading(GlucoseStreams.Historic, target, 7.0, target + 19 * Minute));

        Assert.Equal("missing", result.Status);
    }
}

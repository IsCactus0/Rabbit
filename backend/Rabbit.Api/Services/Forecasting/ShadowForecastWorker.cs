using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;
using Rabbit.Api.Models;

namespace Rabbit.Api.Services.Forecasting;

// TContext is the EXISTING registered Rabbit.Api DbContext type.
//
// Every forecast is made from, and scored against, LibreLinkUp's realtime stream only: the readings the phone
// shows, every 5 minutes. The historic stream (15-minute, about 19 minutes late) disagrees with it, so mixing the
// two made inputs depend on timing and outcomes easier than live use. Forecasts from before streams were recorded
// are baseline-v1; from realtime only, baseline-v2, and V2's FeatureVersion ends in RealtimeSuffix.
public sealed class ShadowForecastWorker<TContext> : BackgroundService where TContext : DbContext
{
    private const long MinuteMs = 60_000;
    private const string LiveSource = "LibreLinkUp";
    private const string BaselineVersion = "baseline-v2";
    private const string BaselineFeatureVersion = "baseline-realtime-30m-v1";
    // Appended to V2's FeatureVersion: its inputs are realtime readings only.
    private const string RealtimeSuffix = "+realtime";
    private static readonly int[] Horizons = [15, 30, 60];

    private readonly IServiceScopeFactory _scopes;
    private readonly ILogger<ShadowForecastWorker<TContext>> _logger;
    private readonly ShadowForecastOptions _options;

    public ShadowForecastWorker(
        IServiceScopeFactory scopes,
        ILogger<ShadowForecastWorker<TContext>> logger,
        IOptions<ShadowForecastOptions> options)
    {
        _scopes = scopes;
        _logger = logger;
        _options = options.Value;
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        if (!_options.Enabled)
        {
            _logger.LogInformation("Shadow forecasting disabled.");
            return;
        }
        if (_options.PollSeconds < 10 || _options.EvaluationGraceMinutes < 5 ||
            _options.TargetToleranceSeconds is < 0 or > 300 ||
            _options.MaxOriginAgeMinutes < 1 || _options.MaxArrivalAgeMinutes < 1)
            throw new InvalidOperationException("Invalid Rabbit:ShadowForecasting configuration.");

        // Excludes pre-existing measurements after a process restart. Do not
        // retroactively manufacture predictions for data inserted while offline.
        long serviceStartedAtMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        _logger.LogInformation("Rabbit shadow forecasting started (V2 enabled={V2}).", _options.EnableV2ML);

        using PeriodicTimer timer = new(TimeSpan.FromSeconds(_options.PollSeconds));
        do
        {
            try
            {
                await RunCycleAsync(serviceStartedAtMs, stoppingToken);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception exception)
            {
                // A forecasting failure must not stop glucose collection.
                _logger.LogError(exception, "Shadow forecasting cycle failed.");
            }
        }
        while (await timer.WaitForNextTickAsync(stoppingToken));
    }

    // LibreLinkUp's realtime stream, the only readings forecasts use or are scored against.
    private static IQueryable<GlucoseMeasurement> Realtime(TContext db) =>
        db.Set<GlucoseMeasurement>()
            .AsNoTracking()
            .Where(item => item.Source == LiveSource && item.Stream == GlucoseStreams.Realtime);

    // Internal for tests.
    internal async Task RunCycleAsync(long serviceStartedAtMs, CancellationToken ct)
    {
        using IServiceScope scope = _scopes.CreateScope();
        TContext db = scope.ServiceProvider.GetRequiredService<TContext>();
        long nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        long newestArrivalFloor = Math.Max(serviceStartedAtMs,
            nowMs - _options.MaxArrivalAgeMinutes * MinuteMs);

        List<GlucoseMeasurement> origins = await Realtime(db)
            .Where(item => item.ReceivedAtUnixMs >= newestArrivalFloor &&
                item.ReceivedAtUnixMs <= nowMs &&
                item.TimestampUnixMs <= nowMs &&
                item.TimestampUnixMs >= nowMs - _options.MaxOriginAgeMinutes * MinuteMs)
            .OrderByDescending(item => item.TimestampUnixMs)
            .Take(1)
            .ToListAsync(ct);

        // Process oldest first, using inputs that were already received by now.
        foreach (GlucoseMeasurement origin in origins.OrderBy(item => item.TimestampUnixMs))
        {
            long originMs = origin.TimestampUnixMs;
            long minValidTargetMs = nowMs + 2 * MinuteMs;
            List<GlucoseMeasurement> history = await Realtime(db)
                .Where(item => item.TimestampUnixMs <= originMs &&
                    item.TimestampUnixMs >= originMs - 30 * MinuteMs &&
                    item.ReceivedAtUnixMs <= nowMs)
                .OrderBy(item => item.TimestampUnixMs)
                .ToListAsync(ct);

            if (history.Count == 0 || history[^1].TimestampUnixMs != originMs)
                continue;

            // A gap means the slope must not use readings from before it.
            int first = 0;
            for (int i = 1; i < history.Count; i++)
                if (history[i].TimestampUnixMs - history[i - 1].TimestampUnixMs > 20 * MinuteMs)
                    first = i;
            List<ForecastGlucosePoint> points = history.Skip(first)
                .Select(item => new ForecastGlucosePoint(item.TimestampUnixMs,
                    item.GlucoseMgDl / DampedTrendForecast.MgDlPerMmolL))
                .ToList();
            if (points.Count == 0)
                continue;

            foreach (int horizon in Horizons)
            {
                long targetMs = originMs + horizon * MinuteMs;
                if (targetMs <= minValidTargetMs)
                    continue;

                double persistence = points[^1].MmolL;
                double damped = DampedTrendForecast.Predict(points, horizon);
                foreach ((string modelID, double predicted) in new[]
                {
                    ("persistence", persistence), ("damped", damped)
                })
                {
                    bool exists = await db.Set<ShadowForecast>().AnyAsync(item =>
                        item.ModelID == modelID &&
                        item.ModelVersion == BaselineVersion &&
                        item.OriginTimestampUnixMs == originMs &&
                        item.HorizonMinutes == horizon, ct);
                    if (exists)
                        continue;

                    db.Add(new ShadowForecast
                    {
                        ModelID = modelID,
                        ModelVersion = BaselineVersion,
                        FeatureVersion = BaselineFeatureVersion,
                        OriginTimestampUnixMs = originMs,
                        GeneratedAtUnixMs = nowMs,
                        InputMaxTimestampUnixMs = originMs,
                        TargetTimestampUnixMs = targetMs,
                        HorizonMinutes = horizon,
                        PredictedGlucoseMmolL = predicted,
                        OriginSource = LiveSource
                    });
                }
            }

            // V2 15-minute experimental shadow model.
            // Never replay previously recorded origins or create stale forecasts.
            if (_options.EnableV2ML &&
                originMs + 15 * MinuteMs > DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 2 * MinuteMs)
            {
                try
                {
                    bool v2Exists = await db.Set<ShadowForecast>().AnyAsync(item =>
                        item.ModelID == PythonV2ShadowForecast.ModelID &&
                        item.ModelVersion == PythonV2ShadowForecast.ModelVersion &&
                        item.OriginTimestampUnixMs == originMs &&
                        item.HorizonMinutes == PythonV2ShadowForecast.HorizonMinutes, ct);

                    if (!v2Exists)
                    {
                        // Capture snapshot before querying history. Late arrivals
                        // are never included even if the database changes mid-query.
                        long asOfMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                        List<GlucoseMeasurement> v2History = await Realtime(db)
                            .Where(item => item.TimestampUnixMs >= originMs - 64 * MinuteMs &&
                                item.TimestampUnixMs <= originMs &&
                                item.ReceivedAtUnixMs <= asOfMs)
                            .OrderBy(item => item.TimestampUnixMs)
                            .ToListAsync(ct);

                        // No segment-start guess or long recording history is required.
                        List<PythonV2ShadowForecast.InputReading> input = v2History
                            .Select(item => new PythonV2ShadowForecast.InputReading(
                                item.TimestampUnixMs, item.GlucoseMgDl,
                                item.ReceivedAtUnixMs))
                            .ToList();

                        PythonV2ShadowForecast.Prediction? v2Prediction =
                            await PythonV2ShadowForecast.PredictAsync(
                                input, originMs, asOfMs, _options, ct);

                        if (v2Prediction is not null)
                        {
                            long generatedMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
                            // A successful inference is NOT enough; the target
                            // must still be in the future with >=2 minutes lead.
                            if (originMs + 15 * MinuteMs > generatedMs + 2 * MinuteMs)
                            {
                                db.Add(new ShadowForecast
                                {
                                    ModelID = PythonV2ShadowForecast.ModelID,
                                    ModelVersion = PythonV2ShadowForecast.ModelVersion,
                                    // The bridge's own feature version is unchanged; only its inputs are.
                                    FeatureVersion = PythonV2ShadowForecast.FeatureVersion + RealtimeSuffix,
                                    OriginTimestampUnixMs = originMs,
                                    GeneratedAtUnixMs = generatedMs,
                                    TargetTimestampUnixMs = originMs + 15 * MinuteMs,
                                    InputMaxTimestampUnixMs = originMs,
                                    HorizonMinutes = 15,
                                    PredictedGlucoseMmolL = v2Prediction.MmolL,
                                    OriginSource = LiveSource
                                });
                            }
                            else
                                _logger.LogDebug("V2 shadow inference finished after forecast cutoff.");
                        }
                        else
                            _logger.LogDebug("V2 shadow inference skipped for incomplete input history.");
                    }
                }
                catch (Exception exception) when (!ct.IsCancellationRequested)
                {
                    // Preserve already tracked baseline forecasts and glucose collection.
                    _logger.LogWarning(exception, "V2 shadow inference failed; existing models unaffected.");
                }
            }
        }
        await db.SaveChangesAsync(ct);
        await EvaluateDueAsync(db, nowMs, ct);
    }

    internal async Task EvaluateDueAsync(TContext db, long nowMs, CancellationToken ct)
    {
        long delayMs = _options.TargetToleranceSeconds * 1000L +
                       _options.EvaluationGraceMinutes * MinuteMs;
        List<ShadowForecast> due = await db.Set<ShadowForecast>()
            .AsNoTracking()
            .Where(forecast => forecast.TargetTimestampUnixMs + delayMs <= nowMs &&
                !db.Set<ShadowForecastEvaluation>().Any(result => result.ForecastID == forecast.ID))
            .OrderBy(forecast => forecast.TargetTimestampUnixMs)
            .Take(250)
            .ToListAsync(ct);

        foreach (ShadowForecast forecast in due)
        {
            long tolerance = _options.TargetToleranceSeconds * 1000L;
            // Scored against the realtime reading nearest the target, as the phone would have shown it.
            List<GlucoseMeasurement> targets = await Realtime(db)
                .Where(item => item.TimestampUnixMs >= forecast.TargetTimestampUnixMs - tolerance &&
                    item.TimestampUnixMs <= forecast.TargetTimestampUnixMs + tolerance &&
                    item.ReceivedAtUnixMs > forecast.GeneratedAtUnixMs &&
                    item.ReceivedAtUnixMs <= nowMs)
                .ToListAsync(ct);
            GlucoseMeasurement? actual = targets
                .OrderBy(item => Math.Abs(item.TimestampUnixMs - forecast.TargetTimestampUnixMs))
                .ThenBy(item => item.ReceivedAtUnixMs)
                .FirstOrDefault();

            string status = "missing";
            double? actualMmolL = null;
            double? error = null;

            if (actual is not null)
            {
                // Exclude forecasts spanning a large recording interruption.
                List<long> timePoints = await Realtime(db)
                    .Where(item => item.TimestampUnixMs > forecast.OriginTimestampUnixMs &&
                        item.TimestampUnixMs <= actual.TimestampUnixMs &&
                        item.ReceivedAtUnixMs <= nowMs)
                    .OrderBy(item => item.TimestampUnixMs)
                    .Select(item => item.TimestampUnixMs)
                    .ToListAsync(ct);
                long previousMs = forecast.OriginTimestampUnixMs;
                bool hasGap = false;
                foreach (long currentMs in timePoints)
                {
                    if (currentMs - previousMs > 20 * MinuteMs)
                    {
                        hasGap = true;
                        break;
                    }
                    previousMs = currentMs;
                }

                status = hasGap ? "gap" : "matched";
                if (!hasGap)
                {
                    actualMmolL = actual.GlucoseMgDl / DampedTrendForecast.MgDlPerMmolL;
                    error = forecast.PredictedGlucoseMmolL - actualMmolL;
                }
            }
            db.Add(new ShadowForecastEvaluation
            {
                ForecastID = forecast.ID,
                Status = status,
                EvaluatedAtUnixMs = nowMs,
                ActualTimestampUnixMs = actual?.TimestampUnixMs,
                ActualGlucoseMmolL = actualMmolL,
                ErrorMmolL = error
            });
        }
        await db.SaveChangesAsync(ct);
        if (due.Count > 0)
            _logger.LogInformation("Shadow forecasts evaluated: {Count}", due.Count);
    }
}

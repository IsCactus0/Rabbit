using Rabbit.Api.Services.Analytics;
using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Endpoints;

/// <summary>Read-only exploration; protected by the existing /api X-Rabbit-Key middleware.</summary>
public static class AnalyticsEndpoints {
    public static void MapAnalyticsEndpoints(this WebApplication app) {
        app.MapGet("/api/analytics/sessions", async Task<IResult> (
            AnalyticsRepository repository, TimeProvider time, int? days,
            double? maxGapMinutes, double? maxSpanMinutes, CancellationToken cancellationToken) => {
            if (!TryBuildRange(days, maxGapMinutes, maxSpanMinutes, time, out AnalysisOptions options,
                out long startMs, out long endMs, out string? error))
                return Results.BadRequest(new { Error = error });
            AnalyticsData data = await repository.LoadAsync(startMs, endMs,
                options.MaxSpanMinutes, cancellationToken);
            IReadOnlyList<EatingSession> sessions = EatingSessionBuilder.Build(data.Meals,
                options.MaxGapMinutes, options.MaxSpanMinutes);
            return Results.Ok(new {
                ContractVersion = SessionComparisonService.ContractVersion,
                Sessions = sessions.Where(x => x.StartUtc.ToUnixTimeMilliseconds() >= startMs &&
                    x.StartUtc.ToUnixTimeMilliseconds() <= endMs).ToArray(),
                InferredNotConfirmed = true,
                Note = "Timestamps represent recorded events, not necessarily actual consumption times."
            });
        });

        app.MapGet("/api/analytics/sessions/compare", async Task<IResult> (
            AnalyticsRepository repository, TimeProvider time, int? days, string? containsName,
            double? maxGapMinutes, double? maxSpanMinutes, bool? excludeAllFollowups,
            bool? excludePriorSessions, bool? excludeChangingBaseline,
            bool? excludeRecordedInsulin, bool? excludeRecordedExercise,
            CancellationToken cancellationToken) => {
            if (!TryBuildRange(days, maxGapMinutes, maxSpanMinutes, time, out AnalysisOptions baseOptions,
                out long startMs, out long endMs, out string? error))
                return Results.BadRequest(new { Error = error });
            if (containsName is { Length: > 150 })
                return Results.BadRequest(new { Error = "containsName must be 150 characters or fewer." });
            AnalysisOptions options = baseOptions with {
                ExcludeAllFollowups = excludeAllFollowups ?? false,
                ExcludePriorSessions = excludePriorSessions ?? false,
                ExcludeChangingBaseline = excludeChangingBaseline ?? false,
                ExcludeRecordedInsulin = excludeRecordedInsulin ?? false,
                ExcludeRecordedExercise = excludeRecordedExercise ?? false
            };
            AnalyticsData data = await repository.LoadAsync(startMs, endMs,
                options.MaxSpanMinutes, cancellationToken);
            IReadOnlyList<EatingSession> sessions = EatingSessionBuilder.Build(data.Meals,
                options.MaxGapMinutes, options.MaxSpanMinutes);
            IReadOnlyList<EatingSession> inRange = sessions.Where(x =>
                x.StartUtc.ToUnixTimeMilliseconds() >= startMs &&
                x.StartUtc.ToUnixTimeMilliseconds() <= endMs).ToArray();
            // Keep buffer sessions for context, but report only episodes anchored inside the range.
            SessionComparisonReport limited = SessionComparisonService.Compare(data,
                sessions, options, containsName, eligibleSessionIDs: inRange.Select(x => x.SessionID).ToHashSet());
            return Results.Ok(limited);
        });

        app.MapGet("/api/analytics/sessions/{sessionID}", async Task<IResult> (
            string sessionID, AnalyticsRepository repository, TimeProvider time,
            int? days, double? maxGapMinutes, double? maxSpanMinutes,
            CancellationToken cancellationToken) => {
            if (!TryBuildRange(days, maxGapMinutes, maxSpanMinutes, time, out AnalysisOptions options,
                out long startMs, out long endMs, out string? error))
                return Results.BadRequest(new { Error = error });
            AnalyticsData data = await repository.LoadAsync(startMs, endMs,
                options.MaxSpanMinutes, cancellationToken);
            IReadOnlyList<EatingSession> sessions = EatingSessionBuilder.Build(data.Meals,
                options.MaxGapMinutes, options.MaxSpanMinutes);
            bool exists = sessions.Any(x => x.SessionID == sessionID &&
                x.StartUtc.ToUnixTimeMilliseconds() >= startMs &&
                x.StartUtc.ToUnixTimeMilliseconds() <= endMs);
            if (!exists)
                return Results.NotFound(new { Error = "Session not found in the requested time range." });
            SessionComparisonReport report = SessionComparisonService.Compare(data, sessions, options, sessionID: sessionID);
            return Results.Ok(report.Episodes[0]);
        });

        MapCoverage(app);
        MapFoodIdentities(app);
    }

    private static void MapFoodIdentities(WebApplication app) {
        // Foods and recipes eaten in the last [days] days, matched by identity (Services/Analytics/FoodIdentities).
        app.MapGet("/api/analytics/foods", async Task<IResult> (
            AnalyticsRepository repository, TimeProvider time, int? days, CancellationToken cancellationToken) => {
            if (await LoadIdentities(repository, time, days, cancellationToken) is not { } loaded)
                return Results.BadRequest(new { Error = "days must be between 1 and 90." });
            return Results.Ok(FoodIdentities.List(loaded.Data, loaded.Sessions, loaded.InRange, loaded.Days, new AnalysisOptions()));
        });

        // Every time one food or recipe (a key from /api/analytics/foods) was eaten, with its glucose response.
        app.MapGet("/api/analytics/foods/compare", async Task<IResult> (
            AnalyticsRepository repository, TimeProvider time, string? key, int? days, CancellationToken cancellationToken) => {
            if (string.IsNullOrWhiteSpace(key) || key.Length > 300)
                return Results.BadRequest(new { Error = "key is required (from /api/analytics/foods)." });
            if (await LoadIdentities(repository, time, days, cancellationToken) is not { } loaded)
                return Results.BadRequest(new { Error = "days must be between 1 and 90." });
            FoodComparison? comparison = FoodIdentities.Compare(loaded.Data, loaded.Sessions, loaded.InRange, key, new AnalysisOptions());
            return comparison is null
                ? Results.NotFound(new { Error = "Not eaten in the requested range." })
                : Results.Ok(comparison);
        });
    }

    private sealed record LoadedIdentities(FoodIdentityData Data, IReadOnlyList<EatingSession> Sessions, HashSet<string> InRange, int Days);

    private static async Task<LoadedIdentities?> LoadIdentities(AnalyticsRepository repository, TimeProvider time,
        int? days, CancellationToken cancellationToken) {
        int count = days ?? 30;
        if (count is < 1 or > 90) return null;
        long endMs = time.GetUtcNow().ToUnixTimeMilliseconds();
        long startMs = endMs - count * 24 * 3600000L;
        FoodIdentityData data = await repository.LoadFoodIdentityDataAsync(startMs, endMs, cancellationToken);
        IReadOnlyList<EatingSession> sessions = EatingSessionBuilder.Build(data.Analytics.Meals);
        HashSet<string> inRange = sessions
            .Where(x => x.StartUtc.ToUnixTimeMilliseconds() >= startMs && x.StartUtc.ToUnixTimeMilliseconds() <= endMs)
            .Select(x => x.SessionID).ToHashSet(StringComparer.Ordinal);
        return new LoadedIdentities(data, sessions, inRange, count);
    }

    private static void MapCoverage(WebApplication app) =>
        // Logging coverage by local day (Services/Analytics/LoggingCoverage): for checking whether logged meals are
        // complete enough to use, not shown in the app.
        app.MapGet("/api/analytics/coverage", async Task<IResult> (
            AnalyticsRepository repository, TimeProvider time, int? days, string? timeZone,
            double? riseMmolL, double? riseWithinMinutes, CancellationToken cancellationToken) => {
            int count = days ?? 14;
            if (count is < 1 or > 90)
                return Results.BadRequest(new { Error = "days must be between 1 and 90." });
            TimeZoneInfo zone = TimeZoneInfo.Local;
            if (timeZone is not null && !TimeZoneInfo.TryFindSystemTimeZoneById(timeZone, out zone!))
                return Results.BadRequest(new { Error = "timeZone must be an IANA time zone such as Australia/Perth." });
            CoverageOptions options = new() {
                RiseMmolL = riseMmolL ?? 3.0,
                RiseWithinMinutes = riseWithinMinutes ?? 120,
            };
            if (!double.IsFinite(options.RiseMmolL) || options.RiseMmolL is < 0.5 or > 15 ||
                !double.IsFinite(options.RiseWithinMinutes) || options.RiseWithinMinutes is < 15 or > 360)
                return Results.BadRequest(new { Error = "Require 0.5 <= riseMmolL <= 15 and 15 <= riseWithinMinutes <= 360." });

            long now = time.GetUtcNow().ToUnixTimeMilliseconds();
            DateOnly first = LoggingCoverage.LocalDate(now - 1, zone).AddDays(1 - count);
            long start = LoggingCoverage.DayStart(first, zone);
            var (meals, insulin, glucose) = await repository.LoadCoverageAsync(
                start, start - (long)(options.RiseWithinMinutes * 60000), now, cancellationToken);
            return Results.Ok(LoggingCoverage.Compute(meals, insulin, glucose, zone, first, now, options,
                AnalyticsRepository.CoverageGlucoseSeries));
        });

    private static bool TryBuildRange(int? days, double? maxGapMinutes,
        double? maxSpanMinutes, TimeProvider time,
        out AnalysisOptions options, out long startMs, out long endMs,
        out string? error) {
        options = new AnalysisOptions {
            MaxGapMinutes = maxGapMinutes ?? 45,
            MaxSpanMinutes = maxSpanMinutes ?? 90
        };
        startMs = endMs = 0;
        error = null;
        int lookback = days ?? 14;
        if (lookback < 1 || lookback > 31) {
            error = "days must be between 1 and 31.";
            return false;
        }
        if (!double.IsFinite(options.MaxGapMinutes) || !double.IsFinite(options.MaxSpanMinutes) ||
            options.MaxGapMinutes <= 0 || options.MaxSpanMinutes < options.MaxGapMinutes ||
            options.MaxSpanMinutes > 240) {
            error = "Require finite 0 < maxGapMinutes <= maxSpanMinutes <= 240.";
            return false;
        }
        endMs = time.GetUtcNow().ToUnixTimeMilliseconds();
        startMs = endMs - (long)lookback * 24 * 3600000L;
        return true;
    }
}

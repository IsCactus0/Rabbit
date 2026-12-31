using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;
using Rabbit.Api.Data;
using Rabbit.Api.Integrations.Glooko;
using Rabbit.Api.Models;
using System.Globalization;

namespace Rabbit.Api.Endpoints;

/// <summary>
/// The insulin pump's records (Integrations/Glooko), read-only: GET /api/pump/status, GET /api/pump/insulin?days=1–31
/// and POST /api/pump/collect to read Glooko now. Nothing here can reach or control the pump.
/// </summary>
public static class PumpEndpoints {
    public const string DelayNotice =
        "Pump data arrives late, often by hours. A missing recent dose doesn't mean none was given, and automated " +
        "basal is known only as daily totals. Don't use this for dosing: check the controller.";

    public static void MapPumpEndpoints(this WebApplication app) {
        app.MapGet("/api/pump/status", async (RabbitDatabaseContext database, IOptions<GlookoOptions> options,
            CancellationToken cancellationToken) => {
                PumpCollectionStatus? status = await database.PumpCollectionStatuses.AsNoTracking()
                    .SingleOrDefaultAsync(x => x.ID == 1, cancellationToken);
                return Results.Ok(new {
                    CollectorEnabled = options.Value.Enabled,
                    options.Value.IntervalMinutes,
                    LastAttemptAt = Time(status?.LastAttemptAtUnixMs),
                    LastSuccessAt = Time(status?.LastSuccessAtUnixMs),
                    LastFailureAt = Time(status?.LastFailureAtUnixMs),
                    ConsecutiveFailures = status?.ConsecutiveFailures ?? 0,
                    status?.LastHttpStatusCode,
                    status?.LastErrorType,
                    status?.LastInserted,
                    status?.LastUpdated,
                    Unavailable = status?.LastUnavailable?.Split(", ") ?? [],
                    LatestRecordAt = Time(await LatestAsync(database, cancellationToken)),
                    Boluses = await database.PumpBoluses.CountAsync(x => x.DeletedAtUnixMs == null, cancellationToken),
                    Basals = await database.PumpBasals.CountAsync(x => x.DeletedAtUnixMs == null, cancellationToken),
                    Events = await database.PumpEvents.CountAsync(x => x.DeletedAtUnixMs == null, cancellationToken),
                    Intervals = await database.PumpIntervals.CountAsync(cancellationToken),
                    DaysWithTotals = await database.PumpDailyTotals.CountAsync(x => x.TotalUnits != null, cancellationToken),
                });
            });

        app.MapPost("/api/pump/collect", async Task<IResult> (PumpCollector collector, CancellationToken cancellationToken) => {
            try {
                return Results.Ok(await collector.CollectAsync(cancellationToken));
            } catch (Exception e) when (e is GlookoSignInException or GlookoFormatException or HttpRequestException) {
                return Results.Json(new { Error = e.Message }, statusCode: StatusCodes.Status502BadGateway);
            }
        });

        app.MapGet("/api/pump/insulin", async Task<IResult> (RabbitDatabaseContext database, TimeProvider time,
            IOptions<GlookoOptions> options, int? days, CancellationToken cancellationToken) => {
                int requested = days ?? 1;
                if (requested is < 1 or > 31)
                    return Results.BadRequest(new { Error = "Days must be between 1 and 31." });
                DateTimeOffset end = time.GetUtcNow(), start = end.AddDays(-requested);
                long from = start.ToUnixTimeMilliseconds(), to = end.ToUnixTimeMilliseconds();
                string firstDate = TimeZoneInfo.ConvertTime(start, TimeZoneInfo.FindSystemTimeZoneById(options.Value.TimeZone))
                    .ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

                List<PumpBolus> boluses = await database.PumpBoluses.AsNoTracking()
                    .Where(x => x.DeletedAtUnixMs == null && x.TimestampUnixMs >= from && x.TimestampUnixMs <= to)
                    .OrderBy(x => x.TimestampUnixMs).ToListAsync(cancellationToken);
                List<PumpBasal> basals = await database.PumpBasals.AsNoTracking()
                    .Where(x => x.DeletedAtUnixMs == null && x.TimestampUnixMs <= to &&
                        x.TimestampUnixMs + (x.DurationSeconds ?? 0) * 1000 >= from)
                    .OrderBy(x => x.TimestampUnixMs).ToListAsync(cancellationToken);
                List<PumpInterval> intervals = await database.PumpIntervals.AsNoTracking()
                    .Where(x => x.StartUnixMs <= to && x.EndUnixMs >= from)
                    .OrderBy(x => x.StartUnixMs).ToListAsync(cancellationToken);
                List<PumpDailyTotal> totals = await database.PumpDailyTotals.AsNoTracking()
                    .Where(x => x.TotalUnits != null && string.Compare(x.LocalDate, firstDate) >= 0)
                    .OrderBy(x => x.LocalDate).ToListAsync(cancellationToken);
                PumpCollectionStatus? status = await database.PumpCollectionStatuses.AsNoTracking()
                    .SingleOrDefaultAsync(x => x.ID == 1, cancellationToken);

                return Results.Ok(new {
                    Start = start,
                    End = end,
                    LastSuccessAt = Time(status?.LastSuccessAtUnixMs),
                    LatestRecordAt = Time(await LatestAsync(database, cancellationToken)),
                    Notice = DelayNotice,
                    Boluses = boluses.Select(x => new {
                        x.RecordID, Timestamp = Time(x.TimestampUnixMs), x.Units, x.CarbohydrateGrams, x.Type,
                    }),
                    ManualBasals = basals.Select(x => new {
                        x.RecordID, Timestamp = Time(x.TimestampUnixMs), x.Kind, x.UnitsPerHour, x.DurationSeconds,
                    }),
                    Intervals = intervals.Select(x => new { x.Kind, Start = Time(x.StartUnixMs), End = Time(x.EndUnixMs) }),
                    DailyTotals = totals.Select(x => new { x.LocalDate, x.TotalUnits, x.BasalUnits, x.BolusUnits }),
                });
            });
    }

    /// <summary>When the newest pump record happened: how far the data reaches, whatever the last read's time.</summary>
    private static async Task<long?> LatestAsync(RabbitDatabaseContext database, CancellationToken cancellationToken) {
        long? bolus = await database.PumpBoluses.MaxAsync(x => (long?)x.TimestampUnixMs, cancellationToken);
        long? happened = await database.PumpEvents.MaxAsync(x => (long?)x.TimestampUnixMs, cancellationToken);
        return bolus is null || happened > bolus ? happened : bolus;
    }

    private static DateTimeOffset? Time(long? unixMs) =>
        unixMs is { } value ? DateTimeOffset.FromUnixTimeMilliseconds(value) : null;
}

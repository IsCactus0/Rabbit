using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using Rabbit.Api.Services.History;
using System.Globalization;
using System.Net;
using System.Text.Json;

namespace Rabbit.Api.Integrations.Glooko;

/// <summary>What one collection changed. Unavailable names the parts Glooko refused or answered unexpectedly.</summary>
public sealed record PumpCollectionResult(int Inserted, int Updated, int Skipped, IReadOnlyList<string> Unavailable);

/// <summary>
/// Copies the pump's records from Glooko: boluses, manual-mode basal, events and alarms from its feeds, mode and
/// delivery periods from its chart, and daily totals from its statistics. Each page is saved with its cursor, so an
/// interrupted run continues where it stopped. Everything arrives late, usually by hours: a missing recent dose
/// doesn't mean none was given.
/// </summary>
public sealed class PumpCollector(
    GlookoClient client,
    IServiceScopeFactory scopes,
    IOptions<GlookoOptions> options,
    TimeProvider time,
    ILogger<PumpCollector> logger) : IDisposable {
    public const string SourceName = "Glooko";

    private const string FirstUpdate = "1970-01-01T00:00:00.000Z";
    private const string FirstGuid = "00000000-0000-0000-0000-000000000000";
    private const string ChartCursor = "chart";
    private const int MaxPages = 200;
    private const int ChartDays = 14;       // Read per request.
    private const int ChartHistoryDays = 90; // Read on the first run.
    private const int RecheckDays = 3;       // Recent days whose periods and totals may still change.
    private const int TotalsPerRun = 14;     // Older days filled in per run.

    private readonly SemaphoreSlim _gate = new(1, 1);
    private readonly TimeZoneInfo _zone = TimeZoneInfo.FindSystemTimeZoneById(options.Value.TimeZone);

    private sealed record Feed(string Name, string Path, string Property,
        Func<PumpCollector, RabbitDatabaseContext, IReadOnlyList<JsonElement>, long, CancellationToken, Task<Counts>> Store);

    private readonly record struct Counts(int Inserted, int Updated, int Skipped) {
        public static Counts operator +(Counts a, Counts b) =>
            new(a.Inserted + b.Inserted, a.Updated + b.Updated, a.Skipped + b.Skipped);
    }

    private static readonly Feed[] Feeds = [
        new("boluses", "/api/v2/pumps/normal_boluses", "normalBoluses", (c, d, r, t, x) => c.StoreAsync(d, d.PumpBoluses, RecordKinds.PumpBolus, r, FillBolus, t, x)),
        new("scheduled-basals", "/api/v2/pumps/scheduled_basals", "scheduledBasals", (c, d, r, t, x) => c.StoreAsync(d, d.PumpBasals, RecordKinds.PumpBasal, r, FillBasal(PumpBasalKinds.Scheduled), t, x)),
        new("temporary-basals", "/api/v2/pumps/temporary_basals", "temporaryBasals", (c, d, r, t, x) => c.StoreAsync(d, d.PumpBasals, RecordKinds.PumpBasal, r, FillBasal(PumpBasalKinds.Temporary), t, x)),
        new("suspended-basals", "/api/v2/pumps/suspend_basals", "suspendBasals", (c, d, r, t, x) => c.StoreAsync(d, d.PumpBasals, RecordKinds.PumpBasal, r, FillBasal(PumpBasalKinds.Suspended), t, x)),
        new("events", "/api/v2/pumps/events", "events", (c, d, r, t, x) => c.StoreAsync(d, d.PumpEvents, RecordKinds.PumpEvent, r, FillEvent, t, x)),
        new("alarms", "/api/v2/pumps/alarms", "alarms", (c, d, r, t, x) => c.StoreAsync(d, d.PumpEvents, RecordKinds.PumpEvent, r, FillAlarm, t, x)),
    ];

    private static readonly Dictionary<string, string> Series = new() {
        ["pumpOp5AutomaticMode"] = PumpIntervalKinds.AutomatedMode,
        ["pumpOp5ManualMode"] = PumpIntervalKinds.ManualMode,
        ["pumpOp5LimitedMode"] = PumpIntervalKinds.LimitedMode,
        ["pumpOp5HypoprotectMode"] = PumpIntervalKinds.ActivityMode,
        ["basalBarAutomated"] = PumpIntervalKinds.AutomatedDelivery,
        ["basalBarAutomatedMax"] = PumpIntervalKinds.MaximumDelivery,
        ["basalBarAutomatedSuspend"] = PumpIntervalKinds.PausedDelivery,
    };

    public void Dispose() => _gate.Dispose();

    public async Task<PumpCollectionResult> CollectAsync(CancellationToken cancellationToken = default) {
        await _gate.WaitAsync(cancellationToken);
        long startedAt = Now();
        try {
            PumpCollectionResult result = await CollectCoreAsync(cancellationToken);
            await RecordAsync(status => {
                status.LastAttemptAtUnixMs = startedAt;
                status.LastSuccessAtUnixMs = Now();
                status.ConsecutiveFailures = 0;
                status.LastHttpStatusCode = null;
                status.LastErrorType = null;
                status.LastInserted = result.Inserted;
                status.LastUpdated = result.Updated;
                status.LastUnavailable = result.Unavailable.Count > 0 ? string.Join(", ", result.Unavailable) : null;
            });
            return result;
        } catch (Exception e) when (!cancellationToken.IsCancellationRequested) {
            await RecordAsync(status => {
                status.LastAttemptAtUnixMs = startedAt;
                status.LastFailureAtUnixMs = Now();
                status.ConsecutiveFailures++;
                status.LastHttpStatusCode = (int?)(e as HttpRequestException)?.StatusCode;
                status.LastErrorType = e.GetType().Name;
            });
            // Where an unexpected error happened, without its message, which could quote a record.
            if (e is not (GlookoSignInException or GlookoFormatException or HttpRequestException or TaskCanceledException))
                logger.LogError("Pump collection failed unexpectedly: {ErrorType}\n{StackTrace}", e.GetType().FullName, e.StackTrace);
            throw;
        } finally {
            _gate.Release();
        }
    }

    private async Task<PumpCollectionResult> CollectCoreAsync(CancellationToken cancellationToken) {
        Counts total = default;
        List<string> unavailable = [];

        async Task Part(string name, Func<RabbitDatabaseContext, Task<Counts>> read) {
            await using AsyncServiceScope scope = scopes.CreateAsyncScope();
            try {
                total += await read(scope.ServiceProvider.GetRequiredService<RabbitDatabaseContext>());
            } catch (Exception e) when (e is GlookoFormatException ||
                (e as HttpRequestException)?.StatusCode is HttpStatusCode.NotFound or HttpStatusCode.UnprocessableEntity) {
                // One part this account doesn't offer, or that has changed, mustn't stop the others.
                unavailable.Add(name);
                logger.LogWarning("Glooko {Part} unavailable: {Reason}", name, e.Message);
            }
        }

        foreach (Feed feed in Feeds)
            await Part(feed.Name, database => ReadFeedAsync(database, feed, cancellationToken));
        await Part("chart", database => ReadChartAsync(database, cancellationToken));
        await Part("daily-totals", database => ReadTotalsAsync(database, cancellationToken));

        if (total.Skipped > 0)
            logger.LogWarning("Skipped {Count} Glooko records without an ID, a time or an amount.", total.Skipped);
        return new PumpCollectionResult(total.Inserted, total.Updated, total.Skipped, unavailable);
    }

    // Feeds.

    private async Task<Counts> ReadFeedAsync(RabbitDatabaseContext database, Feed feed, CancellationToken cancellationToken) {
        PumpFeedCursor cursor = await CursorAsync(database, feed.Name, cancellationToken);
        Counts counts = default;
        for (int number = 0; number < MaxPages; number++) {
            GlookoPage page = await client.FeedAsync(feed.Path, feed.Property, cursor.LastUpdatedAt, cursor.LastGuid, cancellationToken);
            counts += await feed.Store(this, database, page.Records, Now(), cancellationToken);
            bool moved = page.LastUpdatedAt is not null && page.LastGuid is not null &&
                (page.LastUpdatedAt != cursor.LastUpdatedAt || page.LastGuid != cursor.LastGuid);
            if (moved) (cursor.LastUpdatedAt, cursor.LastGuid) = (page.LastUpdatedAt!, page.LastGuid!);
            await database.SaveChangesAsync(cancellationToken);
            if (page.LastPage || page.Records.Count == 0) return counts;
            // More pages but nowhere to continue from: say so rather than pass a part for the whole.
            if (!moved) throw new GlookoFormatException($"The {feed.Name} feed didn't move on.");
        }
        return counts; // The next run continues from the cursor.
    }

    private async Task<Counts> StoreAsync<T>(RabbitDatabaseContext database, DbSet<T> table, string kind,
        IReadOnlyList<JsonElement> records, Func<T, JsonElement, bool> fill, long receivedAt,
        CancellationToken cancellationToken) where T : class, IPumpRecord, new() {
        List<string> ids = records.Select(x => GlookoJson.Text(x, "guid")).OfType<string>().Distinct().ToList();
        Dictionary<string, T> stored = await table.Where(x => x.Source == SourceName && ids.Contains(x.RecordID))
            .ToDictionaryAsync(x => x.RecordID, cancellationToken);

        int inserted = 0, updated = 0, skipped = 0;
        foreach (JsonElement record in records) {
            string? id = GlookoJson.Text(record, "guid");
            T? row = id is null ? null : stored.GetValueOrDefault(id);

            // A deleted record may come without its values, so the stored ones are kept.
            if (GlookoJson.Flag(record, "softDeleted", "soft_deleted")) {
                if (row is { DeletedAtUnixMs: null }) {
                    string current = RecordVersions.Document(row);
                    row.DeletedAtUnixMs = receivedAt;
                    if (RecordVersions.Revised(database, kind, row.RecordID, row, current, receivedAt)) updated++;
                }
                continue;
            }

            string? local = GlookoJson.Text(record, "pumpTimestamp", "pump_timestamp");
            T next = new();
            if (id is null || GlookoJson.LocalClock(local) is not { } clock || !fill(next, record)) {
                skipped++;
                continue;
            }

            string? before = row is null ? null : RecordVersions.Document(row);
            if (row is null) {
                row = next;
                row.Source = SourceName;
                row.RecordID = id;
                row.SourceSyncedAtUnixMs = GlookoJson.UtcTime(GlookoJson.Text(record, "syncTimestamp", "sync_timestamp"));
                RecordVersions.Received(row, receivedAt);
                table.Add(row);
                stored[id] = row;
                inserted++;
            } else {
                fill(row, record);
                row.DeletedAtUnixMs = null;
            }
            row.OriginalTimestampLocal = local;
            row.OriginalUtcOffset = GlookoJson.Text(record, "pumpTimestampUtcOffset", "pump_timestamp_utc_offset");
            row.TimestampUnixMs = GlookoJson.PumpTime(clock, row.OriginalUtcOffset, _zone);
            row.DocumentJson = GlookoJson.Document(record);
            if (before is not null && RecordVersions.Revised(database, kind, id, row, before, receivedAt)) updated++;
        }
        return new Counts(inserted, updated, skipped);
    }

    private static bool FillBolus(PumpBolus row, JsonElement record) {
        if (GlookoJson.Number(record, "insulinDelivered") is not { } units || units < 0) return false;
        row.Units = units;
        row.ProgrammedUnits = GlookoJson.Number(record, "insulinProgrammed");
        row.CarbohydrateGrams = GlookoJson.Number(record, "carbsInput");
        row.InsulinOnBoardUnits = GlookoJson.Number(record, "insulinOnBoard");
        row.Type = GlookoJson.Text(record, "type");
        return true;
    }

    private static Func<PumpBasal, JsonElement, bool> FillBasal(string kind) => (row, record) => {
        row.Kind = kind;
        row.UnitsPerHour = GlookoJson.Number(record, "rate");
        row.DurationSeconds = (long?)GlookoJson.Number(record, "duration");
        return true;
    };

    private static bool FillEvent(PumpEvent row, JsonElement record) {
        row.Kind = PumpEventKinds.Event;
        row.Type = GlookoJson.Text(record, "type") ?? "unknown";
        return true;
    }

    private static bool FillAlarm(PumpEvent row, JsonElement record) {
        row.Kind = PumpEventKinds.Alarm;
        row.Type = GlookoJson.Text(record, "value", "alarm_type") ?? "unknown";
        row.Severity = GlookoJson.Text(record, "alarm_severity");
        return true;
    }

    // Chart.

    private async Task<Counts> ReadChartAsync(RabbitDatabaseContext database, CancellationToken cancellationToken) {
        DateTime now = LocalNow();
        PumpFeedCursor cursor = await CursorAsync(database, ChartCursor, cancellationToken);
        DateTime from = cursor.LastUpdatedAt == FirstUpdate
            ? now.Date.AddDays(-ChartHistoryDays)
            : GlookoJson.LocalClock(cursor.LastUpdatedAt)!.Value.Date.AddDays(-RecheckDays);
        Counts counts = default;
        while (from < now) {
            DateTime to = from.AddDays(ChartDays) < now ? from.AddDays(ChartDays) : now;
            JsonElement series = await client.ChartAsync(from, to, Series.Keys, cancellationToken);
            counts += await StoreIntervalsAsync(database, series, from, to, cancellationToken);
            cursor.LastUpdatedAt = to.ToString("s", CultureInfo.InvariantCulture);
            await database.SaveChangesAsync(cancellationToken);
            from = to;
        }
        return counts;
    }

    /// <summary>
    /// Makes the stored periods between two local times match the chart. Recent periods grow and are redrawn, so
    /// those no longer drawn go, and unchanged ones keep their receipt time. One that crosses the start is split there.
    /// </summary>
    private async Task<Counts> StoreIntervalsAsync(RabbitDatabaseContext database, JsonElement series, DateTime from, DateTime to,
        CancellationToken cancellationToken) {
        long start = GlookoJson.PumpTime(from, null, _zone), end = GlookoJson.PumpTime(to, null, _zone);
        List<PumpInterval> stored = await database.PumpIntervals
            .Where(x => x.Source == SourceName && x.StartUnixMs < end && x.EndUnixMs > start).ToListAsync(cancellationToken);
        int inserted = 0;
        foreach ((string name, string kind) in Series) {
            // A series that's missing altogether says nothing about what's stored.
            if (!series.TryGetProperty(name, out JsonElement points) || points.ValueKind != JsonValueKind.Array) continue;
            HashSet<(long Start, long End)> drawn = Rectangles(name, points)
                .Select(x => (Start: Math.Max(start, GlookoJson.PumpTime(x.Start, null, _zone)),
                    End: Math.Min(end, GlookoJson.PumpTime(x.End, null, _zone))))
                .Where(x => x.End > x.Start).ToHashSet();
            foreach (PumpInterval row in stored.Where(x => x.Kind == kind)) {
                if (row.StartUnixMs < start) row.EndUnixMs = Math.Min(row.EndUnixMs, start);
                else if (!drawn.Remove((row.StartUnixMs, row.EndUnixMs))) database.PumpIntervals.Remove(row);
            }
            foreach ((long Start, long End) in drawn) {
                database.PumpIntervals.Add(new PumpInterval {
                    Source = SourceName, Kind = kind, StartUnixMs = Start, EndUnixMs = End, ReceivedAtUnixMs = Now(),
                });
                inserted++;
            }
        }
        return new Counts(inserted, 0, 0);
    }

    /// <summary>
    /// The periods in a chart series. Each is drawn with five points: (start, 0), (start, 1), (end, 1), (end, 0) and a
    /// break. Heights are for drawing and aren't amounts, so anything else is refused rather than guessed at.
    /// </summary>
    internal static List<(DateTime Start, DateTime End)> Rectangles(string name, JsonElement points) {
        JsonElement[] all = points.EnumerateArray().ToArray();
        if (all.Length % 5 != 0) throw new GlookoFormatException($"Unexpected {name} chart.");
        List<(DateTime, DateTime)> found = [];
        for (int i = 0; i < all.Length; i += 5) {
            double?[] x = all[i..(i + 5)].Select(p => GlookoJson.Number(p, "x")).ToArray();
            double?[] y = all[i..(i + 5)].Select(p => GlookoJson.Number(p, "y")).ToArray();
            if (x[0] is not { } start || x[2] is not { } end || x[1] != start || x[3] != end || x[4] != end || end < start ||
                y[0] != 0 || y[1] is not > 0 || y[2] != y[1] || y[3] != 0 || y[4] is not null)
                throw new GlookoFormatException($"Unexpected {name} chart.");
            found.Add((Clock(start), Clock(end)));
        }
        return found;

        // Seconds since 1970 on the pump's local clock.
        static DateTime Clock(double seconds) =>
            DateTime.SpecifyKind(DateTimeOffset.FromUnixTimeMilliseconds((long)Math.Round(seconds * 1000)).UtcDateTime, DateTimeKind.Unspecified);
    }

    // Daily totals.

    private async Task<Counts> ReadTotalsAsync(RabbitDatabaseContext database, CancellationToken cancellationToken) {
        long? earliest = await database.PumpEvents.Where(x => x.Source == SourceName).MinAsync(x => (long?)x.TimestampUnixMs, cancellationToken);
        if (earliest is null) return default;
        // Whole days only: today's total isn't finished.
        DateOnly yesterday = DateOnly.FromDateTime(LocalNow()).AddDays(-1);
        DateOnly first = DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(DateTimeOffset.FromUnixTimeMilliseconds(earliest.Value), _zone).DateTime);
        Dictionary<string, PumpDailyTotal> stored = await database.PumpDailyTotals.Where(x => x.Source == SourceName)
            .ToDictionaryAsync(x => x.LocalDate, cancellationToken);

        int inserted = 0, updated = 0, older = 0;
        for (DateOnly day = yesterday; day >= first; day = day.AddDays(-1)) {
            string date = day.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
            PumpDailyTotal? row = stored.GetValueOrDefault(date);
            if (day <= yesterday.AddDays(-RecheckDays) && (row is not null || older++ >= TotalsPerRun)) continue;

            JsonElement figures = await client.DayStatisticsAsync(day, cancellationToken);
            (double? total, double? basal, double? bolus) = Totals(figures);
            if (row is null) {
                row = new PumpDailyTotal { Source = SourceName, LocalDate = date, ReceivedAtUnixMs = Now() };
                database.PumpDailyTotals.Add(row);
                inserted++;
            } else if (row.TotalUnits == total && row.BasalUnits == basal && row.BolusUnits == bolus) {
                continue;
            } else {
                updated++;
            }
            (row.TotalUnits, row.BasalUnits, row.BolusUnits) = (total, basal, bolus);
            row.DocumentJson = figures.GetRawText();
            row.UpdatedAtUnixMs = Now();
            await database.SaveChangesAsync(cancellationToken);
        }
        return new Counts(inserted, updated, 0);
    }

    /// <summary>A day's units from Glooko's statistics, or nulls when it has none.</summary>
    internal static (double? Total, double? Basal, double? Bolus) Totals(JsonElement figures) {
        if (!figures.TryGetProperty("totalInsulinPerDay", out _))
            throw new GlookoFormatException("No daily insulin total in Glooko's statistics.");
        if (GlookoJson.Number(figures, "totalInsulinPerDay") is not { } total || total <= 0) return (null, null, null);
        double? Share(string name) => GlookoJson.Number(figures, name) is { } percent and >= 0 and <= 100
            ? Math.Round(total * percent / 100, 2) : null;
        return (total, Share("basalPercentage"), Share("bolusPercentage"));
    }

    // Shared.

    private long Now() => time.GetUtcNow().ToUnixTimeMilliseconds();

    private DateTime LocalNow() => TimeZoneInfo.ConvertTime(time.GetUtcNow(), _zone).DateTime;

    private static async Task<PumpFeedCursor> CursorAsync(RabbitDatabaseContext database, string feed, CancellationToken cancellationToken) {
        PumpFeedCursor? cursor = await database.PumpFeedCursors.SingleOrDefaultAsync(x => x.Feed == feed, cancellationToken);
        if (cursor is null) {
            cursor = new PumpFeedCursor { Feed = feed, LastUpdatedAt = FirstUpdate, LastGuid = FirstGuid };
            database.PumpFeedCursors.Add(cursor);
        }
        return cursor;
    }

    private async Task RecordAsync(Action<PumpCollectionStatus> update) {
        try {
            await using AsyncServiceScope scope = scopes.CreateAsyncScope();
            RabbitDatabaseContext database = scope.ServiceProvider.GetRequiredService<RabbitDatabaseContext>();
            PumpCollectionStatus? status = await database.PumpCollectionStatuses.SingleOrDefaultAsync(x => x.ID == 1);
            if (status is null) database.PumpCollectionStatuses.Add(status = new PumpCollectionStatus());
            update(status);
            await database.SaveChangesAsync();
        } catch (Exception e) {
            logger.LogWarning("Couldn't save the pump collection status ({ErrorType}).", e.GetType().Name);
        }
    }
}

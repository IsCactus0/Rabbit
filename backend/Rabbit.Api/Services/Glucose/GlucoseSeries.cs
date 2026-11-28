using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;

namespace Rabbit.Api.Services.Glucose;

/// <summary>
/// The glucose series Rabbit reads, so the same readings never appear twice and LibreLinkUp's two streams (which
/// disagree, see GlucoseStreams) aren't mixed by accident:
/// <list type="bullet">
/// <item>The display series (<see cref="DisplayAsync"/>): what the phone's Libre app shows. LibreLinkUp's realtime
/// readings, with gaps filled from the 15-minute series (collector downtime, and everything before collection
/// began). Used by GET /api/glucose and the meal-session analytics.</item>
/// <item>The 15-minute series (<see cref="FifteenMinuteAsync"/>): Libre's processed history. LibreView imports and
/// LibreLinkUp's historic stream, which hold the same values. Used for logging coverage, where an even 15-minute
/// spacing matters more than freshness.</item>
/// </list>
/// </summary>
public static class GlucoseSeries {
    private const long Minute = 60_000;

    /// <summary>Two 15-minute readings closer than this are the same reading from both sources.</summary>
    private const long SameReading = 5 * Minute;

    /// <summary>Realtime readings further apart than this (usually 5 minutes; over 10 means at least one was
    /// missed) leave a gap to fill...</summary>
    private const long RealtimeGap = 10 * Minute;

    /// <summary>...with the 15-minute readings in it, except any within this of a realtime reading.</summary>
    private const long TooClose = 30_000;

    public const string DisplayName = "Libre display";
    public const string DisplayDescription =
        "LibreLinkUp realtime readings (as the phone shows them), with gaps of over 10 minutes filled from the " +
        "15-minute series";
    public const string FifteenMinuteDescription =
        "15-minute: LibreView imports and LibreLinkUp's historic stream (the same processed values), " +
        "keeping the earlier of two readings less than 5 minutes apart";

    /// <summary>A stored reading, as a series uses it.</summary>
    public sealed record Reading(long ID, string Source, string? Stream, long TimestampUnixMs, double GlucoseMgDl,
        long ReceivedAtUnixMs) {
        public double MmolL => GlucoseMgDl / 18.01559;
    }

    /// <summary>The display series from <paramref name="from"/> to <paramref name="to"/> (inclusive), oldest first.</summary>
    public static async Task<List<Reading>> DisplayAsync(RabbitDatabaseContext database, long from, long to,
        CancellationToken cancellationToken = default) {
        // Wide enough to see the realtime readings either side of a gap at the edges.
        List<Reading> rows = await LoadAsync(database, from - 6 * 60 * Minute, to + 6 * 60 * Minute, x =>
            x.Source == "LibreView" || (x.Source == "LibreLinkUp" &&
                (x.Stream == GlucoseStreams.Realtime || x.Stream == GlucoseStreams.Historic)), cancellationToken);
        return Display(rows).Where(x => x.TimestampUnixMs >= from && x.TimestampUnixMs <= to).ToList();
    }

    /// <summary>The 15-minute series from <paramref name="from"/> to <paramref name="to"/> (inclusive), oldest first.</summary>
    public static async Task<List<Reading>> FifteenMinuteAsync(RabbitDatabaseContext database, long from, long to,
        CancellationToken cancellationToken = default) =>
        FifteenMinute(await LoadAsync(database, from, to, x =>
            x.Source == "LibreView" || (x.Source == "LibreLinkUp" && x.Stream == GlucoseStreams.Historic),
            cancellationToken));

    /// <summary>LibreView and LibreLinkUp historic readings as one series: of two less than 5 minutes apart, the earlier.</summary>
    public static List<Reading> FifteenMinute(IEnumerable<Reading> readings) {
        List<Reading> series = [];
        foreach (Reading reading in readings
                     .Where(x => x.Source == "LibreView" || (x.Source == "LibreLinkUp" && x.Stream == GlucoseStreams.Historic))
                     .OrderBy(x => x.TimestampUnixMs).ThenBy(x => x.Source == "LibreView" ? 0 : 1)) {
            if (series.Count > 0 && reading.TimestampUnixMs - series[^1].TimestampUnixMs < SameReading) continue;
            series.Add(reading);
        }
        return series;
    }

    /// <summary>
    /// Realtime readings, plus the 15-minute readings inside any gap of over 10 minutes between realtime readings
    /// (or before the first or after the last), leaving out any within 30 seconds of a realtime reading.
    /// </summary>
    public static List<Reading> Display(IEnumerable<Reading> readings) {
        List<Reading> all = readings.ToList();
        List<Reading> realtime = all
            .Where(x => x.Source == "LibreLinkUp" && x.Stream == GlucoseStreams.Realtime)
            .OrderBy(x => x.TimestampUnixMs)
            .ToList();
        List<long> times = realtime.Select(x => x.TimestampUnixMs).ToList();
        IEnumerable<Reading> fill = FifteenMinute(all).Where(x => InGap(times, x.TimestampUnixMs));
        return realtime.Concat(fill).OrderBy(x => x.TimestampUnixMs).ToList();
    }

    /// <summary>Whether <paramref name="t"/> falls in a gap in sorted realtime <paramref name="times"/>, clear of both sides.</summary>
    private static bool InGap(List<long> times, long t) {
        int i = times.BinarySearch(t);
        if (i >= 0) return false;
        i = ~i;
        long? before = i > 0 ? times[i - 1] : null;
        long? after = i < times.Count ? times[i] : null;
        if (t - before < TooClose || after - t < TooClose) return false;
        return before is null || after is null || after - before > RealtimeGap;
    }

    private static Task<List<Reading>> LoadAsync(RabbitDatabaseContext database, long from, long to,
        System.Linq.Expressions.Expression<Func<GlucoseMeasurement, bool>> which, CancellationToken cancellationToken) =>
        database.GlucoseMeasurements.AsNoTracking()
            .Where(x => x.TimestampUnixMs >= from && x.TimestampUnixMs <= to)
            .Where(which)
            .OrderBy(x => x.TimestampUnixMs)
            .Select(x => new Reading(x.ID, x.Source, x.Stream, x.TimestampUnixMs, x.GlucoseMgDl, x.ReceivedAtUnixMs))
            .ToListAsync(cancellationToken);
}

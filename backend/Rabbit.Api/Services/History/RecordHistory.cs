using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;

namespace Rabbit.Api.Services.History;

/// <summary>What to do with rows stored before receipt times were recorded (the AddRecordReceiptHistory migration).</summary>
public enum UnknownReceipt {
    /// <summary>Leave them out: only what Rabbit verifiably knew by then.</summary>
    Exclude,

    /// <summary>
    /// Treat each as known from the moment it happened (its own timestamp). Optimistic: real logs often arrived
    /// later, so use it only where that's acceptable and say so.
    /// </summary>
    AtEventTime,
}

/// <summary>
/// Meal entries and logged events as Rabbit knew them at a given moment, rebuilt from the current rows' receipt
/// times and RecordRevisions. A forecast or backtest made at time T should only see what this returns for T:
/// records uploaded after T are absent, an edit made after T shows its earlier version, and a deletion made after T
/// hasn't happened yet. A version's time (TimestampUnixMs) is its own, so an edit that moves a meal moves it here
/// only from when the edit arrived. A record that isn't returned wasn't known; it may still have happened.
/// Meals stored before receipt times were recorded have estimated receipt times (MealEntry.VersionReceivedAtEstimated on
/// what's returned); filter on it where an estimate isn't good enough.
/// </summary>
public static class RecordHistory {
    /// <summary>Meal entries known at <paramref name="asOf"/>, eaten from <paramref name="from"/> to <paramref name="to"/>
    /// (inclusive), leaving out those deleted by then.</summary>
    public static async Task<List<MealEntry>> MealEntriesAsOfAsync(RabbitDatabaseContext database, long asOf,
        long from, long to, UnknownReceipt unknown = UnknownReceipt.Exclude, CancellationToken cancellationToken = default) =>
        (await AsOfAsync(database, database.MealEntries, RecordKinds.Meal, nameof(MealEntry.MealEntryID),
            x => x.MealEntryID, asOf, from, to, unknown, cancellationToken))
        .Where(x => x.DeletedAtUnixMs == null)
        .ToList();

    /// <summary>Logged events of one kind (e.g. database.InsulinDoses with RecordKinds.Insulin) known at
    /// <paramref name="asOf"/>, from <paramref name="from"/> to <paramref name="to"/> (inclusive).</summary>
    public static Task<List<T>> EventsAsOfAsync<T>(RabbitDatabaseContext database, DbSet<T> set, string kind,
        long asOf, long from, long to, UnknownReceipt unknown = UnknownReceipt.Exclude,
        CancellationToken cancellationToken = default)
        where T : class, ILoggedEntry =>
        AsOfAsync(database, set, kind, nameof(ILoggedEntry.EventID), x => x.EventID, asOf, from, to, unknown,
            cancellationToken);

    private static async Task<List<T>> AsOfAsync<T>(RabbitDatabaseContext database, DbSet<T> set, string kind,
        string idColumn, Func<T, string> idOf, long asOf, long from, long to, UnknownReceipt unknown,
        CancellationToken cancellationToken)
        where T : class, IReceivedRecord {
        // Versions replaced after asOf: any of them may be the one known then.
        List<RecordRevision> revisions = await database.RecordRevisions.AsNoTracking()
            .Where(x => x.Kind == kind && x.SupersededAtUnixMs > asOf)
            .ToListAsync(cancellationToken);
        List<string> revised = revisions.Select(x => x.RecordID).Distinct().ToList();

        // Current rows in range, plus any with an earlier version (an edit may have moved it out of range since).
        // By name: a generic interface member can't be translated reliably in a query.
        List<T> rows = await set.AsNoTracking()
            .Where(x => (EF.Property<long>(x, nameof(IReceivedRecord.TimestampUnixMs)) >= from &&
                         EF.Property<long>(x, nameof(IReceivedRecord.TimestampUnixMs)) <= to) ||
                        revised.Contains(EF.Property<string>(x, idColumn)))
            .ToListAsync(cancellationToken);

        Dictionary<string, (long Since, T Version)> known = [];
        foreach (T row in rows) {
            if (Since(row.VersionReceivedAtUnixMs, row.TimestampUnixMs, unknown) is { } since && since <= asOf)
                known[idOf(row)] = (since, row);
        }
        foreach (RecordRevision revision in revisions) {
            T version = JsonSerializer.Deserialize<T>(revision.DocumentJson)!;
            version.VersionReceivedAtUnixMs = revision.ReceivedAtUnixMs;
            if (version is MealEntry meal) meal.VersionReceivedAtEstimated = revision.ReceivedAtEstimated;
            if (Since(revision.ReceivedAtUnixMs, version.TimestampUnixMs, unknown) is not { } since || since > asOf)
                continue;
            // Versions don't overlap; only rows of unknown receipt treated as known at their event time can, and
            // then the one that started latest is the newest.
            if (!known.TryGetValue(revision.RecordID, out (long Since, T Version) other) || since > other.Since)
                known[revision.RecordID] = (since, version);
        }

        return known.Values
            .Select(x => x.Version)
            .Where(x => x.TimestampUnixMs >= from && x.TimestampUnixMs <= to)
            .OrderBy(x => x.TimestampUnixMs)
            .ToList();
    }

    /// <summary>From when a version was known, or null if that's unknown and unknowns are left out.</summary>
    private static long? Since(long? received, long timestamp, UnknownReceipt unknown) =>
        received ?? (unknown == UnknownReceipt.AtEventTime ? timestamp : null);
}

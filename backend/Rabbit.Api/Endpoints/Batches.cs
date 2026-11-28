using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Models;

namespace Rabbit.Api.Endpoints;

/// <summary>Shared checks and lookups for the batch upload endpoints.</summary>
internal static class Batches {
    /// <summary>Items accepted per request.</summary>
    public const int MaxItems = 1000;

    /// <summary>Heart-rate samples accepted per request, across every record in it.</summary>
    public const int MaxSamples = 20000;

    /// <summary>A size problem as a 400 result, or null when the batch is fine.</summary>
    public static IResult? CheckSize<T>(List<T>? input) =>
        input is null || input.Count is < 1 or > MaxItems
            ? Results.BadRequest($"Batch size must be between 1 and {MaxItems}.")
            : null;

    /// <summary>
    /// A 400 result when the same key appears twice in one batch. The unique indexes would
    /// otherwise fail the whole save with a 500.
    /// </summary>
    public static IResult? CheckUnique<T, TKey>(List<T> input, Func<T, TKey> key) =>
        input.Select(key).Distinct().Count() != input.Count
            ? Results.BadRequest("The batch contains the same record more than once.")
            : null;

    public static bool HasIdentity(string? source, string? recordID) =>
        !string.IsNullOrWhiteSpace(source) && !string.IsNullOrWhiteSpace(recordID);

    /// <summary>
    /// Stored rows for the given (Source, RecordID) pairs, in one query instead of one per item.
    /// </summary>
    public static async Task<Dictionary<(string, string), T>> Existing<T>(
        IQueryable<T> set,
        IEnumerable<(string Source, string RecordID)> keys)
        where T : class, ISourcedRecord {
        List<(string Source, string RecordID)> wanted = keys.ToList();
        List<string> ids = wanted.Select(k => k.RecordID).Distinct().ToList();

        List<T> rows = await set
            .Where(x => ids.Contains(EF.Property<string>(x, nameof(ISourcedRecord.RecordID))))
            .ToListAsync();

        HashSet<(string, string)> wantedSet = wanted.ToHashSet();
        return rows
            .Where(x => wantedSet.Contains((x.Source, x.RecordID)))
            .ToDictionary(x => (x.Source, x.RecordID));
    }

    /// <summary>
    /// Inserts or updates sourced records: finds each by (Source, RecordID), creates it if
    /// missing, then copies the input's values with <paramref name="apply"/>.
    /// </summary>
    public static async Task Upsert<TInput, TEntity>(
        DbSet<TEntity> set,
        List<TInput> input,
        Func<TInput, (string Source, string RecordID)> key,
        Action<TInput, TEntity> apply)
        where TEntity : class, ISourcedRecord, new() {
        Dictionary<(string, string), TEntity> existing =
            await Existing(set, input.Select(key));

        foreach (TInput item in input) {
            (string source, string recordID) = key(item);

            if (!existing.TryGetValue((source, recordID), out TEntity? record)) {
                record = new TEntity {
                    Source = source,
                    RecordID = recordID
                };

                set.Add(record);
            }

            apply(item, record);
        }
    }
}

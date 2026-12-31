using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using Rabbit.Api.Services.History;

namespace Rabbit.Api.Endpoints;

/// <summary>
/// Entries from the app's Log Event sheet. The app sends every kind to /api/events as one
/// array; each entry is stored in its kind's table (InsulinDoses, Medications, Ketones, Moods,
/// Illnesses, Notes). Drinks and activity aren't events: the app writes them to Health Connect and
/// they arrive through /api/hydration and /api/exercise. Uploading an entry again (same ID) updates
/// it, so retries never duplicate, and an entry whose type changed moves to its new table. Each entry
/// keeps when it was received and every earlier version (<see cref="SaveEvents"/>).
/// </summary>
public static class EventEndpoints {
    private const int MaxText = 2000;
    private const int MaxName = 200;
    private const int MaxUnit = 32;

    public static void MapEventEndpoints(this WebApplication app) {
        app.MapPost("/api/events", (List<EventInput> input, RabbitDatabaseContext database) =>
            SaveEvents(database, input, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()));

        // The latest 100 entries of every kind together, in the shape the app uploads.
        app.MapGet("/api/events", async (RabbitDatabaseContext database) => {
            List<EventOutput> recent = [
                .. (await Latest(database.InsulinDoses)).Select(x => Output(x, "INSULIN", x.Units, x.Note)),
                .. (await Latest(database.Medications.Where(x => x.DeletedAtUnixMs == null))).Select(x =>
                    Output(x, "MEDICATION", x.Amount, x.Note) with { Medication = new MedicationInput(x.Name, x.Strength, x.Unit) }),
                .. (await Latest(database.Ketones)).Select(x => Output(x, "KETONES", x.MillimolesPerLiter, x.Note)),
                .. (await Latest(database.Moods)).Select(x => Output(x, "MOOD", null, x.Note) with { Mood = x.Mood }),
                .. (await Latest(database.Illnesses)).Select(x => Output(x, "ILLNESS", null, x.Note) with { Illness = x.Phase }),
                .. (await Latest(database.Notes)).Select(x => Output(x, "NOTE", null, x.Text))
            ];

            return Results.Ok(recent
                .OrderByDescending(x => x.Timestamp)
                .Take(Limit));
        });
    }

    /// <summary>Entries across every kind's table, for /api/status.</summary>
    public static async Task<int> CountAll(RabbitDatabaseContext database) =>
        await database.MealEntries.CountAsync(x => x.DeletedAtUnixMs == null) +
        await database.InsulinDoses.CountAsync() +
        await database.Medications.CountAsync(x => x.DeletedAtUnixMs == null) +
        await database.Ketones.CountAsync() +
        await database.Moods.CountAsync() +
        await database.Illnesses.CountAsync() +
        await database.Notes.CountAsync();

    private const int Limit = 100;

    /// <summary>
    /// Stores uploaded events, received at <paramref name="receivedAt"/> (server time). A new event is stamped with
    /// its receipt time; a change to a stored one keeps the version it replaces in RecordRevisions, including an
    /// event whose type changed (its old row is kept as a revision of the old kind, and the new row keeps the
    /// event's first receipt time). An identical re-upload changes nothing.
    /// </summary>
    public static async Task<IResult> SaveEvents(RabbitDatabaseContext database, List<EventInput> input, long receivedAt) {
        if (Batches.CheckSize(input) is { } size) return size;

        foreach (EventInput item in input) {
            if (Problem(item) is { } problem)
                return Results.BadRequest($"Invalid event '{item.ID}': {problem}.");
        }

        if (Batches.CheckUnique(input, x => x.ID) is { } duplicate)
            return duplicate;

        // When each event was first received, whichever table it's in now, so one that changes type keeps it.
        List<string> ids = input.Select(x => x.ID).ToList();
        Dictionary<string, long?> firstReceived = [];
        await FirstReceived(database.InsulinDoses, ids, firstReceived);
        await FirstReceived(database.Medications, ids, firstReceived);
        await FirstReceived(database.Ketones, ids, firstReceived);
        await FirstReceived(database.Moods, ids, firstReceived);
        await FirstReceived(database.Illnesses, ids, firstReceived);
        await FirstReceived(database.Notes, ids, firstReceived);

        Batch batch = new(database, input, firstReceived, receivedAt);
        await Save(batch, database.InsulinDoses, RecordKinds.Insulin, (x, r) => {
            r.Units = x.Amount!.Value;
            r.Note = Text(x.Note);
        });
        await Save(batch, database.Medications, RecordKinds.Medication, (x, r) => {
            r.Name = x.Medication!.Name.Trim();
            r.Strength = Text(x.Medication.Strength);
            r.Amount = x.Amount!.Value;
            r.Unit = x.Medication.Unit.Trim();
            r.Note = Text(x.Note);
            r.DeletedAtUnixMs = x.DeletedAt?.ToUnixTimeMilliseconds();
        });
        await Save(batch, database.Ketones, RecordKinds.Ketones, (x, r) => {
            r.MillimolesPerLiter = x.Amount!.Value;
            r.Note = Text(x.Note);
        });
        await Save(batch, database.Moods, RecordKinds.Mood, (x, r) => {
            r.Mood = x.Mood!;
            r.Note = Text(x.Note);
        });
        await Save(batch, database.Illnesses, RecordKinds.Illness, (x, r) => {
            r.Phase = x.Illness!;
            r.Note = Text(x.Note);
        });
        await Save(batch, database.Notes, RecordKinds.Note, (x, r) => {
            r.Text = Text(x.Note)!;
        });

        await database.SaveChangesAsync();
        return Results.Ok(new { Received = input.Count });
    }

    private sealed record Batch(
        RabbitDatabaseContext Database,
        List<EventInput> Input,
        Dictionary<string, long?> FirstReceived,
        long ReceivedAt);

    private static async Task FirstReceived<T>(DbSet<T> set, List<string> ids, Dictionary<string, long?> found)
        where T : class, ILoggedEntry {
        foreach (T row in await set.AsNoTracking()
                     .Where(x => ids.Contains(EF.Property<string>(x, nameof(ILoggedEntry.EventID))))
                     .ToListAsync())
            found[row.EventID] = row.ReceivedAtUnixMs;
    }

    /// <summary>Why an entry can't be stored, or null when it's fine.</summary>
    private static string? Problem(EventInput item) {
        if (string.IsNullOrWhiteSpace(item.ID)) return "missing ID";
        if (item.Note is { Length: > MaxText }) return "note is too long";

        return item.Type switch {
            // Meals are meal entries with nutrition snapshots now: /api/meal-entries (FoodEndpoints).
            "INSULIN" or "KETONES" =>
                item.Amount is { } amount && double.IsFinite(amount) && amount >= 0
                    ? null
                    : "needs a non-negative amount",
            "MEDICATION" =>
                item.Amount is not { } dose || !double.IsFinite(dose) || dose <= 0 ? "needs an amount above zero"
                : string.IsNullOrWhiteSpace(item.Medication?.Name) || item.Medication.Name.Length > MaxName ? "needs a medication name"
                : string.IsNullOrWhiteSpace(item.Medication.Unit) || item.Medication.Unit.Length > MaxUnit ? "needs a unit"
                : item.Medication.Strength is { Length: > MaxName } ? "strength is too long"
                : null,
            "MOOD" => string.IsNullOrWhiteSpace(item.Mood) || item.Mood.Length > 32
                ? "needs a mood"
                : null,
            "ILLNESS" => item.Illness is "STARTED" or "RESOLVED"
                ? null
                : "needs STARTED or RESOLVED",
            "NOTE" => string.IsNullOrWhiteSpace(item.Note) ? "needs text" : null,
            _ => "unknown type"
        };
    }

    private static string? Text(string? note) =>
        string.IsNullOrWhiteSpace(note) ? null : note.Trim();

    /// <summary>
    /// Upserts the batch's entries of <paramref name="type"/> into <paramref name="set"/>, and
    /// removes entries now uploaded with a different type, so each ID lives in one table.
    /// </summary>
    private static async Task Save<T>(
        Batch batch,
        DbSet<T> set,
        string type,
        Action<EventInput, T> apply)
        where T : class, ILoggedEntry, new() {
        List<string> ids = batch.Input.Select(x => x.ID).ToList();

        // By name: a generic interface member can't be translated reliably in a query.
        Dictionary<string, T> stored = await set
            .Where(x => ids.Contains(EF.Property<string>(x, nameof(ILoggedEntry.EventID))))
            .ToDictionaryAsync(x => x.EventID);

        foreach (EventInput item in batch.Input) {
            stored.TryGetValue(item.ID, out T? record);

            if (item.Type != type) {
                if (record is not null) {
                    RecordVersions.Removed(batch.Database, type, item.ID, record, batch.ReceivedAt);
                    set.Remove(record);
                }
                continue;
            }

            string? before = record is null ? null : RecordVersions.Document(record);
            if (record is null) {
                record = new T { EventID = item.ID };
                set.Add(record);
            }

            record.TimestampUnixMs = item.Timestamp.ToUnixTimeMilliseconds();
            apply(item, record);

            if (before is not null) {
                RecordVersions.Revised(batch.Database, type, item.ID, record, before, batch.ReceivedAt);
            } else if (batch.FirstReceived.TryGetValue(item.ID, out long? first)) {
                // Moved here from another kind's table: first received then, this version now.
                record.ReceivedAtUnixMs = first;
                record.VersionReceivedAtUnixMs = batch.ReceivedAt;
            } else {
                RecordVersions.Received(record, batch.ReceivedAt);
            }
        }
    }

    private static Task<List<T>> Latest<T>(IQueryable<T> set)
        where T : class, ILoggedEntry =>
        set.AsNoTracking()
            .OrderByDescending(x => EF.Property<long>(x, nameof(ILoggedEntry.TimestampUnixMs)))
            .Take(Limit)
            .ToListAsync();

    private static EventOutput Output(ILoggedEntry entry, string type, double? amount, string? note) =>
        new(entry.EventID,
            type,
            DateTimeOffset.FromUnixTimeMilliseconds(entry.TimestampUnixMs),
            amount,
            note,
            null,
            null);

    private record EventOutput(
        string ID,
        string Type,
        DateTimeOffset Timestamp,
        double? Amount,
        string? Note,
        string? Mood,
        string? Illness,
        MedicationInput? Medication = null);
}

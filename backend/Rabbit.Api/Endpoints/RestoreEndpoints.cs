using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;

namespace Rabbit.Api.Endpoints;

/// <summary>
/// Everything the app has uploaded, page by page, for restoring a phone: GET /api/restore/{kind}?after=&amp;limit=
/// with kind foods, saved-meals, meal-entries or events. Items come back in the same shape the app uploads them
/// (FoodInput, SavedMealInput, MealEntryInput, EventInput), deletions included, so a restore can apply them by the
/// same rule as an upload: the newer updatedAt wins.
/// <para>
/// Pages are in storage order (the row ID), and <c>next</c> is the cursor for the following page, or null on the
/// last one. A row changed while paging keeps its place, so it's read once, as it is when its page is read.
/// </para>
/// </summary>
public static class RestoreEndpoints {
    public const int DefaultLimit = 500;
    public const int MaxLimit = 1000;

    /// <summary>The event tables in paging order; an events cursor is "table:row", so new tables go at the end.</summary>
    private static readonly string[] EventTypes = ["INSULIN", "KETONES", "MOOD", "ILLNESS", "NOTE", "MEDICATION"];

    public record Page<T>(IReadOnlyList<T> Items, string? Next);

    public static void MapRestoreEndpoints(this WebApplication app) {
        app.MapGet("/api/restore/{kind}", async Task<IResult> (string kind, string? after, int? limit, RabbitDatabaseContext database) => {
            int size = limit ?? DefaultLimit;
            if (size is < 1 or > MaxLimit) return Results.BadRequest(new { Error = $"Limit must be between 1 and {MaxLimit}." });
            try {
                return kind switch {
                    "foods" => Results.Ok(await Foods(database, after, size)),
                    "saved-meals" => Results.Ok(await SavedMeals(database, after, size)),
                    "meal-entries" => Results.Ok(await MealEntries(database, after, size)),
                    "events" => Results.Ok(await Events(database, after, size)),
                    _ => Results.NotFound(new { Error = $"Nothing to restore called '{kind}'." }),
                };
            } catch (FormatException) {
                return Results.BadRequest(new { Error = "That isn't a cursor from a previous page." });
            }
        });
    }

    public static async Task<Page<FoodInput>> Foods(RabbitDatabaseContext database, string? after, int limit) {
        long from = RowCursor(after);
        List<Food> rows = await database.Foods.AsNoTracking()
            .Where(x => x.ID > from).OrderBy(x => x.ID).Take(limit + 1).ToListAsync();
        return Paged(rows, limit, x => x.ID.ToString(), x => new FoodInput(
            x.FoodID, x.Name, x.Brand, FoodEndpoints.Json(x.FactsJson), FoodEndpoints.Json(x.ServingsJson),
            new FoodSourceInput(x.SourceType, x.SourceProvider, x.SourceExternalID, x.SourceNote), x.Favourite,
            Time(x.CreatedAtUnixMs), Time(x.UpdatedAtUnixMs), Time(x.DeletedAtUnixMs)));
    }

    public static async Task<Page<SavedMealInput>> SavedMeals(RabbitDatabaseContext database, string? after, int limit) {
        long from = RowCursor(after);
        List<SavedMeal> rows = await database.SavedMeals.AsNoTracking()
            .Where(x => x.ID > from).OrderBy(x => x.ID).Take(limit + 1).ToListAsync();
        return Paged(rows, limit, x => x.ID.ToString(), x => new SavedMealInput(
            x.SavedMealID, x.Name, x.Notes, x.Favourite, x.YieldServings, FoodEndpoints.Json(x.ItemsJson),
            Time(x.LastUsedAtUnixMs), Time(x.CreatedAtUnixMs), Time(x.UpdatedAtUnixMs), Time(x.DeletedAtUnixMs)));
    }

    public static async Task<Page<MealEntryInput>> MealEntries(RabbitDatabaseContext database, string? after, int limit) {
        long from = RowCursor(after);
        List<MealEntry> rows = await database.MealEntries.AsNoTracking()
            .Where(x => x.ID > from).OrderBy(x => x.ID).Take(limit + 1).ToListAsync();
        return Paged(rows, limit, x => x.ID.ToString(), x => new MealEntryInput(
            x.MealEntryID, Time(x.TimestampUnixMs), x.Category, x.Name, x.Notes, x.Method,
            FoodEndpoints.Json(x.ItemsJson), FoodEndpoints.Json(x.TotalsJson), x.SavedMealID, x.Servings, x.Revision,
            Time(x.CreatedAtUnixMs), Time(x.UpdatedAtUnixMs), Time(x.DeletedAtUnixMs)));
    }

    /// <summary>Log Event entries of every type, one table after another. They aren't edited, so they have no updatedAt; only medication can be deleted.</summary>
    public static async Task<Page<EventInput>> Events(RabbitDatabaseContext database, string? after, int limit) {
        (int table, long from) = EventCursor(after);
        List<(int Table, long Row, EventInput Item)> found = [];
        for (int t = table; t < EventTypes.Length && found.Count <= limit; t++) {
            long start = t == table ? from : 0;
            int take = limit + 1 - found.Count;
            switch (t) {
                case 0:
                    foreach (InsulinLog x in await After(database.InsulinDoses, start, take))
                        found.Add((t, x.ID, Event(x, "INSULIN", x.Units, x.Note)));
                    break;
                case 1:
                    foreach (KetoneLog x in await After(database.Ketones, start, take))
                        found.Add((t, x.ID, Event(x, "KETONES", x.MillimolesPerLiter, x.Note)));
                    break;
                case 2:
                    foreach (MoodLog x in await After(database.Moods, start, take))
                        found.Add((t, x.ID, Event(x, "MOOD", null, x.Note) with { Mood = x.Mood }));
                    break;
                case 3:
                    foreach (IllnessLog x in await After(database.Illnesses, start, take))
                        found.Add((t, x.ID, Event(x, "ILLNESS", null, x.Note) with { Illness = x.Phase }));
                    break;
                case 4:
                    foreach (NoteLog x in await After(database.Notes, start, take))
                        found.Add((t, x.ID, Event(x, "NOTE", null, x.Text)));
                    break;
                default:
                    foreach (MedicationLog x in await After(database.Medications, start, take))
                        found.Add((t, x.ID, Event(x, "MEDICATION", x.Amount, x.Note) with {
                            Medication = new MedicationInput(x.Name, x.Strength, x.Unit), DeletedAt = Time(x.DeletedAtUnixMs),
                        }));
                    break;
            }
        }
        return Paged(found, limit, x => $"{x.Table}:{x.Row}", x => x.Item);
    }

    private static Page<TOut> Paged<TRow, TOut>(List<TRow> rows, int limit, Func<TRow, string> cursor, Func<TRow, TOut> item) =>
        rows.Count > limit
            ? new Page<TOut>(rows.Take(limit).Select(item).ToList(), cursor(rows[limit - 1]))
            : new Page<TOut>(rows.Select(item).ToList(), null);

    private static Task<List<T>> After<T>(DbSet<T> set, long row, int take) where T : class, ILoggedEntry =>
        set.AsNoTracking()
            .Where(x => EF.Property<long>(x, nameof(ILoggedEntry.ID)) > row)
            .OrderBy(x => EF.Property<long>(x, nameof(ILoggedEntry.ID)))
            .Take(take)
            .ToListAsync();

    private static EventInput Event(ILoggedEntry entry, string type, double? amount, string? note) =>
        new(entry.EventID, type, Time(entry.TimestampUnixMs), amount, note, null, null);

    /// <summary>A row cursor ("123"), 0 for the first page. Throws FormatException for anything else.</summary>
    private static long RowCursor(string? after) =>
        string.IsNullOrEmpty(after) ? 0
        : long.TryParse(after, System.Globalization.NumberStyles.None, null, out long row) ? row
        : throw new FormatException();

    /// <summary>An events cursor ("2:57"), (0, 0) for the first page. Throws FormatException for anything else.</summary>
    private static (int Table, long Row) EventCursor(string? after) {
        if (string.IsNullOrEmpty(after)) return (0, 0);
        string[] parts = after.Split(':');
        if (parts.Length == 2 && int.TryParse(parts[0], System.Globalization.NumberStyles.None, null, out int table) &&
            table < EventTypes.Length) return (table, RowCursor(parts[1]));
        throw new FormatException();
    }

    private static DateTimeOffset Time(long ms) => DateTimeOffset.FromUnixTimeMilliseconds(ms);
    private static DateTimeOffset? Time(long? ms) => ms is { } v ? DateTimeOffset.FromUnixTimeMilliseconds(v) : null;
}

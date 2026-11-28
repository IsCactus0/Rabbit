using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using Rabbit.Api.Services.History;
using Rabbit.Api.Services.Meals;

namespace Rabbit.Api.Endpoints;

/// <summary>
/// Foods, saved meals and meal entries from the app. Each POST takes 1–1,000 whole documents, upserts them by the
/// app's ID and returns { received }. A document older than the stored one (by updatedAt) is acknowledged but not
/// applied, so retries and out-of-order uploads never overwrite newer data. Deletions arrive as documents with
/// deletedAt set and are kept (soft-deleted). Meal entries also keep when each version arrived and every earlier
/// version (<see cref="SaveMealEntries"/>).
/// </summary>
public static class FoodEndpoints {
    private const int MaxText = 2000;
    private static readonly HashSet<string> Categories = ["meal", "breakfast", "lunch", "dinner", "snack"];
    private static readonly HashSet<string> Methods = ["quick", "foods", "saved"];
    private static readonly HashSet<string> SourceTypes = ["user", "packaging", "import"];

    public static void MapFoodEndpoints(this WebApplication app) {
        app.MapPost("/api/foods", async Task<IResult> (List<FoodInput> input, RabbitDatabaseContext database) => {
            if (Batches.CheckSize(input) is { } size) return size;
            foreach (FoodInput f in input) {
                if (string.IsNullOrWhiteSpace(f.Id) || string.IsNullOrWhiteSpace(f.Name) || f.Name.Length > MaxText ||
                    f.Facts.ValueKind != JsonValueKind.Object || f.Servings.ValueKind != JsonValueKind.Array ||
                    (f.Source?.Type is { } type && !SourceTypes.Contains(type)))
                    return Results.BadRequest($"Invalid food '{f.Id}'.");
            }
            if (Batches.CheckUnique(input, x => x.Id) is { } duplicate) return duplicate;

            List<string> ids = input.Select(x => x.Id).ToList();
            Dictionary<string, Food> stored = await database.Foods.Where(x => ids.Contains(x.FoodID)).ToDictionaryAsync(x => x.FoodID);
            foreach (FoodInput f in input) {
                long updated = f.UpdatedAt.ToUnixTimeMilliseconds();
                if (stored.TryGetValue(f.Id, out Food? row) && row.UpdatedAtUnixMs > updated) continue;
                if (row is null) database.Foods.Add(row = new Food { FoodID = f.Id });
                row.Name = f.Name.Trim();
                row.Brand = f.Brand;
                row.FactsJson = f.Facts.GetRawText();
                row.ServingsJson = f.Servings.GetRawText();
                row.SourceType = f.Source?.Type ?? "user";
                row.SourceProvider = f.Source?.Provider;
                row.SourceExternalID = f.Source?.ExternalId;
                row.SourceNote = f.Source?.Note;
                row.Favourite = f.Favourite;
                row.CreatedAtUnixMs = f.CreatedAt.ToUnixTimeMilliseconds();
                row.UpdatedAtUnixMs = updated;
                row.DeletedAtUnixMs = f.DeletedAt?.ToUnixTimeMilliseconds();
            }
            await database.SaveChangesAsync();
            return Results.Ok(new { Received = input.Count });
        });

        app.MapPost("/api/saved-meals", async Task<IResult> (List<SavedMealInput> input, RabbitDatabaseContext database) => {
            if (Batches.CheckSize(input) is { } size) return size;
            foreach (SavedMealInput m in input) {
                if (string.IsNullOrWhiteSpace(m.Id) || string.IsNullOrWhiteSpace(m.Name) || m.Name.Length > MaxText ||
                    m.Items.ValueKind != JsonValueKind.Array || !(m.YieldServings > 0) || !double.IsFinite(m.YieldServings))
                    return Results.BadRequest($"Invalid saved meal '{m.Id}'.");
            }
            if (Batches.CheckUnique(input, x => x.Id) is { } duplicate) return duplicate;

            List<string> ids = input.Select(x => x.Id).ToList();
            Dictionary<string, SavedMeal> stored = await database.SavedMeals.Where(x => ids.Contains(x.SavedMealID)).ToDictionaryAsync(x => x.SavedMealID);
            foreach (SavedMealInput m in input) {
                long updated = m.UpdatedAt.ToUnixTimeMilliseconds();
                if (stored.TryGetValue(m.Id, out SavedMeal? row) && row.UpdatedAtUnixMs > updated) continue;
                if (row is null) database.SavedMeals.Add(row = new SavedMeal { SavedMealID = m.Id });
                row.Name = m.Name.Trim();
                row.Notes = m.Notes;
                row.Favourite = m.Favourite;
                row.YieldServings = m.YieldServings;
                row.ItemsJson = m.Items.GetRawText();
                row.LastUsedAtUnixMs = m.LastUsedAt?.ToUnixTimeMilliseconds();
                row.CreatedAtUnixMs = m.CreatedAt.ToUnixTimeMilliseconds();
                row.UpdatedAtUnixMs = updated;
                row.DeletedAtUnixMs = m.DeletedAt?.ToUnixTimeMilliseconds();
            }
            await database.SaveChangesAsync();
            return Results.Ok(new { Received = input.Count });
        });

        app.MapPost("/api/meal-entries", (List<MealEntryInput> input, RabbitDatabaseContext database) =>
            SaveMealEntries(database, input, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()));

        // Reads, for analysis. Deleted records are left out; /api/restore (RestoreEndpoints) has everything, for the app.
        app.MapGet("/api/foods", async (RabbitDatabaseContext database) =>
            Results.Ok((await database.Foods.AsNoTracking().Where(x => x.DeletedAtUnixMs == null).OrderBy(x => x.Name).ToListAsync())
                .Select(x => new {
                    ID = x.FoodID, x.Name, x.Brand, Facts = Json(x.FactsJson), Servings = Json(x.ServingsJson),
                    Source = new { Type = x.SourceType, Provider = x.SourceProvider, ExternalId = x.SourceExternalID, Note = x.SourceNote },
                    x.Favourite, UpdatedAt = DateTimeOffset.FromUnixTimeMilliseconds(x.UpdatedAtUnixMs),
                })));

        app.MapGet("/api/saved-meals", async (RabbitDatabaseContext database) =>
            Results.Ok((await database.SavedMeals.AsNoTracking().Where(x => x.DeletedAtUnixMs == null).OrderBy(x => x.Name).ToListAsync())
                .Select(x => new {
                    ID = x.SavedMealID, x.Name, x.Notes, x.Favourite, x.YieldServings, Items = Json(x.ItemsJson),
                    UpdatedAt = DateTimeOffset.FromUnixTimeMilliseconds(x.UpdatedAtUnixMs),
                })));

        app.MapGet("/api/meal-entries", async Task<IResult> (RabbitDatabaseContext database, int? hours) => {
            int requested = hours ?? 24;
            if (requested is < 1 or > 744) return Results.BadRequest(new { Error = "Hours must be between 1 and 744." });
            long since = DateTimeOffset.UtcNow.AddHours(-requested).ToUnixTimeMilliseconds();
            List<MealEntry> rows = await database.MealEntries.AsNoTracking()
                .Where(x => x.DeletedAtUnixMs == null && x.TimestampUnixMs >= since)
                .OrderBy(x => x.TimestampUnixMs)
                .ToListAsync();
            return Results.Ok(rows.Select(x => new {
                ID = x.MealEntryID,
                Timestamp = DateTimeOffset.FromUnixTimeMilliseconds(x.TimestampUnixMs),
                x.Category, x.Name, x.Notes, x.Method,
                x.CarbohydrateGrams, x.ProteinGrams, x.FatGrams, x.CaffeineMilligrams, x.CarbohydrateBasis,
                Totals = Json(x.TotalsJson), Items = Json(x.ItemsJson),
                x.SavedMealID, x.Servings, x.Revision,
            }));
        });
    }

    /// <summary>
    /// Stores uploaded meal entries, received at <paramref name="receivedAt"/> (server time). A new entry is stamped
    /// with its receipt time; a change to a stored one keeps the version it replaces in RecordRevisions (so edits
    /// and deletions can be seen as of any moment), and an identical re-upload changes nothing.
    /// </summary>
    public static async Task<IResult> SaveMealEntries(RabbitDatabaseContext database, List<MealEntryInput> input,
        long receivedAt) {
        if (Batches.CheckSize(input) is { } size) return size;
        foreach (MealEntryInput e in input) {
            if (string.IsNullOrWhiteSpace(e.Id) || !Categories.Contains(e.Category) || !Methods.Contains(e.Method) ||
                e.Items.ValueKind != JsonValueKind.Array || e.Totals.ValueKind != JsonValueKind.Object ||
                (e.Name?.Length ?? 0) > MaxText || (e.Notes?.Length ?? 0) > MaxText ||
                (e.Servings is { } s && (!(s > 0) || !double.IsFinite(s))))
                return Results.BadRequest($"Invalid meal entry '{e.Id}'.");
        }
        if (Batches.CheckUnique(input, x => x.Id) is { } duplicate) return duplicate;

        List<string> ids = input.Select(x => x.Id).ToList();
        Dictionary<string, MealEntry> stored = await database.MealEntries.Where(x => ids.Contains(x.MealEntryID)).ToDictionaryAsync(x => x.MealEntryID);
        List<MealEntry> saved = [];
        foreach (MealEntryInput e in input) {
            long updated = e.UpdatedAt.ToUnixTimeMilliseconds();
            if (stored.TryGetValue(e.Id, out MealEntry? row) && row.UpdatedAtUnixMs > updated) continue;
            string? before = row is null ? null : RecordVersions.Document(row);
            if (row is null) database.MealEntries.Add(row = new MealEntry { MealEntryID = e.Id });
            row.TimestampUnixMs = e.Timestamp.ToUnixTimeMilliseconds();
            row.Category = e.Category;
            row.Name = e.Name;
            row.Notes = e.Notes;
            row.Method = e.Method;
            row.ItemsJson = e.Items.GetRawText();
            row.TotalsJson = e.Totals.GetRawText();
            row.CarbohydrateGrams = TotalValue(e.Totals, "carbohydrate");
            row.ProteinGrams = TotalValue(e.Totals, "protein");
            row.FatGrams = TotalValue(e.Totals, "fat");
            row.CaffeineMilligrams = TotalValue(e.Totals, "caffeine_mg");
            row.CarbohydrateBasis = e.Totals.TryGetProperty("carbBasis", out JsonElement basis) && basis.ValueKind == JsonValueKind.String
                ? basis.GetString() ?? "unspecified" : "unspecified";
            row.SavedMealID = e.SavedMealId;
            row.Servings = e.Servings;
            row.Revision = e.Revision;
            row.CreatedAtUnixMs = e.CreatedAt.ToUnixTimeMilliseconds();
            row.UpdatedAtUnixMs = updated;
            row.DeletedAtUnixMs = e.DeletedAt?.ToUnixTimeMilliseconds();
            if (before is null) RecordVersions.Received(row, receivedAt);
            else if (RecordVersions.Revised(database, RecordKinds.Meal, e.Id, row, before, receivedAt,
                         estimated: row.VersionReceivedAtEstimated))
                row.VersionReceivedAtEstimated = false;
            saved.Add(row);
        }
        // One row per food eaten, for finding foods across meals (Services/Meals/MealItems).
        await MealItems.ReplaceAsync(database, saved);
        await database.SaveChangesAsync();
        return Results.Ok(new { Received = input.Count });
    }

    /** A totals document's value for [code], or null when it's unknown or not a number. */
    private static double? TotalValue(JsonElement totals, string code) =>
        totals.TryGetProperty("values", out JsonElement values) && values.ValueKind == JsonValueKind.Object &&
        values.TryGetProperty(code, out JsonElement v) && v.ValueKind == JsonValueKind.Number && v.TryGetDouble(out double d) &&
        double.IsFinite(d)
            ? d : null;

    /** Stored JSON back as JSON (not a string) in responses. */
    internal static JsonElement Json(string text) {
        using JsonDocument document = JsonDocument.Parse(string.IsNullOrWhiteSpace(text) ? "null" : text);
        return document.RootElement.Clone();
    }
}

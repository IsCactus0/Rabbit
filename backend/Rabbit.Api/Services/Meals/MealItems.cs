using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;

namespace Rabbit.Api.Services.Meals;

/// <summary>
/// Keeps MealEntryItems in step with meal entries: each saved meal's rows are replaced with ones parsed from its
/// ItemsJson, and a deleted meal has none. The AddMealEntryItems migration fills the table the same way in SQL.
/// </summary>
public static class MealItems {
    /// <summary>The rows for one meal entry (none when it's deleted or its items aren't a JSON array).</summary>
    public static List<MealEntryItem> Parse(MealEntry entry) {
        List<MealEntryItem> rows = [];
        if (entry.DeletedAtUnixMs is not null || string.IsNullOrWhiteSpace(entry.ItemsJson)) return rows;
        JsonDocument document;
        try {
            document = JsonDocument.Parse(entry.ItemsJson);
        } catch (JsonException) {
            return rows;
        }
        using (document) {
            if (document.RootElement.ValueKind != JsonValueKind.Array) return rows;
            int position = 0;
            foreach (JsonElement item in document.RootElement.EnumerateArray()) {
                int at = position++;
                if (item.ValueKind != JsonValueKind.Object) continue;
                rows.Add(new MealEntryItem {
                    MealEntryID = entry.MealEntryID,
                    Position = at,
                    ItemID = Text(item, "id"),
                    FoodID = Text(item, "foodId"),
                    Name = Text(item, "name") ?? string.Empty,
                    Brand = Text(item, "brand"),
                    QuantityAmount = Number(item, "quantity", "amount"),
                    QuantityUnit = Text(item, "quantity", "unit"),
                    ServingLabel = Text(item, "quantity", "serving", "label"),
                    CarbohydrateGrams = Number(item, "nutrients", "carbohydrate"),
                    TimestampUnixMs = entry.TimestampUnixMs,
                    SavedMealID = entry.SavedMealID,
                });
            }
        }
        return rows;
    }

    /// <summary>Replaces the rows of <paramref name="entries"/> (tracked; saved by the caller's SaveChanges).</summary>
    public static async Task ReplaceAsync(RabbitDatabaseContext database, IReadOnlyCollection<MealEntry> entries,
        CancellationToken cancellationToken = default) {
        if (entries.Count == 0) return;
        List<string> ids = entries.Select(x => x.MealEntryID).ToList();
        database.MealEntryItems.RemoveRange(
            await database.MealEntryItems.Where(x => ids.Contains(x.MealEntryID)).ToListAsync(cancellationToken));
        foreach (MealEntry entry in entries) database.MealEntryItems.AddRange(Parse(entry));
    }

    private static JsonElement? At(JsonElement element, string[] path) {
        foreach (string name in path) {
            if (element.ValueKind != JsonValueKind.Object || !element.TryGetProperty(name, out element)) return null;
        }
        return element;
    }

    private static string? Text(JsonElement element, params string[] path) =>
        At(element, path) is { ValueKind: JsonValueKind.String } value ? value.GetString() : null;

    private static double? Number(JsonElement element, params string[] path) =>
        At(element, path) is { ValueKind: JsonValueKind.Number } value && value.TryGetDouble(out double d) &&
        double.IsFinite(d) ? d : null;
}

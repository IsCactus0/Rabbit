using System.Text.Json;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Rabbit.Api.Data;
using Rabbit.Api.Endpoints;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Meals;

namespace Rabbit.Api.Tests.Meals;

/// <summary>MealEntryItems: parsed from each meal's items, kept in step on upload, and filled by the migration.</summary>
public sealed class MealItemsTests : IDisposable {
    private static readonly DateTimeOffset Noon = new(2026, 10, 20, 4, 0, 0, TimeSpan.Zero);
    private readonly SqliteConnection connection = new("DataSource=:memory:");
    private readonly RabbitDatabaseContext database;

    public MealItemsTests() {
        connection.Open();
        database = new RabbitDatabaseContext(new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options);
    }

    public void Dispose() {
        database.Dispose();
        connection.Dispose();
    }

    private const string Coffee = """{"id":"i1","foodId":"coffee","name":"Iced Coffee","brand":"Brand","quantity":{"amount":1,"unit":"serving","serving":{"label":"1 drink","amount":500,"unit":"ml"}},"nutrients":{"carbohydrate":36.8}}""";
    private const string Pie = """{"id":"i2","foodId":"pie","name":"Pie","quantity":{"amount":175,"unit":"g"},"nutrients":{"carbohydrate":43.75}}""";
    // Odd shapes the parser must treat the same way as the migration's SQL.
    private const string Odd = """[{"id":7,"name":"Numbered","quantity":{"amount":"2","unit":"g"},"nutrients":{"carbohydrate":"5"}}, "not an object", {"foodId":"f","name":null,"nutrients":{}}]""";

    private static string Items(params string[] items) => "[" + string.Join(",", items) + "]";

    [Fact]
    public void ItemsAreParsedWithStringsAndNumbersOnlyWhereTheyAre() {
        List<MealEntryItem> rows = MealItems.Parse(new MealEntry {
            MealEntryID = "m", TimestampUnixMs = 5, SavedMealID = "s", ItemsJson = Items(Coffee, Pie) });

        Assert.Equal(2, rows.Count);
        MealEntryItem coffee = rows[0];
        Assert.Equal(("m", 0, "i1", "coffee", "Iced Coffee", "Brand"), (coffee.MealEntryID, coffee.Position, coffee.ItemID, coffee.FoodID, coffee.Name, coffee.Brand));
        Assert.Equal((1.0, "serving", "1 drink", 36.8, 5L, "s"), (coffee.QuantityAmount!.Value, coffee.QuantityUnit, coffee.ServingLabel, coffee.CarbohydrateGrams!.Value, coffee.TimestampUnixMs, coffee.SavedMealID));
        Assert.Equal((175.0, "g", null as string), (rows[1].QuantityAmount!.Value, rows[1].QuantityUnit, rows[1].ServingLabel));

        List<MealEntryItem> odd = MealItems.Parse(new MealEntry { MealEntryID = "o", ItemsJson = Odd });
        Assert.Equal([0, 2], odd.Select(x => x.Position));
        Assert.Equal((null as string, "Numbered", null as double?, "g", null as double?), (odd[0].ItemID, odd[0].Name, odd[0].QuantityAmount, odd[0].QuantityUnit, odd[0].CarbohydrateGrams));
        Assert.Equal(("f", ""), (odd[1].FoodID, odd[1].Name));
    }

    [Fact]
    public void DeletedQuickAndUnreadableMealsHaveNoItems() {
        Assert.Empty(MealItems.Parse(new MealEntry { MealEntryID = "d", ItemsJson = Items(Coffee), DeletedAtUnixMs = 1 }));
        Assert.Empty(MealItems.Parse(new MealEntry { MealEntryID = "q", ItemsJson = "[]" }));
        Assert.Empty(MealItems.Parse(new MealEntry { MealEntryID = "x", ItemsJson = "{not json" }));
        Assert.Empty(MealItems.Parse(new MealEntry { MealEntryID = "y", ItemsJson = """{"a":1}""" }));
    }

    private static MealEntryInput Meal(string id, string items, double updatedHours, double? deletedHours = null) => new(
        id, Noon, "lunch", "Lunch", null, "foods", JsonDocument.Parse(items).RootElement,
        JsonDocument.Parse("""{"v":1,"values":{}}""").RootElement, null, null, 1, Noon,
        Noon.AddHours(updatedHours), deletedHours is { } d ? Noon.AddHours(d) : null);

    private async Task Upload(MealEntryInput meal) {
        await FoodEndpoints.SaveMealEntries(database, [meal], Noon.ToUnixTimeMilliseconds());
        database.ChangeTracker.Clear();
    }

    private List<string?> Foods() => database.MealEntryItems.AsNoTracking().OrderBy(x => x.Position).Select(x => x.FoodID).ToList();

    [Fact]
    public async Task UploadsKeepTheRowsInStep() {
        database.Database.EnsureCreated();

        await Upload(Meal("m", Items(Coffee, Pie), 0));
        Assert.Equal(["coffee", "pie"], Foods());

        await Upload(Meal("m", Items(Pie), 1));
        Assert.Equal(["pie"], Foods());

        await Upload(Meal("m", Items(Pie), 0.5)); // older: ignored, rows unchanged
        Assert.Equal(["pie"], Foods());

        await Upload(Meal("m", Items(Pie), 2, deletedHours: 2));
        Assert.Empty(Foods());
    }

    [Fact]
    public async Task TheMigrationFillsTheSameRowsAsTheParser() {
        await database.GetService<IMigrator>().MigrateAsync("20261022213000_AddRecordReceiptHistory");
        (string ID, string Items, long? Deleted)[] meals = [
            ("a", Items(Coffee, Pie), null), ("b", Odd, null), ("c", "[]", null), ("d", Items(Coffee), 99), ("e", "{not json", null),
        ];
        string totals = "{}";
        foreach ((string id, string items, long? deleted) in meals)
            await database.Database.ExecuteSqlAsync($"""
                INSERT INTO MealEntries (MealEntryID, TimestampUnixMs, Category, Method, ItemsJson, TotalsJson, CarbohydrateBasis,
                    Revision, CreatedAtUnixMs, UpdatedAtUnixMs, DeletedAtUnixMs, SavedMealID, ReceivedAtEstimated, VersionReceivedAtEstimated)
                VALUES ({id}, 1000, 'lunch', 'foods', {items}, {totals}, 'unspecified', 1, 1000, 1000, {deleted}, 'recipe', 0, 0)
                """);

        await database.Database.MigrateAsync();

        static string Key(MealEntryItem x) => string.Join("|", x.MealEntryID, x.Position, x.ItemID, x.FoodID, x.Name, x.Brand,
            x.QuantityAmount, x.QuantityUnit, x.ServingLabel, x.CarbohydrateGrams, x.TimestampUnixMs, x.SavedMealID);
        List<string> migrated = database.MealEntryItems.AsNoTracking().AsEnumerable().Select(Key).Order(StringComparer.Ordinal).ToList();
        List<string> parsed = database.MealEntries.AsNoTracking().AsEnumerable().SelectMany(MealItems.Parse).Select(Key).Order(StringComparer.Ordinal).ToList();
        Assert.Equal(4, parsed.Count);
        Assert.Equal(parsed, migrated);
    }
}

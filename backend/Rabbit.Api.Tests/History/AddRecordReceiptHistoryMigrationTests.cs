using System.Text.Json;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Rabbit.Api.Data;
using Rabbit.Api.Endpoints;
using Rabbit.Api.Models;
using Rabbit.Api.Services.History;

namespace Rabbit.Api.Tests.History;

/// <summary>The AddRecordReceiptHistory migration's estimates for meals stored before receipt times were recorded.</summary>
public sealed class AddRecordReceiptHistoryMigrationTests : IDisposable {
    private static readonly DateTimeOffset Noon = new(2026, 10, 20, 4, 0, 0, TimeSpan.Zero);
    private readonly SqliteConnection connection = new("DataSource=:memory:");
    private readonly RabbitDatabaseContext database;

    public AddRecordReceiptHistoryMigrationTests() {
        connection.Open();
        database = new RabbitDatabaseContext(new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options);
    }

    public void Dispose() {
        database.Dispose();
        connection.Dispose();
    }

    private static long At(double hours) => Noon.AddHours(hours).ToUnixTimeMilliseconds();

    private Task AddMeal(string id, double eaten, double created, double updated, double? deleted = null, int revision = 1) {
        long? deletedAt = deleted is { } d ? At(d) : null;
        string totals = """{"v":1,"values":{"carbohydrate":30},"incomplete":[],"carbBasis":"available"}""";
        return database.Database.ExecuteSqlAsync($"""
            INSERT INTO MealEntries (MealEntryID, TimestampUnixMs, Category, Name, Method, ItemsJson, TotalsJson,
                CarbohydrateGrams, CarbohydrateBasis, Revision, CreatedAtUnixMs, UpdatedAtUnixMs, DeletedAtUnixMs)
            VALUES ({id}, {At(eaten)}, 'lunch', {"Meal " + id}, 'quick', '[]', {totals},
                30, 'available', {revision}, {At(created)}, {At(updated)}, {deletedAt})
            """);
    }

    private Task<List<MealEntry>> AsOf(double hours) =>
        RecordHistory.MealEntriesAsOfAsync(database, At(hours), At(-12), At(12));

    private async Task MigrateWithMeals() {
        await database.GetService<IMigrator>().MigrateAsync("20261022204000_LabelGlucoseStreams");
        await AddMeal("logged-on-time", eaten: 0, created: 0, updated: 0);
        await AddMeal("backdated", eaten: 0, created: 0.75, updated: 0.75);
        await AddMeal("deleted", eaten: 1, created: 1, updated: 1.25, deleted: 1.25, revision: 2);
        await database.Database.MigrateAsync();
    }

    [Fact]
    public async Task MealsAreReceivedWhenLoggedAndMarkedAsEstimates() {
        await MigrateWithMeals();

        Dictionary<string, MealEntry> rows = await database.MealEntries.AsNoTracking().ToDictionaryAsync(x => x.MealEntryID);
        Assert.All(rows.Values, x => Assert.True(x.ReceivedAtEstimated && x.VersionReceivedAtEstimated));
        Assert.Equal((At(0.75), At(0.75)), (rows["backdated"].ReceivedAtUnixMs, rows["backdated"].VersionReceivedAtUnixMs));
        Assert.Equal((At(1), At(1.25)), (rows["deleted"].ReceivedAtUnixMs, rows["deleted"].VersionReceivedAtUnixMs));

        RecordRevision revision = await database.RecordRevisions.AsNoTracking().SingleAsync();
        Assert.Equal(("deleted", At(1), At(1.25), true),
            (revision.RecordID, revision.ReceivedAtUnixMs, revision.SupersededAtUnixMs, revision.ReceivedAtEstimated));
        MealEntry before = JsonSerializer.Deserialize<MealEntry>(revision.DocumentJson)!;
        Assert.Null(before.DeletedAtUnixMs);
        Assert.Equal(30, before.CarbohydrateGrams);
        Assert.Equal("""{"v":1,"values":{"carbohydrate":30},"incomplete":[],"carbBasis":"available"}""", before.TotalsJson);
    }

    [Fact]
    public async Task EstimatedHistoryIsRebuiltAsOfAnyTime() {
        await MigrateWithMeals();

        Assert.Equal(["logged-on-time"], (await AsOf(0.5)).Select(x => x.MealEntryID));
        Assert.Equal(["backdated", "logged-on-time", "deleted"],
            (await AsOf(1.1)).Select(x => x.MealEntryID).OrderBy(x => x == "deleted").ThenBy(x => x));
        Assert.True((await AsOf(1.1)).Single(x => x.MealEntryID == "deleted").VersionReceivedAtEstimated);
        Assert.Equal(2, (await AsOf(2)).Count);
    }

    [Fact]
    public async Task TheNextEditReplacesTheVersionEstimateWithTheServersTime() {
        await MigrateWithMeals();

        MealEntryInput edit = new("backdated", Noon, "lunch", "Meal backdated", null, "quick",
            JsonDocument.Parse("[]").RootElement,
            JsonDocument.Parse("""{"v":1,"values":{"carbohydrate":45},"incomplete":[],"carbBasis":"available"}""").RootElement,
            null, null, 2, Noon.AddHours(0.75), Noon.AddHours(2), null);
        await FoodEndpoints.SaveMealEntries(database, [edit], At(2.1));
        database.ChangeTracker.Clear();

        MealEntry row = await database.MealEntries.AsNoTracking().SingleAsync(x => x.MealEntryID == "backdated");
        Assert.True(row.ReceivedAtEstimated);
        Assert.False(row.VersionReceivedAtEstimated);
        Assert.Equal(At(2.1), row.VersionReceivedAtUnixMs);
        RecordRevision kept = await database.RecordRevisions.AsNoTracking().SingleAsync(x => x.RecordID == "backdated");
        Assert.Equal((At(0.75), At(2.1), true), (kept.ReceivedAtUnixMs, kept.SupersededAtUnixMs, kept.ReceivedAtEstimated));
        Assert.Equal(30, (await AsOf(2)).Single(x => x.MealEntryID == "backdated").CarbohydrateGrams);
        Assert.Equal(45, (await AsOf(3)).Single(x => x.MealEntryID == "backdated").CarbohydrateGrams);
    }
}

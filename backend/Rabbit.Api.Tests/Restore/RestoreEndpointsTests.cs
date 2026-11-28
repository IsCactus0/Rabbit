using System.Text.Json;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Endpoints;
using Rabbit.Api.Models;

namespace Rabbit.Api.Tests.Restore;

/// <summary>The restore pages, against the real model in an in-memory SQLite database.</summary>
public sealed class RestoreEndpointsTests : IDisposable {
    private readonly SqliteConnection connection = new("DataSource=:memory:");
    private readonly RabbitDatabaseContext database;

    public RestoreEndpointsTests() {
        connection.Open();
        database = new RabbitDatabaseContext(new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options);
        database.Database.EnsureCreated();
    }

    public void Dispose() {
        database.Dispose();
        connection.Dispose();
    }

    private static readonly DateTimeOffset T = new(2026, 10, 18, 5, 0, 0, TimeSpan.Zero);

    private Food AddFood(string id, long? deletedAt = null) {
        Food food = new() {
            FoodID = id, Name = $"Food {id}", Brand = "Brand",
            FactsJson = """{"v":1,"perAmount":100,"perUnit":"g","carbBasis":"available","values":{"carbohydrate":5.4,"caffeine_mg":0}}""",
            ServingsJson = """[{"label":"1 cup","amount":257.5,"unit":"g"}]""",
            SourceType = "import", SourceProvider = "AUSNUT 2023", SourceExternalID = "F005634", Favourite = true,
            CreatedAtUnixMs = T.ToUnixTimeMilliseconds(), UpdatedAtUnixMs = T.AddMinutes(5).ToUnixTimeMilliseconds(),
            DeletedAtUnixMs = deletedAt,
        };
        database.Foods.Add(food);
        return food;
    }

    [Fact]
    public async Task Foods_come_back_as_uploaded_with_deletions() {
        AddFood("a");
        AddFood("b", deletedAt: T.AddHours(1).ToUnixTimeMilliseconds());
        await database.SaveChangesAsync();

        RestoreEndpoints.Page<FoodInput> page = await RestoreEndpoints.Foods(database, null, 10);

        Assert.Null(page.Next);
        Assert.Equal(new[] { "a", "b" }, page.Items.Select(x => x.Id));
        FoodInput a = page.Items[0];
        Assert.Equal("Food a", a.Name);
        Assert.Equal(5.4, a.Facts.GetProperty("values").GetProperty("carbohydrate").GetDouble());
        Assert.Equal(JsonValueKind.Array, a.Servings.ValueKind);
        Assert.Equal(new FoodSourceInput("import", "AUSNUT 2023", "F005634", null), a.Source);
        Assert.True(a.Favourite);
        Assert.Equal(T, a.CreatedAt);
        Assert.Equal(T.AddMinutes(5), a.UpdatedAt);
        Assert.Null(a.DeletedAt);
        Assert.Equal(T.AddHours(1), page.Items[1].DeletedAt);
    }

    [Fact]
    public async Task Pages_follow_on_until_the_last() {
        for (int i = 0; i < 7; i++) AddFood($"f{i}");
        await database.SaveChangesAsync();

        List<string> seen = [];
        string? after = null;
        int pages = 0;
        do {
            RestoreEndpoints.Page<FoodInput> page = await RestoreEndpoints.Foods(database, after, 3);
            seen.AddRange(page.Items.Select(x => x.Id));
            after = page.Next;
            pages++;
        } while (after is not null);

        Assert.Equal(3, pages);
        Assert.Equal(Enumerable.Range(0, 7).Select(i => $"f{i}"), seen);
    }

    [Fact]
    public async Task An_exact_page_has_no_next() {
        for (int i = 0; i < 3; i++) AddFood($"f{i}");
        await database.SaveChangesAsync();
        Assert.Null((await RestoreEndpoints.Foods(database, null, 3)).Next);
    }

    [Fact]
    public async Task Saved_meals_and_meal_entries_keep_their_documents() {
        database.SavedMeals.Add(new SavedMeal {
            SavedMealID = "s", Name = "Porridge", YieldServings = 2, ItemsJson = """[{"foodId":"a","quantity":{"amount":40,"unit":"g"}}]""",
            LastUsedAtUnixMs = T.ToUnixTimeMilliseconds(), CreatedAtUnixMs = 1, UpdatedAtUnixMs = 2,
        });
        database.MealEntries.Add(new MealEntry {
            MealEntryID = "m", TimestampUnixMs = T.ToUnixTimeMilliseconds(), Category = "breakfast", Method = "saved",
            ItemsJson = "[]", TotalsJson = """{"v":1,"values":{"carbohydrate":30},"incomplete":[],"carbBasis":"available"}""",
            SavedMealID = "s", Servings = 1, Revision = 3, CreatedAtUnixMs = 1, UpdatedAtUnixMs = 2, DeletedAtUnixMs = 4,
        });
        await database.SaveChangesAsync();

        SavedMealInput meal = (await RestoreEndpoints.SavedMeals(database, null, 10)).Items.Single();
        Assert.Equal(2.0, meal.YieldServings);
        Assert.Equal("a", meal.Items[0].GetProperty("foodId").GetString());
        Assert.Equal(T, meal.LastUsedAt);

        MealEntryInput entry = (await RestoreEndpoints.MealEntries(database, null, 10)).Items.Single();
        Assert.Equal("breakfast", entry.Category);
        Assert.Equal(T, entry.Timestamp);
        Assert.Equal(30.0, entry.Totals.GetProperty("values").GetProperty("carbohydrate").GetDouble());
        Assert.Equal(3, entry.Revision);
        Assert.Equal(DateTimeOffset.FromUnixTimeMilliseconds(4), entry.DeletedAt);
    }

    [Fact]
    public async Task Events_page_across_their_tables() {
        long t = T.ToUnixTimeMilliseconds();
        database.InsulinDoses.Add(new InsulinLog { EventID = "i1", TimestampUnixMs = t, Units = 4.5, Note = "bolus" });
        database.InsulinDoses.Add(new InsulinLog { EventID = "i2", TimestampUnixMs = t, Units = 2 });
        database.Moods.Add(new MoodLog { EventID = "m1", TimestampUnixMs = t, Mood = "HAPPY" });
        database.Illnesses.Add(new IllnessLog { EventID = "s1", TimestampUnixMs = t, Phase = "STARTED", Note = "cold" });
        database.Notes.Add(new NoteLog { EventID = "n1", TimestampUnixMs = t, Text = "new sensor" });
        await database.SaveChangesAsync();

        List<EventInput> seen = [];
        string? after = null;
        do {
            RestoreEndpoints.Page<EventInput> page = await RestoreEndpoints.Events(database, after, 2);
            Assert.True(page.Items.Count <= 2);
            seen.AddRange(page.Items);
            after = page.Next;
        } while (after is not null);

        Assert.Equal(new[] { "i1", "i2", "m1", "s1", "n1" }, seen.Select(x => x.ID));
        Assert.Equal(new EventInput("i1", "INSULIN", T, 4.5, "bolus", null, null), seen[0]);
        Assert.Equal("HAPPY", seen[2].Mood);
        Assert.Equal(("STARTED", "cold"), (seen[3].Illness, seen[3].Note));
        Assert.Equal(("NOTE", "new sensor"), (seen[4].Type, seen[4].Note));
    }

    [Fact]
    public async Task Nothing_stored_is_an_empty_last_page() {
        RestoreEndpoints.Page<EventInput> page = await RestoreEndpoints.Events(database, null, 10);
        Assert.Empty(page.Items);
        Assert.Null(page.Next);
    }

    [Theory]
    [InlineData("abc")]
    [InlineData("-1")]
    [InlineData("1:2")]
    public async Task A_bad_food_cursor_is_refused(string after) =>
        await Assert.ThrowsAsync<FormatException>(() => RestoreEndpoints.Foods(database, after, 10));

    [Theory]
    [InlineData("5")]
    [InlineData("9:1")]
    [InlineData("1:x")]
    public async Task A_bad_events_cursor_is_refused(string after) =>
        await Assert.ThrowsAsync<FormatException>(() => RestoreEndpoints.Events(database, after, 10));
}

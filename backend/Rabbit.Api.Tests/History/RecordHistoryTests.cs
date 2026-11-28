using System.Text.Json;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Endpoints;
using Rabbit.Api.Models;
using Rabbit.Api.Services.History;

namespace Rabbit.Api.Tests.History;

/// <summary>
/// Receipt times and revisions for meal entries and events, and rebuilding what Rabbit knew at a given moment:
/// late arrival, delayed phone sync, edits after the fact, soft deletion, type changes, retries and clock skew.
/// </summary>
public sealed class RecordHistoryTests : IDisposable {
    private static readonly DateTimeOffset Noon = new(2026, 10, 23, 4, 0, 0, TimeSpan.Zero); // 12:00 in Perth
    private static readonly long DayStart = Noon.AddHours(-12).ToUnixTimeMilliseconds();
    private static readonly long DayEnd = Noon.AddHours(12).ToUnixTimeMilliseconds();
    private readonly SqliteConnection connection = new("DataSource=:memory:");
    private readonly RabbitDatabaseContext database;

    public RecordHistoryTests() {
        connection.Open();
        database = new RabbitDatabaseContext(new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options);
        database.Database.EnsureCreated();
    }

    public void Dispose() {
        database.Dispose();
        connection.Dispose();
    }

    private static long At(double hours) => Noon.AddHours(hours).ToUnixTimeMilliseconds();

    private static MealEntryInput Meal(string id, double eatenAt, double carbs, double updatedAt = 0,
        double? deletedAt = null, int revision = 1, double clockSkewHours = 0) {
        DateTimeOffset phone(double h) => Noon.AddHours(h + clockSkewHours);
        return new MealEntryInput(
            id, phone(eatenAt), "lunch", "Sandwich", null, "quick",
            JsonDocument.Parse("[]").RootElement,
            JsonDocument.Parse($$"""{"v":1,"values":{"carbohydrate":{{carbs}}},"incomplete":[],"carbBasis":"available"}""").RootElement,
            null, null, revision, phone(eatenAt), phone(updatedAt), deletedAt is { } d ? phone(d) : null);
    }

    private async Task Upload(double receivedAt, params MealEntryInput[] meals) {
        await FoodEndpoints.SaveMealEntries(database, [.. meals], At(receivedAt));
        database.ChangeTracker.Clear();
    }

    private async Task Upload(double receivedAt, params EventInput[] events) {
        await EventEndpoints.SaveEvents(database, [.. events], At(receivedAt));
        database.ChangeTracker.Clear();
    }

    private Task<List<MealEntry>> MealsAsOf(double hours, UnknownReceipt unknown = UnknownReceipt.Exclude) =>
        RecordHistory.MealEntriesAsOfAsync(database, At(hours), DayStart, DayEnd, unknown);

    private static EventInput Insulin(string id, double at, double units) =>
        new(id, "INSULIN", Noon.AddHours(at), units, null, null, null);

    [Fact]
    public async Task AMealIsKnownOnlyFromWhenItArrived() {
        // Eaten at 12:00, but the phone only synced at 15:00.
        await Upload(3, Meal("a", eatenAt: 0, carbs: 40));

        MealEntry row = await database.MealEntries.AsNoTracking().SingleAsync();
        Assert.Equal(At(3), row.ReceivedAtUnixMs);
        Assert.Equal(At(3), row.VersionReceivedAtUnixMs);
        Assert.Empty(await MealsAsOf(1));
        Assert.Empty(await MealsAsOf(2.99));
        Assert.Equal(40, Assert.Single(await MealsAsOf(3)).CarbohydrateGrams);
    }

    [Fact]
    public async Task AnEditAfterTheFactShowsOnlyFromWhenItArrived() {
        await Upload(0.1, Meal("a", eatenAt: 0, carbs: 30, updatedAt: 0.05));
        await Upload(2, Meal("a", eatenAt: 0, carbs: 60, updatedAt: 1.9, revision: 2));

        Assert.Equal(30, Assert.Single(await MealsAsOf(1)).CarbohydrateGrams);
        Assert.Equal(60, Assert.Single(await MealsAsOf(2.5)).CarbohydrateGrams);

        MealEntry row = await database.MealEntries.AsNoTracking().SingleAsync();
        Assert.Equal(At(0.1), row.ReceivedAtUnixMs);
        Assert.Equal(At(2), row.VersionReceivedAtUnixMs);
        RecordRevision revision = await database.RecordRevisions.AsNoTracking().SingleAsync();
        Assert.Equal((RecordKinds.Meal, "a", At(0.1), At(2)),
            (revision.Kind, revision.RecordID, revision.ReceivedAtUnixMs, revision.SupersededAtUnixMs));
        Assert.Equal(30, JsonSerializer.Deserialize<MealEntry>(revision.DocumentJson)!.CarbohydrateGrams);
    }

    [Fact]
    public async Task ARetriedUploadChangesNothing() {
        await Upload(0.1, Meal("a", eatenAt: 0, carbs: 30));
        await Upload(0.5, Meal("a", eatenAt: 0, carbs: 30));

        Assert.Empty(database.RecordRevisions);
        MealEntry row = await database.MealEntries.AsNoTracking().SingleAsync();
        Assert.Equal(At(0.1), row.ReceivedAtUnixMs);
        Assert.Equal(At(0.1), row.VersionReceivedAtUnixMs);
    }

    [Fact]
    public async Task ADeletionHasNotHappenedBeforeItArrives() {
        await Upload(0.1, Meal("a", eatenAt: 0, carbs: 30));
        await Upload(4, Meal("a", eatenAt: 0, carbs: 30, updatedAt: 3.9, deletedAt: 3.9, revision: 2));

        Assert.Single(await MealsAsOf(3));
        Assert.Empty(await MealsAsOf(4));
    }

    [Fact]
    public async Task AMealMovedByAnEditMovesOnlyFromWhenTheEditArrived() {
        await Upload(0.1, Meal("a", eatenAt: 0, carbs: 30));
        // Corrected to the evening before; DayStart..DayEnd still covers both times, so look at a narrow window.
        await Upload(2, Meal("a", eatenAt: -6, carbs: 30, updatedAt: 1.9, revision: 2));

        long lunch0 = At(-1), lunch1 = At(1);
        Assert.Single(await RecordHistory.MealEntriesAsOfAsync(database, At(1), lunch0, lunch1));
        Assert.Empty(await RecordHistory.MealEntriesAsOfAsync(database, At(3), lunch0, lunch1));
        Assert.Single(await RecordHistory.MealEntriesAsOfAsync(database, At(3), At(-7), At(-5)));
    }

    [Fact]
    public async Task ReceiptTimesComeFromTheServerEvenWhenThePhoneClockIsWrong() {
        // The phone's clock is 3 hours fast: its meal time, createdAt and updatedAt all say 15:00.
        await Upload(0.1, Meal("a", eatenAt: 0, carbs: 30, clockSkewHours: 3));

        MealEntry row = await database.MealEntries.AsNoTracking().SingleAsync();
        Assert.Equal(At(0.1), row.ReceivedAtUnixMs);
        // Known from 12:06 by the server's clock; where it sits in time is the phone's (wrong) meal time.
        Assert.Equal(At(3), Assert.Single(await MealsAsOf(0.2)).TimestampUnixMs);
    }

    [Fact]
    public async Task AnOlderUploadArrivingLateIsIgnoredAndLeavesNoRevision() {
        await Upload(0.1, Meal("a", eatenAt: 0, carbs: 60, updatedAt: 0.05, revision: 2));
        await Upload(1, Meal("a", eatenAt: 0, carbs: 30, updatedAt: 0.01, revision: 1));

        Assert.Empty(database.RecordRevisions);
        Assert.Equal(60, Assert.Single(await MealsAsOf(2)).CarbohydrateGrams);
    }

    [Fact]
    public async Task RowsStoredBeforeReceiptTimesAreLeftOutUnlessAskedFor() {
        database.MealEntries.Add(new MealEntry {
            MealEntryID = "old", TimestampUnixMs = At(-2), CarbohydrateGrams = 20, TotalsJson = "{}", ItemsJson = "[]",
        });
        await database.SaveChangesAsync();
        database.ChangeTracker.Clear();

        Assert.Empty(await MealsAsOf(1));
        Assert.Single(await MealsAsOf(1, UnknownReceipt.AtEventTime));
        Assert.Empty(await MealsAsOf(-3, UnknownReceipt.AtEventTime));

        // Edited after receipt times began: the old version is known from its event time, the edit from its arrival.
        await Upload(2, Meal("old", eatenAt: -2, carbs: 25, updatedAt: 1.9, revision: 2));
        MealEntry row = await database.MealEntries.AsNoTracking().SingleAsync();
        Assert.Null(row.ReceivedAtUnixMs);
        Assert.Equal(At(2), row.VersionReceivedAtUnixMs);
        Assert.Equal(20, Assert.Single(await MealsAsOf(1, UnknownReceipt.AtEventTime)).CarbohydrateGrams);
        Assert.Equal(25, Assert.Single(await MealsAsOf(3, UnknownReceipt.AtEventTime)).CarbohydrateGrams);
        Assert.Equal(25, Assert.Single(await MealsAsOf(3)).CarbohydrateGrams);
    }

    [Fact]
    public async Task InsulinEditsAreKeptAndRebuilt() {
        await Upload(0.05, Insulin("i", at: 0, units: 4));
        await Upload(0.5, Insulin("i", at: 0, units: 6));

        Task<List<InsulinLog>> asOf(double h) =>
            RecordHistory.EventsAsOfAsync(database, database.InsulinDoses, RecordKinds.Insulin, At(h), DayStart, DayEnd);
        Assert.Empty(await asOf(0));
        Assert.Equal(4, Assert.Single(await asOf(0.25)).Units);
        Assert.Equal(6, Assert.Single(await asOf(1)).Units);
        Assert.Equal(At(0.05), (await database.InsulinDoses.AsNoTracking().SingleAsync()).ReceivedAtUnixMs);
    }

    [Fact]
    public async Task AnEventThatChangesTypeKeepsItsFirstReceiptAndOldVersion() {
        await Upload(0.05, Insulin("e", at: 0, units: 4));
        await Upload(1, new EventInput("e", "NOTE", Noon, null, "Logged insulin by mistake", null, null));

        Assert.Empty(database.InsulinDoses);
        NoteLog note = await database.Notes.AsNoTracking().SingleAsync();
        Assert.Equal(At(0.05), note.ReceivedAtUnixMs);
        Assert.Equal(At(1), note.VersionReceivedAtUnixMs);

        Task<List<InsulinLog>> insulin(double h) =>
            RecordHistory.EventsAsOfAsync(database, database.InsulinDoses, RecordKinds.Insulin, At(h), DayStart, DayEnd);
        Task<List<NoteLog>> notes(double h) =>
            RecordHistory.EventsAsOfAsync(database, database.Notes, RecordKinds.Note, At(h), DayStart, DayEnd);
        Assert.Equal(4, Assert.Single(await insulin(0.5)).Units);
        Assert.Empty(await notes(0.5));
        Assert.Empty(await insulin(2));
        Assert.Equal("Logged insulin by mistake", Assert.Single(await notes(2)).Text);
    }
}

using Microsoft.AspNetCore.Http;
using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Endpoints;
using Rabbit.Api.Models;

namespace Rabbit.Api.Tests.Medications;

/// <summary>Logged medication doses: storing, deleting, refusing bad ones and restoring them. All doses are invented.</summary>
public sealed class MedicationEventTests : IDisposable {
    private static readonly DateTimeOffset T = new(2026, 12, 31, 5, 0, 0, TimeSpan.Zero);
    private readonly SqliteConnection connection = new("DataSource=:memory:");
    private readonly RabbitDatabaseContext database;

    public MedicationEventTests() {
        connection.Open();
        database = new RabbitDatabaseContext(new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options);
        database.Database.EnsureCreated();
    }

    public void Dispose() {
        database.Dispose();
        connection.Dispose();
    }

    private static EventInput Dose(string id = "d", double? amount = 2, string name = "Example", string? strength = "200 mg",
        string unit = "tablet", DateTimeOffset? deletedAt = null) =>
        new(id, "MEDICATION", T, amount, null, null, null, new MedicationInput(name, strength, unit), deletedAt);

    private async Task<int> Save(long receivedAt, params EventInput[] events) {
        IResult result = await EventEndpoints.SaveEvents(database, [.. events], receivedAt);
        database.ChangeTracker.Clear();
        return ((IStatusCodeHttpResult)result).StatusCode!.Value;
    }

    [Fact]
    public async Task ADoseIsStoredOnceHoweverOftenItsSent() {
        Assert.Equal(200, await Save(1000, Dose()));
        Assert.Equal(200, await Save(2000, Dose()));

        MedicationLog row = database.Medications.Single();
        Assert.Equal(("Example", "200 mg", 2d, "tablet"), (row.Name, row.Strength, row.Amount, row.Unit));
        Assert.Equal((1000L, 1000L), (row.ReceivedAtUnixMs, row.VersionReceivedAtUnixMs));
        Assert.Empty(database.RecordRevisions);
    }

    [Fact]
    public async Task ADeletedDoseIsKeptMarkedWithItsHistory() {
        await Save(1000, Dose());
        await Save(2000, Dose(deletedAt: T.AddHours(1)));

        Assert.Equal(T.AddHours(1).ToUnixTimeMilliseconds(), database.Medications.Single().DeletedAtUnixMs);
        Assert.Equal(RecordKinds.Medication, database.RecordRevisions.Single().Kind);
        Assert.Equal(0, await EventEndpoints.CountAll(database));
    }

    [Fact]
    public async Task ADoseMissingWhatItNeedsIsRefusedAndNothingIsStored() {
        EventInput[] bad = [Dose(amount: null), Dose(amount: 0), Dose(name: " "), Dose(unit: ""), Dose() with { Medication = null }];
        foreach (EventInput item in bad) Assert.Equal(400, await Save(1000, Dose("ok"), item));
        Assert.Empty(database.Medications);
    }

    [Fact]
    public async Task DosesAreRestoredAsUploadedDeletionsIncluded() {
        EventInput kept = Dose("a", strength: null), deleted = Dose("b", deletedAt: T.AddHours(1));
        await Save(1000, kept, deleted, new EventInput("i", "INSULIN", T, 4, null, null, null));

        List<EventInput> seen = [];
        string? after = null;
        do {
            RestoreEndpoints.Page<EventInput> page = await RestoreEndpoints.Events(database, after, 1);
            seen.AddRange(page.Items);
            after = page.Next;
        } while (after is not null);
        Assert.Equal(["i", "a", "b"], seen.Select(x => x.ID));
        Assert.Equal(kept, seen[1]);
        Assert.Equal(deleted, seen[2]);
    }
}

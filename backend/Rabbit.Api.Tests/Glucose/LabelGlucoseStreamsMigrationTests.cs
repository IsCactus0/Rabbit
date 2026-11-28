using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Rabbit.Api.Data;

namespace Rabbit.Api.Tests.Glucose;

/// <summary>The LabelGlucoseStreams migration: its model matches the code, and existing rows are labelled.</summary>
public sealed class LabelGlucoseStreamsMigrationTests : IDisposable {
    private const long Minute = 60_000;
    private readonly SqliteConnection connection = new("DataSource=:memory:");
    private readonly RabbitDatabaseContext database;

    public LabelGlucoseStreamsMigrationTests() {
        connection.Open();
        database = new RabbitDatabaseContext(new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options);
    }

    public void Dispose() {
        database.Dispose();
        connection.Dispose();
    }

    [Fact]
    public void MigrationsMatchTheModel() =>
        Assert.False(database.Database.HasPendingModelChanges());

    [Fact]
    public async Task ExistingLibreLinkUpRowsAreLabelledByHowLateTheyArrived() {
        await database.GetService<IMigrator>().MigrateAsync("20261018143200_AddMealEntryCaffeine");

        long t = 1_792_000_000_000;
        (string Source, long Timestamp, long Received)[] rows = [
            ("LibreLinkUp", t, t + 30_000),                  // current reading, fetched at once
            ("LibreLinkUp", t + 5 * Minute, t + 9 * Minute),  // current reading, a few minutes late
            ("LibreLinkUp", t + 10 * Minute, t + 29 * Minute), // graph point, about 19 minutes late
            ("LibreLinkUp", t + 15 * Minute, t + 600 * Minute), // graph backlog on the first run
            ("LibreView", t + 20 * Minute, t + 9000 * Minute),  // other sources stay unlabelled
        ];
        foreach ((string source, long timestamp, long received) in rows)
            await database.Database.ExecuteSqlAsync(
                $"INSERT INTO GlucoseMeasurements (Source, TimestampUnixMs, GlucoseMgDl, ReceivedAtUnixMs) VALUES ({source}, {timestamp}, 100, {received})");

        await database.Database.MigrateAsync();

        List<string?> streams = await database.GlucoseMeasurements.AsNoTracking()
            .OrderBy(x => x.TimestampUnixMs).Select(x => x.Stream).ToListAsync();
        Assert.Equal(["realtime", "realtime", "historic", "historic", null], streams);
        Assert.All(database.GlucoseMeasurements.AsNoTracking(), x => Assert.Null(x.ValueUpdatedAtUnixMs));
    }
}

using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Integrations.LibreLinkUp;
using Rabbit.Api.Models;

namespace Rabbit.Api.Tests.Glucose;

/// <summary>Storing LibreLinkUp responses: stream labels, first arrival times and revisions.</summary>
public sealed class GlucoseCollectionStreamTests : IDisposable {
    private static readonly DateTimeOffset Start = DateTimeOffset.FromUnixTimeMilliseconds(1_792_000_000_000);
    private readonly SqliteConnection connection = new("DataSource=:memory:");
    private readonly RabbitDatabaseContext database;

    public GlucoseCollectionStreamTests() {
        connection.Open();
        database = new RabbitDatabaseContext(new DbContextOptionsBuilder<RabbitDatabaseContext>().UseSqlite(connection).Options);
        database.Database.EnsureCreated();
    }

    public void Dispose() {
        database.Dispose();
        connection.Dispose();
    }

    private static LibreGlucoseReading Current(int minute, double mgDl) =>
        new(Start.AddMinutes(minute), mgDl, LibreGlucoseReading.CurrentKind);

    private static LibreGlucoseReading Graph(int minute, double mgDl) =>
        new(Start.AddMinutes(minute), mgDl, LibreGlucoseReading.GraphKind);

    private async Task<GlucoseCollectionResult> Store(long receivedAt, LibreGlucoseReading latest, params LibreGlucoseReading[] history) {
        GlucoseCollectionResult result = await GlucoseCollectionService.StoreSnapshotAsync(
            database, new LibreGlucoseSnapshot(latest, history), receivedAt);
        database.ChangeTracker.Clear();
        return result;
    }

    private GlucoseMeasurement At(int minute) =>
        database.GlucoseMeasurements.AsNoTracking().Single(x => x.TimestampUnixMs == Start.AddMinutes(minute).ToUnixTimeMilliseconds());

    [Fact]
    public async Task CurrentReadingIsRealtimeAndGraphPointsAreHistoric() {
        await Store(1000, Current(20, 150), Graph(0, 100), Graph(15, 120));

        Assert.Equal(GlucoseStreams.Historic, At(0).Stream);
        Assert.Equal(GlucoseStreams.Historic, At(15).Stream);
        Assert.Equal(GlucoseStreams.Realtime, At(20).Stream);
        Assert.All(database.GlucoseMeasurements, x => Assert.Equal(1000, x.ReceivedAtUnixMs));
    }

    [Fact]
    public async Task CurrentReadingWinsAGraphPointAtTheSameTimeInOneResponse() {
        await Store(1000, Current(15, 130), Graph(15, 120));

        GlucoseMeasurement row = At(15);
        Assert.Equal(GlucoseStreams.Realtime, row.Stream);
        Assert.Equal(130, row.GlucoseMgDl);
    }

    [Fact]
    public async Task ChangedValueKeepsFirstArrivalAndEveryEarlierValue() {
        await Store(1000, Current(20, 150), Graph(0, 100));
        GlucoseCollectionResult second = await Store(2000, Current(25, 155), Graph(0, 110));
        await Store(3000, Current(30, 160), Graph(0, 120));

        Assert.Equal(1, second.Updated);
        GlucoseMeasurement row = At(0);
        Assert.Equal(120, row.GlucoseMgDl);
        Assert.Equal(1000, row.ReceivedAtUnixMs);
        Assert.Equal(3000, row.ValueUpdatedAtUnixMs);

        List<GlucoseMeasurementRevision> revisions = database.GlucoseMeasurementRevisions.AsNoTracking()
            .Where(x => x.GlucoseMeasurementID == row.ID).OrderBy(x => x.SupersededAtUnixMs).ToList();
        Assert.Collection(revisions,
            first => {
                Assert.Equal(100, first.GlucoseMgDl);
                Assert.Equal(1000, first.ReceivedAtUnixMs);
                Assert.Equal(2000, first.SupersededAtUnixMs);
            },
            next => {
                Assert.Equal(110, next.GlucoseMgDl);
                Assert.Equal(2000, next.ReceivedAtUnixMs);
                Assert.Equal(3000, next.SupersededAtUnixMs);
            });

        // Unchanged readings neither move arrival times nor add revisions.
        Assert.Null(At(20).ValueUpdatedAtUnixMs);
        Assert.Equal(1000, At(20).ReceivedAtUnixMs);
    }

    [Fact]
    public async Task ReadingFromTheOtherStreamAtTheSameTimeIsSkipped() {
        await Store(1000, Current(20, 150), Graph(15, 120));
        GlucoseCollectionResult result = await Store(2000, Current(15, 135));

        Assert.Equal(1, result.OtherStreamSkipped);
        Assert.Equal(0, result.Updated);
        GlucoseMeasurement row = At(15);
        Assert.Equal(GlucoseStreams.Historic, row.Stream);
        Assert.Equal(120, row.GlucoseMgDl);
        Assert.Null(row.ValueUpdatedAtUnixMs);
        Assert.Empty(database.GlucoseMeasurementRevisions);
    }

    [Fact]
    public async Task RowStoredBeforeStreamsTakesTheStreamOfItsNextReading() {
        database.GlucoseMeasurements.Add(new GlucoseMeasurement {
            Source = GlucoseCollectionService.SourceName,
            TimestampUnixMs = Start.ToUnixTimeMilliseconds(),
            GlucoseMgDl = 100,
            ReceivedAtUnixMs = 500,
        });
        await database.SaveChangesAsync();
        database.ChangeTracker.Clear();

        GlucoseCollectionResult result = await Store(1000, Current(20, 150), Graph(0, 100));

        Assert.Equal(1, result.Unchanged);
        Assert.Equal(GlucoseStreams.Historic, At(0).Stream);
        Assert.Equal(500, At(0).ReceivedAtUnixMs);
    }
}

using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using System.Diagnostics;

namespace Rabbit.Api.Integrations.LibreLinkUp;

public sealed record GlucoseCollectionResult(
    int Fetched,
    int Inserted,
    int Updated,
    int Unchanged,
    DateTimeOffset? LatestMeasurementAt,
    // Readings skipped because the other stream already has one at that time.
    int OtherStreamSkipped = 0);

public sealed class GlucoseCollectionService(
    LibreLinkUpClient client,
    RabbitDatabaseContext database,
    GlucoseCollectionGate gate,
    GlucoseCollectionDiagnostics diagnostics,
    ILogger<GlucoseCollectionService> logger) {
    public const string SourceName = "LibreLinkUp";

    private readonly LibreLinkUpClient _client = client;
    private readonly RabbitDatabaseContext _database = database;
    private readonly GlucoseCollectionGate _gate = gate;
    private readonly GlucoseCollectionDiagnostics _diagnostics = diagnostics;
    private readonly ILogger<GlucoseCollectionService> _logger = logger;

    public Task<GlucoseCollectionResult> CollectAsync(
        CancellationToken cancellationToken = default,
        GlucoseCollectionTrigger trigger = GlucoseCollectionTrigger.Manual) {

        return _gate.RunAsync(
            () => CollectTrackedAsync(cancellationToken, trigger),
            cancellationToken);
    }

    private async Task<GlucoseCollectionResult> CollectTrackedAsync(
        CancellationToken cancellationToken,
        GlucoseCollectionTrigger trigger) {

        DateTimeOffset startedAt = DateTimeOffset.UtcNow;
        Stopwatch stopwatch = Stopwatch.StartNew();

        GlucoseCollectionResult result;

        try {
            // Existing LibreLinkUp retrieval and SQLite persistence.
            result = await CollectCoreAsync(cancellationToken);
        } catch (OperationCanceledException)
              when (cancellationToken.IsCancellationRequested) {
            // Shutdown/request cancellation isn't a collection failure.
            throw;
        } catch (Exception exception) {
            stopwatch.Stop();

            await TryWriteDiagnosticsAsync(token =>
                _diagnostics.RecordFailureAsync(
                    startedAt,
                    stopwatch.Elapsed,
                    trigger,
                    exception,
                    token));

            throw;
        }

        stopwatch.Stop();

        await TryWriteDiagnosticsAsync(token =>
            _diagnostics.RecordSuccessAsync(
                startedAt,
                stopwatch.Elapsed,
                trigger,
                result,
                token));

        return result;
    }

    private async Task TryWriteDiagnosticsAsync(
        Func<CancellationToken, Task> operation) {

        using CancellationTokenSource timeout =
            new(TimeSpan.FromSeconds(10));

        try {
            await operation(timeout.Token);
        } catch (Exception exception) {
            _logger.LogWarning(
                "Unable to persist glucose collection diagnostics. " +
                "Error type: {ErrorType}.",
                exception.GetType().Name);
        }
    }
    private async Task<GlucoseCollectionResult> CollectCoreAsync(
        CancellationToken cancellationToken = default) {
        // Retrieve measurements from Abbott.
        LibreGlucoseSnapshot snapshot =
            await _client.FetchAsync(cancellationToken);

        GlucoseCollectionResult result = await StoreSnapshotAsync(
            _database, snapshot,
            DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            cancellationToken);

        if (result.OtherStreamSkipped > 0)
            _logger.LogInformation(
                "Skipped {Count} LibreLinkUp readings: the other stream " +
                "already has a reading at that time.",
                result.OtherStreamSkipped);

        return result;
    }

    /// <summary>
    /// Stores one LibreLinkUp response, labelling each reading with its stream: the connection's current reading
    /// is realtime and the graph's points are historic (see GlucoseStreams). A row keeps the stream it was first
    /// stored with, and a reading from the other stream at the same time is skipped rather than mixed in.
    /// ReceivedAtUnixMs is when a reading first arrived and never changes; when the source later changes a
    /// value, the old one is kept in GlucoseMeasurementRevisions, so what was known at any moment can be rebuilt.
    /// </summary>
    public static async Task<GlucoseCollectionResult> StoreSnapshotAsync(
        RabbitDatabaseContext database,
        LibreGlucoseSnapshot snapshot,
        long receivedAt,
        CancellationToken cancellationToken = default) {

        // Deduplicate by timestamp.
        // The current reading is processed last so it wins
        // when it overlaps with historical graph data.
        Dictionary<long, (double MgDl, string Stream)> readings = new();

        IEnumerable<LibreGlucoseReading> samples =
            snapshot.History.Append(snapshot.Latest);

        foreach (LibreGlucoseReading reading in samples) {
            if (!double.IsFinite(reading.MgDl) ||
                reading.MgDl <= 0)
                throw new InvalidOperationException(
                    "Invalid glucose measurement.");

            long timestamp =
                reading.MeasuredAt.ToUnixTimeMilliseconds();

            readings[timestamp] = (reading.MgDl, StreamOf(reading));
        }

        if (readings.Count == 0)
            return new GlucoseCollectionResult(
                0, 0, 0, 0, null);

        // Retrieve existing measurements within this range.
        long earliest = readings.Keys.Min();
        long latest = readings.Keys.Max();

        List<GlucoseMeasurement> existing =
            await database.GlucoseMeasurements
                .Where(x =>
                    x.Source == SourceName &&
                    x.TimestampUnixMs >= earliest &&
                    x.TimestampUnixMs <= latest)
                .ToListAsync(cancellationToken);

        Dictionary<long, GlucoseMeasurement> existingByTime =
            existing.ToDictionary(x => x.TimestampUnixMs);

        int inserted = 0;
        int updated = 0;
        int unchanged = 0;
        int otherStream = 0;

        foreach ((long timestamp, (double mgDl, string stream)) in readings) {
            if (existingByTime.TryGetValue(
                timestamp, out GlucoseMeasurement? record)) {
                // Only rows from before streams were recorded lack one.
                record.Stream ??= stream;

                if (record.Stream != stream) {
                    otherStream++;
                } else if (record.GlucoseMgDl != mgDl) {
                    // Keep the value being replaced and when it arrived.
                    database.GlucoseMeasurementRevisions.Add(
                        new GlucoseMeasurementRevision {
                            GlucoseMeasurementID = record.ID,
                            GlucoseMgDl = record.GlucoseMgDl,
                            ReceivedAtUnixMs =
                                record.ValueUpdatedAtUnixMs ??
                                record.ReceivedAtUnixMs,
                            SupersededAtUnixMs = receivedAt
                        });

                    record.GlucoseMgDl = mgDl;
                    record.ValueUpdatedAtUnixMs = receivedAt;
                    updated++;
                } else {
                    unchanged++;
                }
            } else {
                database.GlucoseMeasurements.Add(
                    new GlucoseMeasurement {
                        Source = SourceName,
                        Stream = stream,
                        TimestampUnixMs = timestamp,
                        GlucoseMgDl = mgDl,
                        ReceivedAtUnixMs = receivedAt
                    });

                inserted++;
            }
        }

        // Commit the complete batch.
        await database.SaveChangesAsync(cancellationToken);

        return new GlucoseCollectionResult(
            readings.Count,
            inserted,
            updated,
            unchanged,
            DateTimeOffset.FromUnixTimeMilliseconds(latest),
            otherStream);
    }

    private static string StreamOf(LibreGlucoseReading reading) =>
        reading.Kind == LibreGlucoseReading.CurrentKind
            ? GlucoseStreams.Realtime
            : GlucoseStreams.Historic;
}

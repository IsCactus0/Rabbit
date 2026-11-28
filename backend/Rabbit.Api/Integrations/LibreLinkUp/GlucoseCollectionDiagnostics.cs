using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;

namespace Rabbit.Api.Integrations.LibreLinkUp;

public enum GlucoseCollectionTrigger {
    Manual,
    Background
}

public sealed class GlucoseCollectionDiagnostics(
    IServiceScopeFactory scopeFactory) {
    private readonly IServiceScopeFactory _scopeFactory = scopeFactory;

    public Task RecordSuccessAsync(
        DateTimeOffset startedAt,
        TimeSpan duration,
        GlucoseCollectionTrigger trigger,
        GlucoseCollectionResult result,
        CancellationToken cancellationToken) {

        return UpdateAsync(status => {
            status.LastAttemptAtUnixMs =
                startedAt.ToUnixTimeMilliseconds();

            status.LastSuccessAtUnixMs =
                DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

            status.LastAttemptSucceeded = true;
            status.LastTrigger = trigger.ToString();
            status.LastDurationMs = (long)duration.TotalMilliseconds;

            status.ConsecutiveFailures = 0;
            status.LastHttpStatusCode = null;
            status.LastErrorType = null;

            status.LastFetched = result.Fetched;
            status.LastInserted = result.Inserted;
            status.LastUpdated = result.Updated;
            status.LastUnchanged = result.Unchanged;

            if (result.LatestMeasurementAt is DateTimeOffset latest) {
                long latestMs = latest.ToUnixTimeMilliseconds();

                status.LatestMeasurementAtUnixMs = Math.Max(
                    status.LatestMeasurementAtUnixMs ?? latestMs,
                    latestMs);
            }
        }, cancellationToken);
    }

    public Task RecordFailureAsync(
        DateTimeOffset startedAt,
        TimeSpan duration,
        GlucoseCollectionTrigger trigger,
        Exception exception,
        CancellationToken cancellationToken) {

        return UpdateAsync(status => {
            status.LastAttemptAtUnixMs =
                startedAt.ToUnixTimeMilliseconds();

            status.LastFailureAtUnixMs =
                DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();

            status.LastAttemptSucceeded = false;
            status.LastTrigger = trigger.ToString();
            status.LastDurationMs = (long)duration.TotalMilliseconds;

            if (status.ConsecutiveFailures < int.MaxValue)
                status.ConsecutiveFailures++;

            // Store error metadata, not the exception message.
            status.LastErrorType = exception.GetType().Name;

            status.LastHttpStatusCode =
                exception is HttpRequestException httpException &&
                httpException.StatusCode.HasValue
                    ? (int)httpException.StatusCode.Value
                    : null;
        }, cancellationToken);
    }

    private async Task UpdateAsync(
        Action<GlucoseCollectionStatus> update,
        CancellationToken cancellationToken) {
        await using AsyncServiceScope scope =
            _scopeFactory.CreateAsyncScope();

        RabbitDatabaseContext database =
            scope.ServiceProvider.GetRequiredService<RabbitDatabaseContext>();

        GlucoseCollectionStatus? status =
            await database.GlucoseCollectionStatuses
                .SingleOrDefaultAsync(
                    x => x.ID == 1,
                    cancellationToken);

        if (status is null) {
            status = new GlucoseCollectionStatus { ID = 1 };
            database.GlucoseCollectionStatuses.Add(status);
        }

        update(status);

        await database.SaveChangesAsync(cancellationToken);
    }
}

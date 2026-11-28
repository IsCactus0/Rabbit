namespace Rabbit.Api.Models;

public sealed class GlucoseCollectionStatus {
    // There is only one status record for now.
    public int ID { get; set; } = 1;

    public long? LastAttemptAtUnixMs { get; set; }
    public long? LastSuccessAtUnixMs { get; set; }
    public long? LastFailureAtUnixMs { get; set; }
    public long? LatestMeasurementAtUnixMs { get; set; }

    public bool? LastAttemptSucceeded { get; set; }
    public string? LastTrigger { get; set; }
    public long? LastDurationMs { get; set; }

    public int ConsecutiveFailures { get; set; }

    public int? LastHttpStatusCode { get; set; }
    public string? LastErrorType { get; set; }

    // Counts from the most recent successful collection.
    public int? LastFetched { get; set; }
    public int? LastInserted { get; set; }
    public int? LastUpdated { get; set; }
    public int? LastUnchanged { get; set; }
}

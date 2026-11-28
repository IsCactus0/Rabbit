namespace Rabbit.Api.Models;

public class GlucoseMeasurement {
    public long ID { get; set; }

    // Identifies the source of the measurement.
    public string Source { get; set; } = string.Empty;

    // Which of the source's streams it came from (GlucoseStreams). LibreLinkUp only; null for other sources.
    public string? Stream { get; set; }

    // Original glucose measurement timestamp (UTC).
    public long TimestampUnixMs { get; set; }

    // Glucose concentration in mg/dL.
    public double GlucoseMgDl { get; set; }

    // When Rabbit first retrieved this measurement. Never changes after it is stored.
    public long ReceivedAtUnixMs { get; set; }

    // When the current GlucoseMgDl arrived, if the source later changed the value (the earlier values are in
    // GlucoseMeasurementRevisions). Null when the value is the one first received.
    public long? ValueUpdatedAtUnixMs { get; set; }
    public string? Device { get; set; }
    public string? SerialNumber { get; set; }
    public string? OriginalTimestampLocal { get; set; }
    public string? OriginalUtcOffset { get; set; }
    public double? OriginalGlucoseMmolL { get; set; }
    public int? SourceRow { get; set; }
}

/// <summary>
/// LibreLinkUp's two streams, which disagree and are not interchangeable:
/// realtime is the connection's current reading (about every 5 minutes, fetched within a minute or so), as the
/// phone shows it; historic is the graph's processed 15-minute series (fetched about 19 minutes late), the same
/// values LibreView exports.
/// </summary>
public static class GlucoseStreams {
    public const string Realtime = "realtime";
    public const string Historic = "historic";
}

/// <summary>
/// A value a glucose measurement held before the source changed it: what it was, when it arrived and when it was
/// replaced. With the measurement's own times, this gives what Rabbit knew at any moment.
/// </summary>
public class GlucoseMeasurementRevision {
    public long ID { get; set; }
    public long GlucoseMeasurementID { get; set; }
    public double GlucoseMgDl { get; set; }
    public long ReceivedAtUnixMs { get; set; }
    public long SupersededAtUnixMs { get; set; }
}

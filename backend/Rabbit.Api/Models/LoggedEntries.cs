namespace Rabbit.Api.Models;

/// <summary>
/// An entry from the app's Log Event sheet. Each kind has its own table, so a kind can gain
/// columns later without moving its data. EventID is the app's own ID for the entry.
/// Drinks and activity logged in the app aren't here: the app writes them to Health Connect, so
/// they arrive with the rest as Hydration and ExerciseSessions (RecordingMethod 3, manual entry).
/// </summary>
public interface ILoggedEntry : IReceivedRecord {
    long ID { get; set; }
    string EventID { get; set; }
}

/// <summary>Insulin entered by hand (pump records will arrive separately).</summary>
public class InsulinLog : ILoggedEntry {
    public long ID { get; set; }
    public string EventID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }

    public double Units { get; set; }
    public string? Note { get; set; }
}

/// <summary>
/// A dose of a medication or supplement, as it was logged. Unlike the other kinds it can be deleted in the app: the
/// row stays, marked with when, so anything reading doses must leave those out. A dose that isn't logged may still
/// have been taken.
/// </summary>
public class MedicationLog : ILoggedEntry {
    public long ID { get; set; }
    public string EventID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }

    public string Name { get; set; } = string.Empty;

    /// <summary>The strength of one unit, as typed ("200 mg"). Null when it wasn't given.</summary>
    public string? Strength { get; set; }

    /// <summary>How many of <see cref="Unit"/> were taken.</summary>
    public double Amount { get; set; }

    /// <summary>One of the app's DoseUnit codes ("tablet", "ml", "puff"...).</summary>
    public string Unit { get; set; } = string.Empty;
    public string? Note { get; set; }
    public long? DeletedAtUnixMs { get; set; }
}

/// <summary>A blood ketone reading.</summary>
public class KetoneLog : ILoggedEntry {
    public long ID { get; set; }
    public string EventID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }

    public double MillimolesPerLiter { get; set; }
    public string? Note { get; set; }
}

/// <summary>A mood check-in: one of the app's Mood names (HAPPY ... ANGRY) and optional words.</summary>
public class MoodLog : ILoggedEntry {
    public long ID { get; set; }
    public string EventID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }

    public string Mood { get; set; } = string.Empty;
    public string? Note { get; set; }
}

/// <summary>The start ("STARTED") or end ("RESOLVED") of an illness period, with symptoms.</summary>
public class IllnessLog : ILoggedEntry {
    public long ID { get; set; }
    public string EventID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }

    public string Phase { get; set; } = string.Empty;
    public string? Note { get; set; }
}

/// <summary>A free-text timeline note.</summary>
public class NoteLog : ILoggedEntry {
    public long ID { get; set; }
    public string EventID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }

    public string Text { get; set; } = string.Empty;
}

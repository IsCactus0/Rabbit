namespace Rabbit.Api.Models;

/// <summary>
/// A record identified by the app that wrote it (Source, the Android package name) and that
/// app's record ID. The pair is unique per table, so uploading a record again updates it.
/// </summary>
public interface ISourcedRecord {
    string Source { get; set; }
    string RecordID { get; set; }
}

public class SleepSession : ISourcedRecord {
    public long ID { get; set; }

    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;

    public long StartUnixMs { get; set; }
    public long EndUnixMs { get; set; }
    public string? Title { get; set; }
    public string? Notes { get; set; }

    /// <summary>Every stage, in the source's order. Replaced as a whole on upload.</summary>
    public List<SleepStage> Stages { get; set; } = [];
}

public class SleepStage {
    public long ID { get; set; }
    public long SleepSessionID { get; set; }

    public int Ordinal { get; set; }
    public long StartUnixMs { get; set; }
    public long EndUnixMs { get; set; }

    /// <summary>Health Connect's SleepSessionRecord.STAGE_TYPE_* value.</summary>
    public int Stage { get; set; }
}

public class ExerciseSession : ISourcedRecord {
    public long ID { get; set; }

    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;

    public long StartUnixMs { get; set; }
    public long EndUnixMs { get; set; }

    /// <summary>Health Connect's ExerciseSessionRecord.EXERCISE_TYPE_* value.</summary>
    public int ExerciseType { get; set; }
    public string? Title { get; set; }
    public string? Notes { get; set; }

    /// <summary>
    /// Health Connect's Metadata.RECORDING_METHOD_* value: 0 unknown, 1 actively recorded, 2 automatically
    /// recorded, 3 manual entry (activity logged in Rabbit, or typed into another app).
    /// </summary>
    public int RecordingMethod { get; set; }
}

public class HydrationMeasurement : ISourcedRecord {
    public long ID { get; set; }

    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;

    public long StartUnixMs { get; set; }
    public long EndUnixMs { get; set; }
    public double VolumeMilliliters { get; set; }

    /// <summary>
    /// Health Connect's Metadata.RECORDING_METHOD_* value: 3 is a manual entry (a drink logged in Rabbit, or typed
    /// into another app); a smart bottle's drinks are automatically recorded (2).
    /// </summary>
    public int RecordingMethod { get; set; }
}

public class DistanceMeasurement : ISourcedRecord {
    public long ID { get; set; }

    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;

    public long StartUnixMs { get; set; }
    public long EndUnixMs { get; set; }
    public double Meters { get; set; }
}

public class CaloriesMeasurement : ISourcedRecord {
    public long ID { get; set; }

    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;

    public long StartUnixMs { get; set; }
    public long EndUnixMs { get; set; }
    public double Kilocalories { get; set; }
}

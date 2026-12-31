namespace Rabbit.Api.Models;

/// <summary>
/// A record read from the insulin pump's cloud account (Omnipod 5 through Glooko). Read-only copies: Rabbit never
/// controls the pump. RecordID is the source's own ID. Earlier versions are kept in <see cref="RecordRevision"/>.
/// These are separate from <see cref="InsulinLog"/>, which holds doses entered by hand.
/// </summary>
public interface IPumpRecord : IReceivedRecord {
    long ID { get; set; }
    string Source { get; set; }
    string RecordID { get; set; }

    /// <summary>The pump's own local time, as the source gave it.</summary>
    string? OriginalTimestampLocal { get; set; }

    /// <summary>The offset the source gave for that time. Some records say +00:00 whatever the pump's clock.</summary>
    string? OriginalUtcOffset { get; set; }

    /// <summary>When the record reached the source, from the version first received.</summary>
    long? SourceSyncedAtUnixMs { get; set; }

    /// <summary>When Rabbit learned that the source had deleted the record. Null while it's current.</summary>
    long? DeletedAtUnixMs { get; set; }

    /// <summary>The source's record, without its edit times.</summary>
    string DocumentJson { get; set; }
}

/// <summary>A bolus the pump delivered.</summary>
public class PumpBolus : IPumpRecord {
    public long ID { get; set; }
    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    public string? OriginalTimestampLocal { get; set; }
    public string? OriginalUtcOffset { get; set; }
    public long? SourceSyncedAtUnixMs { get; set; }
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }
    public long? DeletedAtUnixMs { get; set; }
    public string DocumentJson { get; set; } = "{}";

    /// <summary>Units delivered, which can be less than the units programmed.</summary>
    public double Units { get; set; }
    public double? ProgrammedUnits { get; set; }

    /// <summary>Carbohydrate entered on the pump. It may describe a meal that is also logged in Rabbit.</summary>
    public double? CarbohydrateGrams { get; set; }

    /// <summary>Insulin on board as the pump reported it at the time of this bolus.</summary>
    public double? InsulinOnBoardUnits { get; set; }
    public string? Type { get; set; }
}

/// <summary>
/// A basal segment with a known rate. For an Omnipod 5 that is manual mode only: Glooko's records don't include the
/// amounts delivered in automated mode (see <see cref="PumpInterval"/> and <see cref="PumpDailyTotal"/>).
/// </summary>
public class PumpBasal : IPumpRecord {
    public long ID { get; set; }
    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    public string? OriginalTimestampLocal { get; set; }
    public string? OriginalUtcOffset { get; set; }
    public long? SourceSyncedAtUnixMs { get; set; }
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }
    public long? DeletedAtUnixMs { get; set; }
    public string DocumentJson { get; set; } = "{}";

    /// <summary>One of <see cref="PumpBasalKinds"/>.</summary>
    public string Kind { get; set; } = string.Empty;

    /// <summary>Null when the source gave no rate. Unknown is never stored as zero.</summary>
    public double? UnitsPerHour { get; set; }
    public long? DurationSeconds { get; set; }
}

public static class PumpBasalKinds {
    public const string Scheduled = "scheduled";
    public const string Temporary = "temporary";
    public const string Suspended = "suspended";
}

/// <summary>A pump event (Pod change, sensor change) or alarm.</summary>
public class PumpEvent : IPumpRecord {
    public long ID { get; set; }
    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    public string? OriginalTimestampLocal { get; set; }
    public string? OriginalUtcOffset { get; set; }
    public long? SourceSyncedAtUnixMs { get; set; }
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }
    public long? DeletedAtUnixMs { get; set; }
    public string DocumentJson { get; set; } = "{}";

    /// <summary>One of <see cref="PumpEventKinds"/>.</summary>
    public string Kind { get; set; } = string.Empty;
    public string Type { get; set; } = string.Empty;
    public string? Severity { get; set; }
}

public static class PumpEventKinds {
    public const string Event = "event";
    public const string Alarm = "alarm";
}

/// <summary>
/// A period the pump spent in one state, read from the source's chart. It says what the pump was doing, never how
/// much insulin it gave. Kinds overlap: delivery can be paused while the pump is in automated mode.
/// </summary>
public class PumpInterval {
    public long ID { get; set; }
    public string Source { get; set; } = string.Empty;

    /// <summary>One of <see cref="PumpIntervalKinds"/>.</summary>
    public string Kind { get; set; } = string.Empty;
    public long StartUnixMs { get; set; }
    public long EndUnixMs { get; set; }
    public long ReceivedAtUnixMs { get; set; }
}

public static class PumpIntervalKinds {
    public const string AutomatedMode = "mode_automated";
    public const string ManualMode = "mode_manual";
    public const string LimitedMode = "mode_limited";
    public const string ActivityMode = "mode_activity";
    public const string AutomatedDelivery = "delivery_automated";
    public const string MaximumDelivery = "delivery_maximum";
    public const string PausedDelivery = "delivery_paused";
}

/// <summary>
/// One local day's insulin as the source calculated it, the only place automated basal appears in units. A row
/// without units means the source had none for that day.
/// </summary>
public class PumpDailyTotal {
    public long ID { get; set; }
    public string Source { get; set; } = string.Empty;

    /// <summary>The local day, as yyyy-MM-dd.</summary>
    public string LocalDate { get; set; } = string.Empty;
    public double? TotalUnits { get; set; }

    /// <summary>The source's total and its basal and bolus percentages, multiplied out.</summary>
    public double? BasalUnits { get; set; }
    public double? BolusUnits { get; set; }

    /// <summary>The source's whole answer for the day.</summary>
    public string DocumentJson { get; set; } = "{}";
    public long ReceivedAtUnixMs { get; set; }

    /// <summary>When the current figures arrived. Late uploads change a day's total.</summary>
    public long UpdatedAtUnixMs { get; set; }
}

/// <summary>How far one of the source's feeds has been read.</summary>
public class PumpFeedCursor {
    public string Feed { get; set; } = string.Empty;
    public string LastUpdatedAt { get; set; } = string.Empty;
    public string LastGuid { get; set; } = string.Empty;
}

/// <summary>The pump collector's last run. There is only one row.</summary>
public class PumpCollectionStatus {
    public int ID { get; set; } = 1;
    public long? LastAttemptAtUnixMs { get; set; }
    public long? LastSuccessAtUnixMs { get; set; }
    public long? LastFailureAtUnixMs { get; set; }
    public int ConsecutiveFailures { get; set; }
    public int? LastHttpStatusCode { get; set; }
    public string? LastErrorType { get; set; }
    public int? LastInserted { get; set; }
    public int? LastUpdated { get; set; }

    /// <summary>Comma-separated parts the source refused or answered in an unexpected form on the last run.</summary>
    public string? LastUnavailable { get; set; }
}

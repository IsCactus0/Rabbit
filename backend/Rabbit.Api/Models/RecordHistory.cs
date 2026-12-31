namespace Rabbit.Api.Models;

/// <summary>
/// A record the app uploads (a meal entry or a logged event), with when the server received it. Receipt times come
/// from the server's clock, never the phone's, so they say what Rabbit knew and when even if the phone's clock is
/// wrong or it synced late. Earlier versions of a record are kept in <see cref="RecordRevision"/>.
/// </summary>
public interface IReceivedRecord {
    /// <summary>When it happened, as the app recorded it.</summary>
    long TimestampUnixMs { get; set; }

    /// <summary>
    /// When Rabbit first received the record, in any version. Never changes once set. Null for rows stored before
    /// receipt times were recorded (the AddRecordReceiptHistory migration).
    /// </summary>
    long? ReceivedAtUnixMs { get; set; }

    /// <summary>When the current version arrived. Null when unknown: stored before receipt times were recorded and unchanged since.</summary>
    long? VersionReceivedAtUnixMs { get; set; }
}

/// <summary>
/// A version of a meal entry or logged event that a later upload replaced: an edit, a soft deletion, or an event
/// changing type (which moves it to another table). Together with the current row's receipt times, this gives the
/// record as Rabbit knew it at any moment (Services/History/RecordHistory).
/// </summary>
public class RecordRevision {
    public long ID { get; set; }

    /// <summary>The kind this version was stored as (<see cref="RecordKinds"/>).</summary>
    public string Kind { get; set; } = string.Empty;

    /// <summary>The app's ID for the record: MealEntryID or EventID.</summary>
    public string RecordID { get; set; } = string.Empty;

    /// <summary>The replaced version's row as JSON: its columns, without the database ID and receipt times.</summary>
    public string DocumentJson { get; set; } = "{}";

    /// <summary>When this version arrived. Null when unknown (it was stored before receipt times were recorded).</summary>
    public long? ReceivedAtUnixMs { get; set; }

    /// <summary>When the next version replaced it.</summary>
    public long SupersededAtUnixMs { get; set; }

    /// <summary>
    /// True when ReceivedAtUnixMs is an estimate from the phone's clock and SupersededAtUnixMs may be too: versions
    /// of meals stored before receipt times were recorded (see MealEntry.ReceivedAtEstimated), including each
    /// deleted meal's version from before its deletion, rebuilt by the migration.
    /// </summary>
    public bool ReceivedAtEstimated { get; set; }
}

/// <summary>The kinds of record kept in <see cref="RecordRevision"/>: the app's event types, plus meal entries.</summary>
public static class RecordKinds {
    public const string Meal = "MEAL";
    public const string Insulin = "INSULIN";
    public const string Medication = "MEDICATION";
    public const string Ketones = "KETONES";
    public const string Mood = "MOOD";
    public const string Illness = "ILLNESS";
    public const string Note = "NOTE";

    // The pump's own records (Models/PumpRecords.cs).
    public const string PumpBolus = "PUMP_BOLUS";
    public const string PumpBasal = "PUMP_BASAL";
    public const string PumpEvent = "PUMP_EVENT";
}

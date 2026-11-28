using System.Text.Json;
using System.Text.Json.Nodes;
using Rabbit.Api.Data;
using Rabbit.Api.Models;

namespace Rabbit.Api.Services.History;

/// <summary>
/// Keeps uploads' history as they're stored: a new record is stamped with when it arrived, and a change to an
/// existing one keeps the replaced version in RecordRevisions. An upload identical to what's stored (a retry)
/// changes nothing. Receipt times are the caller's server time, never the phone's.
/// </summary>
public static class RecordVersions {
    private static readonly string[] NotContent = [
        "ID", nameof(IReceivedRecord.ReceivedAtUnixMs), nameof(IReceivedRecord.VersionReceivedAtUnixMs),
        nameof(MealEntry.ReceivedAtEstimated), nameof(MealEntry.VersionReceivedAtEstimated),
    ];

    /// <summary>
    /// The row's content as JSON, without its database ID and receipt times: what a revision keeps, and what's
    /// compared to tell a real change from a retry. RecordHistory reads it back as the same type.
    /// </summary>
    public static string Document(IReceivedRecord row) {
        JsonObject json = JsonSerializer.SerializeToNode(row, row.GetType())!.AsObject();
        foreach (string name in NotContent) json.Remove(name);
        return json.ToJsonString();
    }

    /// <summary>A record stored for the first time: received now, in its first version.</summary>
    public static void Received(IReceivedRecord row, long receivedAt) {
        row.ReceivedAtUnixMs = receivedAt;
        row.VersionReceivedAtUnixMs = receivedAt;
    }

    /// <summary>
    /// After an upload has been applied to a stored row, given the row's <see cref="Document"/> from before: if the
    /// content changed, keeps the version it replaced and records when the new one arrived. Returns whether it did.
    /// <paramref name="estimated"/> says the replaced version's receipt time was an estimate.
    /// </summary>
    public static bool Revised(RabbitDatabaseContext database, string kind, string recordID, IReceivedRecord row,
        string before, long receivedAt, bool estimated = false) {
        if (Document(row) == before) return false;
        Keep(database, kind, recordID, before, row.VersionReceivedAtUnixMs, receivedAt, estimated);
        row.VersionReceivedAtUnixMs = receivedAt;
        return true;
    }

    /// <summary>A row about to be removed from its table (an event that changed type): keeps it as a revision.</summary>
    public static void Removed(RabbitDatabaseContext database, string kind, string recordID, IReceivedRecord row,
        long receivedAt) =>
        Keep(database, kind, recordID, Document(row), row.VersionReceivedAtUnixMs, receivedAt, estimated: false);

    private static void Keep(RabbitDatabaseContext database, string kind, string recordID, string document,
        long? receivedAt, long supersededAt, bool estimated) =>
        database.RecordRevisions.Add(new RecordRevision {
            Kind = kind,
            RecordID = recordID,
            DocumentJson = document,
            ReceivedAtUnixMs = receivedAt,
            SupersededAtUnixMs = supersededAt,
            ReceivedAtEstimated = estimated,
        });
}

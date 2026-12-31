using System.Globalization;
using System.Text.Json;

namespace Rabbit.Api.Integrations.Glooko;

/// <summary>Reads values and times from Glooko's records, whose feeds name the same things in different ways.</summary>
public static class GlookoJson {
    private static readonly string[] EditFields = ["updatedAt", "updated_at", "updatedBy", "updated_by"];

    /// <summary>The first of the named properties that holds text.</summary>
    public static string? Text(JsonElement record, params string[] names) {
        if (record.ValueKind == JsonValueKind.Object)
            foreach (string name in names)
                if (record.TryGetProperty(name, out JsonElement value) && value.ValueKind == JsonValueKind.String &&
                    !string.IsNullOrWhiteSpace(value.GetString()))
                    return value.GetString();
        return null;
    }

    /// <summary>The first of the named properties that holds a finite number, as a number or as text.</summary>
    public static double? Number(JsonElement record, params string[] names) {
        if (record.ValueKind != JsonValueKind.Object) return null;
        foreach (string name in names) {
            if (!record.TryGetProperty(name, out JsonElement value)) continue;
            double number;
            if (value.ValueKind == JsonValueKind.Number) number = value.GetDouble();
            else if (value.ValueKind != JsonValueKind.String || !double.TryParse(value.GetString(),
                         NumberStyles.Float, CultureInfo.InvariantCulture, out number)) continue;
            if (double.IsFinite(number)) return number;
        }
        return null;
    }

    public static bool Flag(JsonElement record, params string[] names) =>
        names.Any(name => record.TryGetProperty(name, out JsonElement value) && value.ValueKind == JsonValueKind.True);

    /// <summary>A time that really is UTC, such as when a record was synced.</summary>
    public static long? UtcTime(string? text) =>
        DateTimeOffset.TryParse(text, CultureInfo.InvariantCulture,
            DateTimeStyles.AssumeUniversal | DateTimeStyles.AdjustToUniversal, out DateTimeOffset time)
            ? time.ToUnixTimeMilliseconds() : null;

    /// <summary>The clock time in a timestamp, ignoring the Z that Glooko writes after the pump's local time.</summary>
    public static DateTime? LocalClock(string? text) =>
        UtcTime(text) is { } ms ? DateTime.SpecifyKind(DateTimeOffset.FromUnixTimeMilliseconds(ms).UtcDateTime, DateTimeKind.Unspecified) : null;

    /// <summary>
    /// The real time of a pump clock time. The record's own offset is used when it has one, except +00:00, which
    /// Glooko also writes when it doesn't know; then the configured time zone decides.
    /// </summary>
    public static long PumpTime(DateTime local, string? offset, TimeZoneInfo zone) {
        TimeSpan difference = Offset(offset) is { } known && known != TimeSpan.Zero ? known : zone.GetUtcOffset(local);
        return new DateTimeOffset(local, difference).ToUnixTimeMilliseconds();
    }

    /// <summary>
    /// The record as stored: without the fields that change whenever Glooko touches it. A record can name a field
    /// twice, which JsonObject refuses; the last value is kept, the one the readers above use.
    /// </summary>
    public static string Document(JsonElement record) {
        Dictionary<string, JsonElement> fields = [];
        foreach (JsonProperty field in record.EnumerateObject())
            if (!EditFields.Contains(field.Name)) fields[field.Name] = field.Value;
        return JsonSerializer.Serialize(fields);
    }

    private static TimeSpan? Offset(string? text) {
        if (string.IsNullOrEmpty(text) || text[0] is not ('+' or '-') ||
            !TimeSpan.TryParseExact(text[1..], [@"hh\:mm", "hhmm"], CultureInfo.InvariantCulture, out TimeSpan offset) ||
            offset > TimeSpan.FromHours(14)) return null;
        return text[0] == '-' ? -offset : offset;
    }
}

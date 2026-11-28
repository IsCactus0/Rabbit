namespace Rabbit.Api.Models;

public class HeartRateMeasurement {
    public long ID { get; set; }

    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;

    public int SampleIndex { get; set; }
    public long TimestampUnixMs { get; set; }
    public long BeatsPerMinute { get; set; }
}

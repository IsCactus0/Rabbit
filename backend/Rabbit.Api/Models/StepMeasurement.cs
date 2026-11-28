namespace Rabbit.Api.Models;

public class StepMeasurement : ISourcedRecord {
    public long ID { get; set; }

    public string Source { get; set; } = string.Empty;
    public string RecordID { get; set; } = string.Empty;

    public long StartUnixMs { get; set; }
    public long EndUnixMs { get; set; }
    public long Count { get; set; }
}

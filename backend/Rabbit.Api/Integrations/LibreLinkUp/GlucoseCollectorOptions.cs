namespace Rabbit.Api.Integrations.LibreLinkUp;

public sealed class GlucoseCollectorOptions {
    public bool Enabled { get; set; } = false;
    public int IntervalMinutes { get; set; } = 5;
}

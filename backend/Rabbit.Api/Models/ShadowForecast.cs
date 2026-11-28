namespace Rabbit.Api.Models;

public sealed class ShadowForecast
{
    public long ID { get; set; }
    public string ModelID { get; set; } = "";
    public string ModelVersion { get; set; } = "";
    public string FeatureVersion { get; set; } = "baseline-v1";
    public long OriginTimestampUnixMs { get; set; }
    public long GeneratedAtUnixMs { get; set; }
    public long TargetTimestampUnixMs { get; set; }
    public long InputMaxTimestampUnixMs { get; set; }
    public int HorizonMinutes { get; set; }
    public double PredictedGlucoseMmolL { get; set; }
    public string OriginSource { get; set; } = "LibreLinkUp";
}

public sealed class ShadowForecastEvaluation
{
    public long ForecastID { get; set; }
    public string Status { get; set; } = ""; // matched, missing, gap
    public long EvaluatedAtUnixMs { get; set; }
    public long? ActualTimestampUnixMs { get; set; }
    public double? ActualGlucoseMmolL { get; set; }
    public double? ErrorMmolL { get; set; }
}

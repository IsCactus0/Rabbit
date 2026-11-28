namespace Rabbit.Api.Services.Forecasting;

public readonly record struct ForecastGlucosePoint(long TimestampUnixMs, double MmolL);

public static class DampedTrendForecast
{
    public const double MgDlPerMmolL = 18.01559;
    private const double DecayMinutes = 20.0;
    private const long MinuteMs = 60_000;

    public static double Predict(
        IReadOnlyList<ForecastGlucosePoint> sortedReadings,
        int horizonMinutes)
    {
        if (sortedReadings.Count == 0)
            throw new ArgumentException("At least one reading is required.", nameof(sortedReadings));
        if (horizonMinutes <= 0)
            throw new ArgumentOutOfRangeException(nameof(horizonMinutes));

        ForecastGlucosePoint origin = sortedReadings[^1];
        long windowStart = origin.TimestampUnixMs - 30 * MinuteMs;
        List<ForecastGlucosePoint> window = sortedReadings
            .Where(item => item.TimestampUnixMs >= windowStart &&
                           item.TimestampUnixMs <= origin.TimestampUnixMs)
            .ToList();

        // Match backtest_glucose_history.py's fallback criteria exactly.
        if (window.Count < 3 ||
            window[^1].TimestampUnixMs - window[0].TimestampUnixMs < 10 * MinuteMs ||
            window.Zip(window.Skip(1), (a, b) => b.TimestampUnixMs - a.TimestampUnixMs)
                  .Any(step => step <= 0 || step > 20 * MinuteMs))
            return origin.MmolL;

        double startMs = window[0].TimestampUnixMs;
        double meanX = window.Average(item => (item.TimestampUnixMs - startMs) / MinuteMs);
        double meanY = window.Average(item => item.MmolL);
        double denominator = 0;
        double numerator = 0;
        foreach (ForecastGlucosePoint point in window)
        {
            double centredX = (point.TimestampUnixMs - startMs) / MinuteMs - meanX;
            denominator += centredX * centredX;
            numerator += centredX * (point.MmolL - meanY);
        }
        if (denominator <= 0)
            return origin.MmolL;

        double slope = numerator / denominator;
        double dampedMinutes = DecayMinutes *
            (1.0 - Math.Exp(-horizonMinutes / DecayMinutes));
        return Math.Max(0, origin.MmolL + slope * dampedMinutes);
    }
}

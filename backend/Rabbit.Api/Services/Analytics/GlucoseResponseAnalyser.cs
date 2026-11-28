using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Services.Analytics;

/// <summary>V7 baseline, trend, sampling flags and 5-minute grid. Descriptive only.</summary>
public static class GlucoseResponseAnalyser {
    public const double MgDlPerMmolL = 18.01559;
    private const double MaxGapMinutes = 15.0;

    public static GlucoseResponse Analyse(EatingSession session, IEnumerable<GlucoseSample> readings) {
        long anchor = session.StartUtc.ToUnixTimeMilliseconds();
        List<GlucoseSample> candidates = readings.Where(x =>
            x.TimestampUnixMs >= anchor - 30 * 60000L &&
            x.TimestampUnixMs <= anchor + 180 * 60000L &&
            x.GlucoseMgDl > 0 && double.IsFinite(x.GlucoseMgDl)).ToList();

        // V7 chooses the coherent source with most distinct timestamps (a provisional policy).
        string? source = candidates
            .GroupBy(x => x.Source ?? "<unspecified>", StringComparer.Ordinal)
            .Select(g => new { Source = g.Key, Count = g.Select(x => x.TimestampUnixMs).Distinct().Count() })
            .OrderByDescending(x => x.Count).ThenBy(x => x.Source, StringComparer.Ordinal)
            .Select(x => x.Source).FirstOrDefault();

        List<(double Minute, double Value)> window = candidates
            .Where(x => string.Equals(x.Source ?? "<unspecified>", source, StringComparison.Ordinal))
            .GroupBy(x => x.TimestampUnixMs)
            .Select(g => g.OrderByDescending(x => x.ReceivedAtUnixMs)
                .ThenByDescending(x => x.ID).First())
            .OrderBy(x => x.TimestampUnixMs)
            .Select(x => ((x.TimestampUnixMs - anchor) / 60000.0,
                x.GlucoseMgDl / MgDlPerMmolL))
            .ToList();
        List<(double Minute, double Value)> pre = window
            .Where(x => x.Minute >= -20 && x.Minute < 0).ToList();
        List<(double Minute, double Value)> post = window
            .Where(x => x.Minute >= 0 && x.Minute <= 180).ToList();
        double? baseline = pre.Count >= 2 ? Median(pre.Select(x => x.Value).ToArray()) : null;
        double? peak = baseline.HasValue && post.Count > 0
            ? post.Max(x => x.Value) - baseline.Value : null;
        // When the highest reading was (the first, if several share it). Not part of V7, which reports only its size.
        double? peakMinute = peak.HasValue
            ? post.First(x => x.Value - baseline!.Value == peak.Value).Minute : null;
        double? first = post.Count > 0 ? post[0].Minute : null;
        double? last = post.Count > 0 ? post[^1].Minute : null;
        double? maxGap = window.Count >= 2
            ? Enumerable.Range(1, window.Count - 1)
                .Max(i => window[i].Minute - window[i - 1].Minute) : null;
        List<string> flags = [];
        if (pre.Count < 2)
            flags.Add("insufficient_premeal_baseline");
        else if (pre[^1].Minute < -10)
            flags.Add("baseline_not_recent");
        if (post.Count < 6)
            flags.Add("few_postmeal_readings");
        if (!first.HasValue || first.Value > 10)
            flags.Add("missing_early_postmeal_coverage");
        if (!last.HasValue || last.Value < 150)
            flags.Add("short_postmeal_coverage");
        if (!maxGap.HasValue || maxGap.Value > MaxGapMinutes)
            flags.Add("sampling_gap_over_15min");

        double? trend = null;
        if (pre.Count >= 3 && pre[^1].Minute - pre[0].Minute >= 10) {
            double xbar = pre.Average(x => x.Minute);
            double ybar = pre.Average(x => x.Value);
            double denominator = pre.Sum(x => Math.Pow(x.Minute - xbar, 2));
            if (denominator > 0)
                trend = pre.Sum(x => (x.Minute - xbar) * (x.Value - ybar)) / denominator;
        }

        List<AlignedGlucosePoint> curve = [];
        for (int minute = 0; minute <= 180; minute += 5) {
            double? value = null;
            if (baseline.HasValue) {
                for (int i = 0; i < window.Count; i++) {
                    if (Math.Abs(window[i].Minute - minute) <= 1e-7) {
                        value = window[i].Value - baseline.Value;
                        break;
                    }
                    if (i == 0)
                        continue;
                    double gap = window[i].Minute - window[i - 1].Minute;
                    if (gap <= 0 || gap > MaxGapMinutes ||
                        minute < window[i - 1].Minute || minute > window[i].Minute)
                        continue;
                    double fraction = (minute - window[i - 1].Minute) / gap;
                    value = window[i - 1].Value + fraction * (window[i].Value - window[i - 1].Value)
                        - baseline.Value;
                    break;
                }
            }
            curve.Add(new AlignedGlucosePoint(minute, value));
        }
        return new GlucoseResponse(source, baseline, peak, peakMinute, trend, window.Count, pre.Count,
            post.Count, first, last, maxGap, flags.Count == 0, flags, curve);
    }

    public static double Median(double[] values) => Quantile(values, 0.5);
    public static double Quantile(double[] values, double percentile) {
        if (values.Length == 0)
            throw new ArgumentException("Quantile requires at least one value.", nameof(values));
        double[] sorted = values.Order().ToArray();
        double index = (sorted.Length - 1) * percentile;
        int left = (int)Math.Floor(index);
        int right = (int)Math.Ceiling(index);
        return sorted[left] + (sorted[right] - sorted[left]) * (index - left);
    }
}

using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Services.Analytics;

/// <summary>
/// How completely meals, carbohydrate and insulin were logged, day by day, judged against glucose: eating sessions
/// (grouped as for meal responses), sessions with unknown carbohydrate, insulin doses, CGM coverage, and glucose
/// rises with and without a meal logged around them. It answers whether logged meals are complete enough to use as
/// forecasting inputs. A rise with no meal logged may still have another cause (the dawn phenomenon, stress,
/// illness, missed insulin), so it's a prompt to look, not proof of a missed meal. Read-only and deterministic.
/// </summary>
public static class LoggingCoverage {
    private const long Minute = 60_000;
    private const long Slot = 15 * Minute;

    /// <summary>
    /// Coverage for each local day from <paramref name="firstDay"/> to the day containing <paramref name="nowMs"/>.
    /// <paramref name="meals"/> should reach back far enough to group sessions that start on the first day; glucose
    /// should be one series (time, mmol/L), oldest first, reaching back <see cref="CoverageOptions.RiseWithinMinutes"/>.
    /// </summary>
    public static CoverageReport Compute(
        IReadOnlyList<MealObservation> meals,
        IReadOnlyList<long> insulinTimes,
        IReadOnlyList<(long TimestampUnixMs, double MmolL)> glucose,
        TimeZoneInfo timeZone,
        DateOnly firstDay,
        long nowMs,
        CoverageOptions options,
        string glucoseSeries) {
        // The day containing the last moment before now (so exactly midnight doesn't add an empty day).
        DateOnly today = LocalDate(nowMs - 1, timeZone);
        List<EatingSession> sessions = [.. EatingSessionBuilder.Build(meals)];
        List<GlucoseRise> rises = FindRises(glucose, meals, options);

        List<CoverageDay> days = [];
        for (DateOnly day = firstDay; day <= today; day = day.AddDays(1)) {
            long start = DayStart(day, timeZone);
            long end = Math.Min(DayStart(day.AddDays(1), timeZone), nowMs);
            bool inDay(long t) => t >= start && t < end;

            List<EatingSession> daySessions = sessions.Where(x => inDay(x.StartUtc.ToUnixTimeMilliseconds())).ToList();
            List<(long TimestampUnixMs, double MmolL)> readings = glucose.Where(x => inDay(x.TimestampUnixMs)).ToList();
            List<GlucoseRise> dayRises = rises.Where(x => inDay(x.StartUtc.ToUnixTimeMilliseconds())).ToList();
            double coverage = GlucoseCoverage(readings, start, end);
            int unknownCarbs = daySessions.Count(x => x.UnknownCarbohydrateEntries > 0);

            days.Add(new CoverageDay(
                day,
                Math.Round((end - start) / 3_600_000.0, 2),
                meals.Count(x => inDay(x.TimestampUnixMs)),
                daySessions.Count,
                unknownCarbs,
                insulinTimes.Count(inDay),
                readings.Count,
                Math.Round(coverage, 3),
                Math.Round(LongestGap(readings, start, end) / (double)Minute, 1),
                dayRises,
                coverage >= options.CompleteGlucoseCoverage && daySessions.Count > 0 && unknownCarbs == 0 &&
                dayRises.All(x => x.MealLogged)));
        }

        double dayCount = days.Sum(x => x.HoursCovered) / 24.0;
        int sessionCount = days.Sum(x => x.Sessions);
        int riseCount = days.Sum(x => x.Rises.Count);
        double hours = days.Sum(x => x.HoursCovered);
        CoverageSummary summary = new(
            days.Count,
            Rate(sessionCount, dayCount),
            sessionCount == 0 ? null : Math.Round(1 - days.Sum(x => x.SessionsWithUnknownCarbohydrate) / (double)sessionCount, 3),
            Rate(days.Sum(x => x.InsulinDoses), dayCount),
            hours == 0 ? 0 : Math.Round(days.Sum(x => x.GlucoseCoverage * x.HoursCovered) / hours, 3),
            riseCount,
            riseCount == 0 ? null : Math.Round(days.Sum(x => x.Rises.Count(r => r.MealLogged)) / (double)riseCount, 3),
            days.Count(x => x.LoggingLooksComplete));

        return new CoverageReport(timeZone.Id, glucoseSeries, options, summary, days,
            "A rise with no meal logged may have another cause (dawn phenomenon, stress, illness, missed insulin). " +
            "A day looks complete when CGM coverage reaches the threshold, at least one eating session was logged, " +
            "every session's carbohydrate is known and every rise has a meal logged around it. Times are as recorded.");
    }

    /// <summary>
    /// Rises of at least <see cref="CoverageOptions.RiseMmolL"/> within <see cref="CoverageOptions.RiseWithinMinutes"/>,
    /// from the lowest reading before the climb to the highest before glucose falls back
    /// <see cref="CoverageOptions.PeakDropMmolL"/>. Never traced across a gap; the next rise starts after the peak.
    /// </summary>
    public static List<GlucoseRise> FindRises(IReadOnlyList<(long TimestampUnixMs, double MmolL)> glucose,
        IReadOnlyList<MealObservation> meals, CoverageOptions options) {
        long within = (long)(options.RiseWithinMinutes * Minute);
        long maxGap = (long)(options.MaxReadingGapMinutes * Minute);
        long lead = (long)(options.MealLeadMinutes * Minute);
        List<GlucoseRise> rises = [];
        int floor = 0;
        int i = 0;
        while (i < glucose.Count) {
            if (i > 0 && glucose[i].TimestampUnixMs - glucose[i - 1].TimestampUnixMs > maxGap) floor = i;

            // The lowest reading in the window before this one (the latest, on ties, so the rise starts nearest).
            int low = -1;
            for (int k = floor; k < i; k++) {
                if (glucose[i].TimestampUnixMs - glucose[k].TimestampUnixMs > within) continue;
                if (low < 0 || glucose[k].MmolL <= glucose[low].MmolL) low = k;
            }

            if (low >= 0 && glucose[i].MmolL - glucose[low].MmolL >= options.RiseMmolL) {
                int peak = i;
                int j = i;
                while (j + 1 < glucose.Count &&
                       glucose[j + 1].TimestampUnixMs - glucose[j].TimestampUnixMs <= maxGap &&
                       glucose[j + 1].MmolL > glucose[peak].MmolL - options.PeakDropMmolL) {
                    j++;
                    if (glucose[j].MmolL > glucose[peak].MmolL) peak = j;
                }

                long riseStart = glucose[low].TimestampUnixMs;
                long peakAt = glucose[peak].TimestampUnixMs;
                List<string> mealIDs = meals
                    .Where(x => x.TimestampUnixMs >= riseStart - lead && x.TimestampUnixMs <= peakAt)
                    .Select(x => x.MealID)
                    .ToList();
                rises.Add(new GlucoseRise(
                    DateTimeOffset.FromUnixTimeMilliseconds(riseStart), Math.Round(glucose[low].MmolL, 2),
                    DateTimeOffset.FromUnixTimeMilliseconds(glucose[peak].TimestampUnixMs), Math.Round(glucose[peak].MmolL, 2),
                    Math.Round(glucose[peak].MmolL - glucose[low].MmolL, 2), mealIDs));

                floor = peak;
                i = peak + 1;
                continue;
            }
            i++;
        }
        return rises;
    }

    /// <summary>The share of the 15-minute slots from start to end that have at least one reading.</summary>
    private static double GlucoseCoverage(List<(long TimestampUnixMs, double MmolL)> readings, long start, long end) {
        long slots = (end - start + Slot - 1) / Slot;
        if (slots <= 0) return 0;
        return readings.Select(x => (x.TimestampUnixMs - start) / Slot).Distinct().Count() / (double)slots;
    }

    /// <summary>The longest stretch without a reading, counting from the start and to the end of the span.</summary>
    private static long LongestGap(List<(long TimestampUnixMs, double MmolL)> readings, long start, long end) {
        long longest = 0;
        long previous = start;
        foreach ((long t, _) in readings) {
            longest = Math.Max(longest, t - previous);
            previous = t;
        }
        return Math.Max(longest, end - previous);
    }

    private static double Rate(int count, double days) => days <= 0 ? 0 : Math.Round(count / days, 2);

    public static DateOnly LocalDate(long unixMs, TimeZoneInfo timeZone) =>
        DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(DateTimeOffset.FromUnixTimeMilliseconds(unixMs), timeZone).DateTime);

    public static long DayStart(DateOnly day, TimeZoneInfo timeZone) {
        DateTime midnight = day.ToDateTime(TimeOnly.MinValue, DateTimeKind.Unspecified);
        return new DateTimeOffset(midnight, timeZone.GetUtcOffset(midnight)).ToUnixTimeMilliseconds();
    }
}

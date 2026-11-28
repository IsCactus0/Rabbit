namespace Rabbit.Api.Services.Analytics.Models;

/// <summary>Thresholds for <see cref="LoggingCoverage"/>; every one is reported back with the results.</summary>
public sealed record CoverageOptions {
    /// <summary>A rise is glucose climbing at least this much (mmol/L) from a low point...</summary>
    public double RiseMmolL { get; init; } = 3.0;

    /// <summary>...within this many minutes of it.</summary>
    public double RiseWithinMinutes { get; init; } = 120;

    /// <summary>A rise ends once glucose falls this far (mmol/L) below its highest reading.</summary>
    public double PeakDropMmolL { get; init; } = 1.0;

    /// <summary>A meal is logged around a rise when it was eaten from this long before the rise began until its
    /// peak (a long climb can begin before the meal that drives most of it).</summary>
    public double MealLeadMinutes { get; init; } = 60;

    /// <summary>Readings further apart than this are a gap: rises aren't traced across one.</summary>
    public double MaxReadingGapMinutes { get; init; } = 30;

    /// <summary>The share of a day's 15-minute slots with a reading needed for the day to count as complete.</summary>
    public double CompleteGlucoseCoverage { get; init; } = 0.8;
}

/// <summary>Glucose climbing <see cref="RiseMmolL"/> from <see cref="StartUtc"/> to <see cref="PeakUtc"/>, with the
/// meals that could explain it (none means no meal was logged, not that none was eaten).</summary>
public sealed record GlucoseRise(DateTimeOffset StartUtc, double StartMmolL, DateTimeOffset PeakUtc, double PeakMmolL,
    double RiseMmolL, IReadOnlyList<string> MealIDs) {
    public bool MealLogged => MealIDs.Count > 0;
}

/// <summary>One local day's logging and CGM coverage. Today's figures cover the day so far.</summary>
public sealed record CoverageDay(
    DateOnly Date,
    double HoursCovered,
    int MealEntries,
    int Sessions,
    int SessionsWithUnknownCarbohydrate,
    int InsulinDoses,
    int GlucoseReadings,
    double GlucoseCoverage,
    double LongestGlucoseGapMinutes,
    IReadOnlyList<GlucoseRise> Rises,
    bool LoggingLooksComplete) {
    public int RisesWithoutMeal => Rises.Count(x => !x.MealLogged);
}

/// <summary>The range's totals. Rates are per day of the range (today counting as the part elapsed).</summary>
public sealed record CoverageSummary(
    int Days,
    double MealSessionsPerDay,
    double? KnownCarbohydrateShare,
    double InsulinDosesPerDay,
    double GlucoseCoverage,
    int Rises,
    double? RisesWithMealShare,
    int CompleteDays);

public sealed record CoverageReport(
    string TimeZone,
    string GlucoseSeries,
    CoverageOptions Options,
    CoverageSummary Summary,
    IReadOnlyList<CoverageDay> Days,
    string Notes);

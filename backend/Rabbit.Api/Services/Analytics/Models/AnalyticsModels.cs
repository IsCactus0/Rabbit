namespace Rabbit.Api.Services.Analytics.Models;

public sealed record MealObservation(string MealID, long TimestampUnixMs, string Name,
    string? SavedMealID, double? CarbohydrateGrams);
public sealed record SessionEntry(string MealID, string Name, DateTimeOffset TimestampUtc,
    double MinutesSinceSessionStart, string? SavedMealID, double? CarbohydrateGrams);
public sealed record EatingSession(string SessionID, DateTimeOffset StartUtc, DateTimeOffset EndUtc,
    IReadOnlyList<SessionEntry> Entries, double KnownCarbohydrateGrams,
    double? CarbohydrateGrams, int UnknownCarbohydrateEntries) {
    public bool Inferred => true;
    public double DurationMinutes => (EndUtc - StartUtc).TotalMinutes;
    public IReadOnlyList<string> MemberIDs => Entries.Select(x => x.MealID).ToArray();
    public string Name => string.Join(" + ", Entries.Select(x => x.Name));
}
public sealed record GlucoseSample(long ID, long TimestampUnixMs, double GlucoseMgDl,
    string Source, long ReceivedAtUnixMs);
public sealed record InsulinEvent(string EventID, long TimestampUnixMs, double Units);
public sealed record ExerciseEvent(string Source, string RecordID, long StartUnixMs,
    long EndUnixMs, int ExerciseType);
public sealed record AlignedGlucosePoint(int Minute, double? ChangeMmolL);
public sealed record GlucoseResponse(
    string? GlucoseSource, double? BaselineMmolL, double? PeakChangeMmolL, double? PeakMinute,
    double? PreSessionTrendMmolLPerMin, int ReadingsInWindow, int BaselineReadings,
    int PostSessionReadings, double? FirstPostSessionMinute, double? LastPostSessionMinute,
    double? MaxSampleGapMinutes, bool MeasurementComplete,
    IReadOnlyList<string> MeasurementFlags, IReadOnlyList<AlignedGlucosePoint> AlignedChange);
public sealed record RelativeInsulinEvent(string EventID, double MinutesRelativeToSession, double Units);
public sealed record RelativeExerciseEvent(string Source, string RecordID, int ExerciseTypeCode,
    double StartMinutesRelativeToSession, double EndMinutesRelativeToSession);
public sealed record SessionContext(
    IReadOnlyList<EatingSession> PreviousSessions, IReadOnlyList<EatingSession> FollowingSessions,
    IReadOnlyList<RelativeInsulinEvent> RecordedInsulinPrevious6h,
    IReadOnlyList<RelativeInsulinEvent> RecordedInsulinNext3h,
    IReadOnlyList<RelativeExerciseEvent> RecordedExercisePrevious3h,
    IReadOnlyList<RelativeExerciseEvent> RecordedExerciseNext3h,
    IReadOnlyList<string> ContextFlags) {
    public bool HasRecordedFollowingZeroCarbohydrateSession =>
        FollowingSessions.Any(x => x.CarbohydrateGrams == 0);
}
public sealed record SessionEpisode(EatingSession Session, GlucoseResponse Response,
    SessionContext Context, bool SelectedForCurrentFilters, IReadOnlyList<string> ExclusionReasons);
public sealed record AggregatePoint(int Minute, int N, double? MedianMmolL,
    double? P25MmolL, double? P75MmolL);
public sealed record AnalysisOptions {
    public double MaxGapMinutes { get; init; } = 45;
    public double MaxSpanMinutes { get; init; } = 90;
    public bool ExcludeAllFollowups { get; init; }
    public bool ExcludePriorSessions { get; init; }
    public bool ExcludeChangingBaseline { get; init; }
    public bool ExcludeRecordedInsulin { get; init; }
    public bool ExcludeRecordedExercise { get; init; }
}
public sealed record SessionComparisonReport(
    string ContractVersion, string AnalysisLabel, AnalysisOptions Options,
    int CandidateCount, int CompleteGlucoseEpisodes, int SelectedForCurrentFilters,
    IReadOnlyDictionary<string, int> ExclusionReasonCounts,
    IReadOnlyList<SessionEpisode> Episodes, IReadOnlyList<AggregatePoint> Aggregate,
    string Notes);
public sealed record AnalyticsData(
    IReadOnlyList<MealObservation> Meals, IReadOnlyList<GlucoseSample> Glucose,
    IReadOnlyList<InsulinEvent> Insulin, IReadOnlyList<ExerciseEvent> Exercise);

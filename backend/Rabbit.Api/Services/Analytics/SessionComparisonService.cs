using System.Text;
using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Services.Analytics;

/// <summary>Pure V7 episode selection and pointwise descriptive aggregates.</summary>
public static class SessionComparisonService {
    public const string ContractVersion = "session-v7.0";

    public static SessionComparisonReport Compare(AnalyticsData data,
        IReadOnlyList<EatingSession> sessions, AnalysisOptions options,
        string? containsName = null, string? sessionID = null,
        IReadOnlySet<string>? eligibleSessionIDs = null) {
        string? normalisedName = containsName is null ? null : NormaliseName(containsName);
        EatingSession[] candidates = sessions.Where(x =>
            (sessionID is null || x.SessionID == sessionID) &&
            (eligibleSessionIDs is null || eligibleSessionIDs.Contains(x.SessionID)) &&
            (normalisedName is null || x.Entries.Any(e => NormaliseName(e.Name) == normalisedName)))
            .ToArray();
        List<SessionEpisode> episodes = [];
        Dictionary<string, int> reasonsCount = new(StringComparer.Ordinal);
        foreach (EatingSession session in candidates) {
            GlucoseResponse response = GlucoseResponseAnalyser.Analyse(session, data.Glucose);
            SessionContext context = ContextExtractor.Extract(session, sessions,
                data.Insulin, data.Exercise, response.PreSessionTrendMmolLPerMin);
            List<string> reasons = SelectReasons(response, context, options);
            foreach (string reason in reasons)
                reasonsCount[reason] = reasonsCount.GetValueOrDefault(reason) + 1;
            episodes.Add(new SessionEpisode(session, response, context,
                reasons.Count == 0, reasons));
        }
        List<SessionEpisode> selected = episodes.Where(x => x.SelectedForCurrentFilters).ToList();
        IReadOnlyList<AggregatePoint> aggregate = selected.Count >= 2
            ? Summarise(selected) : [];
        return new SessionComparisonReport(ContractVersion,
            normalisedName is null ? "Eating sessions" : $"Sessions containing {containsName}",
            options, candidates.Length, episodes.Count(x => x.Response.MeasurementComplete),
            selected.Count, reasonsCount, episodes, aggregate,
            "Exploratory observations, not food-specific causal effects or insulin-dosing advice. " +
            "Session grouping is inferred; recorded insulin is not insulin-on-board.");
    }

    public static List<string> SelectReasons(GlucoseResponse response,
        SessionContext context, AnalysisOptions options) {
        List<string> reasons = [..response.MeasurementFlags];
        if (options.ExcludeAllFollowups) {
            if (context.FollowingSessions.Count > 0)
                reasons.Add("following_session_any_recorded_carbohydrate");
        } else if (context.FollowingSessions.Any(x => !x.CarbohydrateGrams.HasValue || x.CarbohydrateGrams > 0))
            reasons.Add("following_session_positive_or_unknown_carbohydrate");
        if (options.ExcludePriorSessions && context.PreviousSessions.Count > 0)
            reasons.Add("preceding_session_in_previous_3h");
        if (options.ExcludeChangingBaseline && context.ContextFlags.Contains("changing_premeal_glucose"))
            reasons.Add("changing_premeal_glucose");
        if (options.ExcludeRecordedInsulin && context.RecordedInsulinPrevious6h.Count > 0)
            reasons.Add("recorded_insulin_in_previous_6h");
        if (options.ExcludeRecordedExercise &&
            (context.RecordedExercisePrevious3h.Count > 0 || context.RecordedExerciseNext3h.Count > 0))
            reasons.Add("recorded_exercise_near_session");
        return reasons;
    }

    public static IReadOnlyList<AggregatePoint> Summarise(IReadOnlyList<SessionEpisode> selected) {
        List<AggregatePoint> result = [];
        for (int minute = 0; minute <= 180; minute += 5) {
            double[] values = selected.Select(x => x.Response.AlignedChange[minute / 5].ChangeMmolL)
                .Where(x => x.HasValue && double.IsFinite(x.Value))
                .Select(x => x!.Value).ToArray();
            result.Add(values.Length < 2
                ? new AggregatePoint(minute, values.Length, null, null, null)
                : new AggregatePoint(minute, values.Length,
                    GlucoseResponseAnalyser.Quantile(values, 0.5),
                    GlucoseResponseAnalyser.Quantile(values, 0.25),
                    GlucoseResponseAnalyser.Quantile(values, 0.75)));
        }
        return result;
    }

    // Python Unicode casefold has no direct .NET equivalent; add common sharp-S mapping.
    public static string NormaliseName(string text) {
        string value = text.Normalize(NormalizationForm.FormKC).ToUpperInvariant()
            .Replace("ẞ", "SS", StringComparison.Ordinal)
            .Replace("ß", "SS", StringComparison.Ordinal);
        return string.Join(" ", value.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));
    }
}

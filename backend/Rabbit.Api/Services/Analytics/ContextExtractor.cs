using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Services.Analytics;

/// <summary>Attach logged events and neighbouring inferred sessions; no insulin-on-board inference.</summary>
public static class ContextExtractor {
    public static SessionContext Extract(EatingSession session, IReadOnlyList<EatingSession> all,
        IEnumerable<InsulinEvent> insulin, IEnumerable<ExerciseEvent> exercise,
        double? preSessionTrendMmolLPerMin) {
        long start = session.StartUtc.ToUnixTimeMilliseconds();
        const long hour = 3600000L;
        IReadOnlyList<EatingSession> previous = all.Where(x =>
            x.SessionID != session.SessionID && x.StartUtc >= session.StartUtc.AddHours(-3) &&
            x.StartUtc < session.StartUtc).ToArray();
        IReadOnlyList<EatingSession> following = all.Where(x =>
            x.SessionID != session.SessionID && x.StartUtc >= session.StartUtc &&
            x.StartUtc <= session.StartUtc.AddHours(3)).ToArray();

        List<InsulinEvent> doses = insulin
            .Where(x => x.Units > 0 && double.IsFinite(x.Units) &&
                x.TimestampUnixMs >= start - 6 * hour && x.TimestampUnixMs <= start + 3 * hour)
            .OrderBy(x => x.TimestampUnixMs).ThenBy(x => x.EventID, StringComparer.Ordinal)
            .ToList();
        static RelativeInsulinEvent DescribeInsulin(InsulinEvent dose, long anchor) =>
            new(dose.EventID, Math.Round((dose.TimestampUnixMs - anchor) / 60000.0,
                2, MidpointRounding.ToEven), dose.Units);
        RelativeInsulinEvent[] beforeInsulin = doses.Where(x => x.TimestampUnixMs < start)
            .Select(x => DescribeInsulin(x, start)).ToArray();
        RelativeInsulinEvent[] afterInsulin = doses.Where(x => x.TimestampUnixMs >= start)
            .Select(x => DescribeInsulin(x, start)).ToArray();

        List<ExerciseEvent> exercises = exercise.Where(x =>
            x.EndUnixMs > x.StartUnixMs && x.StartUnixMs < start + 3 * hour &&
            x.EndUnixMs > start - 3 * hour)
            .OrderBy(x => x.StartUnixMs)
            .ToList();
        static RelativeExerciseEvent DescribeExercise(ExerciseEvent item, long anchor) =>
            new(item.Source, item.RecordID, item.ExerciseType,
                Math.Round((item.StartUnixMs - anchor) / 60000.0, 2, MidpointRounding.ToEven),
                Math.Round((item.EndUnixMs - anchor) / 60000.0, 2, MidpointRounding.ToEven));
        // Sessions that cross the anchor appear in both groups, as in V7.
        RelativeExerciseEvent[] beforeExercise = exercises.Where(x =>
            x.StartUnixMs < start && x.EndUnixMs > start - 3 * hour)
            .Select(x => DescribeExercise(x, start)).ToArray();
        RelativeExerciseEvent[] afterExercise = exercises.Where(x =>
            x.StartUnixMs < start + 3 * hour && x.EndUnixMs > start)
            .Select(x => DescribeExercise(x, start)).ToArray();

        List<string> flags = [];
        if (previous.Count > 0)
            flags.Add("other_session_in_previous_3h");
        if (following.Count > 0)
            flags.Add("other_session_in_following_3h");
        if (preSessionTrendMmolLPerMin is double trend && Math.Abs(trend) >= 0.05)
            flags.Add("changing_premeal_glucose");
        if (beforeInsulin.Length > 0)
            flags.Add("recorded_insulin_in_previous_6h");
        if (afterInsulin.Length > 0)
            flags.Add("recorded_insulin_in_following_3h");
        if (beforeExercise.Length > 0)
            flags.Add("recorded_exercise_in_previous_3h");
        if (afterExercise.Length > 0)
            flags.Add("recorded_exercise_in_following_3h");
        return new SessionContext(previous, following, beforeInsulin, afterInsulin,
            beforeExercise, afterExercise, flags);
    }
}

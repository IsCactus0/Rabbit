using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Services.Analytics;

/// <summary>Pure V7 grouping. Both the consecutive gap and total span must fit.</summary>
public static class EatingSessionBuilder {
    public static IReadOnlyList<EatingSession> Build(
        IEnumerable<MealObservation> meals, double maxGapMinutes = 45,
        double maxSpanMinutes = 90) {
        if (!double.IsFinite(maxGapMinutes) || !double.IsFinite(maxSpanMinutes) ||
            maxGapMinutes <= 0 || maxSpanMinutes < maxGapMinutes)
            throw new ArgumentOutOfRangeException(nameof(maxGapMinutes),
                "Require finite 0 < maxGapMinutes <= maxSpanMinutes.");

        List<MealObservation> ordered = meals
            .Where(x => !string.IsNullOrWhiteSpace(x.MealID))
            .OrderBy(x => x.TimestampUnixMs)
            .ThenBy(x => x.MealID, StringComparer.Ordinal)
            .ToList();
        if (ordered.Select(x => x.MealID).Distinct(StringComparer.Ordinal).Count() != ordered.Count)
            throw new ArgumentException("Duplicate MealEntryID in session input.", nameof(meals));

        List<EatingSession> result = [];
        List<MealObservation> group = [];
        foreach (MealObservation meal in ordered) {
            if (group.Count > 0) {
                double gap = (meal.TimestampUnixMs - group[^1].TimestampUnixMs) / 60000.0;
                double span = (meal.TimestampUnixMs - group[0].TimestampUnixMs) / 60000.0;
                if (gap > maxGapMinutes || span > maxSpanMinutes) {
                    result.Add(Create(group));
                    group.Clear();
                }
            }
            group.Add(meal);
        }
        if (group.Count > 0)
            result.Add(Create(group));
        return result;
    }

    private static EatingSession Create(IReadOnlyList<MealObservation> meals) {
        long start = meals[0].TimestampUnixMs;
        double known = 0;
        int missing = 0;
        List<SessionEntry> entries = [];
        foreach (MealObservation meal in meals) {
            double? carbs = meal.CarbohydrateGrams is double value && double.IsFinite(value) && value >= 0
                ? value : null;
            if (carbs.HasValue)
                known += carbs.Value;
            else
                missing++;
            entries.Add(new SessionEntry(meal.MealID,
                string.IsNullOrWhiteSpace(meal.Name) ? "Meal" : meal.Name,
                DateTimeOffset.FromUnixTimeMilliseconds(meal.TimestampUnixMs),
                Math.Round((meal.TimestampUnixMs - start) / 60000.0, 3, MidpointRounding.ToEven),
                string.IsNullOrWhiteSpace(meal.SavedMealID) ? null : meal.SavedMealID,
                carbs));
        }
        return new EatingSession("session:" + meals[0].MealID,
            DateTimeOffset.FromUnixTimeMilliseconds(start),
            DateTimeOffset.FromUnixTimeMilliseconds(meals[^1].TimestampUnixMs),
            entries, known, missing == 0 ? known : null, missing);
    }
}

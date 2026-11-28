using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Analytics.Models;
using Rabbit.Api.Services.Glucose;

namespace Rabbit.Api.Services.Analytics;

/// <summary>Read-only, bounded EF projections. Raw tables remain the sole source of truth.</summary>
public sealed class AnalyticsRepository(RabbitDatabaseContext database) {
    public async Task<AnalyticsData> LoadAsync(long startMs, long endMs,
        double maxSessionSpanMinutes, CancellationToken cancellationToken) {
        long marginMs = checked((long)Math.Ceiling(maxSessionSpanMinutes * 60000));
        long mealStart = checked(startMs - 3 * 3600000L - marginMs);
        long mealEnd = checked(endMs + 3 * 3600000L + marginMs);

        List<MealObservation> meals = await database.MealEntries.AsNoTracking()
            .Where(x => x.DeletedAtUnixMs == null && x.TimestampUnixMs >= mealStart &&
                x.TimestampUnixMs <= mealEnd && x.MealEntryID != "")
            .OrderBy(x => x.TimestampUnixMs).ThenBy(x => x.MealEntryID)
            .Select(x => new MealObservation(x.MealEntryID, x.TimestampUnixMs,
                // As V7: a blank name falls back to the category.
                string.IsNullOrWhiteSpace(x.Name) ? x.Category : x.Name, x.SavedMealID, x.CarbohydrateGrams))
            .ToListAsync(cancellationToken);

        // The display series (as the phone shows it), under one source name so a session never drops the readings
        // that fill a realtime gap.
        List<GlucoseSample> glucose = (await GlucoseSeries.DisplayAsync(database,
                startMs - 30 * 60000L, endMs + 180 * 60000L, cancellationToken))
            .Select(x => new GlucoseSample(x.ID, x.TimestampUnixMs, x.GlucoseMgDl,
                GlucoseSeries.DisplayName, x.ReceivedAtUnixMs))
            .ToList();

        List<InsulinEvent> insulin = await database.InsulinDoses.AsNoTracking()
            .Where(x => x.TimestampUnixMs >= startMs - 6 * 3600000L &&
                x.TimestampUnixMs <= endMs + 3 * 3600000L)
            .OrderBy(x => x.TimestampUnixMs)
            .Select(x => new InsulinEvent(x.EventID, x.TimestampUnixMs, x.Units))
            .ToListAsync(cancellationToken);

        List<ExerciseEvent> exercise = await database.ExerciseSessions.AsNoTracking()
            .Where(x => x.StartUnixMs < endMs + 3 * 3600000L &&
                x.EndUnixMs > startMs - 3 * 3600000L)
            .OrderBy(x => x.StartUnixMs)
            .Select(x => new ExerciseEvent(x.Source, x.RecordID,
                x.StartUnixMs, x.EndUnixMs, x.ExerciseType))
            .ToListAsync(cancellationToken);

        return new AnalyticsData(meals, glucose, insulin, exercise);
    }

    /// <summary>
    /// The analysis data from <paramref name="startMs"/> to <paramref name="endMs"/> plus what identity matching needs:
    /// each meal's foods (MealEntryItems), the catalogue foods they came from (deleted ones too, as old meals may use
    /// them), recipe names and each meal's servings.
    /// </summary>
    public async Task<FoodIdentityData> LoadFoodIdentityDataAsync(long startMs, long endMs, CancellationToken cancellationToken) {
        AnalyticsData data = await LoadAsync(startMs, endMs, 90, cancellationToken);
        List<string> mealIDs = data.Meals.Select(x => x.MealID).ToList();
        List<MealEntryItem> items = await database.MealEntryItems.AsNoTracking()
            .Where(x => mealIDs.Contains(x.MealEntryID))
            .ToListAsync(cancellationToken);
        List<string> foodIDs = items.Select(x => x.FoodID).OfType<string>().Distinct().ToList();
        Dictionary<string, CatalogueFood> foods = await database.Foods.AsNoTracking()
            .Where(x => foodIDs.Contains(x.FoodID))
            .Select(x => new CatalogueFood(x.FoodID, x.Name, x.SourceProvider, x.SourceExternalID))
            .ToDictionaryAsync(x => x.FoodID, cancellationToken);
        Dictionary<string, string> recipes = await database.SavedMeals.AsNoTracking()
            .ToDictionaryAsync(x => x.SavedMealID, x => x.Name, cancellationToken);
        Dictionary<string, double?> servings = await database.MealEntries.AsNoTracking()
            .Where(x => mealIDs.Contains(x.MealEntryID))
            .ToDictionaryAsync(x => x.MealEntryID, x => x.Servings, cancellationToken);
        return new FoodIdentityData(data, items, foods, recipes, servings);
    }

    /// <summary>The glucose series logging coverage is judged against (see <see cref="LoadCoverageAsync"/>).</summary>
    public const string CoverageGlucoseSeries = GlucoseSeries.FifteenMinuteDescription;

    /// <summary>
    /// Meals (non-deleted, from 3 hours before <paramref name="startMs"/> so sessions group as they would),
    /// insulin dose times and the 15-minute glucose series (GlucoseSeries) from <paramref name="glucoseFromMs"/>, for
    /// <see cref="LoggingCoverage"/>: evenly spaced, and the same series as all history before collection began.
    /// </summary>
    public async Task<(List<MealObservation> Meals, List<long> InsulinTimes, List<(long TimestampUnixMs, double MmolL)> Glucose)>
        LoadCoverageAsync(long startMs, long glucoseFromMs, long endMs, CancellationToken cancellationToken) {
        long mealStart = startMs - 3 * 3600000L;
        List<MealObservation> meals = await database.MealEntries.AsNoTracking()
            .Where(x => x.DeletedAtUnixMs == null && x.TimestampUnixMs >= mealStart &&
                x.TimestampUnixMs <= endMs && x.MealEntryID != "")
            .OrderBy(x => x.TimestampUnixMs).ThenBy(x => x.MealEntryID)
            .Select(x => new MealObservation(x.MealEntryID, x.TimestampUnixMs,
                string.IsNullOrWhiteSpace(x.Name) ? x.Category : x.Name, x.SavedMealID, x.CarbohydrateGrams))
            .ToListAsync(cancellationToken);

        List<long> insulin = await database.InsulinDoses.AsNoTracking()
            .Where(x => x.TimestampUnixMs >= startMs && x.TimestampUnixMs <= endMs)
            .OrderBy(x => x.TimestampUnixMs)
            .Select(x => x.TimestampUnixMs)
            .ToListAsync(cancellationToken);

        List<(long TimestampUnixMs, double MmolL)> glucose =
            (await GlucoseSeries.FifteenMinuteAsync(database, glucoseFromMs, endMs, cancellationToken))
            .Select(x => (x.TimestampUnixMs, x.MmolL))
            .ToList();
        return (meals, insulin, glucose);
    }
}

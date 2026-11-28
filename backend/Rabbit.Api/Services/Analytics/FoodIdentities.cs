using System.Globalization;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Services.Analytics;

/// <summary>
/// Finds the same food or recipe across meals by identity rather than name: recipes by saved meal, foods by their
/// database code when imported (so separate catalogue copies of one AUSNUT food or barcode match) or else by
/// catalogue entry, and quick entries by name. A food counts inside combinations too: each occasion says whether
/// it was eaten alone or with what. Occasions are the session analysis's eating sessions, with its responses and
/// default filters; "typical" figures are medians of comparable occasions. Descriptive only.
/// </summary>
public static class FoodIdentities {
    public const string Notes =
        "Occasions are inferred eating sessions; times are as recorded. A food eaten with others shares their " +
        "response, so typical figures for eaten-alone occasions are given separately. Matches by name (quick " +
        "entries) are weaker than by recipe or food. Foods only ever eaten as part of a recipe are listed under the " +
        "recipe, not on their own. Observations, not causal effects or dosing advice.";

    private static readonly HashSet<string> CategoryNames = ["MEAL", "BREAKFAST", "LUNCH", "DINNER", "SNACK"];

    /// <summary>One food in a session: its identity key and, for catalogue items, the logged item.</summary>
    private sealed record Part(string Key, MealEntryItem? Item, double? CarbohydrateGrams);

    /// <summary>A meal entry's identities: its recipe, if any, and its foods (items, or its name for quick entries).</summary>
    private sealed record EntryParts(string? Recipe, IReadOnlyList<Part> Foods, double? CarbohydrateGrams);

    private sealed class Index {
        public Dictionary<string, FoodIdentity> Identities { get; } = [];
        public Dictionary<string, EntryParts> Entries { get; }

        public Index(FoodIdentityData data) => Entries = Build(data);

        private Dictionary<string, EntryParts> Build(FoodIdentityData d) {
            ILookup<string, MealEntryItem> items = d.Items.ToLookup(x => x.MealEntryID, StringComparer.Ordinal);
            Dictionary<string, EntryParts> entries = new(StringComparer.Ordinal);
            // Oldest first, so later names win as labels for name-matched identities.
            foreach (MealObservation meal in d.Analytics.Meals.OrderBy(x => x.TimestampUnixMs)) {
                string? recipe = null;
                if (!string.IsNullOrWhiteSpace(meal.SavedMealID)) {
                    recipe = "recipe:" + meal.SavedMealID;
                    Identities[recipe] = new FoodIdentity(recipe, "recipe",
                        d.RecipeNames.GetValueOrDefault(meal.SavedMealID) ?? meal.Name, "recipe");
                }
                List<Part> foods = [];
                List<MealEntryItem> mealItems = items[meal.MealID].OrderBy(x => x.Position).ToList();
                foreach (MealEntryItem item in mealItems)
                    if (FoodKey(d, item) is { } key) foods.Add(new Part(key, item, item.CarbohydrateGrams));
                if (mealItems.Count == 0 && NameKey(meal.Name) is { } quick)
                    foods.Add(new Part(Name(quick, meal.Name), null, meal.CarbohydrateGrams));
                entries[meal.MealID] = new EntryParts(recipe, foods, meal.CarbohydrateGrams);
            }
            return entries;
        }

        private string? FoodKey(FoodIdentityData d, MealEntryItem item) {
            if (item.FoodID is { } id && d.Foods.TryGetValue(id, out CatalogueFood? food)) {
                if (!string.IsNullOrWhiteSpace(food.Provider) && !string.IsNullOrWhiteSpace(food.ExternalID)) {
                    string key = $"ref:{food.Provider}:{food.ExternalID}";
                    Identities[key] = new FoodIdentity(key, "food", food.Name, $"{food.Provider} {food.ExternalID}");
                    return key;
                }
                string own = "food:" + id;
                Identities[own] = new FoodIdentity(own, "food", food.Name, "catalogue food");
                return own;
            }
            if (item.FoodID is { } missing) {
                // Logged from a catalogue food that's no longer there.
                string own = "food:" + missing;
                Identities.TryAdd(own, new FoodIdentity(own, "food", item.Name, "catalogue food"));
                return own;
            }
            return NameKey(item.Name) is { } name ? Name(name, item.Name) : null;
        }

        private string Name(string key, string label) {
            Identities[key] = new FoodIdentity(key, "name", label.Trim(), "name");
            return key;
        }
    }

    /// <summary>The name identity for a name, or null for a blank one or one that's only a meal category.</summary>
    private static string? NameKey(string? name) {
        if (string.IsNullOrWhiteSpace(name)) return null;
        string normalised = SessionComparisonService.NormaliseName(name);
        return CategoryNames.Contains(normalised) ? null : "name:" + normalised;
    }

    /// <summary>
    /// Every recipe eaten in the sessions in range, and every food eaten outside a recipe at least once (a recipe's
    /// ingredients would otherwise each appear, never alone), most often eaten first.
    /// </summary>
    public static FoodIdentityList List(FoodIdentityData data, IReadOnlyList<EatingSession> sessions,
        IReadOnlySet<string> inRange, int days, AnalysisOptions options) {
        Index index = new(data);
        Dictionary<string, SessionEpisode> episodes = Episodes(data, sessions, inRange, options);
        Dictionary<string, (int Occasions, int Alone, int Complete, int ComparableAlone, DateTimeOffset Last)> counts = [];
        HashSet<string> outsideRecipes = new(StringComparer.Ordinal);
        foreach (EatingSession session in sessions.Where(x => inRange.Contains(x.SessionID))) {
            SessionEpisode episode = episodes[session.SessionID];
            foreach (EntryParts parts in Parts(index, session).Where(x => x.Recipe is null))
                outsideRecipes.UnionWith(parts.Foods.Select(f => f.Key));
            foreach (string key in KeysIn(index, session)) {
                bool alone = Alone(index, session, key);
                var c = counts.GetValueOrDefault(key);
                counts[key] = (c.Occasions + 1, c.Alone + (alone ? 1 : 0),
                    c.Complete + (episode.Response.MeasurementComplete ? 1 : 0),
                    c.ComparableAlone + (alone && episode.SelectedForCurrentFilters ? 1 : 0),
                    session.StartUtc > c.Last ? session.StartUtc : c.Last);
            }
        }
        return new FoodIdentityList(days, counts
            .Where(x => x.Key.StartsWith("recipe:", StringComparison.Ordinal) || outsideRecipes.Contains(x.Key))
            .Select(x => new FoodIdentitySummary(index.Identities[x.Key], x.Value.Occasions, x.Value.Alone,
                x.Value.Complete, x.Value.ComparableAlone, x.Value.Last))
            .OrderByDescending(x => x.Occasions).ThenByDescending(x => x.LastEatenUtc).ThenBy(x => x.Identity.Key, StringComparer.Ordinal)
            .ToList(), Notes);
    }

    /// <summary>Every occasion of <paramref name="key"/> in range, or null if it wasn't eaten then.</summary>
    public static FoodComparison? Compare(FoodIdentityData data, IReadOnlyList<EatingSession> sessions,
        IReadOnlySet<string> inRange, string key, AnalysisOptions options) {
        Index index = new(data);
        List<EatingSession> occasions = sessions
            .Where(x => inRange.Contains(x.SessionID) && KeysIn(index, x).Contains(key))
            .OrderBy(x => x.StartUtc).ToList();
        if (occasions.Count == 0 || !index.Identities.TryGetValue(key, out FoodIdentity? identity)) return null;
        Dictionary<string, SessionEpisode> episodes = Episodes(data, sessions,
            occasions.Select(x => x.SessionID).ToHashSet(), options);

        List<(FoodOccasion Occasion, SessionEpisode Episode)> rows = [];
        foreach (EatingSession session in occasions) {
            SessionEpisode episode = episodes[session.SessionID];
            (double? carbs, string? portion) = Amount(index, data, session, key);
            rows.Add((new FoodOccasion(
                session.SessionID, session.StartUtc, session.Name, Alone(index, session, key),
                OtherFoods(index, session, key), carbs, portion,
                episode.Response.BaselineMmolL, episode.Response.PeakChangeMmolL, episode.Response.PeakMinute,
                episode.Response.MeasurementComplete, episode.SelectedForCurrentFilters, episode.ExclusionReasons), episode));
        }

        List<SessionEpisode> aloneComparable = rows.Where(x => x.Occasion.Alone && x.Occasion.Comparable).Select(x => x.Episode).ToList();
        return new FoodComparison(identity, rows.Select(x => x.Occasion).ToList(),
            Typical(rows.Where(x => x.Occasion.Alone && x.Occasion.Comparable).Select(x => x.Occasion).ToList()),
            Typical(rows.Where(x => x.Occasion.Comparable).Select(x => x.Occasion).ToList()),
            aloneComparable.Count >= 2 ? SessionComparisonService.Summarise(aloneComparable) : [],
            Notes);
    }

    private static Dictionary<string, SessionEpisode> Episodes(FoodIdentityData data, IReadOnlyList<EatingSession> sessions,
        IReadOnlySet<string> eligible, AnalysisOptions options) =>
        SessionComparisonService.Compare(data.Analytics, sessions, options, eligibleSessionIDs: eligible)
            .Episodes.ToDictionary(x => x.Session.SessionID, StringComparer.Ordinal);

    private static IEnumerable<EntryParts> Parts(Index index, EatingSession session) =>
        session.Entries.Select(e => index.Entries.TryGetValue(e.MealID, out EntryParts? parts)
            ? parts : new EntryParts(null, [], e.CarbohydrateGrams));

    private static HashSet<string> KeysIn(Index index, EatingSession session) {
        HashSet<string> keys = new(StringComparer.Ordinal);
        foreach (EntryParts parts in Parts(index, session)) {
            if (parts.Recipe is { } recipe) keys.Add(recipe);
            foreach (Part part in parts.Foods) keys.Add(part.Key);
        }
        return keys;
    }

    /// <summary>
    /// Whether nothing else was eaten in the session: for a recipe, every entry is that recipe; for a food or name,
    /// every food logged is it (an entry with nothing identifiable, such as an unnamed quick entry, isn't).
    /// </summary>
    private static bool Alone(Index index, EatingSession session, string key) =>
        key.StartsWith("recipe:", StringComparison.Ordinal)
            ? Parts(index, session).All(x => x.Recipe == key)
            : Parts(index, session).All(x => x.Foods.Count > 0 && x.Foods.All(f => f.Key == key));

    /// <summary>What else was eaten in the session: other recipes by name, otherwise other foods (an entry with
    /// nothing identifiable counts as "(unidentified)").</summary>
    private static List<string> OtherFoods(Index index, EatingSession session, string key) {
        bool recipeKey = key.StartsWith("recipe:", StringComparison.Ordinal);
        List<string> others = [];
        foreach (EntryParts parts in Parts(index, session)) {
            if (recipeKey && parts.Recipe == key) continue;
            // A recipe is named whole, unless it's the one containing this food (then its other foods are listed).
            if (parts.Recipe is { } recipe && (recipeKey || parts.Foods.All(f => f.Key != key))) {
                others.Add(index.Identities[recipe].Label);
                continue;
            }
            if (parts.Foods.Count == 0) {
                others.Add("(unidentified)");
                continue;
            }
            others.AddRange(parts.Foods.Where(f => f.Key != key).Select(f => index.Identities[f.Key].Label));
        }
        return others.Distinct(StringComparer.Ordinal).ToList();
    }

    /// <summary>How much of <paramref name="key"/> was eaten in the session: its carbohydrate (null if any part's is
    /// unknown) and a description of the portion.</summary>
    private static (double? Carbs, string? Portion) Amount(Index index, FoodIdentityData data, EatingSession session, string key) {
        if (key.StartsWith("recipe:", StringComparison.Ordinal)) {
            List<SessionEntry> entries = session.Entries.Where(e => index.Entries.GetValueOrDefault(e.MealID)?.Recipe == key).ToList();
            double? servings = entries.All(e => data.Servings.GetValueOrDefault(e.MealID) is not null)
                ? entries.Sum(e => data.Servings[e.MealID]!.Value) : null;
            return (Sum(entries.Select(e => e.CarbohydrateGrams)),
                servings is { } s ? $"{s.ToString("0.##", CultureInfo.InvariantCulture)} serving{(s == 1 ? "" : "s")}" : null);
        }
        List<Part> parts = Parts(index, session).SelectMany(x => x.Foods).Where(f => f.Key == key).ToList();
        List<string> portions = parts.Where(p => p.Item is not null).Select(p => Portion(p.Item!)).OfType<string>().ToList();
        return (Sum(parts.Select(p => p.CarbohydrateGrams)), portions.Count > 0 ? string.Join(" + ", portions) : null);
    }

    private static string? Portion(MealEntryItem item) {
        if (item.QuantityAmount is not { } amount) return null;
        string number = amount.ToString("0.##", CultureInfo.InvariantCulture);
        return item.QuantityUnit == "serving"
            ? $"{number} × {item.ServingLabel ?? "serving"}"
            : $"{number} {item.QuantityUnit}".Trim();
    }

    private static double? Sum(IEnumerable<double?> values) {
        double total = 0;
        foreach (double? value in values) {
            if (value is not { } v) return null;
            total += v;
        }
        return Math.Round(total, 2);
    }

    private static FoodTypical Typical(List<FoodOccasion> occasions) {
        double[] rises = occasions.Select(x => x.RiseMmolL).OfType<double>().ToArray();
        double[] peaks = occasions.Select(x => x.PeakMinute).OfType<double>().ToArray();
        return new FoodTypical(occasions.Count,
            rises.Length >= 2 ? Math.Round(GlucoseResponseAnalyser.Quantile(rises, 0.5), 2) : null,
            peaks.Length >= 2 ? Math.Round(GlucoseResponseAnalyser.Quantile(peaks, 0.5), 1) : null);
    }
}

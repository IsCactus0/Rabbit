using Rabbit.Api.Models;
using Rabbit.Api.Services.Analytics;
using Rabbit.Api.Services.Analytics.Models;

namespace Rabbit.Api.Tests.Analytics;

/// <summary>Matching foods and recipes across meals by identity, and describing each occasion.</summary>
public sealed class FoodIdentitiesTests {
    private static readonly long Start = 1_792_000_000_000;
    private const long Hour = 3_600_000;
    private readonly List<MealObservation> meals = [];
    private readonly List<MealEntryItem> items = [];
    private readonly Dictionary<string, CatalogueFood> foods = [];
    private readonly Dictionary<string, string> recipes = [];
    private readonly Dictionary<string, double?> servings = [];
    private readonly List<GlucoseSample> glucose = [];

    /// <summary>A meal at <paramref name="hours"/>, with glucose flat at 6 before it and rising 3 over the next hour.</summary>
    private void Meal(string id, double hours, string name, string? recipe = null, double? carbs = 30, double? serves = 1,
        params (string FoodID, double Carbs)[] foodsEaten) {
        long t = Start + (long)(hours * Hour);
        meals.Add(new MealObservation(id, t, name, recipe, carbs));
        servings[id] = serves;
        for (int i = 0; i < foodsEaten.Length; i++)
            items.Add(new MealEntryItem { MealEntryID = id, Position = i, FoodID = foodsEaten[i].FoodID, Name = foodsEaten[i].FoodID,
                QuantityAmount = 1, QuantityUnit = "serving", ServingLabel = "1 cup", CarbohydrateGrams = foodsEaten[i].Carbs,
                TimestampUnixMs = t, SavedMealID = recipe });
        for (int m = -30; m <= 180; m += 5) {
            double value = 6 + (m <= 0 ? 0 : 3 * Math.Min(m, 60) / 60.0);
            glucose.Add(new GlucoseSample(glucose.Count + 1, t + m * 60_000L, value * GlucoseResponseAnalyser.MgDlPerMmolL, "Libre display", t));
        }
    }

    private (FoodIdentityData Data, IReadOnlyList<EatingSession> Sessions, HashSet<string> InRange) Build() {
        FoodIdentityData data = new(new AnalyticsData(meals, glucose.OrderBy(x => x.TimestampUnixMs).ToList(), [], []),
            items, foods, recipes, servings);
        IReadOnlyList<EatingSession> sessions = EatingSessionBuilder.Build(meals);
        return (data, sessions, sessions.Select(x => x.SessionID).ToHashSet());
    }

    private FoodIdentityList List() {
        var (data, sessions, inRange) = Build();
        return FoodIdentities.List(data, sessions, inRange, 30, new AnalysisOptions());
    }

    private FoodComparison? Compare(string key) {
        var (data, sessions, inRange) = Build();
        return FoodIdentities.Compare(data, sessions, inRange, key, new AnalysisOptions());
    }

    [Fact]
    public void ARecipeLoggedUnderDifferentNamesIsOneRecipe() {
        recipes["cookie"] = "Choc Chip Cookie";
        Meal("a", 0, "Morning Tea", recipe: "cookie", serves: 3);
        Meal("b", 6, "snack", recipe: "cookie", serves: 2);
        Meal("c", 12, "Choc Chip Cookie", recipe: "cookie", serves: 2);

        FoodIdentitySummary summary = Assert.Single(List().Identities);
        Assert.Equal(("recipe:cookie", "recipe", "Choc Chip Cookie", 3, 3, 3), (summary.Identity.Key, summary.Identity.Kind,
            summary.Identity.Label, summary.Occasions, summary.Alone, summary.ComparableAlone));

        FoodComparison comparison = Compare("recipe:cookie")!;
        Assert.Equal(["3 servings", "2 servings", "2 servings"], comparison.Occasions.Select(x => x.Portion));
        Assert.Equal((3, 3.0, 60.0), (comparison.Alone.N, comparison.Alone.RiseMmolL!.Value, comparison.Alone.PeakMinute!.Value));
        Assert.Equal(3, comparison.AloneCurve.First(x => x.Minute == 60).N);
    }

    [Fact]
    public void CopiesOfOneDatabaseFoodMatchByItsCode() {
        foods["milk-1"] = new CatalogueFood("milk-1", "Skim Milk", "AUSNUT 2023", "F005640");
        foods["milk-2"] = new CatalogueFood("milk-2", "Milk, skim", "AUSNUT 2023", "F005640");
        foods["own"] = new CatalogueFood("own", "My Smoothie", null, null);
        Meal("a", 0, "Milk", foodsEaten: ("milk-1", 10));
        Meal("b", 6, "Milk", foodsEaten: ("milk-2", 12));
        Meal("c", 12, "Smoothie", foodsEaten: ("own", 30));

        Dictionary<string, FoodIdentitySummary> list = List().Identities.ToDictionary(x => x.Identity.Key);
        Assert.Equal(2, list["ref:AUSNUT 2023:F005640"].Occasions);
        Assert.Equal("AUSNUT 2023 F005640", list["ref:AUSNUT 2023:F005640"].Identity.MatchedOn);
        Assert.Equal(1, list["food:own"].Occasions);
        Assert.Equal("catalogue food", list["food:own"].Identity.MatchedOn);
    }

    [Fact]
    public void AFoodInsideACombinationIsAnOccasionSharedWithTheOthers() {
        foods["coffee"] = new CatalogueFood("coffee", "Iced Coffee", null, null);
        foods["pie"] = new CatalogueFood("pie", "Pie", null, null);
        Meal("a", 0, "Coffee", foodsEaten: ("coffee", 36.8));
        Meal("b", 6, "Lunch", foodsEaten: [("pie", 43.75), ("coffee", 36.8)]);
        Meal("c", 12, "Pie", foodsEaten: ("pie", 43.75));
        Meal("d", 12.25, "Coffee", foodsEaten: ("coffee", 36.8)); // same session as the pie, logged separately

        FoodComparison coffee = Compare("food:coffee")!;
        Assert.Equal([true, false, false], coffee.Occasions.Select(x => x.Alone));
        Assert.Equal([[], ["Pie"], ["Pie"]], coffee.Occasions.Select(x => x.OtherFoods));
        Assert.All(coffee.Occasions, x => Assert.Equal((36.8, "1 × 1 cup"), (x.CarbohydrateGrams!.Value, x.Portion)));
        Assert.Equal((1, null as double?), (coffee.Alone.N, coffee.Alone.RiseMmolL));
        Assert.Equal(3.0, coffee.IncludingShared.RiseMmolL);
    }

    [Fact]
    public void RecipeIngredientsAreListedOnlyOnceEatenOutsideARecipe() {
        recipes["weetbix"] = "Weet-Bix";
        foods["wb"] = new CatalogueFood("wb", "Weet-Bix", null, null);
        foods["milk"] = new CatalogueFood("milk", "Milk", null, null);
        Meal("a", 0, "Weet-Bix", recipe: "weetbix", foodsEaten: [("wb", 20), ("milk", 10)]);

        Assert.Equal(["recipe:weetbix"], List().Identities.Select(x => x.Identity.Key));
        FoodComparison ingredient = Compare("food:wb")!;
        Assert.Equal(["Milk"], Assert.Single(ingredient.Occasions).OtherFoods);

        Meal("b", 6, "Dry Weet-Bix", foodsEaten: ("wb", 20));
        Assert.Equal(2, List().Identities.Single(x => x.Identity.Key == "food:wb").Occasions);
    }

    [Fact]
    public void QuickEntriesMatchByNameButNotByCategory() {
        Meal("a", 0, "Chicken Tortellini");
        Meal("b", 6, "chicken  tortellini");
        Meal("c", 12, "snack");

        FoodIdentitySummary only = Assert.Single(List().Identities);
        Assert.Equal(("name:CHICKEN TORTELLINI", "name", 2), (only.Identity.Key, only.Identity.Kind, only.Occasions));
        Assert.Equal("chicken  tortellini", only.Identity.Label);
        Assert.Null(Compare("name:SNACK"));
    }
}

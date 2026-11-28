using Rabbit.Api.Models;

namespace Rabbit.Api.Services.Analytics.Models;

/// <summary>A catalogue food's identity: its name and, for imported foods, the source and code it came from.</summary>
public sealed record CatalogueFood(string FoodID, string Name, string? Provider, string? ExternalID);

/// <summary>Everything <see cref="FoodIdentities"/> reads: the analysis data, each meal's foods, the catalogue and recipes.</summary>
public sealed record FoodIdentityData(
    AnalyticsData Analytics,
    IReadOnlyList<MealEntryItem> Items,
    IReadOnlyDictionary<string, CatalogueFood> Foods,
    IReadOnlyDictionary<string, string> RecipeNames,
    IReadOnlyDictionary<string, double?> Servings);

/// <summary>
/// What makes meals "the same": a recipe (saved meal), a food (by its database code when it was imported, so
/// copies of one AUSNUT food or barcode match, otherwise by catalogue entry), or, for quick entries and foods not
/// from the catalogue, the name (the weakest match). <see cref="Key"/> is what the compare endpoint takes.
/// </summary>
public sealed record FoodIdentity(string Key, string Kind, string Label, string MatchedOn);

/// <summary>How often an identity was eaten in the range: occasions are eating sessions containing it.</summary>
public sealed record FoodIdentitySummary(
    FoodIdentity Identity,
    int Occasions,
    int Alone,
    int Complete,
    int ComparableAlone,
    DateTimeOffset LastEatenUtc);

public sealed record FoodIdentityList(int Days, IReadOnlyList<FoodIdentitySummary> Identities, string Notes);

/// <summary>
/// One time an identity was eaten: the session's glucose response, whether it was eaten alone (nothing else in the
/// session) and, if not, what with, and how much (carbohydrate and portion of this identity only).
/// <see cref="Comparable"/>: complete and passing the session analysis's default filters.
/// </summary>
public sealed record FoodOccasion(
    string SessionID,
    DateTimeOffset StartUtc,
    string SessionName,
    bool Alone,
    IReadOnlyList<string> OtherFoods,
    double? CarbohydrateGrams,
    string? Portion,
    double? BaselineMmolL,
    double? RiseMmolL,
    double? PeakMinute,
    bool Complete,
    bool Comparable,
    IReadOnlyList<string> ExclusionReasons);

/// <summary>Medians over <see cref="N"/> comparable occasions; null with fewer than two.</summary>
public sealed record FoodTypical(int N, double? RiseMmolL, double? PeakMinute);

public sealed record FoodComparison(
    FoodIdentity Identity,
    IReadOnlyList<FoodOccasion> Occasions,
    FoodTypical Alone,
    FoodTypical IncludingShared,
    IReadOnlyList<AggregatePoint> AloneCurve,
    string Notes);

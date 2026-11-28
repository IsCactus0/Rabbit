using System.Text.Json;

namespace Rabbit.Api.Models;

/*
 * The food database, as uploaded by the app (see the project's food-and-meal-data-model.md). Nutrition, servings and
 * items are kept as the JSON the app sent ("v": 1 documents), so imported values and meal snapshots are stored
 * exactly as recorded; a few columns are pulled out for querying. Each record is keyed by the app's own ID, keeps
 * the newest version by UpdatedAt, and is soft-deleted (DeletedAtUnixMs) so deletions are kept too.
 */

/** A reusable food definition. Meal entries never read from it: they carry their own copy. */
public class Food {
    public long ID { get; set; }
    public string FoodID { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;
    public string? Brand { get; set; }
    /** Nutrition per reference quantity: {"v","perAmount","perUnit","perServing","carbBasis","values"}. */
    public string FactsJson { get; set; } = "{}";
    public string ServingsJson { get; set; } = "[]";
    /** user, packaging or import. */
    public string SourceType { get; set; } = "user";
    public string? SourceProvider { get; set; }
    public string? SourceExternalID { get; set; }
    public string? SourceNote { get; set; }
    public bool Favourite { get; set; }
    public long CreatedAtUnixMs { get; set; }
    public long UpdatedAtUnixMs { get; set; }
    public long? DeletedAtUnixMs { get; set; }
}

/** A reusable combination of foods (a recipe when YieldServings > 1). */
public class SavedMeal {
    public long ID { get; set; }
    public string SavedMealID { get; set; } = string.Empty;
    public string Name { get; set; } = string.Empty;
    public string? Notes { get; set; }
    public bool Favourite { get; set; }
    public double YieldServings { get; set; } = 1;
    /** [{"foodId","quantity"}]. */
    public string ItemsJson { get; set; } = "[]";
    public long? LastUsedAtUnixMs { get; set; }
    public long CreatedAtUnixMs { get; set; }
    public long UpdatedAtUnixMs { get; set; }
    public long? DeletedAtUnixMs { get; set; }
}

/** A meal that was eaten, with its nutrition snapshot. Earlier versions are kept in RecordRevisions (kind MEAL). */
public class MealEntry : IReceivedRecord {
    public long ID { get; set; }
    public string MealEntryID { get; set; } = string.Empty;
    public long TimestampUnixMs { get; set; }
    /** meal, breakfast, lunch, dinner or snack. */
    public string Category { get; set; } = "meal";
    public string? Name { get; set; }
    public string? Notes { get; set; }
    /** quick, foods or saved. */
    public string Method { get; set; } = "quick";
    /** Each food as eaten: name, quantity, a copy of its nutrition and its nutrients. */
    public string ItemsJson { get; set; } = "[]";
    /** {"v","values","incomplete","carbBasis"}. */
    public string TotalsJson { get; set; } = "{}";
    // From TotalsJson, for querying. Null when unknown (never 0 for unknown).
    public double? CarbohydrateGrams { get; set; }
    public double? ProteinGrams { get; set; }
    public double? FatGrams { get; set; }
    /** caffeine_mg, for looking at caffeine beside glucose. Null when unknown (most typed-in meals). */
    public double? CaffeineMilligrams { get; set; }
    /** available, total, unspecified or mixed. */
    public string CarbohydrateBasis { get; set; } = "unspecified";
    public string? SavedMealID { get; set; }
    public double? Servings { get; set; }
    public int Revision { get; set; }
    public long CreatedAtUnixMs { get; set; }
    public long UpdatedAtUnixMs { get; set; }
    public long? DeletedAtUnixMs { get; set; }
    /** Server receipt times (IReceivedRecord); CreatedAt and UpdatedAt above are the phone's. */
    public long? ReceivedAtUnixMs { get; set; }
    public long? VersionReceivedAtUnixMs { get; set; }
    /**
     * Meals stored before receipt times were recorded (the AddRecordReceiptHistory migration) have them estimated from the phone's clock:
     * ReceivedAt from createdAt (when the meal was logged, which can be later than it was eaten) and
     * VersionReceivedAt from updatedAt. The server's time replaces the version estimate once the meal next changes.
     */
    public bool ReceivedAtEstimated { get; set; }
    public bool VersionReceivedAtEstimated { get; set; }
}

public record FoodSourceInput(string? Type, string? Provider, string? ExternalId, string? Note);

public record FoodInput(
    string Id,
    string Name,
    string? Brand,
    JsonElement Facts,
    JsonElement Servings,
    FoodSourceInput? Source,
    bool Favourite,
    DateTimeOffset CreatedAt,
    DateTimeOffset UpdatedAt,
    DateTimeOffset? DeletedAt);

public record SavedMealInput(
    string Id,
    string Name,
    string? Notes,
    bool Favourite,
    double YieldServings,
    JsonElement Items,
    DateTimeOffset? LastUsedAt,
    DateTimeOffset CreatedAt,
    DateTimeOffset UpdatedAt,
    DateTimeOffset? DeletedAt);

public record MealEntryInput(
    string Id,
    DateTimeOffset Timestamp,
    string Category,
    string? Name,
    string? Notes,
    string Method,
    JsonElement Items,
    JsonElement Totals,
    string? SavedMealId,
    double? Servings,
    int Revision,
    DateTimeOffset CreatedAt,
    DateTimeOffset UpdatedAt,
    DateTimeOffset? DeletedAt);

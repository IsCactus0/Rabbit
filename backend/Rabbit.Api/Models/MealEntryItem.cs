namespace Rabbit.Api.Models;

/// <summary>
/// One food eaten, from a meal entry's items: an index of MealEntries.ItemsJson so foods can be found and compared
/// across meals ("every time I ate this", including inside combinations). Derived, never edited directly: the
/// server rebuilds a meal's rows whenever the meal is saved and removes them when it's deleted
/// (Services/Meals/MealItems). The meal entry document stays the record, with its history in RecordRevisions.
/// Quick entries have no items, so no rows.
/// </summary>
public class MealEntryItem {
    public long ID { get; set; }

    /// <summary>The meal entry's app ID (MealEntries.MealEntryID).</summary>
    public string MealEntryID { get; set; } = string.Empty;

    /// <summary>Its place in the meal's items, from 0.</summary>
    public int Position { get; set; }

    /// <summary>The item's own ID in the meal.</summary>
    public string? ItemID { get; set; }

    /// <summary>The catalogue food it was logged from (Foods.FoodID), when it was.</summary>
    public string? FoodID { get; set; }

    public string Name { get; set; } = string.Empty;
    public string? Brand { get; set; }

    /// <summary>How much was eaten: an amount of a unit (g, ml, serving...), with the serving's label for servings.</summary>
    public double? QuantityAmount { get; set; }
    public string? QuantityUnit { get; set; }
    public string? ServingLabel { get; set; }

    /// <summary>Carbohydrate in what was eaten (null when unknown, never 0 for unknown).</summary>
    public double? CarbohydrateGrams { get; set; }

    /// <summary>The meal's time and saved meal (recipe), copied for querying.</summary>
    public long TimestampUnixMs { get; set; }
    public string? SavedMealID { get; set; }
}

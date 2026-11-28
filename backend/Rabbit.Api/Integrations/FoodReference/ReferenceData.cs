namespace Rabbit.Api.Integrations.FoodReference;

/*
 * Reference foods: published nutrition datasets (FSANZ's AUSNUT 2023, and AFCD Release 3 beside it) converted into
 * Rabbit's food document shape, searched on the server and copied into the app's catalogue when added. See the
 * project's australian-food-database.md. Values are kept as published; the mappings below only choose which published
 * column becomes which Rabbit nutrient code.
 */

/// <summary>Who published a dataset, which release it is, and how it must be credited.</summary>
public sealed record ReferenceSourceInfo(
    string Provider,
    string Name,
    string Release,
    string Attribution,
    string Licence,
    string LicenceUrl) {
    /// <summary>AUSNUT, for a release named as FSANZ names it ("AUSNUT 2023"). The provider id stays "ausnut" across releases.</summary>
    public static ReferenceSourceInfo Ausnut(string release) => new(
        Provider: "ausnut",
        Name: release,
        Release: release,
        Attribution: $"Nutrient data: Food Standards Australia New Zealand, {release}, licensed under CC BY 4.0. " +
                     "Rabbit is not endorsed by FSANZ.",
        Licence: "CC BY 4.0",
        LicenceUrl: "https://creativecommons.org/licenses/by/4.0/");

    public static readonly ReferenceSourceInfo Ausnut2023 = Ausnut("AUSNUT 2023");

    /// <summary>
    /// The Australian Food Composition Database, for a release named as FSANZ names its files ("AFCD Release 3"). The
    /// provider id stays "afcd" across releases.
    /// </summary>
    public static ReferenceSourceInfo Afcd(string release) => new(
        Provider: "afcd",
        Name: release,
        Release: release,
        Attribution: $"Nutrient data: Food Standards Australia New Zealand, Australian Food Composition Database ({release}), " +
                     "licensed under CC BY 4.0. Rabbit is not endorsed by FSANZ.",
        Licence: "CC BY 4.0",
        LicenceUrl: "https://creativecommons.org/licenses/by/4.0/");

    public static readonly ReferenceSourceInfo Afcd3 = Afcd("AFCD Release 3");
}

/// <summary>One published food, converted.</summary>
public sealed record ReferenceFood(
    string Key,
    long? SurveyId,
    string Name,
    string? Description,
    string Derivation,
    string? Classification,
    string? FoodGroup,
    // Rabbit nutrient codes → values per 100 g, in mapping order.
    IReadOnlyList<KeyValuePair<string, double>> Nutrients,
    // Every published value, mapped or not, exactly as given (blanks left out).
    IReadOnlyList<RawNutrient> Raw,
    IReadOnlyList<ReferenceMeasure> Measures) {
    public double? Nutrient(string code) {
        foreach (KeyValuePair<string, double> pair in Nutrients) {
            if (pair.Key == code) return pair.Value;
        }
        return null;
    }
}

/// <summary>A published value: the column's name and unit as published, and the value per 100 g.</summary>
public sealed record RawNutrient(string Name, string Unit, double Value);

/// <summary>
/// A published measure. <see cref="Kind"/> is "portion" (a named amount with its gram weight, which becomes a serving)
/// or "density" (grams per millilitre, kept but never used for conversions). <see cref="Volume"/> is as published:
/// millilitres for a portion (0 when it isn't a volume), 1 or 0 for a density.
/// </summary>
public sealed record ReferenceMeasure(long? MeasureId, string Kind, string Label, double Grams, double? Volume);

/// <summary>A converted dataset and what was wrong with it.</summary>
public sealed record ReferenceDataset(
    ReferenceSourceInfo Source,
    IReadOnlyList<ReferenceFood> Foods,
    // Problems that must stop the dataset being used (missing columns, invalid values, …).
    IReadOnlyList<string> Problems,
    // Things worth reporting that don't make the data wrong.
    IReadOnlyList<string> Warnings);

/// <summary>Which published column becomes which Rabbit nutrient code.</summary>
public sealed record NutrientMapping(string Code, string Column);

/// <summary>
/// How one dataset's columns become Rabbit's codes: the mapped columns, plus the two carbohydrate columns (with and
/// without sugar alcohols, whose difference is <see cref="AusnutMapping.SugarAlcohols"/>) and the two energy columns
/// (with and without fibre, checked against each other). Every dataset maps to the same codes.
/// </summary>
public sealed record ReferenceMapping(
    IReadOnlyList<NutrientMapping> Columns,
    string CarbohydrateWithSugarAlcohols,
    string CarbohydrateWithoutSugarAlcohols,
    string EnergyWithFibre,
    string EnergyWithoutFibre);

public static class AusnutMapping {
    public const string CarbohydrateWithSugarAlcohols = "Available carbohydrate, with sugar alcohols (g)";
    public const string CarbohydrateWithoutSugarAlcohols = "Available carbohydrate, without sugar alcohols (g)";
    public const string EnergyWithFibre = "Energy with dietary fibre (kJ)";
    public const string EnergyWithoutFibre = "Energy without dietary fibre (kJ)";

    /// <summary>The code derived as carbohydrate with minus without sugar alcohols.</summary>
    public const string SugarAlcohols = "sugar_alcohols";

    /// <summary>
    /// Published columns → Rabbit codes. Carbohydrate is FSANZ's available carbohydrate *with* sugar alcohols
    /// (sorbitol, mannitol, maltitol, glycerol; decided 18 Oct 2026); <see cref="SugarAlcohols"/> is stored beside it
    /// so the figure without them is always carbohydrate − sugar_alcohols. Both definitions exclude fibre, so the
    /// basis is "available".
    /// </summary>
    public static readonly IReadOnlyList<NutrientMapping> Columns = [
        new("energy_kj", EnergyWithFibre),
        new("protein", "Protein (g)"),
        new("fat", "Total fat (g)"),
        new("saturated_fat", "Total saturated fat (g)"),
        new("carbohydrate", CarbohydrateWithSugarAlcohols),
        new("sugars", "Total sugars (g)"),
        new("fibre", "Dietary fibre (g)"),
        new("sodium_mg", "Sodium (Na) (mg)"),
        new("starch", "Starch (g)"),
        new("alcohol", "Alcohol (g)"),
        new("added_sugars", "Added sugars (g)"),
        new("free_sugars", "Free sugars (g)"),
        new("caffeine_mg", "Caffeine (mg)"),
    ];

    /// <summary>Columns read for checks but not mapped to a code of their own.</summary>
    public static readonly IReadOnlyList<string> CheckedColumns = [CarbohydrateWithoutSugarAlcohols, EnergyWithoutFibre];

    public static readonly ReferenceMapping Mapping = new(
        Columns, CarbohydrateWithSugarAlcohols, CarbohydrateWithoutSugarAlcohols, EnergyWithFibre, EnergyWithoutFibre);
}

/// <summary>
/// AFCD's names for the same columns (checked against Release 3's per-100 g nutrient profiles on 19 Oct 2026). Its
/// energy is "equated", its fat and fibre are named the other way round, and saturated fat is the equated sum of the
/// saturated fatty acids in grams (it also has a % of total fatty acids column, which isn't used). The two
/// carbohydrate columns and the codes are the same as AUSNUT's.
/// </summary>
public static class AfcdMapping {
    public const string EnergyWithFibre = "Energy with dietary fibre, equated (kJ)";
    public const string EnergyWithoutFibre = "Energy, without dietary fibre, equated (kJ)";

    public static readonly IReadOnlyList<NutrientMapping> Columns = [
        new("energy_kj", EnergyWithFibre),
        new("protein", "Protein (g)"),
        new("fat", "Fat, total (g)"),
        new("saturated_fat", "Total saturated fatty acids, equated (g)"),
        new("carbohydrate", AusnutMapping.CarbohydrateWithSugarAlcohols),
        new("sugars", "Total sugars (g)"),
        new("fibre", "Total dietary fibre (g)"),
        new("sodium_mg", "Sodium (Na) (mg)"),
        new("starch", "Starch (g)"),
        new("alcohol", "Alcohol (g)"),
        new("added_sugars", "Added sugars (g)"),
        new("free_sugars", "Free sugars (g)"),
        new("caffeine_mg", "Caffeine (mg)"),
    ];

    public static readonly ReferenceMapping Mapping = new(
        Columns,
        AusnutMapping.CarbohydrateWithSugarAlcohols,
        AusnutMapping.CarbohydrateWithoutSugarAlcohols,
        EnergyWithFibre,
        EnergyWithoutFibre);
}

namespace Rabbit.Api.Integrations.FoodReference;

/// <summary>
/// Checks a converted dataset before it's used: enough foods, every food complete and internally consistent, and a
/// few well-known foods within broad ranges. The ranges are deliberately wide so FSANZ's corrections pass; they're
/// there to catch a column that moved or changed meaning, not to second-guess the data.
/// </summary>
public static class ReferenceValidator {
    /// <summary>A known food and the ranges its carbohydrate and energy (per 100 g) must fall in.</summary>
    public sealed record KnownFood(string Key, string Name, double CarbohydrateMin, double CarbohydrateMax, double EnergyMin, double EnergyMax);

    /// <param name="Mapping">Whose column names the energy check reads (AUSNUT's when null).</param>
    public sealed record Options(int MinimumFoods, IReadOnlyList<KnownFood> KnownFoods, ReferenceMapping? Mapping = null) {
        private static readonly KnownFood[] Staples = [
            new("F001463", "Bread, white, commercial", 35, 55, 900, 1200),
            new("F005634", "Milk, cow, fluid, regular fat (~3.5%)", 3, 6, 200, 330),
            new("F000091", "Apple, fuji, unpeeled, raw", 9, 16, 180, 300),
            new("F000262", "Banana, cavendish, peeled, raw", 15, 25, 300, 480),
            new("F008402", "Soft drink, cola flavour", 9, 14, 150, 260),
        ];

        /// <summary>For AUSNUT 2023 (3,741 foods when checked on 18 Oct 2026).</summary>
        public static readonly Options Ausnut2023 = new(3000, Staples, AusnutMapping.Mapping);

        /// <summary>
        /// For AFCD Release 3 (1,588 foods when checked on 19 Oct 2026): the same five foods (AFCD has them, with the
        /// same values), plus two only AFCD has.
        /// </summary>
        public static readonly Options Afcd3 = new(1300, [
            .. Staples,
            new("F000564", "Beef, diced, untrimmed, raw", 0, 2, 450, 800),
            new("F000446", "Bean, mung, whole, dried, uncooked", 35, 50, 1150, 1450),
        ], AfcdMapping.Mapping);
    }

    /// <summary>Every problem found, including the importer's; empty when the dataset can be used.</summary>
    public static List<string> Validate(ReferenceDataset dataset, Options options) {
        List<string> problems = [.. dataset.Problems];

        if (dataset.Foods.Count < options.MinimumFoods)
            problems.Add($"Only {dataset.Foods.Count} foods were read; at least {options.MinimumFoods} were expected.");

        Dictionary<string, ReferenceFood> byKey = new(StringComparer.Ordinal);
        foreach (ReferenceFood food in dataset.Foods) {
            if (!byKey.TryAdd(food.Key, food)) problems.Add($"{food.Key} appears more than once.");
        }

        ReferenceMapping columns = options.Mapping ?? AusnutMapping.Mapping;
        int inconsistent = 0;
        foreach (ReferenceFood food in dataset.Foods) {
            foreach (NutrientMapping mapping in columns.Columns) {
                if (food.Nutrient(mapping.Code) is null) problems.Add($"{food.Key} has no value for {mapping.Code}.");
            }
            if (food.Nutrient(AusnutMapping.SugarAlcohols) is null) problems.Add($"{food.Key} has no value for sugar_alcohols.");

            // Energy with fibre adds fibre's energy, so it can't be lower than without (allowing for rounding).
            double? withFibre = Raw(food, columns.EnergyWithFibre);
            double? withoutFibre = Raw(food, columns.EnergyWithoutFibre);
            if (withFibre is { } a && withoutFibre is { } b && a < b - 1 && ++inconsistent <= 20)
                problems.Add($"{food.Key}: energy with fibre ({a} kJ) is below energy without fibre ({b} kJ).");

            foreach (ReferenceMeasure measure in food.Measures) {
                if (!(measure.Grams > 0) || !double.IsFinite(measure.Grams))
                    problems.Add($"{food.Key}: the measure '{measure.Label}' has no positive gram amount.");
            }
        }

        foreach (KnownFood known in options.KnownFoods) {
            if (!byKey.TryGetValue(known.Key, out ReferenceFood? food)) {
                problems.Add($"The check food {known.Key} ({known.Name}) is missing.");
                continue;
            }
            double? carbohydrate = food.Nutrient("carbohydrate");
            double? energy = food.Nutrient("energy_kj");
            if (carbohydrate is not { } c || c < known.CarbohydrateMin || c > known.CarbohydrateMax)
                problems.Add($"The check food {known.Key} ({known.Name}) has carbohydrate {carbohydrate?.ToString() ?? "missing"} g/100 g; " +
                             $"expected {known.CarbohydrateMin}–{known.CarbohydrateMax}.");
            if (energy is not { } e || e < known.EnergyMin || e > known.EnergyMax)
                problems.Add($"The check food {known.Key} ({known.Name}) has energy {energy?.ToString() ?? "missing"} kJ/100 g; " +
                             $"expected {known.EnergyMin}–{known.EnergyMax}.");
        }

        return problems;
    }

    private static double? Raw(ReferenceFood food, string column) {
        string header = AusnutImporter.Normalise(column);
        foreach (RawNutrient raw in food.Raw) {
            if (string.Equals($"{raw.Name} ({raw.Unit})", header, StringComparison.OrdinalIgnoreCase)) return raw.Value;
        }
        return null;
    }
}

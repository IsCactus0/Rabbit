using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

public class AusnutImporterTests {
    private static readonly Lazy<ReferenceDataset> Dataset = new(Fixtures.Import);

    private static ReferenceFood Food(string key) => Dataset.Value.Foods.Single(x => x.Key == key);

    [Fact]
    public void Reads_every_fixture_food_without_problems() {
        ReferenceDataset dataset = Dataset.Value;
        Assert.Empty(dataset.Problems);
        Assert.Empty(dataset.Warnings);
        Assert.Equal(Fixtures.FoodCount, dataset.Foods.Count);
    }

    [Fact]
    public void Maps_published_columns_to_rabbit_codes() {
        ReferenceFood bread = Food("F001463");
        Assert.Equal("Bread, white, commercial", bread.Name);
        Assert.Equal(1050, bread.Nutrient("energy_kj"));
        Assert.Equal(46.2, bread.Nutrient("carbohydrate"));
        Assert.Equal(3.2, bread.Nutrient("fibre"));
        Assert.Equal(0, bread.Nutrient("sugar_alcohols"));
        Assert.Equal(
            new[] { "energy_kj", "protein", "fat", "saturated_fat", "carbohydrate", "sugars", "fibre", "sodium_mg", "starch", "alcohol",
             "added_sugars", "free_sugars", "caffeine_mg", "sugar_alcohols" },
            bread.Nutrients.Select(x => x.Key));
    }

    [Theory]
    [InlineData("F010242", 78.8, 78.8)] // Marshmallow, no added sugar: 78.8 g with sugar alcohols, 0 without.
    [InlineData("F007494", 45, 12.7)] // Prune: natural sorbitol.
    [InlineData("F010138", 47.6, 35)] // Chocolate, milk, no added sugar.
    [InlineData("F000091", 12.5, 0.4)] // Apple, fuji.
    public void Carbohydrate_includes_sugar_alcohols_and_keeps_them_separately(string key, double carbohydrate, double sugarAlcohols) {
        ReferenceFood food = Food(key);
        Assert.Equal(carbohydrate, food.Nutrient("carbohydrate"));
        Assert.Equal(sugarAlcohols, food.Nutrient("sugar_alcohols")!.Value, precision: 3);
    }

    [Fact]
    public void Keeps_every_published_value_raw() {
        ReferenceFood bread = Food("F001463");
        Assert.Equal(58, bread.Raw.Count);
        Assert.Contains(bread.Raw, x => x is { Name: "Available carbohydrate, without sugar alcohols", Unit: "g", Value: 46.2 });
        Assert.Contains(bread.Raw, x => x is { Name: "Calcium (Ca)", Unit: "mg" });
    }

    [Fact]
    public void Reads_details_and_food_groups() {
        ReferenceFood cola = Food("F008402");
        Assert.Equal(11603001, cola.SurveyId);
        Assert.Equal("11603", cola.Classification);
        Assert.Equal("Soft drinks, cola", cola.FoodGroup);
        Assert.False(string.IsNullOrWhiteSpace(cola.Description));
    }

    [Fact]
    public void Trims_and_collapses_spacing_in_names() =>
        Assert.Equal("Chocolate, milk, no added sugar", Food("F010138").Name);

    [Fact]
    public void Turns_measures_into_portions_and_keeps_densities_apart() {
        ReferenceFood milk = Food("F005634");
        (string, string, double)[] expected = [
            ("density", "density", 1.03),
            ("portion", "1 bottle, small (300 mL)", 309),
            ("portion", "1 carton, small (150 mL; Devondale)", 154.5),
            ("portion", "1 cup (250 mL)", 257.5),
        ];
        Assert.Equal(expected, milk.Measures.Select(x => (x.Kind, x.Label, x.Grams)));

        ReferenceFood bread = Food("F001463");
        Assert.Contains(bread.Measures, x => x is { Kind: "portion", Label: "1 slice, regular", Grams: 33 });
        Assert.Contains(bread.Measures, x => x is {
            Kind: "portion", Label: "1 slice, thick (Abbotts Village, Helgas, Lawson's & Woolworth's Country Loaf)", Grams: 45,
        });
    }

    [Theory]
    [InlineData("millilitres", "500", null, null, 500d, "500 mL")]
    [InlineData("can", null, null, null, 375d, "1 can (375 mL)")]
    [InlineData("slice", "regular", null, null, 0d, "1 slice, regular")]
    [InlineData("carton", "small", null, "Devondale", 150d, "1 carton, small (150 mL; Devondale)")]
    [InlineData("biscuit", "jumbo", "bakery", null, null, "1 biscuit, jumbo, bakery")]
    public void Portion_labels(string d1, string? d2, string? d3, string? d4, double? volume, string expected) =>
        Assert.Equal(expected, AusnutImporter.PortionLabel(d1, d2, d3, d4, volume));

    [Fact]
    public void The_wrong_file_is_reported_not_guessed() {
        // The measures workbook where the nutrient profiles should be: it has food keys but no nutrient columns.
        ReferenceDataset dataset = Fixtures.Import(Fixtures.Details, Fixtures.Measures, Fixtures.Measures);
        Assert.Empty(dataset.Foods);
        Assert.Contains(dataset.Problems, x => x.Contains("'Available carbohydrate, with sugar alcohols (g)' is missing"));
    }
}

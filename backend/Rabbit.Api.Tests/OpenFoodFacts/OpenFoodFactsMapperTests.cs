using System.Text.Json;
using System.Text.Json.Nodes;
using Rabbit.Api.Integrations.FoodReference;
using Rabbit.Api.Integrations.OpenFoodFacts;

namespace Rabbit.Api.Tests.OpenFoodFacts;

/// <summary>
/// Real Open Food Facts records (trimmed to the fields Rabbit asks for): Arnott's Kingston (a serving, a 200 g pack,
/// and placeholder zeros), Powerade (per 100 mL, a 750 mL bottle, no sodium) and Vegemite (no servings, and listed as
/// sold in France only).
/// </summary>
public class OpenFoodFactsMapperTests {
    internal static string Folder => Path.Combine(AppContext.BaseDirectory, "Fixtures", "OpenFoodFacts");

    private static OpenFoodFactsFood Map(string code) {
        using JsonDocument document = JsonDocument.Parse(File.ReadAllText(Path.Combine(Folder, code + ".json")));
        return OpenFoodFactsMapper.Map(code, document.RootElement.GetProperty("product"));
    }

    private static JsonNode Values(OpenFoodFactsFood food) => food.Detail!.Food["facts"]!["values"]!;

    private static (string? Label, double? Amount, string? Unit)[] Servings(OpenFoodFactsFood food) =>
        food.Detail!.Food["servings"]!.AsArray()
            .Select(x => ((string?)x!["label"], (double?)x["amount"], (string?)x["unit"])).ToArray();

    [Fact]
    public void A_biscuit_maps_its_label_and_skips_placeholder_zeros() {
        OpenFoodFactsFood kingston = Map("9310072002095");

        Assert.Equal(("Arnott's Kingston Biscuits 200G", "Arnott's"), (kingston.Name, kingston.Brand));
        Assert.Equal(("off", "9310072002095", "Biscuits"), (kingston.Detail!.Provider, kingston.Detail.Key, kingston.Detail.FoodGroup));
        Assert.Equal("ODbL 1.0", kingston.Detail.Licence);
        Assert.Contains("Open Food Facts contributors", kingston.Detail.Attribution);

        JsonNode facts = kingston.Detail.Food["facts"]!;
        Assert.Equal(100.0, (double?)facts["perAmount"]);
        Assert.Equal(("g", "available"), ((string?)facts["perUnit"], (string?)facts["carbBasis"]));

        JsonNode values = Values(kingston);
        Assert.Equal(2078.73, (double?)values["energy_kj"]);
        Assert.Equal(63.9, (double?)values["carbohydrate"]);
        Assert.Equal(43.602, (double?)values["sugars"]);
        Assert.Equal(24.1, (double?)values["fat"]);
        Assert.Equal(16.504, (double?)values["saturated_fat"]);
        Assert.Equal(4.51, (double?)values["protein"]);
        Assert.Equal(3.008, (double?)values["fibre"]);
        Assert.Equal(549.0, (double?)values["sodium_mg"]);
        // 0 starch, caffeine and added sugar there are placeholders: unknown, not 0.
        Assert.Equal(new[] { "energy_kj", "protein", "fat", "saturated_fat", "carbohydrate", "sugars", "fibre", "sodium_mg" },
            values.AsObject().Select(x => x.Key));

        Assert.Equal(new (string?, double?, string?)[] { ("1 buscuit (13.3 g)", 13.3, "g"), ("Whole pack (200 g)", 200.0, "g") },
            Servings(kingston));

        JsonNode source = kingston.Detail.Food["source"]!;
        Assert.Equal(("import", "Open Food Facts", "9310072002095"),
            ((string?)source["type"], (string?)source["provider"], (string?)source["externalId"]));
    }

    [Fact]
    public void Every_per_100_value_is_kept_as_published_except_scores_and_estimates() {
        OpenFoodFactsFood kingston = Map("9310072002095");

        PublishedNutrients published = Assert.Single(kingston.Detail!.Published);
        Assert.Equal(("off", "Open Food Facts"), (published.Provider, published.Source));
        IReadOnlyList<PublishedValue> values = published.Values;
        Assert.Contains(values, x => x is { Name: "sodium", Unit: "g", Value: 0.549 });
        Assert.Contains(values, x => x is { Name: "energy-kcal", Unit: "kcal" });
        Assert.Contains(values, x => x is { Name: "starch", Value: 0.0 });
        Assert.DoesNotContain(values, x => x.Name.StartsWith("nova", StringComparison.Ordinal));
        Assert.DoesNotContain(values, x => x.Name.StartsWith("fruits-vegetables", StringComparison.Ordinal));
    }

    [Fact]
    public void A_drink_is_per_100_mL_with_its_bottle() {
        OpenFoodFactsFood powerade = Map("9300675024235");

        Assert.Equal(("Powerade Mountain Blast", "Coca-Cola"), (powerade.Name, powerade.Brand));
        Assert.Equal("ml", (string?)powerade.Detail!.Food["facts"]!["perUnit"]);
        Assert.Equal(105.0, (double?)Values(powerade)["energy_kj"]);
        Assert.Equal(5.8, (double?)Values(powerade)["carbohydrate"]);
        Assert.Null(Values(powerade)["sodium_mg"]); // Not on the record: unknown.
        Assert.Equal(new (string?, double?, string?)[] { ("Whole pack (750 mL)", 750.0, "ml") }, Servings(powerade));
    }

    [Fact]
    public void An_Australian_barcode_means_available_carbohydrate_wherever_it_is_listed_as_sold() {
        OpenFoodFactsFood vegemite = Map("9300650658516");

        Assert.Equal("available", (string?)vegemite.Detail!.Food["facts"]!["carbBasis"]);
        Assert.Equal(798.0, (double?)Values(vegemite)["energy_kj"]);
        Assert.Equal(3450.0, (double?)Values(vegemite)["sodium_mg"]);
        Assert.Equal("Yeast extract spreads", vegemite.Detail.FoodGroup);
        Assert.Empty(Servings(vegemite));
    }

    [Theory]
    [InlineData("0012345678905", new[] { "en:united-states" }, "total")]
    [InlineData("0012345678905", new[] { "en:united-states", "en:canada" }, "total")]
    [InlineData("0012345678905", new[] { "en:united-states", "en:australia" }, "available")]
    [InlineData("5000112637922", new[] { "en:united-kingdom" }, "unspecified")]
    [InlineData("5000112637922", new string[0], "unspecified")]
    [InlineData("9400547000005", new string[0], "available")]
    public void Carbohydrate_basis_follows_the_barcode_or_where_its_sold(string code, string[] countries, string expected) =>
        Assert.Equal(expected, OpenFoodFactsMapper.CarbohydrateBasis(code, countries));

    [Fact]
    public void Energy_comes_from_kcal_when_kJ_is_missing() {
        OpenFoodFactsFood food = MapJson("""
            { "product_name": "Test", "nutriments": { "energy-kcal_100g": 100, "carbohydrates_100g": "12.5" } }
            """);
        Assert.Equal(418.4, (double?)Values(food)["energy_kj"]);
        Assert.Equal(12.5, (double?)Values(food)["carbohydrate"]); // Numbers as strings are read too.
    }

    [Fact]
    public void A_product_without_nutrition_keeps_its_name_and_brand_but_no_food() {
        OpenFoodFactsFood food = MapJson("""
            { "product_name": "  Mystery   Crackers ", "brands": " , Acme, Other", "nutriments": { "salt_100g": 1 } }
            """);
        Assert.Null(food.Detail);
        Assert.Equal(("Mystery Crackers", "Acme"), (food.Name, food.Brand));

        OpenFoodFactsFood nameless = MapJson("""{ "product_name": "" }""");
        Assert.Equal("Product 9310072000527", nameless.Name);
        Assert.Null(nameless.Brand);
    }

    [Fact]
    public void A_serving_in_other_units_than_the_values_is_left_out() {
        OpenFoodFactsFood food = MapJson("""
            { "product_name": "Juice", "nutrition_data_per": "100ml",
              "serving_quantity": 30, "serving_quantity_unit": "g", "serving_size": "30 g",
              "product_quantity": 1, "product_quantity_unit": "l",
              "nutriments": { "carbohydrates_100g": 10 } }
            """);
        Assert.Empty(Servings(food));
    }

    private static OpenFoodFactsFood MapJson(string json) {
        using JsonDocument document = JsonDocument.Parse(json);
        return OpenFoodFactsMapper.Map("9310072000527", document.RootElement);
    }
}

public class BarcodeTests {
    [Theory]
    [InlineData("9310072002095", "9310072002095")]
    [InlineData(" 9310072002095 ", "9310072002095")]
    [InlineData("012345678905", "0012345678905")]   // UPC-A as EAN-13.
    [InlineData("09310072002095", "9310072002095")] // GTIN-14 with a leading 0.
    [InlineData("96385074", "96385074")]            // EAN-8.
    [InlineData("9310072002096", null)]             // Wrong check digit.
    [InlineData("931007200209", null)]              // 12 digits, wrong check digit once padded.
    [InlineData("93100720020", null)]               // A length no GTIN has.
    [InlineData("93100720020a5", null)]
    [InlineData("../../etc", null)]
    [InlineData("", null)]
    [InlineData(null, null)]
    public void Barcodes_are_checked_and_put_in_one_form(string? scanned, string? expected) =>
        Assert.Equal(expected, Barcode.Normalise(scanned));

    [Theory]
    [InlineData("9310072002095", true)]
    [InlineData("9400547000005", true)]
    [InlineData("9500000000000", false)]
    [InlineData("0012345678905", false)]
    [InlineData("93100720", false)] // EAN-8 prefixes aren't countries.
    public void Australian_and_New_Zealand_barcodes_are_known_by_their_prefix(string code, bool expected) =>
        Assert.Equal(expected, Barcode.IsAustralianOrNewZealand(code));

    [Fact]
    public void The_user_agent_names_a_contact_only_when_one_is_set() {
        Assert.Equal("Rabbit/1.0 (personal nutrition app)", new OpenFoodFactsOptions().UserAgent);
        Assert.Equal("Rabbit/1.0 (personal nutrition app; me@example.com)",
            new OpenFoodFactsOptions { ContactEmail = " me@example.com " }.UserAgent);
    }
}

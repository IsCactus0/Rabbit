using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Integrations.OpenFoodFacts;

/// <summary>Product barcodes (GTINs) as scanned: checked and put in one form, so a code is looked up and cached once.</summary>
public static class Barcode {
    /// <summary>
    /// The barcode as 8, 13 or 14 digits, or null when it isn't a valid one: digits only, a 12-digit UPC-A as its
    /// 13-digit EAN form (a leading 0), a 14-digit GTIN with a leading 0 as its 13 digits, and the check digit right.
    /// </summary>
    public static string? Normalise(string? scanned) {
        string digits = scanned?.Trim() ?? string.Empty;
        if (digits.Length == 0 || !digits.All(char.IsAsciiDigit)) return null;
        if (digits.Length == 12) digits = "0" + digits;
        else if (digits.Length == 14 && digits[0] == '0') digits = digits[1..];
        return digits.Length is 8 or 13 or 14 && CheckDigitIsRight(digits) ? digits : null;
    }

    /// <summary>GS1's check: the data digits weighted 3, 1, 3, … from the right, and the last digit brings the sum to a multiple of 10.</summary>
    public static bool CheckDigitIsRight(string digits) {
        int sum = 0;
        for (int i = digits.Length - 2, weight = 3; i >= 0; i--, weight = 4 - weight) sum += (digits[i] - '0') * weight;
        return (10 - sum % 10) % 10 == digits[^1] - '0';
    }

    /// <summary>GS1 prefixes 930–939 are Australia's and 940–949 New Zealand's.</summary>
    public static bool IsAustralianOrNewZealand(string code) => code.Length == 13 && code[0] == '9' && code[1] is '3' or '4';
}

/// <summary>A product from Open Food Facts: the food (null when it has no nutrition) and what's known of it either way.</summary>
public sealed record OpenFoodFactsFood(ReferenceFoodDetail? Detail, string Name, string? Brand);

/// <summary>
/// Turns an Open Food Facts product into Rabbit's food document, in the same shape as the published datasets'
/// (provider "off", the barcode as its key), so the app shows and adds it the same way.
/// <list type="bullet">
/// <item>Values are per 100 g, or per 100 mL when the label gives them that way. Open Food Facts gives mass nutrients
/// in grams; sodium becomes mg.</item>
/// <item>The label nutrients map whenever they're there, 0 included. The extras (sugar alcohols as polyols, starch,
/// added sugars, caffeine) only when above 0: the database is crowd-sourced, and a 0 there is as often a placeholder
/// as a measurement (Arnott's Kingston has 0 starch, iron and vitamins). Alcohol is a % by volume there, so it isn't
/// mapped. Anything left out is unknown, never 0.</item>
/// <item>Carbohydrate is "available" for Australian and New Zealand labels (by the barcode's prefix, or where it's
/// sold) and "total" for US and Canadian ones; otherwise unspecified.</item>
/// <item>Servings: the label's serving size and the whole pack, when their weights (or volumes) are known.</item>
/// <item>Every per-100 value Open Food Facts has is kept as published, beside the document.</item>
/// </list>
/// </summary>
public static class OpenFoodFactsMapper {
    public const string Provider = "off";
    public const string Source = "Open Food Facts";
    public const string Licence = "ODbL 1.0";
    public const string LicenceUrl = "https://opendatacommons.org/licenses/odbl/1-0/";
    public const string Attribution =
        "Product data: Open Food Facts contributors (openfoodfacts.org), available under the Open Database License. " +
        "It's crowd-sourced: check it against the label.";

    /// <summary>Label nutrients: Rabbit code, Open Food Facts name, and what to multiply by.</summary>
    private static readonly (string Code, string Name, double Factor)[] LabelNutrients = [
        ("protein", "proteins", 1),
        ("fat", "fat", 1),
        ("saturated_fat", "saturated-fat", 1),
        ("carbohydrate", "carbohydrates", 1),
        ("sugars", "sugars", 1),
        ("fibre", "fiber", 1),
        ("sodium_mg", "sodium", 1000),
    ];

    /// <summary>Kept only when above 0 (see the class notes).</summary>
    private static readonly (string Code, string Name, double Factor)[] Extras = [
        ("sugar_alcohols", "polyols", 1),
        ("starch", "starch", 1),
        ("added_sugars", "added-sugars", 1),
        ("caffeine_mg", "caffeine", 1000),
    ];

    /// <summary>Per-100 values that aren't nutrients (scores and estimates), left out of the published values.</summary>
    private static readonly string[] NotNutrients = ["nova", "nutrition-score", "fruits-vegetables", "carbon-footprint", "ecoscore"];

    public static OpenFoodFactsFood Map(string code, JsonElement product) {
        string name = Clean(Text(product, "product_name")) ?? Clean(Text(product, "product_name_en")) ??
                      Clean(Text(product, "generic_name")) ?? $"Product {code}";
        string? brand = Text(product, "brands")?.Split(',').Select(Clean).FirstOrDefault(x => x is not null);
        JsonElement nutriments = product.TryGetProperty("nutriments", out JsonElement n) && n.ValueKind == JsonValueKind.Object ? n : default;

        JsonObject values = new();
        if (Energy(nutriments) is { } energy) values["energy_kj"] = energy;
        foreach ((string nutrient, string offName, double factor) in LabelNutrients) {
            if (PerHundred(nutriments, offName) is { } v) values[nutrient] = Round(v * factor);
        }
        foreach ((string nutrient, string offName, double factor) in Extras) {
            if (PerHundred(nutriments, offName) is double v && v > 0) values[nutrient] = Round(v * factor);
        }
        if (!values.ContainsKey("carbohydrate") && !values.ContainsKey("energy_kj")) return new OpenFoodFactsFood(null, name, brand);

        bool liquid = string.Equals(Text(product, "nutrition_data_per"), "100ml", StringComparison.OrdinalIgnoreCase);
        string unit = liquid ? "ml" : "g";
        JsonObject food = new() {
            ["name"] = name,
            ["brand"] = brand,
            ["facts"] = new JsonObject {
                ["v"] = 1,
                ["perAmount"] = 100.0,
                ["perUnit"] = unit,
                ["carbBasis"] = CarbohydrateBasis(code, Tags(product, "countries_tags")),
                ["values"] = values,
            },
            ["servings"] = Servings(product, unit),
            ["source"] = new JsonObject {
                ["type"] = "import",
                ["provider"] = Source,
                ["externalId"] = code,
                ["note"] = "Open Food Facts, crowd-sourced (ODbL)",
            },
        };

        ReferenceFoodDetail detail = new(
            Provider: Provider,
            Key: code,
            Name: name,
            Description: "Crowd-sourced from the product's label: check the values against the pack.",
            Derivation: "Crowd-sourced",
            FoodGroup: FoodGroup(Tags(product, "categories_tags")),
            Food: food,
            Attribution: Attribution,
            Licence: Licence,
            LicenceUrl: LicenceUrl,
            Published: [new PublishedNutrients(Provider, Source, Published(nutriments))]);
        return new OpenFoodFactsFood(detail, name, brand);
    }

    /// <summary>
    /// A product from a search, as a search result: its barcode, name, brand and carbohydrate per 100 g (or mL). Null
    /// when it has no usable barcode or name, or no carbohydrate or energy (adding it would give an empty food).
    /// </summary>
    public static ReferenceSearchResult? SearchResult(JsonElement product) {
        string? code = Barcode.Normalise(Text(product, "code"));
        if (code is null) return null;
        string? name = Clean(Text(product, "product_name")) ?? Clean(Text(product, "product_name_en")) ?? Clean(Text(product, "generic_name"));
        if (name is null) return null;
        JsonElement nutriments = product.TryGetProperty("nutriments", out JsonElement n) && n.ValueKind == JsonValueKind.Object ? n : default;
        double? carbohydrate = PerHundred(nutriments, "carbohydrates");
        if (carbohydrate is null && Energy(nutriments) is null) return null;
        bool liquid = string.Equals(Text(product, "nutrition_data_per"), "100ml", StringComparison.OrdinalIgnoreCase);
        return new ReferenceSearchResult(Provider, code, name, FoodGroup: null,
            CarbohydratePer100: carbohydrate is { } c ? Round(c) : null, ReferenceUnit: liquid ? "ml" : "g",
            ProviderLabel: Source, Brand: SearchBrand(product));
    }

    /// <summary>Where the product is sold, as Open Food Facts' country tags ("en:australia").</summary>
    public static IReadOnlyList<string> CountryTags(JsonElement product) => Tags(product, "countries_tags");

    /// <summary>
    /// "Arnott's, Campbell's" → "Arnott's". Search indexes may give brands as tags instead ("xx:arnott-s"), which are
    /// made readable ("Arnott's") as the best that can be done until the product itself is fetched.
    /// </summary>
    private static string? SearchBrand(JsonElement product) {
        if (Text(product, "brands") is { } text) return text.Split(',').Select(Clean).FirstOrDefault(x => x is not null);
        string? tag = Tags(product, "brands").Select(Clean).FirstOrDefault(x => x is not null);
        if (tag is null) return null;
        if (tag.Length > 3 && tag[2] == ':') tag = tag[3..];
        // Tags lose apostrophes: "arnott-s" was "Arnott's".
        string words = System.Text.RegularExpressions.Regex.Replace(tag, @"(?<=[a-z])-s(?=-|$)", "'s").Replace('-', ' ').Trim();
        return words.Length == 0 ? null : string.Join(' ', words.Split(' ', StringSplitOptions.RemoveEmptyEntries)
            .Select(w => char.ToUpperInvariant(w[0]) + w[1..]));
    }

    /// <summary>kJ per 100: as given, else from kcal (×4.184), else the plain energy value (which Open Food Facts keeps in kJ).</summary>
    private static double? Energy(JsonElement nutriments) =>
        PerHundred(nutriments, "energy-kj") is { } kj ? Round(kj)
        : PerHundred(nutriments, "energy-kcal") is { } kcal ? Round(kcal * 4.184)
        : PerHundred(nutriments, "energy") is { } energy ? Round(energy)
        : (double?)null;

    public static string CarbohydrateBasis(string code, IReadOnlyList<string> countries) =>
        Barcode.IsAustralianOrNewZealand(code) || countries.Any(x => x is "en:australia" or "en:new-zealand") ? "available"
        : countries.Count > 0 && countries.All(x => x is "en:united-states" or "en:canada") ? "total"
        : "unspecified";

    private static JsonArray Servings(JsonElement product, string unit) {
        string shown = unit == "ml" ? "mL" : "g";
        JsonArray servings = new();
        double? serving = Number(product, "serving_quantity");
        string servingUnit = Text(product, "serving_quantity_unit")?.Trim().ToLowerInvariant() ?? unit;
        if (serving is > 0 && servingUnit == unit) {
            servings.Add(new JsonObject {
                ["label"] = Clean(Text(product, "serving_size")) ?? $"1 serving ({Format(serving.Value)} {shown})",
                ["amount"] = serving.Value,
                ["unit"] = unit,
            });
        }
        double? pack = Number(product, "product_quantity");
        string packUnit = Text(product, "product_quantity_unit")?.Trim().ToLowerInvariant() ?? unit;
        if (pack is > 0 && packUnit == unit && pack != serving) {
            servings.Add(new JsonObject {
                ["label"] = $"Whole pack ({Format(pack.Value)} {shown})",
                ["amount"] = pack.Value,
                ["unit"] = unit,
            });
        }
        return servings;
    }

    /// <summary>The most specific category, readable: "en:biscuits" → "Biscuits".</summary>
    private static string? FoodGroup(IReadOnlyList<string> categories) {
        if (categories.Count == 0) return null;
        string tag = categories[^1];
        string words = (tag.Contains(':') ? tag[(tag.IndexOf(':') + 1)..] : tag).Replace('-', ' ').Trim();
        return words.Length == 0 ? null : char.ToUpperInvariant(words[0]) + words[1..];
    }

    private static List<PublishedValue> Published(JsonElement nutriments) {
        List<PublishedValue> values = [];
        if (nutriments.ValueKind != JsonValueKind.Object) return values;
        foreach (JsonProperty property in nutriments.EnumerateObject()) {
            if (!property.Name.EndsWith("_100g", StringComparison.Ordinal)) continue;
            string name = property.Name[..^5];
            if (NotNutrients.Any(x => name.StartsWith(x, StringComparison.Ordinal))) continue;
            if (NumberOf(property.Value) is not { } value) continue;
            string unit = name switch {
                "energy-kcal" => "kcal",
                "energy" or "energy-kj" => "kJ",
                "alcohol" => "% vol",
                _ => "g",
            };
            values.Add(new PublishedValue(name, unit, value));
        }
        return values;
    }

    // JSON helpers: Open Food Facts sometimes gives numbers as strings.

    private static double? PerHundred(JsonElement nutriments, string name) =>
        nutriments.ValueKind == JsonValueKind.Object && nutriments.TryGetProperty(name + "_100g", out JsonElement v) &&
        NumberOf(v) is { } d && d >= 0
            ? d
            : null;

    private static double? Number(JsonElement o, string name) =>
        o.ValueKind == JsonValueKind.Object && o.TryGetProperty(name, out JsonElement v) ? NumberOf(v) : null;

    private static double? NumberOf(JsonElement v) => v.ValueKind switch {
        JsonValueKind.Number when v.TryGetDouble(out double d) && double.IsFinite(d) => d,
        JsonValueKind.String when double.TryParse(v.GetString(), NumberStyles.Float, CultureInfo.InvariantCulture, out double d) && double.IsFinite(d) => d,
        _ => null,
    };

    private static string? Text(JsonElement o, string name) =>
        o.ValueKind == JsonValueKind.Object && o.TryGetProperty(name, out JsonElement v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;

    private static List<string> Tags(JsonElement o, string name) =>
        o.ValueKind == JsonValueKind.Object && o.TryGetProperty(name, out JsonElement v) && v.ValueKind == JsonValueKind.Array
            ? v.EnumerateArray().Where(x => x.ValueKind == JsonValueKind.String).Select(x => x.GetString()!).ToList()
            : [];

    private static string? Clean(string? text) =>
        string.IsNullOrWhiteSpace(text) ? null : string.Join(' ', text.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));

    private static double Round(double value) => Math.Round(value, 3);

    private static string Format(double value) => value.ToString("0.###", CultureInfo.InvariantCulture);
}

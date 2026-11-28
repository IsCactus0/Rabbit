using System.Globalization;

namespace Rabbit.Api.Integrations.FoodReference;

/// <summary>
/// Reads the Australian Food Composition Database (AFCD Release 3): its Food Details and Nutrient profiles workbooks,
/// into a <see cref="ReferenceDataset"/> in the same shape as AUSNUT's, with the same codes (<see cref="AfcdMapping"/>).
/// <list type="bullet">
/// <item>Nutrients come from the per-100 g sheet. The workbook also has a per-100 mL sheet for liquids, which is never
/// read: Rabbit's facts are per 100 g.</item>
/// <item>AFCD has no measures file. A liquid's published specific gravity (grams per mL) gives it two servings,
/// "100 mL" and "1 cup (250 mL)", so it can be logged by volume like AUSNUT's liquids. Other foods are in grams
/// only.</item>
/// <item>AFCD's details give a classification code but no food group name. Its codes are AUSNUT 2023's ("Groups align
/// with those used in the AUSNUT 2023 dataset"), so the names come from <c>foodGroups</c>: AUSNUT's code → name.</item>
/// <item>Unlike AUSNUT, AFCD leaves values it hasn't analysed blank. Blanks are left out of the raw values; every
/// mapped column is a core nutrient AFCD gives for every food, and a blank one is a problem.</item>
/// </list>
/// The other AFCD files (recipes, nutrient details, food group information, reference list) describe how the values
/// were derived and aren't needed.
/// </summary>
public static class AfcdImporter {
    private const string DetailsSheet = "Food details";
    private const string ProfilesSheet = "All solids & liquids per 100 g";

    /// <summary>The volumes a liquid gets as servings, with their labels (in AUSNUT's style).</summary>
    private static readonly (string Label, double Millilitres)[] LiquidServings = [("100 mL", 100), ("1 cup (250 mL)", 250)];

    public static ReferenceDataset Import(Stream details, Stream nutrients, ReferenceSourceInfo source,
        IReadOnlyDictionary<string, string>? foodGroups = null) {
        AusnutImporter.Report report = new();

        AusnutImporter.SheetTable? profiles = AusnutImporter.Open(nutrients, ProfilesSheet, report, PerHundredGrams);
        AusnutImporter.SheetTable? detailTable = AusnutImporter.Open(details, DetailsSheet, report);
        if (profiles is null || detailTable is null) return new ReferenceDataset(source, [], report.Problems, report.Warnings);

        (Dictionary<string, AusnutImporter.Details> foodDetails, Dictionary<string, List<ReferenceMeasure>> measures) =
            ReadDetails(detailTable, foodGroups, report);
        List<ReferenceFood> foods = AusnutImporter.ReadFoods(profiles, foodDetails, measures, AfcdMapping.Mapping, report);

        HashSet<string> keys = foods.Select(x => x.Key).ToHashSet(StringComparer.Ordinal);
        foreach (string key in foodDetails.Keys.Where(x => !keys.Contains(x)))
            report.Warning($"Food Details lists {key}, which has no nutrient profile.");
        if (foodGroups is not null) {
            int unnamed = foods.Count(x => x.FoodGroup is null);
            if (unnamed > 0) report.Warning($"{unnamed} AFCD food(s) have a classification AUSNUT doesn't name, so no food group.");
        }

        return new ReferenceDataset(source, foods, report.Problems, report.Warnings);
    }

    /// <summary>Never the per-100 mL sheet: everything Rabbit stores is per 100 g.</summary>
    private static bool PerHundredGrams(string sheet) =>
        !sheet.Contains("100 mL", StringComparison.OrdinalIgnoreCase) && !sheet.Contains("100mL", StringComparison.OrdinalIgnoreCase);

    private static (Dictionary<string, AusnutImporter.Details>, Dictionary<string, List<ReferenceMeasure>>) ReadDetails(
        AusnutImporter.SheetTable table, IReadOnlyDictionary<string, string>? foodGroups, AusnutImporter.Report report) {
        Dictionary<string, AusnutImporter.Details> details = new(StringComparer.Ordinal);
        Dictionary<string, List<ReferenceMeasure>> measures = new(StringComparer.Ordinal);
        int? classification = table.Column("Classification", report, required: false);
        int? description = table.Column("Food description", report, required: false);
        int? derivation = table.Column("Derivation", report, required: false);
        int? gravity = table.Column("Specific gravity", report, required: false);

        foreach (XlsxRow row in table.Rows) {
            string key = AusnutImporter.Text(row[table.KeyColumn])!;
            if (details.ContainsKey(key)) {
                report.Problem("details", $"Food Details lists {key} more than once.");
                continue;
            }
            string? code = classification is { } c ? AusnutImporter.Clean(AusnutImporter.Text(row[c])) : null;
            details[key] = new AusnutImporter.Details(
                SurveyId: null,
                Description: description is { } d ? AusnutImporter.Clean(AusnutImporter.Text(row[d])) : null,
                Derivation: derivation is { } v ? AusnutImporter.Clean(AusnutImporter.Text(row[v])) : null,
                Classification: code,
                FoodGroup: code is not null && foodGroups is not null && foodGroups.TryGetValue(code, out string? group) ? group : null);

            // 0 for solids; grams per mL for liquids.
            if (gravity is { } g && AusnutImporter.Number(row[g]) is { } perMillilitre && perMillilitre > 0 && double.IsFinite(perMillilitre)) {
                measures[key] = LiquidServings
                    .Select(x => new ReferenceMeasure(null, "portion", x.Label, Math.Round(perMillilitre * x.Millilitres, 3), x.Millilitres))
                    .Append(new ReferenceMeasure(null, "density", "density", perMillilitre, 1))
                    .ToList();
            }
        }
        return (details, measures);
    }

    /// <summary>AUSNUT's classification code → food group name, for naming AFCD's groups.</summary>
    public static Dictionary<string, string> FoodGroups(ReferenceDataset ausnut) {
        Dictionary<string, string> groups = new(StringComparer.Ordinal);
        foreach (ReferenceFood food in ausnut.Foods) {
            if (food.Classification is { } code && food.FoodGroup is { } name) groups.TryAdd(code, name);
        }
        return groups;
    }

    /// <summary>"AFCD Release 3" from a file name like "AFCD Release 3 - Food Details.xlsx", or null.</summary>
    public static string? ReleaseFromFileName(string fileName) {
        string words = AusnutDownloadPage.Words(fileName);
        string[] parts = words.Split(' ');
        int at = Array.IndexOf(parts, "afcd");
        return at >= 0 && at + 2 < parts.Length && parts[at + 1] == "release" &&
               int.TryParse(parts[at + 2], NumberStyles.None, CultureInfo.InvariantCulture, out int number)
            ? $"AFCD Release {number}"
            : null;
    }
}

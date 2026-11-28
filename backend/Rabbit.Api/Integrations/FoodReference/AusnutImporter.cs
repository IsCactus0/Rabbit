using System.Globalization;
using System.Text.RegularExpressions;

namespace Rabbit.Api.Integrations.FoodReference;

/// <summary>
/// Reads AUSNUT 2023's Food details, Food nutrient profiles and Food measures workbooks into a
/// <see cref="ReferenceDataset"/>. Sheets, header rows and columns are found by their text rather than their
/// position, because FSANZ revises the files (AFCD, for one, lists the same nutrients in a different order). Anything
/// that would make the data wrong is reported in <see cref="ReferenceDataset.Problems"/> instead of being guessed.
/// </summary>
public static partial class AusnutImporter {
    private const string KeyHeader = "Public food key";
    private const string ClassificationHeader = "2023 Food and dietary supplement classification";
    private const int MaxProblemsPerKind = 20;

    private static readonly HashSet<string> IdentityHeaders =
        new(["Survey ID", KeyHeader, "Derivation", "Food name"], StringComparer.OrdinalIgnoreCase);

    [GeneratedRegex(@"^F\d{6}$")]
    private static partial Regex KeyPattern();

    /// <summary>"Calcium (Ca) (mg)" → name "Calcium (Ca)", unit "mg".</summary>
    [GeneratedRegex(@"^(?<name>.+?)\s*\((?<unit>[^()]+)\)$")]
    private static partial Regex NutrientHeader();

    [GeneratedRegex(@"\s+")]
    private static partial Regex Whitespace();

    public static ReferenceDataset Import(Stream details, Stream nutrients, Stream measures) =>
        Import(details, nutrients, measures, ReferenceSourceInfo.Ausnut2023);

    public static ReferenceDataset Import(Stream details, Stream nutrients, Stream measures, ReferenceSourceInfo source) {
        Report report = new();

        SheetTable? profiles = Open(nutrients, "Food nutrient profiles", report);
        SheetTable? detailTable = Open(details, "Food details", report);
        SheetTable? measureTable = Open(measures, "Food measures", report);
        if (profiles is null || detailTable is null || measureTable is null)
            return new ReferenceDataset(source, [], report.Problems, report.Warnings);

        Dictionary<string, Details> foodDetails = ReadDetails(detailTable, report);
        Dictionary<string, List<ReferenceMeasure>> foodMeasures = ReadMeasures(measureTable, report);
        List<ReferenceFood> foods = ReadFoods(profiles, foodDetails, foodMeasures, AusnutMapping.Mapping, report);

        HashSet<string> keys = foods.Select(x => x.Key).ToHashSet(StringComparer.Ordinal);
        // FSANZ's own files have a few of these (4 in AUSNUT 2023); the measures are simply unused.
        foreach (string key in foodMeasures.Keys.Where(x => !keys.Contains(x)))
            report.Warning($"Food measures lists {key}, which has no nutrient profile; its measures were left out.");
        foreach (string key in foodDetails.Keys.Where(x => !keys.Contains(x)))
            report.Warning($"Food details lists {key}, which has no nutrient profile.");

        return new ReferenceDataset(source, foods, report.Problems, report.Warnings);
    }

    /// <summary>A food's row in a details workbook (AUSNUT's or AFCD's).</summary>
    internal sealed record Details(long? SurveyId, string? Description, string? Derivation, string? Classification, string? FoodGroup);

    private static Dictionary<string, Details> ReadDetails(SheetTable table, Report report) {
        Dictionary<string, Details> result = new(StringComparer.Ordinal);
        int? surveyId = table.Column("Survey ID", report, required: false);
        int? description = table.Column("Food description", report, required: false);
        int? derivation = table.Column("Derivation", report, required: false);

        // The classification spans two columns, named in the row under the header: "Code" and "Food group name".
        int? classification = table.Column(ClassificationHeader, report, required: false);
        int? code = null;
        int? group = null;
        if (classification is { } c) {
            if (string.Equals(Text(table.SubHeader?[c]), "Code", StringComparison.OrdinalIgnoreCase) &&
                string.Equals(Text(table.SubHeader?[c + 1]), "Food group name", StringComparison.OrdinalIgnoreCase)) {
                code = c;
                group = c + 1;
            } else {
                report.Warning($"Food details: '{ClassificationHeader}' no longer has Code and Food group name columns; food groups were left out.");
            }
        }

        foreach (XlsxRow row in table.Rows) {
            string key = Text(row[table.KeyColumn])!;
            if (result.ContainsKey(key)) {
                report.Problem("details", $"Food details lists {key} more than once.");
                continue;
            }
            result[key] = new Details(
                SurveyId: Integer(surveyId is { } s ? row[s] : null),
                Description: Clean(description is { } d ? Text(row[d]) : null),
                Derivation: Clean(derivation is { } v ? Text(row[v]) : null),
                Classification: code is { } k ? Text(row[k]) : null,
                FoodGroup: Clean(group is { } g ? Text(row[g]) : null));
        }
        return result;
    }

    private static Dictionary<string, List<ReferenceMeasure>> ReadMeasures(SheetTable table, Report report) {
        Dictionary<string, List<ReferenceMeasure>> result = new(StringComparer.Ordinal);
        int? measureId = table.Column("Measure ID", report, required: false);
        int? first = table.Column("Descriptor 1", report, required: true);
        int? second = table.Column("Descriptor 2", report, required: false);
        int? third = table.Column("Descriptor 3", report, required: false);
        int? fourth = table.Column("Descriptor 4", report, required: false);
        int? grams = table.Column("Gram amount", report, required: true);
        int? volume = table.Column("Volume", report, required: false);
        if (first is null || grams is null) return result;

        foreach (XlsxRow row in table.Rows) {
            string key = Text(row[table.KeyColumn])!;
            string? d1 = Clean(Text(row[first.Value]));
            double? g = Number(row[grams.Value]);
            if (d1 is null || g is not > 0 || !double.IsFinite(g.Value)) {
                report.Problem("measures", $"Food measures row {row.Number} ({key}) has no descriptor or no positive gram amount.");
                continue;
            }
            double? v = volume is { } vc ? Number(row[vc]) : null;
            string? d2 = second is { } c2 ? Clean(Text(row[c2])) : null;
            string? d3 = third is { } c3 ? Clean(Text(row[c3])) : null;
            string? d4 = fourth is { } c4 ? Clean(Text(row[c4])) : null;
            bool density = string.Equals(d1, "density", StringComparison.OrdinalIgnoreCase);
            ReferenceMeasure measure = new(
                MeasureId: measureId is { } m ? Integer(row[m]) : null,
                Kind: density ? "density" : "portion",
                Label: density ? Join(", ", d1, d2, d3) : PortionLabel(d1, d2, d3, d4, v),
                Grams: g.Value,
                Volume: v);
            if (!result.TryGetValue(key, out List<ReferenceMeasure>? list)) result[key] = list = [];
            list.Add(measure);
        }
        return result;
    }

    /// <summary>
    /// A serving label from a measure's descriptors: "1 slice, thick", "1 can (375 mL)", "500 mL",
    /// "1 carton, small (150 mL; Devondale)". Every measure is for one unit (FSANZ: "All measures are for one (1)
    /// unit"). Descriptor 4 names example products, so it goes in brackets.
    /// </summary>
    public static string PortionLabel(string d1, string? d2, string? d3, string? d4, double? volume) {
        bool millilitres = string.Equals(d1, "millilitres", StringComparison.OrdinalIgnoreCase);
        string label = millilitres && d2 is not null && double.TryParse(d2, NumberStyles.Float, CultureInfo.InvariantCulture, out _)
            ? $"{d2} mL"
            : "1 " + Join(", ", d1, d2, d3);
        List<string> notes = [];
        if (volume is > 0 && !millilitres) notes.Add($"{Format(volume.Value)} mL");
        if (d4 is not null) notes.Add(d4);
        return notes.Count > 0 ? $"{label} ({string.Join("; ", notes)})" : label;
    }

    /// <summary>
    /// Reads a nutrient profiles table (AUSNUT's or AFCD's, by <paramref name="mapping"/>) into foods, joining each to
    /// its details and measures. A food missing any mapped value is left out with a problem.
    /// </summary>
    internal static List<ReferenceFood> ReadFoods(
        SheetTable table,
        Dictionary<string, Details> details,
        Dictionary<string, List<ReferenceMeasure>> measures,
        ReferenceMapping mapping,
        Report report) {
        List<ReferenceFood> foods = [];
        int? name = table.Column("Food name", report, required: true);
        int? derivation = table.Column("Derivation", report, required: false);
        int? surveyId = table.Column("Survey ID", report, required: false);

        // Every nutrient column, as published.
        List<(int Column, string Name, string Unit)> published = [];
        for (int i = 0; i < table.Header.Count; i++) {
            string? header = table.Header[i];
            if (header is null || IdentityHeaders.Contains(header)) continue;
            Match match = NutrientHeader().Match(header);
            if (match.Success) published.Add((i, match.Groups["name"].Value, match.Groups["unit"].Value));
        }

        // The mapped columns must each be there exactly once.
        List<(string Code, int Column)> mapped = [];
        foreach (NutrientMapping m in mapping.Columns) {
            if (table.Column(m.Column, report, required: true) is { } column) mapped.Add((m.Code, column));
        }
        int? withAlcohols = table.Column(mapping.CarbohydrateWithSugarAlcohols, report, required: true);
        int? withoutAlcohols = table.Column(mapping.CarbohydrateWithoutSugarAlcohols, report, required: true);
        if (name is null || mapped.Count != mapping.Columns.Count || withAlcohols is null || withoutAlcohols is null)
            return foods;

        HashSet<string> seen = new(StringComparer.Ordinal);
        foreach (XlsxRow row in table.Rows) {
            string key = Text(row[table.KeyColumn])!;
            if (!seen.Add(key)) {
                report.Problem("keys", $"Food nutrient profiles lists {key} more than once.");
                continue;
            }
            string? foodName = Clean(Text(row[name.Value]));
            if (foodName is null) {
                report.Problem("names", $"{key} has no food name.");
                continue;
            }

            List<RawNutrient> raw = [];
            foreach ((int column, string nutrient, string unit) in published) {
                object? cell = row[column];
                if (cell is null || (cell is string blank && string.IsNullOrWhiteSpace(blank))) continue;
                if (Number(cell) is { } value && double.IsFinite(value)) {
                    raw.Add(new RawNutrient(nutrient, unit, value));
                } else {
                    report.Problem("values", $"{key}: '{nutrient} ({unit})' is '{cell}', not a number.");
                }
            }

            bool complete = true;
            List<KeyValuePair<string, double>> values = [];
            foreach ((string code, int column) in mapped) {
                double? value = Number(row[column]);
                if (value is not { } v || !double.IsFinite(v)) {
                    report.Problem("values", $"{key}: '{table.Header[column]}' is missing.");
                    complete = false;
                } else if (v < 0) {
                    report.Problem("values", $"{key}: '{table.Header[column]}' is negative ({Format(v)}).");
                    complete = false;
                } else {
                    values.Add(new(code, v));
                }
            }
            double? with = Number(row[withAlcohols.Value]);
            double? without = Number(row[withoutAlcohols.Value]);
            if (with is { } w && without is { } wo) {
                double difference = Math.Round(w - wo, 3);
                if (difference < -0.1)
                    report.Problem("consistency", $"{key}: carbohydrate with sugar alcohols ({Format(w)}) is below without ({Format(wo)}).");
                // Both are published, so the amount is known: 0 is a real 0 here.
                values.Add(new(AusnutMapping.SugarAlcohols, Math.Max(0, difference)));
            } else {
                complete = false;
            }
            if (!complete) continue;

            details.TryGetValue(key, out Details? d);
            if (d is null) report.Warning($"{key} has no row in Food details.");
            foods.Add(new ReferenceFood(
                Key: key,
                SurveyId: d?.SurveyId ?? Integer(surveyId is { } s ? row[s] : null),
                Name: foodName,
                Description: d?.Description,
                Derivation: Clean(derivation is { } dv ? Text(row[dv]) : null) ?? d?.Derivation ?? "Unknown",
                Classification: d?.Classification,
                FoodGroup: d?.FoodGroup,
                Nutrients: values,
                Raw: raw,
                Measures: measures.TryGetValue(key, out List<ReferenceMeasure>? m) ? m : []));
        }
        return foods;
    }

    /// <summary>
    /// The sheet holding the data: the first one (other than Contents, and passing <paramref name="accept"/> when
    /// given) with a "Public food key" header, preferring the expected name. Returns null, with a problem, when there's
    /// none.
    /// </summary>
    internal static SheetTable? Open(Stream stream, string file, Report report, Func<string, bool>? accept = null) {
        XlsxWorkbook workbook;
        try {
            workbook = XlsxWorkbook.Open(stream);
        } catch (InvalidDataException e) {
            report.Problem("files", $"{file}: {e.Message}");
            return null;
        }
        using (workbook) {
            IEnumerable<string> candidates = workbook.SheetNames
                .Where(x => !string.Equals(x, "Contents", StringComparison.OrdinalIgnoreCase) && (accept?.Invoke(x) ?? true))
                .OrderByDescending(x => string.Equals(x, file, StringComparison.OrdinalIgnoreCase));
            foreach (string sheet in candidates) {
                List<XlsxRow> rows = workbook.ReadRows(sheet).ToList();
                if (SheetTable.Find(rows, KeyHeader, KeyPattern()) is { } table) return table;
            }
        }
        report.Problem("files", $"{file}: no sheet has a '{KeyHeader}' column.");
        return null;
    }

    // Cell helpers.

    internal static string Normalise(string text) => Whitespace().Replace(text, " ").Trim();

    internal static string? Clean(string? text) =>
        string.IsNullOrWhiteSpace(text) ? null : Normalise(text);

    internal static string? Text(object? cell) => cell switch {
        null => null,
        string s => s,
        double d => d % 1 == 0 && Math.Abs(d) < 1e15
            ? ((long)d).ToString(CultureInfo.InvariantCulture)
            : d.ToString("R", CultureInfo.InvariantCulture),
        _ => Convert.ToString(cell, CultureInfo.InvariantCulture),
    };

    internal static double? Number(object? cell) => cell switch {
        double d => d,
        string s when double.TryParse(s.Trim(), NumberStyles.Float, CultureInfo.InvariantCulture, out double d) => d,
        _ => null,
    };

    internal static long? Integer(object? cell) =>
        Number(cell) is { } d && d % 1 == 0 && Math.Abs(d) < 1e15 ? (long)d : null;

    private static string Join(string separator, params string?[] parts) =>
        string.Join(separator, parts.Where(x => !string.IsNullOrWhiteSpace(x)));

    internal static string Format(double value) => value.ToString("0.###", CultureInfo.InvariantCulture);

    /// <summary>Problems (capped per kind, with a count of the rest) and warnings.</summary>
    internal sealed class Report {
        private readonly Dictionary<string, int> counts = new(StringComparer.Ordinal);
        private readonly List<string> problems = [];
        public List<string> Warnings { get; } = [];

        public List<string> Problems {
            get {
                List<string> result = [.. problems];
                foreach ((string kind, int count) in counts) {
                    if (count > MaxProblemsPerKind) result.Add($"…and {count - MaxProblemsPerKind} more {kind} problems.");
                }
                return result;
            }
        }

        public void Problem(string kind, string message) {
            int count = counts.TryGetValue(kind, out int c) ? c + 1 : 1;
            counts[kind] = count;
            if (count <= MaxProblemsPerKind) problems.Add(message);
        }

        public void Warning(string message) {
            if (Warnings.Count < 50) Warnings.Add(message);
        }
    }

    /// <summary>
    /// A table in a sheet: the header row (the first row with <c>keyHeader</c> in it), the row under it (FSANZ puts
    /// sub-headings there), and the data rows: every later row whose key column holds a food key.
    /// </summary>
    internal sealed class SheetTable {
        public required IReadOnlyList<string?> Header { get; init; }
        public required XlsxRow? SubHeader { get; init; }
        public required List<XlsxRow> Rows { get; init; }
        public required int KeyColumn { get; init; }

        public static SheetTable? Find(List<XlsxRow> rows, string keyHeader, Regex keyPattern) {
            for (int i = 0; i < rows.Count; i++) {
                List<string?> header = rows[i].Cells.Select(x => Text(x) is { } t ? Normalise(t) : null).ToList();
                int key = header.FindIndex(x => string.Equals(x, keyHeader, StringComparison.OrdinalIgnoreCase));
                if (key < 0) continue;
                List<XlsxRow> data = rows.Skip(i + 1)
                    .Where(r => Text(r[key]) is { } k && keyPattern.IsMatch(k.Trim()))
                    .Select(r => r[key] is string s && s != s.Trim() ? Trimmed(r, key) : r)
                    .ToList();
                return new SheetTable {
                    Header = header,
                    SubHeader = i + 1 < rows.Count ? rows[i + 1] : null,
                    Rows = data,
                    KeyColumn = key,
                };
            }
            return null;
        }

        private static XlsxRow Trimmed(XlsxRow row, int key) {
            object?[] cells = (object?[])row.Cells.Clone();
            cells[key] = ((string)cells[key]!).Trim();
            return row with { Cells = cells };
        }

        /// <summary>The column with this header (ignoring case and spacing), or null; more than one is a problem.</summary>
        public int? Column(string name, Report report, bool required) {
            string wanted = Normalise(name);
            List<int> matches = [];
            for (int i = 0; i < Header.Count; i++) {
                if (string.Equals(Header[i], wanted, StringComparison.OrdinalIgnoreCase)) matches.Add(i);
            }
            if (matches.Count == 1) return matches[0];
            if (matches.Count > 1) {
                report.Problem("columns", $"The column '{wanted}' appears {matches.Count} times.");
            } else if (required) {
                report.Problem("columns", $"The column '{wanted}' is missing.");
            }
            return null;
        }
    }
}

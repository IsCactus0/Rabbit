using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

/// <summary>
/// The fixture workbooks, real values: 10 AUSNUT 2023 foods (the five check foods plus edge cases), and 10 AFCD Release
/// 3 foods (the same five check foods, and five only AFCD has: raw beef, dried mung beans, a red wine (a liquid, with a
/// specific gravity), a pear with sugar alcohols, and a cake mix whose classification AUSNUT doesn't name). The AFCD
/// nutrient profiles workbook has its per-100 mL sheet first, to show it's never read.
/// </summary>
internal static class Fixtures {
    public static string Folder => Path.Combine(AppContext.BaseDirectory, "Fixtures");
    public static string Details => Path.Combine(Folder, "AUSNUT 2023 - Food details.xlsx");
    public static string Nutrients => Path.Combine(Folder, "AUSNUT 2023 - Food nutrient profiles.xlsx");
    public static string Measures => Path.Combine(Folder, "AUSNUT 2023 - Food measures.xlsx");

    public static string AfcdDetails => Path.Combine(Folder, "AFCD Release 3 - Food Details.xlsx");
    public static string AfcdNutrients => Path.Combine(Folder, "AFCD Release 3 - Nutrient profiles.xlsx");

    public const int FoodCount = 10;
    public const int AfcdFoodCount = 10;
    /// <summary>AFCD foods the AUSNUT fixture doesn't have.</summary>
    public const int AfcdOnlyCount = 5;

    public static readonly ReferenceValidator.Options Options =
        ReferenceValidator.Options.Ausnut2023 with { MinimumFoods = FoodCount };

    public static readonly ReferenceValidator.Options AfcdOptions =
        ReferenceValidator.Options.Afcd3 with { MinimumFoods = AfcdFoodCount };

    public static ReferenceDataset Import() => Import(Details, Nutrients, Measures);

    public static ReferenceDataset Import(string details, string nutrients, string measures) {
        using FileStream d = File.OpenRead(details);
        using FileStream n = File.OpenRead(nutrients);
        using FileStream m = File.OpenRead(measures);
        return AusnutImporter.Import(d, n, m);
    }

    public static ReferenceDataset ImportAfcd(IReadOnlyDictionary<string, string>? foodGroups = null) =>
        ImportAfcd(AfcdDetails, AfcdNutrients, foodGroups);

    public static ReferenceDataset ImportAfcd(string details, string nutrients, IReadOnlyDictionary<string, string>? foodGroups = null) {
        using FileStream d = File.OpenRead(details);
        using FileStream n = File.OpenRead(nutrients);
        return AfcdImporter.Import(d, n, ReferenceSourceInfo.Afcd3, foodGroups);
    }

    /// <summary>A fresh folder under the temp directory, deleted when disposed.</summary>
    public sealed class TemporaryFolder : IDisposable {
        public string Path { get; } = System.IO.Path.Combine(System.IO.Path.GetTempPath(), "rabbit-tests-" + Guid.NewGuid().ToString("N"));

        public TemporaryFolder() => Directory.CreateDirectory(Path);

        public void Dispose() {
            try {
                Directory.Delete(Path, recursive: true);
            } catch (IOException) {
                // A file still open on Windows; the temp folder is cleaned up eventually anyway.
            }
        }
    }
}

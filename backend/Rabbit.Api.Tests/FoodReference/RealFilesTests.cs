using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

/// <summary>
/// The full FSANZ files, when available: set RABBIT_AUSNUT_DIR to a folder holding AUSNUT 2023's Food details, Food
/// nutrient profiles and Food measures workbooks, and optionally AFCD Release 3's Food Details and Nutrient profiles
/// (file names as FSANZ gives them, naming AUSNUT or AFCD). Without it these pass without checking anything, so the
/// real files never need to be in the repository; set but pointing at nothing, they fail, so a mistyped folder isn't
/// mistaken for a pass.
/// </summary>
public class RealFilesTests {
    private static string[]? Folder() {
        string? folder = Environment.GetEnvironmentVariable("RABBIT_AUSNUT_DIR");
        if (string.IsNullOrWhiteSpace(folder)) return null;
        if (!Directory.Exists(folder)) throw new DirectoryNotFoundException($"RABBIT_AUSNUT_DIR is set to '{folder}', which doesn't exist.");
        return Directory.GetFiles(folder, "*.xlsx");
    }

    /// <summary>The file naming <paramref name="dataset"/> and <paramref name="words"/>, or null.</summary>
    private static string? Find(string[] files, string dataset, string words) =>
        files.SingleOrDefault(x => Names(x, dataset, words));

    private static bool Names(string path, string dataset, string words) {
        string name = AusnutDownloadPage.Words(Path.GetFileName(path));
        return name.Split(' ').Contains(dataset) && name.Contains(words, StringComparison.Ordinal);
    }

    private static (string Details, string Nutrients, string Measures)? Ausnut() {
        if (Folder() is not { } files) return null;
        string Required(string words) => Find(files, "ausnut", words)
            ?? throw new FileNotFoundException($"No .xlsx file naming AUSNUT and '{words}' in RABBIT_AUSNUT_DIR.");
        return (Required("food details"), Required("nutrient profiles"), Required("food measures"));
    }

    private static (string Details, string Nutrients)? Afcd() {
        if (Folder() is not { } files) return null;
        string? details = Find(files, "afcd", "food details");
        string? nutrients = Find(files, "afcd", "nutrient profiles");
        return details is not null && nutrients is not null ? (details, nutrients) : null;
    }

    [Fact]
    public async Task The_published_files_import_validate_and_search() {
        if (Ausnut() is not { } files) return;

        ReferenceDataset dataset = Fixtures.Import(files.Details, files.Nutrients, files.Measures);
        Assert.Empty(ReferenceValidator.Validate(dataset, ReferenceValidator.Options.Ausnut2023));
        Assert.Equal(3741, dataset.Foods.Count);

        using Fixtures.TemporaryFolder folder = new();
        string path = Path.Combine(folder.Path, "reference.db");
        ReferenceDatabaseWriter.Write(dataset, path, [], DateTimeOffset.UtcNow);
        ReferenceFoodStore store = new(path);

        List<ReferenceSearchResult> bread = await store.SearchAsync("white bread", 5, CancellationToken.None);
        Assert.Equal("F001463", bread[0].Key);
        List<ReferenceSearchResult> milk = await store.SearchAsync("milk", 5, CancellationToken.None);
        Assert.All(milk, x => Assert.StartsWith("Milk", x.Name));
    }

    [Fact]
    public async Task AFCD_adds_its_own_foods_and_its_values_for_AUSNUTs() {
        if (Ausnut() is not { } ausnutFiles || Afcd() is not { } afcdFiles) return;

        ReferenceDataset ausnut = Fixtures.Import(ausnutFiles.Details, ausnutFiles.Nutrients, ausnutFiles.Measures);
        ReferenceDataset afcd = Fixtures.ImportAfcd(afcdFiles.Details, afcdFiles.Nutrients, AfcdImporter.FoodGroups(ausnut));
        Assert.Empty(ReferenceValidator.Validate(afcd, ReferenceValidator.Options.Afcd3));
        Assert.Equal(1588, afcd.Foods.Count);
        Assert.Equal(213, afcd.Foods.Count(x => x.Measures.Count > 0)); // The liquids.

        using Fixtures.TemporaryFolder folder = new();
        string path = Path.Combine(folder.Path, "reference.db");
        int listed = ReferenceDatabaseWriter.Write(
            [new ReferenceBuildSource(ausnut, []), new ReferenceBuildSource(afcd, [])], path, DateTimeOffset.UtcNow);
        Assert.Equal(3741 + 387, listed);
        ReferenceFoodStore store = new(path);

        ReferenceSearchResult beef = (await store.SearchAsync("beef diced untrimmed raw", 5, CancellationToken.None))[0];
        Assert.Equal(("afcd", "F000564"), (beef.Provider, beef.Key));
        ReferenceFoodDetail milk = (await store.GetAsync("ausnut", "F005634", CancellationToken.None))!;
        Assert.Equal(new[] { "ausnut", "afcd" }, milk.Published.Select(x => x.Provider));
    }
}

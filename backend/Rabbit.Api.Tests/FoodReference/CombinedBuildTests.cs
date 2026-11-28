using System.Text.Json.Nodes;
using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

/// <summary>AUSNUT and AFCD in one reference.db: AUSNUT's foods, AFCD's own foods, and AFCD's values beside AUSNUT's.</summary>
public sealed class CombinedBuildTests : IDisposable {
    private readonly Fixtures.TemporaryFolder folder = new();
    private readonly ReferenceFoodStore store;
    private readonly int listed;

    public CombinedBuildTests() {
        string path = Path.Combine(folder.Path, "reference.db");
        ReferenceDataset ausnut = Fixtures.Import();
        listed = ReferenceDatabaseWriter.Write([
            new ReferenceBuildSource(ausnut, [new ReferenceSourceFile("ausnut.xlsx", "00", 1)]),
            new ReferenceBuildSource(Fixtures.ImportAfcd(AfcdImporter.FoodGroups(ausnut)), [new ReferenceSourceFile("afcd.xlsx", "11", 1)]),
        ], path, DateTimeOffset.UnixEpoch);
        store = new ReferenceFoodStore(path);
    }

    public void Dispose() => folder.Dispose();

    [Fact]
    public async Task Each_food_is_listed_once() {
        Assert.Equal(Fixtures.FoodCount + Fixtures.AfcdOnlyCount, listed);

        List<ReferenceProviderStatus> providers = await store.ProvidersAsync(CancellationToken.None);
        Assert.Equal(new[] { ("afcd", "AFCD Release 3", Fixtures.AfcdOnlyCount), ("ausnut", "AUSNUT 2023", Fixtures.FoodCount) },
            providers.Select(x => (x.Provider, x.Release, x.FoodCount)));
        Assert.Contains("Australian Food Composition Database", providers[0].Attribution);
        Assert.Equal("afcd.xlsx", (string?)providers[0].SourceFiles![0]!["name"]);

        // Milk is in both; search shows AUSNUT's.
        List<ReferenceSearchResult> milk = await store.SearchAsync("milk cow fluid", 10, CancellationToken.None);
        ReferenceSearchResult only = Assert.Single(milk, x => x.Key == "F005634");
        Assert.Equal("ausnut", only.Provider);
        Assert.Null(await store.GetAsync("afcd", "F005634", CancellationToken.None));
    }

    [Fact]
    public async Task AFCD_only_foods_are_searchable() {
        ReferenceSearchResult beef = (await store.SearchAsync("beef diced", 5, CancellationToken.None))[0];
        Assert.Equal(("afcd", "F000564", "AFCD Release 3"), (beef.Provider, beef.Key, beef.ProviderLabel));
        Assert.Equal(0.0, beef.CarbohydratePer100);

        ReferenceFoodDetail wine = (await store.GetAsync("afcd", "F009572", CancellationToken.None))!;
        Assert.Contains("Australian Food Composition Database", wine.Attribution);
        JsonNode food = wine.Food;
        Assert.Equal("AFCD Release 3", (string?)food["source"]!["provider"]);
        Assert.Equal("F009572", (string?)food["source"]!["externalId"]);
        Assert.Equal("AFCD Release 3, Food Standards Australia New Zealand", (string?)food["source"]!["note"]);
        Assert.Equal(332.0, (double?)food["facts"]!["values"]!["energy_kj"]);
        Assert.Equal(new[] { "100 mL", "1 cup (250 mL)" }, food["servings"]!.AsArray().Select(x => (string?)x!["label"]));
        Assert.Equal(99.0, (double?)food["servings"]![0]!["amount"]);
    }

    [Fact]
    public async Task A_shared_food_carries_both_providers_values() {
        ReferenceFoodDetail milk = (await store.GetAsync("ausnut", "F005634", CancellationToken.None))!;

        // The document is AUSNUT's alone; AFCD's values come after AUSNUT's, separately, never merged into it.
        Assert.Equal("AUSNUT 2023", (string?)milk.Food["source"]!["provider"]);
        Assert.Equal(new[] { ("ausnut", "AUSNUT 2023"), ("afcd", "AFCD Release 3") }, milk.Published.Select(x => (x.Provider, x.Source)));
        Assert.Contains(milk.Published[0].Values, x => x.Name == "Total fat" && x.Unit == "g");
        Assert.Contains(milk.Published[1].Values, x => x is { Name: "Fat, total", Unit: "g", Value: 3.4 });
        Assert.True(milk.Published[1].Values.Count > milk.Published[0].Values.Count);

        // An AFCD-only food has its own set only.
        ReferenceFoodDetail beef = (await store.GetAsync("afcd", "F000564", CancellationToken.None))!;
        Assert.Equal("afcd", Assert.Single(beef.Published).Provider);
    }

    [Fact]
    public void Each_provider_is_compared_on_its_own() {
        string ausnutOnly = Path.Combine(folder.Path, "ausnut-only.db");
        ReferenceDatabaseWriter.Write(Fixtures.Import(), ausnutOnly, [], DateTimeOffset.UnixEpoch);

        Dictionary<string, (int Before, int After, int Removed)> providers =
            ReferenceUpdater.CompareProviders(ausnutOnly, store.DatabasePath);
        Assert.Equal((10, 10, 0), providers["ausnut"]);
        Assert.Equal((0, Fixtures.AfcdOnlyCount, 0), providers["afcd"]);
    }

    [Fact]
    public void A_provider_can_only_be_in_a_build_once() {
        ReferenceDataset ausnut = Fixtures.Import();
        Assert.Throws<ArgumentException>(() => ReferenceDatabaseWriter.Write(
            [new ReferenceBuildSource(ausnut, []), new ReferenceBuildSource(ausnut, [])],
            Path.Combine(folder.Path, "twice.db"), DateTimeOffset.UnixEpoch));
    }

    [Theory]
    [InlineData("AUSNUT 2023", "ausnut=AUSNUT 2023")]
    [InlineData("AUSNUT 2023 + AFCD Release 3", "ausnut=AUSNUT 2023;afcd=AFCD Release 3")]
    public void A_builds_release_names_each_provider(string release, string expected) =>
        Assert.Equal(expected, string.Join(';', ReferenceBuild.Releases(release).Select(x => $"{x.Key}={x.Value}")));
}

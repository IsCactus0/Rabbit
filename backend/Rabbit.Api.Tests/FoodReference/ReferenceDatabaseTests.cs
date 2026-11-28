using System.Text.Json.Nodes;
using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

public class ReferenceDatabaseTests {
    private static readonly ReferenceSourceFile[] Files = [new("fixture.xlsx", "00", 1)];

    private static ReferenceFoodStore Build(Fixtures.TemporaryFolder folder) {
        string path = Path.Combine(folder.Path, "reference.db");
        ReferenceDatabaseWriter.Write(Fixtures.Import(), path, Files, DateTimeOffset.UnixEpoch);
        return new ReferenceFoodStore(path);
    }

    [Fact]
    public async Task Search_puts_whole_word_matches_first() {
        using Fixtures.TemporaryFolder folder = new();
        ReferenceFoodStore store = Build(folder);

        List<ReferenceSearchResult> bread = await store.SearchAsync("white bread", 10, CancellationToken.None);
        Assert.Equal(new[] { "F001463", "F001541" }, bread.Select(x => x.Key));
        Assert.Equal(46.2, bread[0].CarbohydratePer100);
        Assert.Equal("AUSNUT 2023", bread[0].ProviderLabel);

        // Both "Milk, cow, …" and "Chocolate, milk, …" contain the word; the one that starts with it comes first.
        List<ReferenceSearchResult> milk = await store.SearchAsync("milk", 10, CancellationToken.None);
        Assert.Equal("F005634", milk[0].Key);
    }

    [Fact]
    public async Task Search_matches_prefixes_and_spelling_variants() {
        using Fixtures.TemporaryFolder folder = new();
        ReferenceFoodStore store = Build(folder);

        Assert.Contains(await store.SearchAsync("bre whi", 10, CancellationToken.None), x => x.Key == "F001463");
        Assert.Equal("F008402", (await store.SearchAsync("coke", 10, CancellationToken.None))[0].Key);
        Assert.Empty(await store.SearchAsync("--", 10, CancellationToken.None));
        Assert.Empty(await store.SearchAsync("pineapple", 10, CancellationToken.None));
    }

    [Theory]
    [InlineData("white bre", "\"white\"* \"bre\"*")]
    [InlineData("  \"bread\" OR NEAR(", "\"bread\"* \"or\"* \"near\"*")]
    [InlineData("Yogurt", "(\"yogurt\"* OR \"yoghurt\"*)")]
    [InlineData("--", null)]
    public void Typed_text_cannot_change_the_query_syntax(string query, string? expected) =>
        Assert.Equal(expected, ReferenceFoodStore.MatchExpression(query));

    [Fact]
    public async Task A_food_comes_back_in_the_shape_the_app_saves() {
        using Fixtures.TemporaryFolder folder = new();
        ReferenceFoodStore store = Build(folder);

        ReferenceFoodDetail? detail = await store.GetAsync("ausnut", "F005634", CancellationToken.None);
        Assert.NotNull(detail);
        Assert.Contains("Food Standards Australia New Zealand", detail.Attribution);

        JsonNode food = detail.Food;
        Assert.Equal("Milk, cow, fluid, regular fat (~3.5%)", (string?)food["name"]);
        Assert.Equal(1, (int?)food["facts"]!["v"]);
        Assert.Equal(100, (double?)food["facts"]!["perAmount"]);
        Assert.Equal("g", (string?)food["facts"]!["perUnit"]);
        Assert.Equal("available", (string?)food["facts"]!["carbBasis"]);
        Assert.Equal(5.4, (double?)food["facts"]!["values"]!["carbohydrate"]);
        Assert.Equal("import", (string?)food["source"]!["type"]);
        Assert.Equal("AUSNUT 2023", (string?)food["source"]!["provider"]);
        Assert.Equal("F005634", (string?)food["source"]!["externalId"]);

        // Portions only (no density), in grams.
        JsonArray servings = food["servings"]!.AsArray();
        Assert.Equal(new[] { "1 bottle, small (300 mL)", "1 carton, small (150 mL; Devondale)", "1 cup (250 mL)" },
            servings.Select(x => (string?)x!["label"]));
        Assert.All(servings, x => Assert.Equal("g", (string?)x!["unit"]));
        Assert.Equal(257.5, (double?)servings[2]!["amount"]);

        Assert.Null(await store.GetAsync("ausnut", "F999999", CancellationToken.None));
    }

    [Fact]
    public async Task Portions_with_the_same_label_get_their_weight() {
        using Fixtures.TemporaryFolder folder = new();
        ReferenceFoodStore store = Build(folder);

        ReferenceFoodDetail detail = (await store.GetAsync("ausnut", "F000245", CancellationToken.None))!;
        Assert.Equal(new[] { "1 can, large (Heinz), 425 g", "1 can, large (Heinz), 555 g" },
            detail.Food["servings"]!.AsArray().Select(x => (string?)x!["label"]));
    }

    [Fact]
    public async Task Providers_describe_the_build() {
        using Fixtures.TemporaryFolder folder = new();
        ReferenceFoodStore store = Build(folder);

        ReferenceProviderStatus provider = Assert.Single(await store.ProvidersAsync(CancellationToken.None));
        Assert.Equal("ausnut", provider.Provider);
        Assert.Equal("AUSNUT 2023", provider.Release);
        Assert.Equal(Fixtures.FoodCount, provider.FoodCount);
        Assert.Equal(DateTimeOffset.UnixEpoch, provider.BuiltAt);
        Assert.Equal("fixture.xlsx", (string?)provider.SourceFiles![0]!["name"]);
    }

    [Fact]
    public void A_new_build_replaces_the_old_one_and_keeps_it_as_previous() {
        using Fixtures.TemporaryFolder folder = new();
        string path = Path.Combine(folder.Path, "reference.db");
        ReferenceDatabaseWriter.Write(Fixtures.Import(), path, Files, DateTimeOffset.UnixEpoch);
        ReferenceDatabaseWriter.Write(Fixtures.Import(), path, Files, DateTimeOffset.UnixEpoch.AddDays(1));

        Assert.True(File.Exists(path));
        Assert.True(File.Exists(Path.Combine(folder.Path, "reference.previous.db")));
        Assert.False(File.Exists(path + ".new"));
    }

    [Fact]
    public void Without_a_build_the_store_is_unavailable() {
        using Fixtures.TemporaryFolder folder = new();
        Assert.False(new ReferenceFoodStore(Path.Combine(folder.Path, "reference.db")).Available);
    }
}

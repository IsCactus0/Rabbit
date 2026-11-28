using System.Net;
using System.Text.Json.Nodes;
using Microsoft.Extensions.Logging.Abstractions;
using Rabbit.Api.Integrations.FoodReference;
using Rabbit.Api.Integrations.OpenFoodFacts;

namespace Rabbit.Api.Tests.OpenFoodFacts;

public sealed class ProductSearchTests : IDisposable {
    private sealed class Clock : TimeProvider {
        public DateTimeOffset Now { get; set; } = new(2026, 10, 23, 0, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
    }

    /// <summary>Search-a-licious and the older search, answering with what each test sets.</summary>
    private sealed class FakeOpenFoodFacts : HttpMessageHandler, IHttpClientFactory {
        public List<Uri> Requests { get; } = [];
        public Func<Uri, Task<HttpResponseMessage>>? Searchalicious { get; set; }
        public Func<Uri, Task<HttpResponseMessage>>? Classic { get; set; }

        public HttpClient CreateClient(string name) {
            Assert.Equal(BarcodeLookup.HttpClientName, name);
            return new HttpClient(this, disposeHandler: false);
        }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) {
            Uri uri = request.RequestUri!;
            Requests.Add(uri);
            Func<Uri, Task<HttpResponseMessage>>? answer = uri.Host == "search.openfoodfacts.org" ? Searchalicious : Classic;
            return answer is null ? Task.FromResult(new HttpResponseMessage(HttpStatusCode.ServiceUnavailable)) : answer(uri);
        }
    }

    private static Task<HttpResponseMessage> Json(JsonNode body) =>
        Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body.ToJsonString()) });

    private static JsonObject Product(string? code, string? name, double? carbohydrate, object? brands = null, string? per = null,
                                      string[]? countries = null) {
        JsonObject nutriments = new();
        if (carbohydrate is { } c) nutriments["carbohydrates_100g"] = c;
        JsonObject product = new() { ["code"] = code, ["product_name"] = name, ["nutriments"] = nutriments };
        if (brands is string text) product["brands"] = text;
        if (brands is string[] tags) product["brands"] = new JsonArray(tags.Select(x => (JsonNode?)x).ToArray());
        if (per is not null) product["nutrition_data_per"] = per;
        if (countries is not null) product["countries_tags"] = new JsonArray(countries.Select(x => (JsonNode?)x).ToArray());
        return product;
    }

    private static Task<HttpResponseMessage> Hits(params JsonObject[] products) =>
        Json(new JsonObject { ["hits"] = new JsonArray(products.Select(x => (JsonNode?)x).ToArray()), ["count"] = products.Length });

    private readonly string folder = Directory.CreateTempSubdirectory("rabbit-off-search-").FullName;
    private readonly Clock clock = new();
    private readonly FakeOpenFoodFacts off = new();

    public void Dispose() => Directory.Delete(folder, recursive: true);

    private ProductSearch Search(OpenFoodFactsOptions? options = null) =>
        new(off, options ?? new OpenFoodFactsOptions { MinSecondsBetweenSearches = 0, MinSecondsBetweenClassicSearches = 0 },
            Path.Combine(folder, "reference", "barcodes.db"), clock, NullLogger<ProductSearch>.Instance);

    [Fact]
    public async Task Products_are_listed_with_their_carbohydrate_and_brand_and_searched_once() {
        off.Searchalicious = _ => Hits(
            Product("9310072002095", "Kingston Biscuits", 63.9, "Arnott's, Campbell's"),
            Product("9300675024235", "Powerade Mountain Blast", 5.9, new[] { "xx:coca-cola" }, per: "100ml"),
            Product("9310072002095", "Kingston again", 63.9),       // the same barcode twice
            Product(null, "No barcode", 10),
            Product("9300650658516", null, 10),                       // no name
            Product("9310055537187", "No nutrition", null),
            Product("12345", "Not a barcode", 10));

        ProductSearch search = Search();
        ProductSearchResult result = await search.SearchAsync("  Arnott's   KINGSTON ", 20, CancellationToken.None);

        Assert.Equal(ProductSearchOutcome.Found, result.Outcome);
        Assert.Equal(
            [
                new ReferenceSearchResult("off", "9310072002095", "Kingston Biscuits", null, 63.9, "g", "Open Food Facts", "Arnott's"),
                new ReferenceSearchResult("off", "9300675024235", "Powerade Mountain Blast", null, 5.9, "ml", "Open Food Facts", "Coca Cola"),
            ],
            result.Items);

        Uri request = Assert.Single(off.Requests);
        Assert.Equal("https://search.openfoodfacts.org/search", request.GetLeftPart(UriPartial.Path));
        string query = Uri.UnescapeDataString(request.Query);
        Assert.Contains("q=arnott's kingston&", query);
        Assert.Contains("fields=code,product_name,", query);
        Assert.Contains("countries_tags", query);
        Assert.Contains("fields=code,product_name,", query);

        // The same words (any case or spacing) come from the cache, even after a restart, for a week.
        clock.Now += TimeSpan.FromDays(6);
        Assert.Equal(2, (await Search().SearchAsync("arnott's kingston", 20, CancellationToken.None)).Items.Count);
        Assert.Single((await Search().SearchAsync("arnott's kingston", 1, CancellationToken.None)).Items);
        Assert.Single(off.Requests);

        clock.Now += TimeSpan.FromDays(2);
        await Search().SearchAsync("arnott's kingston", 20, CancellationToken.None);
        Assert.Equal(2, off.Requests.Count);
    }

    [Fact]
    public async Task Only_products_sold_in_australia_are_listed_those_known_to_be_first() {
        // As Search-a-licious answers: it can't filter by country, so it's done with each product's countries.
        off.Searchalicious = _ => Hits(
            Product("9310072030425", "Tim Tam (no countries)", 60),
            Product("9310072034577", "Tim Tam (UK)", 60, countries: ["en:united-kingdom"]),
            Product("9310072032092", "Raspberry Tim Tams", 63.2, countries: ["en:australia"]),
            Product("5000159407236", "Imported, no countries", 50),
            Product("3017620422003", "Sold here too", 57.5, countries: ["en:france", "en:australia"]));

        ProductSearchResult result = await Search().SearchAsync("tim tam", 20, CancellationToken.None);

        Assert.Equal(
            ["Raspberry Tim Tams", "Sold here too", "Tim Tam (no countries)"],
            result.Items.Select(x => x.Name));
        Assert.Contains("page_size=100", Assert.Single(off.Requests).Query);

        // Without a country, everything listable is.
        off.Requests.Clear();
        ProductSearch anywhere = Search(new OpenFoodFactsOptions { SearchCountry = "", MinSecondsBetweenSearches = 0 });
        Assert.Equal(5, (await anywhere.SearchAsync("tim tams", 20, CancellationToken.None)).Items.Count);
    }

    private static ReferenceSearchResult Listed(string code, string name, double? carbohydrate, string? brand = null, string unit = "g") =>
        new("off", code, name, null, carbohydrate, unit, "Open Food Facts", brand);

    [Fact]
    public void The_same_product_under_several_barcodes_is_listed_once() {
        List<ReferenceSearchResult> collapsed = ProductSearch.Collapse([
            Listed("9310072000206", "Tim Tam Original", 63.1, "Arnott's"),
            Listed("9310072000213", "Arnotts Tim Tam Original 200g", 63.2, "Arnotts"),       // brand in the name, pack size
            Listed("9310072000220", "Tim Tam Original", 63.0, "Tim Tam"),                     // brand that's in the other's name
            Listed("9310072000237", "Original Tim Tam 12 pack", 64.5, null),                 // word order, no brand
            Listed("9310072000244", "Tim Tam Double Coat", 61.0, "Arnott's"),                // a different product
            Listed("9310072000251", "Tim Tam Original", 55.0, "Arnott's"),                   // carbohydrate too far apart
            Listed("9300000000001", "Milk Chocolate", 56.0, "Cadbury"),
            Listed("9300000000002", "Milk Chocolate", 56.3, "Nestlé"),                       // another brand's
            Listed("9300000000003", "Coca-Cola", 10.6, "Coca-Cola", unit: "ml"),
            Listed("9300000000004", "Coca-Cola 1.25L", 10.6, "Coca-Cola", unit: "ml"),
            Listed("9300000000005", "Coca-Cola", 10.6, "Coca-Cola"),                          // per 100 g, so kept apart
            Listed("9300000000006", "Plain", null, null),
            Listed("9300000000007", "Plain", null, null),
        ]);

        Assert.Equal(
            ["9310072000206", "9310072000244", "9310072000251", "9300000000001", "9300000000002",
             "9300000000003", "9300000000005", "9300000000006"],
            collapsed.Select(x => x.Key));
    }

    [Fact]
    public async Task Duplicates_are_collapsed_before_the_limit_is_taken() {
        off.Searchalicious = _ => Hits(
            Product("9310072030425", "Tim Tam Original", 63.1, "Arnott's"),
            Product("9310072034577", "Tim Tam Original 330g", 63.3, "Arnott's"),
            Product("9310072032092", "Raspberry Tim Tams", 63.2, "Arnott's"));
        ProductSearchResult result = await Search().SearchAsync("tim tam", 2, CancellationToken.None);
        Assert.Equal(["Tim Tam Original", "Raspberry Tim Tams"], result.Items.Select(x => x.Name));
    }

    [Fact]
    public async Task Brand_tags_are_made_readable() {
        off.Searchalicious = _ => Hits(Product("9310072002095", "Kingston", 63.9, new[] { "xx:arnott-s", "xx:campbell-s" }));
        ProductSearchResult result = await Search().SearchAsync("kingston", 20, CancellationToken.None);
        Assert.Equal("Arnott's", Assert.Single(result.Items).Brand);
    }

    [Fact]
    public async Task The_older_search_is_used_when_search_a_licious_fails() {
        off.Searchalicious = _ => Json(new JsonObject { ["errors"] = new JsonArray(new JsonObject { ["title"] = "Bad query" }) });
        off.Classic = _ => Json(new JsonObject {
            ["products"] = new JsonArray(Product("9310072002095", "Kingston Biscuits", 63.9, "Arnott's")),
        });

        ProductSearchResult result = await Search().SearchAsync("kingston", 20, CancellationToken.None);

        Assert.Equal("9310072002095", Assert.Single(result.Items).Key);
        Assert.Equal(2, off.Requests.Count);
        Uri classic = off.Requests[1];
        Assert.Equal("https://world.openfoodfacts.org/cgi/search.pl", classic.GetLeftPart(UriPartial.Path));
        string query = Uri.UnescapeDataString(classic.Query);
        Assert.Contains("search_terms=kingston", query);
        Assert.Contains("json=1", query);
        Assert.Contains("tagtype_0=countries&tag_contains_0=contains&tag_0=en:australia", query);
    }

    [Fact]
    public async Task An_old_answer_is_used_when_open_food_facts_cant_be_searched() {
        off.Searchalicious = _ => Hits(Product("9310072002095", "Kingston Biscuits", 63.9));
        await Search().SearchAsync("kingston", 20, CancellationToken.None);

        clock.Now += TimeSpan.FromDays(30);
        off.Searchalicious = _ => throw new HttpRequestException("No route to host.");
        off.Classic = _ => Task.FromResult(new HttpResponseMessage(HttpStatusCode.TooManyRequests));

        ProductSearchResult stale = await Search().SearchAsync("kingston", 20, CancellationToken.None);
        Assert.Equal(ProductSearchOutcome.Found, stale.Outcome);
        Assert.Single(stale.Items);

        ProductSearchResult none = await Search().SearchAsync("tim tam", 20, CancellationToken.None);
        Assert.Equal(ProductSearchOutcome.Unavailable, none.Outcome);
        Assert.Empty(none.Items);
    }

    [Fact]
    public async Task A_search_that_turns_rabbit_away_is_left_alone_for_a_while() {
        // Search-a-licious busy (a "high demand" web page), the older search rate-limiting.
        off.Searchalicious = _ => Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) {
            Content = new StringContent("<html><body>High demand, please try again later</body></html>"),
        });
        off.Classic = _ => Task.FromResult(new HttpResponseMessage(HttpStatusCode.TooManyRequests));

        ProductSearch search = Search();
        ProductSearchResult first = await search.SearchAsync("kingston", 20, CancellationToken.None);
        Assert.Equal(ProductSearchOutcome.Unavailable, first.Outcome);
        Assert.Contains("paused", first.Message);
        Assert.Equal(2, off.Requests.Count);

        // Nothing more is sent for half an hour...
        clock.Now += TimeSpan.FromMinutes(29);
        Assert.Equal(ProductSearchOutcome.Unavailable, (await search.SearchAsync("tim tam", 20, CancellationToken.None)).Outcome);
        Assert.Equal(2, off.Requests.Count);

        // ...then it's asked again.
        clock.Now += TimeSpan.FromMinutes(2);
        off.Searchalicious = _ => Hits(Product("9300650658516", "Tim Tam", 60));
        Assert.Single((await search.SearchAsync("tim tam", 20, CancellationToken.None)).Items);
        Assert.Equal(3, off.Requests.Count);
    }

    [Fact]
    public async Task While_search_a_licious_is_left_alone_the_older_search_answers() {
        off.Searchalicious = _ => Task.FromResult(new HttpResponseMessage(HttpStatusCode.ServiceUnavailable));
        off.Classic = _ => Json(new JsonObject { ["products"] = new JsonArray(Product("9310072002095", "Kingston", 63.9)) });

        ProductSearch search = Search();
        Assert.Single((await search.SearchAsync("kingston", 20, CancellationToken.None)).Items);
        Assert.Single((await search.SearchAsync("monte carlo", 20, CancellationToken.None)).Items);
        Assert.Equal(
            ["search.openfoodfacts.org", "world.openfoodfacts.org", "world.openfoodfacts.org"],
            off.Requests.Select(x => x.Host));
    }

    [Fact]
    public async Task Without_the_fallback_only_search_a_licious_is_asked() {
        off.Searchalicious = _ => Task.FromResult(new HttpResponseMessage(HttpStatusCode.BadGateway));
        ProductSearch search = Search(new OpenFoodFactsOptions { MinSecondsBetweenSearches = 0, ClassicSearchFallback = false });
        Assert.Equal(ProductSearchOutcome.Unavailable, (await search.SearchAsync("kingston", 20, CancellationToken.None)).Outcome);
        Assert.Single(off.Requests);
    }

    [Fact]
    public async Task A_search_waiting_its_turn_is_dropped_when_a_newer_one_arrives() {
        TaskCompletionSource<HttpResponseMessage> first = new(TaskCreationOptions.RunContinuationsAsynchronously);
        off.Searchalicious = uri => Uri.UnescapeDataString(uri.Query).Contains("q=tim&")
            ? first.Task
            : Hits(Product("9300650658516", Uri.UnescapeDataString(uri.Query).Contains("tim tam") ? "Tim Tam" : "Other", 60));

        ProductSearch search = Search();
        Task<ProductSearchResult> typing = search.SearchAsync("tim", 20, CancellationToken.None);
        Task<ProductSearchResult> waiting = search.SearchAsync("tim t", 20, CancellationToken.None);
        Task<ProductSearchResult> latest = search.SearchAsync("tim tam", 20, CancellationToken.None);
        first.SetResult(await Hits(Product("9310072002095", "Tim", 60)));

        Assert.Equal(ProductSearchOutcome.Found, (await typing).Outcome);
        Assert.Equal(ProductSearchOutcome.Superseded, (await waiting).Outcome);
        Assert.Equal("Tim Tam", Assert.Single((await latest).Items).Name);
        Assert.Equal(2, off.Requests.Count);
    }

    [Fact]
    public async Task Turned_off_it_answers_only_from_the_cache() {
        ProductSearch search = Search(new OpenFoodFactsOptions { Enabled = false });
        Assert.Equal(ProductSearchOutcome.Unavailable, (await search.SearchAsync("kingston", 20, CancellationToken.None)).Outcome);
        Assert.Empty(off.Requests);
    }

    [Fact]
    public void Search_words_lose_query_syntax() {
        Assert.Equal("milk countries en france", ProductSearch.Normalise("Milk countries:\"en:france\""));
        Assert.Equal("arnott's tim tam", ProductSearch.Normalise("Arnott's (Tim) Tam*"));
    }
}

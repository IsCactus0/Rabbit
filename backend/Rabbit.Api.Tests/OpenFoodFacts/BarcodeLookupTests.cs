using System.Net;
using Microsoft.Extensions.Logging.Abstractions;
using Rabbit.Api.Integrations.OpenFoodFacts;
using Rabbit.Api.Tests.FoodReference;

namespace Rabbit.Api.Tests.OpenFoodFacts;

public sealed class BarcodeLookupTests : IDisposable {
    private sealed class Clock : TimeProvider {
        public DateTimeOffset Now { get; set; } = new(2026, 10, 19, 0, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
    }

    /// <summary>Open Food Facts, answering from the fixture records: a product's file, else the "not found" answer.</summary>
    private sealed class FakeOpenFoodFacts : HttpMessageHandler, IHttpClientFactory {
        public List<Uri> Requests { get; } = [];
        /// <summary>Set to answer with this status instead.</summary>
        public HttpStatusCode? Status { get; set; }
        public bool Unreachable { get; set; }
        /// <summary>Open Food Facts answers "not found" with a 404 (and "status": 0); some answers come as a 200.</summary>
        public bool NotFoundAs404 { get; set; } = true;

        public HttpClient CreateClient(string name) {
            Assert.Equal(BarcodeLookup.HttpClientName, name);
            return new HttpClient(this, disposeHandler: false);
        }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) {
            Requests.Add(request.RequestUri!);
            if (Unreachable) throw new HttpRequestException("No route to host.");
            if (Status is { } status) return Task.FromResult(new HttpResponseMessage(status));

            string code = request.RequestUri!.Segments[^1].Replace(".json", "");
            string file = Path.Combine(OpenFoodFactsMapperTests.Folder, code + ".json");
            bool found = File.Exists(file);
            return Task.FromResult(new HttpResponseMessage(found || !NotFoundAs404 ? HttpStatusCode.OK : HttpStatusCode.NotFound) {
                Content = new StringContent(File.ReadAllText(found ? file : Path.Combine(OpenFoodFactsMapperTests.Folder, "not-found.json"))),
            });
        }
    }

    private readonly Fixtures.TemporaryFolder temp = new();
    private readonly Clock clock = new();
    private readonly FakeOpenFoodFacts off = new();

    public void Dispose() => temp.Dispose();

    private BarcodeLookup Lookup(OpenFoodFactsOptions? options = null) =>
        new(off, options ?? new OpenFoodFactsOptions { MinSecondsBetweenRequests = 0 },
            Path.Combine(temp.Path, "reference", "barcodes.db"), clock, NullLogger<BarcodeLookup>.Instance);

    [Fact]
    public async Task A_product_is_fetched_once_then_answered_from_the_cache() {
        BarcodeLookup lookup = Lookup();

        BarcodeResult first = await lookup.LookupAsync("9310072002095", CancellationToken.None);
        Assert.Equal(BarcodeOutcome.Found, first.Outcome);
        Assert.Equal(("9310072002095", "Arnott's Kingston Biscuits 200G", "Arnott's"), (first.Code, first.Name, first.Brand));
        Assert.Equal(63.9, (double?)first.Food!.Food["facts"]!["values"]!["carbohydrate"]);

        Uri request = Assert.Single(off.Requests);
        Assert.Equal("https://world.openfoodfacts.org/api/v2/product/9310072002095.json", request.GetLeftPart(UriPartial.Path));
        Assert.Contains("fields=code,product_name,", request.Query);

        // A new lookup service (a restart) still has it.
        clock.Now += TimeSpan.FromDays(29);
        BarcodeResult again = await Lookup().LookupAsync("09310072002095", CancellationToken.None);
        Assert.Equal(BarcodeOutcome.Found, again.Outcome);
        Assert.Single(off.Requests);
    }

    [Fact]
    public async Task A_product_is_looked_up_again_once_its_copy_is_old() {
        BarcodeLookup lookup = Lookup();
        await lookup.LookupAsync("9300675024235", CancellationToken.None);

        clock.Now += TimeSpan.FromDays(31);
        Assert.Equal(BarcodeOutcome.Found, (await lookup.LookupAsync("9300675024235", CancellationToken.None)).Outcome);
        Assert.Equal(2, off.Requests.Count);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task Not_found_is_remembered_for_a_day(bool as404) {
        off.NotFoundAs404 = as404;
        BarcodeLookup lookup = Lookup();

        BarcodeResult missing = await lookup.LookupAsync("9310072000527", CancellationToken.None);
        Assert.Equal((BarcodeOutcome.NotFound, "9310072000527"), (missing.Outcome, missing.Code));
        Assert.Null(missing.Food);

        clock.Now += TimeSpan.FromHours(23);
        await lookup.LookupAsync("9310072000527", CancellationToken.None);
        Assert.Single(off.Requests);

        clock.Now += TimeSpan.FromHours(2);
        await lookup.LookupAsync("9310072000527", CancellationToken.None);
        Assert.Equal(2, off.Requests.Count);
    }

    [Theory]
    [InlineData("9310072002096")]
    [InlineData("hello")]
    [InlineData("../../api/v2/search")]
    public async Task An_invalid_barcode_is_never_sent(string scanned) {
        BarcodeResult result = await Lookup().LookupAsync(scanned, CancellationToken.None);
        Assert.Equal(BarcodeOutcome.Invalid, result.Outcome);
        Assert.Empty(off.Requests);
    }

    [Fact]
    public async Task An_old_copy_is_used_when_Open_Food_Facts_cant_be_reached() {
        BarcodeLookup lookup = Lookup();
        await lookup.LookupAsync("9300650658516", CancellationToken.None);
        clock.Now += TimeSpan.FromDays(60);

        off.Unreachable = true;
        BarcodeResult stale = await lookup.LookupAsync("9300650658516", CancellationToken.None);
        Assert.Equal((BarcodeOutcome.Found, "Vegemite"), (stale.Outcome, stale.Name));

        off.Unreachable = false;
        off.Status = HttpStatusCode.TooManyRequests;
        Assert.Equal(BarcodeOutcome.Found, (await lookup.LookupAsync("9300650658516", CancellationToken.None)).Outcome);
        Assert.Equal(3, off.Requests.Count);
    }

    [Theory]
    [InlineData(true, null)]
    [InlineData(false, HttpStatusCode.ServiceUnavailable)]
    [InlineData(false, HttpStatusCode.TooManyRequests)]
    public async Task Without_a_copy_a_failure_is_unavailable_and_not_cached(bool unreachable, HttpStatusCode? status) {
        off.Unreachable = unreachable;
        off.Status = status;
        BarcodeLookup lookup = Lookup();

        BarcodeResult result = await lookup.LookupAsync("9310072002095", CancellationToken.None);
        Assert.Equal((BarcodeOutcome.Unavailable, "9310072002095"), (result.Outcome, result.Code));

        off.Unreachable = false;
        off.Status = null;
        Assert.Equal(BarcodeOutcome.Found, (await lookup.LookupAsync("9310072002095", CancellationToken.None)).Outcome);
    }

    [Fact]
    public async Task Turned_off_it_answers_only_from_the_cache() {
        await Lookup().LookupAsync("9310072002095", CancellationToken.None);
        clock.Now += TimeSpan.FromDays(60);
        BarcodeLookup disabled = Lookup(new OpenFoodFactsOptions { Enabled = false, MinSecondsBetweenRequests = 0 });

        Assert.Equal(BarcodeOutcome.Found, (await disabled.LookupAsync("9310072002095", CancellationToken.None)).Outcome);
        Assert.Equal(BarcodeOutcome.Unavailable, (await disabled.LookupAsync("9300650658516", CancellationToken.None)).Outcome);
        Assert.Single(off.Requests);
    }

    [Fact]
    public async Task A_product_without_nutrition_is_not_found_but_named() {
        // Open Food Facts has the product, but not its nutrition table.
        BarcodeLookup bareLookup = new(new SingleAnswer("""
            { "code": "9310072000527", "status": 1, "product": { "product_name": "Mystery Crackers", "brands": "Acme" } }
            """), new OpenFoodFactsOptions { MinSecondsBetweenRequests = 0 },
            Path.Combine(temp.Path, "bare.db"), clock, NullLogger<BarcodeLookup>.Instance);

        BarcodeResult result = await bareLookup.LookupAsync("9310072000527", CancellationToken.None);
        Assert.Equal((BarcodeOutcome.NotFound, "Mystery Crackers", "Acme"), (result.Outcome, result.Name, result.Brand));
        Assert.Null(result.Food);
    }

    private sealed class SingleAnswer(string json) : HttpMessageHandler, IHttpClientFactory {
        public HttpClient CreateClient(string name) => new(this, disposeHandler: false);

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(json) });
    }

    [Fact]
    public async Task Requests_are_spaced_out() {
        // A real clock here: the gap is waited on.
        BarcodeLookup timed = new(off, new OpenFoodFactsOptions { MinSecondsBetweenRequests = 0.2 },
            Path.Combine(temp.Path, "timed.db"), TimeProvider.System, NullLogger<BarcodeLookup>.Instance);

        System.Diagnostics.Stopwatch watch = System.Diagnostics.Stopwatch.StartNew();
        await Task.WhenAll(
            timed.LookupAsync("9310072002095", CancellationToken.None),
            timed.LookupAsync("9300650658516", CancellationToken.None),
            timed.LookupAsync("9300675024235", CancellationToken.None));
        Assert.Equal(3, off.Requests.Count);
        Assert.True(watch.Elapsed >= TimeSpan.FromSeconds(0.35), $"Took {watch.Elapsed}.");
    }
}

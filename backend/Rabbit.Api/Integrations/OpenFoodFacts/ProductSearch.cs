using System.Net;
using System.Text.Json;
using System.Text.RegularExpressions;
using Microsoft.Data.Sqlite;
using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Integrations.OpenFoodFacts;

public enum ProductSearchOutcome {
    Found,
    /// <summary>A newer search arrived while this one waited its turn, so it wasn't sent (the app has moved on).</summary>
    Superseded,
    /// <summary>Open Food Facts couldn't be searched and nothing was cached for the words.</summary>
    Unavailable,
}

public sealed record ProductSearchResult(ProductSearchOutcome Outcome, IReadOnlyList<ReferenceSearchResult> Items, string? Message);

/// <summary>
/// Searches Open Food Facts' packaged foods by name for the app (GET /api/reference-foods/off?q=), limited to products
/// sold in <see cref="OpenFoodFactsOptions.SearchCountry"/> and with carbohydrate or energy on their label. Results
/// list the product (<see cref="OpenFoodFactsMapper.SearchResult"/>); adding one fetches it by barcode, like a scan.
/// <list type="bullet">
/// <item>Asks Search-a-licious (search.openfoodfacts.org) first; if that fails, Open Food Facts' older search
/// (cgi/search.pl, 10 searches a minute) when <see cref="OpenFoodFactsOptions.ClassicSearchFallback"/> is on.</item>
/// <item>Neither is meant for search-as-you-type, so: answers are cached by their words for
/// <see cref="OpenFoodFactsOptions.SearchCacheDays"/> in barcodes.db (an older answer is used when Open Food Facts can't
/// be reached), searches go one at a time and spaced apart, a search still waiting when a newer one arrives is
/// dropped rather than sent, and a search service that turns Rabbit away (429, 503, 403 or an HTML page) isn't asked
/// again for <see cref="OpenFoodFactsOptions.SearchPauseMinutes"/>.</item>
/// </list>
/// </summary>
public sealed partial class ProductSearch(
    IHttpClientFactory httpClients,
    OpenFoodFactsOptions options,
    string cachePath,
    TimeProvider time,
    ILogger<ProductSearch> logger) {
    public const int MinQuery = 3;
    public const int MaxQuery = 100;
    public const int MaxLimit = 30;

    /// <summary>Asked for each time, so the cache can answer any limit up to <see cref="MaxLimit"/> after filtering.</summary>
    private const int PageSize = 50;

    /// <summary>More from Search-a-licious, which can't filter by country, so enough are left once it's done here.</summary>
    private const int SearchaliciousPageSize = 100;

    public const string Fields = "code,product_name,product_name_en,generic_name,brands,nutriments,nutrition_data_per,countries_tags";

    private readonly SemaphoreSlim gate = new(1, 1);
    private DateTimeOffset lastSearch = DateTimeOffset.MinValue;
    private DateTimeOffset lastClassicSearch = DateTimeOffset.MinValue;
    private DateTimeOffset searchaliciousPausedUntil = DateTimeOffset.MinValue;
    private DateTimeOffset classicPausedUntil = DateTimeOffset.MinValue;
    private long latest;

    private sealed record Cached(List<ReferenceSearchResult> Items, DateTimeOffset FetchedAt);

    /// <summary>The words as cached and sent: lower case, single spaces, without Lucene's operators and quotes.</summary>
    public static string Normalise(string query) =>
        string.Join(' ', Operators().Replace(query.ToLowerInvariant(), " ").Split(' ', StringSplitOptions.RemoveEmptyEntries));

    [GeneratedRegex("""[+\-!(){}\[\]^"~*?:\\/&|<>=]""")]
    private static partial Regex Operators();

    public async Task<ProductSearchResult> SearchAsync(string query, int limit, CancellationToken cancellationToken) {
        string words = Normalise(query);
        if (words.Length < MinQuery) return Found([], limit);

        Cached? cached = Read(words);
        if (cached is not null && Fresh(cached)) return Found(cached.Items, limit);
        if (!options.Enabled) {
            return cached is not null ? Found(cached.Items, limit) : Unavailable("Open Food Facts is turned off on this server.");
        }

        long ticket = Interlocked.Increment(ref latest);
        await gate.WaitAsync(cancellationToken);
        try {
            if (ticket != Interlocked.Read(ref latest)) return Superseded();
            // The same words may have been searched while this one waited.
            if (Read(words) is { } fresh && Fresh(fresh)) return Found(fresh.Items, limit);

            // A search that turned Rabbit away (busy, rate-limited or blocked) isn't asked again for a while.
            DateTimeOffset now = time.GetUtcNow();
            bool searchalicious = now >= searchaliciousPausedUntil;
            bool classic = options.ClassicSearchFallback && now >= classicPausedUntil;
            if (!searchalicious && !classic) {
                return cached is not null ? Found(cached.Items, limit) : Unavailable(PausedMessage);
            }

            List<ReferenceSearchResult>? items = null;
            Exception? failure = null;
            if (searchalicious) {
                try {
                    items = await SearchaliciousAsync(words, ticket, cancellationToken);
                } catch (Exception e) when (Failed(e, cancellationToken)) {
                    failure = e;
                    if (Refused(e)) {
                        searchaliciousPausedUntil = time.GetUtcNow() + Pause;
                        logger.LogWarning("Search-a-licious turned the search for '{Words}' away ({Reason}); not asking it again until {Until:u}.",
                            words, e.Message, searchaliciousPausedUntil);
                    } else {
                        logger.LogWarning(e, "Open Food Facts search for '{Words}' failed.", words);
                    }
                }
            }
            if (items is null && (failure is not null || !searchalicious) && classic) {
                try {
                    items = await ClassicSearchAsync(words, ticket, cancellationToken);
                } catch (Exception e) when (Failed(e, cancellationToken)) {
                    failure = e;
                    if (Refused(e)) {
                        classicPausedUntil = time.GetUtcNow() + Pause;
                        logger.LogWarning("Open Food Facts' older search turned the search for '{Words}' away ({Reason}); not asking it again until {Until:u}.",
                            words, e.Message, classicPausedUntil);
                    } else {
                        logger.LogWarning(e, "Open Food Facts' older search for '{Words}' failed too.", words);
                    }
                }
            }
            if (items is null) {
                if (failure is null) return Superseded();
                return cached is not null
                    ? Found(cached.Items, limit)
                    : Unavailable(Refused(failure) ? PausedMessage : $"Open Food Facts couldn't be searched: {failure.Message}");
            }
            // Nothing found isn't kept: it's as likely a passing problem (or a product not added yet) as a real answer.
            if (items.Count > 0) Write(words, items);
            return Found(items, limit);
        } finally {
            gate.Release();
        }
    }

    private const string PausedMessage =
        "Open Food Facts is busy or asked Rabbit to slow down, so searching it is paused for a while. Barcode scans still work.";

    private TimeSpan Pause => TimeSpan.FromMinutes(options.SearchPauseMinutes);

    /// <summary>
    /// Open Food Facts saying no rather than failing: too many requests, busy (its "high demand" page), forbidden, or a
    /// web page where JSON should be.
    /// </summary>
    private static bool Refused(Exception e) =>
        e is JsonException ||
        e is HttpRequestException { StatusCode: HttpStatusCode.TooManyRequests or HttpStatusCode.ServiceUnavailable or HttpStatusCode.Forbidden };

    private static bool Failed(Exception e, CancellationToken cancellationToken) =>
        e is HttpRequestException or JsonException or InvalidOperationException ||
        e is TaskCanceledException && !cancellationToken.IsCancellationRequested;

    private bool Fresh(Cached cached) => time.GetUtcNow() - cached.FetchedAt < TimeSpan.FromDays(options.SearchCacheDays);

    private static ProductSearchResult Found(List<ReferenceSearchResult> items, int limit) =>
        new(ProductSearchOutcome.Found, Collapse(items).Take(Math.Clamp(limit, 1, MaxLimit)).ToList(), null);

    /// <summary>
    /// One entry per product: Open Food Facts often has the same product several times (each pack size, multipack and
    /// relaunch has its own barcode, entered by different people), with nutrition a rounding apart. Entries are the
    /// same product when they're measured the same way (g or mL), have the same name words once the brands and pack
    /// sizes are taken out ("Arnott's Tim Tam Original 200g" and "Tim Tam Original" by Tim Tam), have brands that
    /// agree (the same, one missing, or one's brand in the other's name), and carbohydrate within 1 g or 5% per 100.
    /// The first of each (the most relevant, or the one known to be sold here) is kept.
    /// </summary>
    internal static List<ReferenceSearchResult> Collapse(IReadOnlyList<ReferenceSearchResult> items) {
        List<(ReferenceSearchResult Item, HashSet<string> Name, HashSet<string> Brand)> kept = [];
        foreach (ReferenceSearchResult item in items) {
            HashSet<string> name = Words(item.Name), brand = Words(item.Brand);
            if (!kept.Any(k => SameProduct(k.Item, k.Name, k.Brand, item, name, brand))) kept.Add((item, name, brand));
        }
        return kept.Select(x => x.Item).ToList();
    }

    private static bool SameProduct(
        ReferenceSearchResult a, HashSet<string> nameA, HashSet<string> brandA,
        ReferenceSearchResult b, HashSet<string> nameB, HashSet<string> brandB) {
        if (a.ReferenceUnit != b.ReferenceUnit) return false;
        bool brandsAgree = brandA.Count == 0 || brandB.Count == 0 || brandA.SetEquals(brandB) ||
                           brandA.IsSubsetOf(nameB) || brandB.IsSubsetOf(nameA);
        if (!brandsAgree) return false;
        HashSet<string> productA = [.. nameA.Except(brandA).Except(brandB)];
        HashSet<string> productB = [.. nameB.Except(brandA).Except(brandB)];
        if (productA.Count == 0 && productB.Count == 0) {
            if (!brandA.SetEquals(brandB) || brandA.Count == 0) return false;
        } else if (!productA.SetEquals(productB)) {
            return false;
        }
        return (a.CarbohydratePer100, b.CarbohydratePer100) switch {
            (null, null) => true,
            ({ } x, { } y) => Math.Abs(x - y) <= Math.Max(1.0, 0.05 * Math.Max(x, y)),
            _ => false,
        };
    }

    /// <summary>The words of a name or brand: lower case, apostrophes dropped, without pack sizes and filler words.</summary>
    private static HashSet<string> Words(string? text) {
        if (string.IsNullOrWhiteSpace(text)) return [];
        string plain = text.ToLowerInvariant().Replace("'", "").Replace("’", "").Replace("&", " and ");
        return [.. NotWord().Split(plain).Where(w => w.Length > 0 && !PackSize().IsMatch(w) && !Filler.Contains(w))];
    }

    private static readonly HashSet<string> Filler = new(StringComparer.Ordinal) {
        "and", "the", "with", "of", "a", "g", "gm", "kg", "ml", "l", "lt", "pack", "pk", "multipack", "x", "value", "share",
    };

    [GeneratedRegex(@"[^\p{L}\p{N}.]+|(?<!\d)\.|\.(?!\d)")]
    private static partial Regex NotWord();

    /// <summary>"200g", "1.25l", "6pk", "x12", "12x", "330"</summary>
    [GeneratedRegex(@"^(x?\d+([.]\d+)?(g|gm|grams?|kg|ml|l|lt|litres?|pk|pack|x|s)?|x\d+)$")]
    private static partial Regex PackSize();

    private static ProductSearchResult Superseded() =>
        new(ProductSearchOutcome.Superseded, [], "A newer search replaced this one.");

    private static ProductSearchResult Unavailable(string message) => new(ProductSearchOutcome.Unavailable, [], message);

    /// <summary>
    /// Waits until <paramref name="seconds"/> have passed since <paramref name="last"/>; false when a newer search
    /// arrived meanwhile (so this one shouldn't be sent).
    /// </summary>
    private async Task<bool> WaitTurnAsync(DateTimeOffset last, double seconds, long ticket, CancellationToken cancellationToken) {
        TimeSpan wait = last + TimeSpan.FromSeconds(seconds) - time.GetUtcNow();
        if (wait > TimeSpan.Zero) await Task.Delay(wait, time, cancellationToken);
        return ticket == Interlocked.Read(ref latest);
    }

    /// <summary>Search-a-licious: the words, with the country as a filter. Null when superseded; throws when it fails.</summary>
    private async Task<List<ReferenceSearchResult>?> SearchaliciousAsync(string words, long ticket, CancellationToken cancellationToken) {
        if (!await WaitTurnAsync(lastSearch, options.MinSecondsBetweenSearches, ticket, cancellationToken)) return null;
        lastSearch = time.GetUtcNow();

        // Its live index can't filter by country (countries_tags is only returned, and "countries" is empty: checked 23
        // Oct 2026), so the country is applied to what comes back (Results).
        Uri url = new(new Uri(options.SearchBaseUrl),
            $"search?q={Uri.EscapeDataString(words)}&langs=en&page_size={SearchaliciousPageSize}&fields={Fields}");
        using JsonDocument document = await GetAsync(url, cancellationToken);
        JsonElement root = document.RootElement;
        if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty("hits", out JsonElement hits) || hits.ValueKind != JsonValueKind.Array) {
            string? error = root.ValueKind == JsonValueKind.Object && root.TryGetProperty("errors", out JsonElement errors) ? errors.GetRawText() : null;
            throw new InvalidOperationException($"Search-a-licious answered without results{(error is null ? "" : ": " + error)}.");
        }
        return Results(hits, "Search-a-licious", words);
    }

    /// <summary>The older search (cgi/search.pl), filtered to the country by tag. Null when superseded; throws when it fails.</summary>
    private async Task<List<ReferenceSearchResult>?> ClassicSearchAsync(string words, long ticket, CancellationToken cancellationToken) {
        if (!await WaitTurnAsync(lastClassicSearch, options.MinSecondsBetweenClassicSearches, ticket, cancellationToken)) return null;
        lastClassicSearch = time.GetUtcNow();

        string country = string.IsNullOrWhiteSpace(options.SearchCountry)
            ? ""
            : $"&tagtype_0=countries&tag_contains_0=contains&tag_0={Uri.EscapeDataString(options.SearchCountry.Trim())}";
        Uri url = new(new Uri(options.BaseUrl),
            $"cgi/search.pl?search_terms={Uri.EscapeDataString(words)}&search_simple=1&action=process&json=1" +
            $"&page_size={PageSize}&fields={Fields}{country}");
        using JsonDocument document = await GetAsync(url, cancellationToken);
        JsonElement root = document.RootElement;
        if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty("products", out JsonElement products) ||
            products.ValueKind != JsonValueKind.Array) {
            throw new InvalidOperationException("Open Food Facts' search answered without products.");
        }
        return Results(products, "The older search", words);
    }

    private async Task<JsonDocument> GetAsync(Uri url, CancellationToken cancellationToken) {
        HttpClient http = httpClients.CreateClient(BarcodeLookup.HttpClientName);
        using HttpResponseMessage response = await http.GetAsync(url, cancellationToken);
        response.EnsureSuccessStatusCode();
        return JsonDocument.Parse(await response.Content.ReadAsStringAsync(cancellationToken));
    }

    /// <summary>
    /// Products with a barcode, a name and some nutrition, each barcode once, in the order given; with a
    /// <see cref="OpenFoodFactsOptions.SearchCountry"/>, only those sold there (by their countries), or with no countries
    /// recorded but an Australian or New Zealand barcode when the country is one of those, listed after.
    /// </summary>
    private List<ReferenceSearchResult> Results(JsonElement products, string service, string words) {
        string country = options.SearchCountry?.Trim() ?? "";
        bool local = country is "en:australia" or "en:new-zealand";
        List<ReferenceSearchResult> sold = [], likely = [];
        HashSet<string> seen = new(StringComparer.Ordinal);
        int listable = 0;
        foreach (JsonElement product in products.EnumerateArray()) {
            if (product.ValueKind != JsonValueKind.Object) continue;
            if (OpenFoodFactsMapper.SearchResult(product) is not { } item || !seen.Add(item.Key)) continue;
            listable++;
            if (country.Length == 0) {
                sold.Add(item);
                continue;
            }
            IReadOnlyList<string> countries = OpenFoodFactsMapper.CountryTags(product);
            if (countries.Contains(country, StringComparer.OrdinalIgnoreCase)) sold.Add(item);
            else if (countries.Count == 0 && local && Barcode.IsAustralianOrNewZealand(item.Key)) likely.Add(item);
        }
        List<ReferenceSearchResult> items = [.. sold, .. likely];
        logger.LogInformation(
            "{Service} gave {Products} products for '{Words}': {Listable} with a barcode, a name and nutrition, {Kept} of them sold in {Country}.",
            service, products.GetArrayLength(), words, listable, items.Count, country.Length == 0 ? "any country" : country);
        if (listable == 0 && products.GetArrayLength() > 0 && products[0].ValueKind == JsonValueKind.Object) {
            // So a change in what Open Food Facts sends shows up in the log, not just as "nothing found".
            string first = products[0].GetRawText();
            logger.LogWarning("None of {Service}'s products for '{Words}' could be listed. The first: {Product}",
                service, words, first.Length > 1500 ? first[..1500] + "…" : first);
        }
        return items;
    }

    // The cache: one row per set of words, beside the barcode cache.

    private SqliteConnection Open() {
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(cachePath))!);
        SqliteConnection connection = new(new SqliteConnectionStringBuilder {
            DataSource = cachePath, Mode = SqliteOpenMode.ReadWriteCreate, Pooling = false,
        }.ToString());
        connection.Open();
        using SqliteCommand create = connection.CreateCommand();
        create.CommandText = """
            CREATE TABLE IF NOT EXISTS off_searches (
                words TEXT PRIMARY KEY,
                results TEXT NOT NULL,
                fetched_at TEXT NOT NULL);
            """;
        create.ExecuteNonQuery();
        return connection;
    }

    private Cached? Read(string words) {
        using SqliteConnection connection = Open();
        using SqliteCommand command = connection.CreateCommand();
        command.CommandText = "SELECT results, fetched_at FROM off_searches WHERE words = $words;";
        command.Parameters.AddWithValue("$words", words);
        using SqliteDataReader reader = command.ExecuteReader();
        if (!reader.Read()) return null;
        List<ReferenceSearchResult>? items;
        try {
            items = JsonSerializer.Deserialize<List<ReferenceSearchResult>>(reader.GetString(0));
        } catch (JsonException) {
            return null;
        }
        // An empty answer kept by an earlier version is ignored, so the words are searched again.
        return items is null || items.Count == 0
            ? null
            : new Cached(items, DateTimeOffset.Parse(reader.GetString(1), System.Globalization.CultureInfo.InvariantCulture));
    }

    private void Write(string words, List<ReferenceSearchResult> items) {
        using SqliteConnection connection = Open();
        using SqliteCommand command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO off_searches (words, results, fetched_at) VALUES ($words, $results, $fetchedAt)
            ON CONFLICT (words) DO UPDATE SET results = excluded.results, fetched_at = excluded.fetched_at;
            """;
        command.Parameters.AddWithValue("$words", words);
        command.Parameters.AddWithValue("$results", JsonSerializer.Serialize(items));
        command.Parameters.AddWithValue("$fetchedAt", time.GetUtcNow().ToString("O"));
        command.ExecuteNonQuery();
    }
}

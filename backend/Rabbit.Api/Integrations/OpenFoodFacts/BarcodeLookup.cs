using System.Net;
using System.Text.Json;
using Microsoft.Data.Sqlite;
using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Integrations.OpenFoodFacts;

/// <summary>Settings for barcode lookups (configuration section Rabbit:OpenFoodFacts).</summary>
public sealed class OpenFoodFactsOptions {
    public bool Enabled { get; set; } = true;

    public string BaseUrl { get; set; } = "https://world.openfoodfacts.org/";

    /// <summary>
    /// Rabbit's Open Food Facts account, optional (<see cref="OpenFoodFactsAccount"/>): signed in, requests get priority
    /// when Open Food Facts is busy. Set both in /etc/rabbit-api.env (Rabbit__OpenFoodFacts__Username, …__Password).
    /// </summary>
    public string? Username { get; set; }

    public string? Password { get; set; }

    /// <summary>The least time between sign-ins (after a session is turned away, or a sign-in fails).</summary>
    public double SignInRetryMinutes { get; set; } = 15;

    /// <summary>Open Food Facts asks apps to name a contact in their User-Agent; optional.</summary>
    public string? ContactEmail { get; set; }

    /// <summary>How long a product found is kept before it's looked up again.</summary>
    public double FoundCacheDays { get; set; } = 30;

    /// <summary>How long "not found" is remembered (products are added all the time).</summary>
    public double NotFoundCacheHours { get; set; } = 24;

    /// <summary>The gap kept between requests: Open Food Facts allows 15 product reads a minute.</summary>
    public double MinSecondsBetweenRequests { get; set; } = 4;

    /// <summary>Search-a-licious, Open Food Facts' search by name (the ingredient search's packaged foods).</summary>
    public string SearchBaseUrl { get; set; } = "https://search.openfoodfacts.org/";

    /// <summary>Only products sold here (an Open Food Facts country tag); empty searches every country.</summary>
    public string SearchCountry { get; set; } = "en:australia";

    /// <summary>How long a search's results are kept before the same words are searched again.</summary>
    public double SearchCacheDays { get; set; } = 7;

    /// <summary>The gap kept between searches sent to Search-a-licious.</summary>
    public double MinSecondsBetweenSearches { get; set; } = 3;

    /// <summary>Whether a failed Search-a-licious search tries Open Food Facts' older search (cgi/search.pl) instead.</summary>
    public bool ClassicSearchFallback { get; set; } = true;

    /// <summary>The gap kept between searches sent to the older search, which allows 10 a minute (this keeps to 6).</summary>
    public double MinSecondsBetweenClassicSearches { get; set; } = 10;

    /// <summary>How long a search service that turned Rabbit away (busy, rate-limited, blocked) is left alone.</summary>
    public double SearchPauseMinutes { get; set; } = 30;

    public string UserAgent =>
        $"Rabbit/1.0 (personal nutrition app{(string.IsNullOrWhiteSpace(ContactEmail) ? "" : "; " + ContactEmail.Trim())})";
}

public enum BarcodeOutcome {
    Found,
    /// <summary>Not in Open Food Facts, or there without nutrition (its name and brand are still given).</summary>
    NotFound,
    /// <summary>Not a valid barcode (wrong length or check digit).</summary>
    Invalid,
    /// <summary>Open Food Facts couldn't be asked and nothing was cached.</summary>
    Unavailable,
}

public sealed record BarcodeResult(BarcodeOutcome Outcome, string? Code, ReferenceFoodDetail? Food, string? Name, string? Brand, string Message);

/// <summary>
/// Looks barcodes up in Open Food Facts for the app (GET /api/reference-foods/off/{barcode}): the code is checked and
/// normalised (<see cref="Barcode"/>), then answered from the cache, or asked for and cached. Products found are kept
/// for <see cref="OpenFoodFactsOptions.FoundCacheDays"/>, "not found" for <see cref="OpenFoodFactsOptions.NotFoundCacheHours"/>,
/// and when Open Food Facts can't be reached an older answer is used rather than none. Requests are spaced to stay
/// within its limits, one at a time. The cache is barcodes.db beside reference.db: Open Food Facts' own data (ODbL),
/// nothing personal, rebuilt by looking things up again, so it needs no migration or backup.
/// </summary>
public sealed class BarcodeLookup(
    IHttpClientFactory httpClients,
    OpenFoodFactsOptions options,
    string cachePath,
    TimeProvider time,
    ILogger<BarcodeLookup> logger) {
    public const string HttpClientName = "OpenFoodFacts";

    /// <summary>Only what the mapper reads, so answers stay small.</summary>
    public const string Fields =
        "code,product_name,product_name_en,generic_name,brands,quantity,product_quantity,product_quantity_unit,serving_size," +
        "serving_quantity,serving_quantity_unit,nutrition_data_per,countries_tags,categories_tags,states_tags,nutriments,last_modified_t";

    private readonly SemaphoreSlim gate = new(1, 1);
    private DateTimeOffset lastRequest = DateTimeOffset.MinValue;

    private sealed record Cached(bool Found, string? Product, DateTimeOffset FetchedAt);

    public async Task<BarcodeResult> LookupAsync(string scanned, CancellationToken cancellationToken) {
        string? code = Barcode.Normalise(scanned);
        if (code is null) return new BarcodeResult(BarcodeOutcome.Invalid, null, null, null, null, $"'{scanned}' isn't a valid barcode.");

        Cached? cached = Read(code);
        if (cached is not null && Fresh(cached)) return Answer(code, cached);
        if (!options.Enabled) {
            return cached is not null
                ? Answer(code, cached)
                : new BarcodeResult(BarcodeOutcome.Unavailable, code, null, null, null, "Barcode lookups are turned off on this server.");
        }

        Cached fetched;
        try {
            fetched = await FetchAsync(code, cancellationToken);
        } catch (Exception e) when (e is HttpRequestException or TaskCanceledException or JsonException && !cancellationToken.IsCancellationRequested) {
            logger.LogWarning(e, "Open Food Facts lookup for {Code} failed.", code);
            return cached is not null
                ? Answer(code, cached)
                : new BarcodeResult(BarcodeOutcome.Unavailable, code, null, null, null, $"Open Food Facts couldn't be reached: {e.Message}");
        }
        Write(code, fetched);
        return Answer(code, fetched);
    }

    private bool Fresh(Cached cached) =>
        time.GetUtcNow() - cached.FetchedAt < (cached.Found
            ? TimeSpan.FromDays(options.FoundCacheDays)
            : TimeSpan.FromHours(options.NotFoundCacheHours));

    private static BarcodeResult Answer(string code, Cached cached) {
        if (!cached.Found || cached.Product is null)
            return new BarcodeResult(BarcodeOutcome.NotFound, code, null, null, null, $"Open Food Facts doesn't have {code}.");
        using JsonDocument product = JsonDocument.Parse(cached.Product);
        OpenFoodFactsFood food = OpenFoodFactsMapper.Map(code, product.RootElement);
        return food.Detail is null
            ? new BarcodeResult(BarcodeOutcome.NotFound, code, null, food.Name, food.Brand, $"Open Food Facts has {food.Name}, but without nutrition information.")
            : new BarcodeResult(BarcodeOutcome.Found, code, food.Detail, food.Name, food.Brand, $"{food.Name}, from Open Food Facts.");
    }

    /// <summary>One request, spaced from the last. A 404 or "status": 0 is "not found"; other failures throw.</summary>
    private async Task<Cached> FetchAsync(string code, CancellationToken cancellationToken) {
        await gate.WaitAsync(cancellationToken);
        try {
            TimeSpan wait = lastRequest + TimeSpan.FromSeconds(options.MinSecondsBetweenRequests) - time.GetUtcNow();
            if (wait > TimeSpan.Zero) await Task.Delay(wait, time, cancellationToken);
            lastRequest = time.GetUtcNow();

            HttpClient http = httpClients.CreateClient(HttpClientName);
            Uri url = new(new Uri(options.BaseUrl), $"api/v2/product/{code}.json?fields={Fields}");
            using HttpResponseMessage response = await http.GetAsync(url, cancellationToken);
            DateTimeOffset now = time.GetUtcNow();
            if (response.StatusCode == HttpStatusCode.NotFound) return new Cached(false, null, now);
            response.EnsureSuccessStatusCode();

            using JsonDocument document = JsonDocument.Parse(await response.Content.ReadAsStringAsync(cancellationToken));
            JsonElement root = document.RootElement;
            bool found = root.TryGetProperty("status", out JsonElement status) && status.ValueKind == JsonValueKind.Number &&
                         status.GetInt32() == 1 && root.TryGetProperty("product", out JsonElement product) &&
                         product.ValueKind == JsonValueKind.Object;
            return found ? new Cached(true, root.GetProperty("product").GetRawText(), now) : new Cached(false, null, now);
        } finally {
            gate.Release();
        }
    }

    // The cache: one row per barcode, created on first use.

    private SqliteConnection Open() {
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(cachePath))!);
        SqliteConnection connection = new(new SqliteConnectionStringBuilder {
            DataSource = cachePath, Mode = SqliteOpenMode.ReadWriteCreate, Pooling = false,
        }.ToString());
        connection.Open();
        using SqliteCommand create = connection.CreateCommand();
        create.CommandText = """
            CREATE TABLE IF NOT EXISTS off_products (
                code TEXT PRIMARY KEY,
                found INTEGER NOT NULL,
                product TEXT,
                fetched_at TEXT NOT NULL);
            """;
        create.ExecuteNonQuery();
        return connection;
    }

    private Cached? Read(string code) {
        using SqliteConnection connection = Open();
        using SqliteCommand command = connection.CreateCommand();
        command.CommandText = "SELECT found, product, fetched_at FROM off_products WHERE code = $code;";
        command.Parameters.AddWithValue("$code", code);
        using SqliteDataReader reader = command.ExecuteReader();
        return reader.Read()
            ? new Cached(reader.GetInt64(0) == 1, reader.IsDBNull(1) ? null : reader.GetString(1),
                DateTimeOffset.Parse(reader.GetString(2), System.Globalization.CultureInfo.InvariantCulture))
            : null;
    }

    private void Write(string code, Cached cached) {
        using SqliteConnection connection = Open();
        using SqliteCommand command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO off_products (code, found, product, fetched_at) VALUES ($code, $found, $product, $fetchedAt)
            ON CONFLICT (code) DO UPDATE SET found = excluded.found, product = excluded.product, fetched_at = excluded.fetched_at;
            """;
        command.Parameters.AddWithValue("$code", code);
        command.Parameters.AddWithValue("$found", cached.Found ? 1 : 0);
        command.Parameters.AddWithValue("$product", (object?)cached.Product ?? DBNull.Value);
        command.Parameters.AddWithValue("$fetchedAt", cached.FetchedAt.ToString("O"));
        command.ExecuteNonQuery();
    }
}

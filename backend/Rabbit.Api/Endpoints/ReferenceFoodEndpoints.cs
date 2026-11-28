using Rabbit.Api.Integrations.FoodReference;
using Rabbit.Api.Integrations.OpenFoodFacts;

namespace Rabbit.Api.Endpoints;

/// <summary>
/// Searching published nutrition data (AUSNUT, and AFCD's foods AUSNUT doesn't have) and fetching a food in the shape
/// the app saves to its catalogue, with every value FSANZ publishes for it (AFCD's beside AUSNUT's where both have the
/// food), plus the reference data's build status and controls. Adding a food is the app saving the returned document
/// as its own Food and uploading it to /api/foods like any other, so later builds never change it. Until a reference
/// database has been built on this server, search and fetch return 503 (and /api/reference-sources says it isn't
/// available). Packaged foods come from Open Food Facts by barcode: /api/reference-foods/off/{barcode}, and by name:
/// /api/reference-foods/off?q= (<see cref="ProductSearch"/>), which work whether or not a reference database has been
/// built.
/// </summary>
public static class ReferenceFoodEndpoints {
    private const int MaxQuery = 200;
    // One build holds every provider, so activating or rolling back through either acts on the whole build.
    private static readonly HashSet<string> Providers =
        new([ReferenceSourceInfo.Ausnut2023.Provider, ReferenceSourceInfo.Afcd3.Provider], StringComparer.Ordinal);

    public static void MapReferenceFoodEndpoints(this WebApplication app) {
        app.MapGet("/api/reference-foods", async Task<IResult> (
            ReferenceFoodStore store,
            string? q,
            int? limit,
            CancellationToken cancellationToken) => {
                string query = q?.Trim() ?? string.Empty;
                if (query.Length is < 2 or > MaxQuery)
                    return Results.BadRequest(new { Error = $"q must be between 2 and {MaxQuery} characters." });
                int requested = limit ?? 20;
                if (requested is < 1 or > ReferenceFoodStore.MaxLimit)
                    return Results.BadRequest(new { Error = $"limit must be between 1 and {ReferenceFoodStore.MaxLimit}." });
                if (!store.Available) return Unavailable();

                List<ReferenceSearchResult> items = await store.SearchAsync(query, requested, cancellationToken);
                return Results.Ok(new { Items = items });
            });

        // Packaged foods by name, from Open Food Facts (separate from the search above, which it doesn't slow down).
        app.MapGet("/api/reference-foods/off", async Task<IResult> (
            ProductSearch search,
            string? q,
            int? limit,
            CancellationToken cancellationToken) => {
                string query = q?.Trim() ?? string.Empty;
                if (query.Length is < ProductSearch.MinQuery or > ProductSearch.MaxQuery)
                    return Results.BadRequest(new { Error = $"q must be between {ProductSearch.MinQuery} and {ProductSearch.MaxQuery} characters." });
                int requested = limit ?? 20;
                if (requested is < 1 or > ProductSearch.MaxLimit)
                    return Results.BadRequest(new { Error = $"limit must be between 1 and {ProductSearch.MaxLimit}." });

                ProductSearchResult result = await search.SearchAsync(query, requested, cancellationToken);
                return result.Outcome switch {
                    ProductSearchOutcome.Found => Results.Ok(new { result.Items }),
                    ProductSearchOutcome.Superseded => Results.Conflict(new { Error = result.Message }),
                    _ => Results.Json(new { Error = result.Message }, statusCode: StatusCodes.Status502BadGateway),
                };
            });

        app.MapGet("/api/reference-foods/{provider}/{key}", async Task<IResult> (
            ReferenceFoodStore store,
            BarcodeLookup barcodes,
            string provider,
            string key,
            CancellationToken cancellationToken) => {
                if (provider == OpenFoodFactsMapper.Provider) return await LookupBarcode(barcodes, key, cancellationToken);
                if (!store.Available) return Unavailable();
                ReferenceFoodDetail? food = await store.GetAsync(provider, key, cancellationToken);
                return food is null
                    ? Results.NotFound(new { Error = $"No reference food '{provider}/{key}'." })
                    : Results.Ok(food);
            });

        // What's built, what's waiting, and how the last checks went.
        app.MapGet("/api/reference-sources", async (
            ReferenceFoodStore store,
            ReferenceUpdater updater,
            ReferenceUpdaterOptions options,
            CancellationToken cancellationToken) => {
                ReferenceUpdateState state = updater.ReadState();
                return Results.Ok(new {
                    store.Available,
                    Providers = store.Available ? await store.ProvidersAsync(cancellationToken) : new List<ReferenceProviderStatus>(),
                    Updates = new {
                        options.Enabled,
                        options.IntervalHours,
                        options.PageUrl,
                        options.AfcdPageUrl,
                        state.Active,
                        state.Previous,
                        state.Pending,
                        state.LastCheck,
                        RecentChecks = state.History,
                    },
                });
            });

        // Checks FSANZ now (downloads only what changed). Returns the check's outcome.
        app.MapPost("/api/reference-sources/check", async (ReferenceUpdater updater, CancellationToken cancellationToken) =>
            Results.Ok(await updater.CheckAsync("manual", cancellationToken)));

        // Makes a pending build (a new release, or a revision that changed a lot) the active one.
        app.MapPost("/api/reference-sources/{provider}/activate", async Task<IResult> (
            string provider,
            ReferenceUpdater updater,
            CancellationToken cancellationToken) => {
                if (!Providers.Contains(provider)) return Results.NotFound(new { Error = $"No reference provider '{provider}'." });
                (bool done, string message) = await updater.ActivateAsync(cancellationToken);
                return done ? Results.Ok(new { Message = message }) : Results.Conflict(new { Error = message });
            });

        // Goes back to the build the active one replaced (and calling it again goes forward).
        app.MapPost("/api/reference-sources/{provider}/rollback", async Task<IResult> (
            string provider,
            ReferenceUpdater updater,
            CancellationToken cancellationToken) => {
                if (!Providers.Contains(provider)) return Results.NotFound(new { Error = $"No reference provider '{provider}'." });
                (bool done, string message) = await updater.RollbackAsync(cancellationToken);
                return done ? Results.Ok(new { Message = message }) : Results.Conflict(new { Error = message });
            });
    }

    /// <summary>
    /// A barcode looked up in Open Food Facts: the food (200); not found, with the product's name and brand when Open
    /// Food Facts has it without nutrition, so the app can start a food from them (404, "notFound": true); not a barcode
    /// (400); or Open Food Facts couldn't be asked (502).
    /// </summary>
    private static async Task<IResult> LookupBarcode(BarcodeLookup barcodes, string code, CancellationToken cancellationToken) {
        BarcodeResult result = await barcodes.LookupAsync(code, cancellationToken);
        return result.Outcome switch {
            BarcodeOutcome.Found => Results.Ok(result.Food),
            BarcodeOutcome.NotFound => Results.NotFound(new {
                Error = result.Message, NotFound = true, result.Code, result.Name, result.Brand,
            }),
            BarcodeOutcome.Invalid => Results.BadRequest(new { Error = result.Message }),
            _ => Results.Json(new { Error = result.Message, result.Code }, statusCode: StatusCodes.Status502BadGateway),
        };
    }

    private static IResult Unavailable() =>
        Results.Json(new { Error = "Reference foods aren't available: no reference database has been built on this server." },
            statusCode: StatusCodes.Status503ServiceUnavailable);
}

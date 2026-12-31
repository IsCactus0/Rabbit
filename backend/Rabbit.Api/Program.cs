using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;
using Rabbit.Api.Data;
using Rabbit.Api.Endpoints;
using Rabbit.Api.Integrations.FoodReference;
using Rabbit.Api.Integrations.Glooko;
using Rabbit.Api.Integrations.LibreLinkUp;
using Rabbit.Api.Integrations.OpenFoodFacts;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Analytics;
using Rabbit.Api.Services.Glucose;
using Rabbit.Api.Services.Backups;
using Rabbit.Api.Services.Forecasting;
using System.Security.Cryptography;
using System.Text;

// "build-reference …" builds the reference food database and exits (Integrations/FoodReference).
bool buildReference = args is [ReferenceBuildCommand.Name, ..];

WebApplicationBuilder builder =
    WebApplication.CreateBuilder(buildReference ? Array.Empty<string>() : args);

// Entity Framework logs every SQL command at Information, burying the service's own messages in the journal.
// Failed commands still appear (they're logged as errors). Remove this line to see every command while debugging.
builder.Logging.AddFilter("Microsoft.EntityFrameworkCore.Database.Command", LogLevel.Warning);

// Configuration.
string databasePath =
    builder.Configuration["Rabbit:DatabasePath"]
    ?? Path.Combine(
        builder.Environment.ContentRootPath,
        "data",
        "rabbit.db");

// Reference foods (published nutrition data): a separate, read-only database that each build replaces whole.
string referenceDatabasePath =
    builder.Configuration["Rabbit:ReferenceDatabasePath"]
    ?? Path.Combine(
        Path.GetDirectoryName(Path.GetFullPath(databasePath))!,
        "reference",
        "reference.db");

if (buildReference) {
    Environment.ExitCode = await ReferenceBuildCommand.RunAsync(args[1..], referenceDatabasePath, Console.Out);
    return;
}

string apiKey =
    builder.Configuration["Rabbit:ApiKey"]
    ?? throw new InvalidOperationException(
        "Rabbit:ApiKey has not been configured.");

Directory.CreateDirectory(
    Path.GetDirectoryName(
        Path.GetFullPath(databasePath))!);

// Database.
builder.Services.AddDbContext<RabbitDatabaseContext>(options => options.UseSqlite($"Data Source={databasePath}"));
builder.Services.Configure<LibreLinkUpOptions>(builder.Configuration.GetSection("LibreLinkUp"));
builder.Services.AddHttpClient("LibreLinkUp", client => client.Timeout = TimeSpan.FromSeconds(30));
builder.Services.AddSingleton<LibreLinkUpClient>();
builder.Services.AddScoped<GlucoseCollectionService>();
builder.Services.Configure<GlucoseCollectorOptions>(builder.Configuration.GetSection("GlucoseCollector"));
builder.Services.AddSingleton<GlucoseCollectionGate>();
builder.Services.AddHostedService<GlucoseBackgroundService>();
builder.Services.AddSingleton<GlucoseCollectionDiagnostics>();
builder.Services.Configure<ShadowForecastOptions>(
builder.Configuration.GetSection("Rabbit:ShadowForecasting"));
builder.Services.AddHostedService<ShadowForecastWorker<RabbitDatabaseContext>>();
builder.Services.AddSingleton(new ReferenceFoodStore(referenceDatabasePath));
// Keeps reference.db current with FSANZ's AUSNUT files (Rabbit:ReferenceUpdates; on by default, weekly).
builder.Services.AddSingleton(
    builder.Configuration.GetSection("Rabbit:ReferenceUpdates").Get<ReferenceUpdaterOptions>() ?? new ReferenceUpdaterOptions());
builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddHttpClient(ReferenceUpdater.HttpClientName, client => {
    client.Timeout = TimeSpan.FromMinutes(2);
    client.DefaultRequestHeaders.UserAgent.ParseAdd("Rabbit/1.0 (personal nutrition app; reference data updater)");
});
builder.Services.AddSingleton(services => new ReferenceUpdater(
    services.GetRequiredService<IHttpClientFactory>(),
    services.GetRequiredService<ReferenceUpdaterOptions>(),
    services.GetRequiredService<ReferenceFoodStore>(),
    services.GetRequiredService<TimeProvider>(),
    services.GetRequiredService<ILogger<ReferenceUpdater>>()));
builder.Services.AddHostedService<ReferenceUpdaterService>();
// Packaged foods by barcode and by name from Open Food Facts (Rabbit:OpenFoodFacts), cached in barcodes.db beside
// reference.db. With an account set, requests carry Rabbit's signed-in session (priority when Open Food Facts is busy).
OpenFoodFactsOptions openFoodFacts =
    builder.Configuration.GetSection("Rabbit:OpenFoodFacts").Get<OpenFoodFactsOptions>() ?? new OpenFoodFactsOptions();
string barcodeCachePath = Path.Combine(Path.GetDirectoryName(Path.GetFullPath(referenceDatabasePath))!, "barcodes.db");
builder.Services.AddSingleton(openFoodFacts);
builder.Services.AddSingleton(services => new OpenFoodFactsAccount(
    services.GetRequiredService<IHttpClientFactory>(),
    services.GetRequiredService<OpenFoodFactsOptions>(),
    barcodeCachePath,
    services.GetRequiredService<TimeProvider>(),
    services.GetRequiredService<ILogger<OpenFoodFactsAccount>>()));
builder.Services.AddTransient<OpenFoodFactsSessionHandler>();
// Cookies are handled by OpenFoodFactsSessionHandler, not the HTTP handler (which the factory replaces every few minutes).
builder.Services.AddHttpClient(BarcodeLookup.HttpClientName, client => {
    client.Timeout = TimeSpan.FromSeconds(10);
    client.DefaultRequestHeaders.UserAgent.TryParseAdd(openFoodFacts.UserAgent);
}).ConfigurePrimaryHttpMessageHandler(() => new SocketsHttpHandler { UseCookies = false })
  .AddHttpMessageHandler<OpenFoodFactsSessionHandler>();
builder.Services.AddHttpClient(OpenFoodFactsAccount.SignInClientName, client => {
    client.Timeout = TimeSpan.FromSeconds(15);
    client.DefaultRequestHeaders.UserAgent.TryParseAdd(openFoodFacts.UserAgent);
}).ConfigurePrimaryHttpMessageHandler(() => new SocketsHttpHandler { UseCookies = false });
builder.Services.AddSingleton(services => new BarcodeLookup(
    services.GetRequiredService<IHttpClientFactory>(),
    services.GetRequiredService<OpenFoodFactsOptions>(),
    barcodeCachePath,
    services.GetRequiredService<TimeProvider>(),
    services.GetRequiredService<ILogger<BarcodeLookup>>()));
builder.Services.AddSingleton(services => new ProductSearch(
    services.GetRequiredService<IHttpClientFactory>(),
    services.GetRequiredService<OpenFoodFactsOptions>(),
    barcodeCachePath,
    services.GetRequiredService<TimeProvider>(),
    services.GetRequiredService<ILogger<ProductSearch>>()));
// Nightly backups of rabbit.db to the backup drive (Rabbit:Backups; off until Folder is set).
builder.Services.AddSingleton(
    builder.Configuration.GetSection("Rabbit:Backups").Get<BackupOptions>() ?? new BackupOptions());
builder.Services.AddSingleton(services => new DatabaseBackup(
    databasePath,
    services.GetRequiredService<BackupOptions>(),
    services.GetRequiredService<TimeProvider>(),
    services.GetRequiredService<ILogger<DatabaseBackup>>()));
builder.Services.AddHostedService<BackupService>();
builder.Services.AddScoped<AnalyticsRepository>();
// The insulin pump's records from Glooko (the Glooko section; off until enabled). Read-only.
// GlookoClient keeps its own session, and redirects aren't followed because requests carry the account's details.
builder.Services.Configure<GlookoOptions>(builder.Configuration.GetSection("Glooko"));
builder.Services.AddHttpClient(GlookoClient.HttpClientName, client => client.Timeout = TimeSpan.FromSeconds(60))
    .ConfigurePrimaryHttpMessageHandler(() => new SocketsHttpHandler { UseCookies = false, AllowAutoRedirect = false });
builder.Services.AddSingleton<GlookoClient>();
builder.Services.AddSingleton<PumpCollector>();
builder.Services.AddHostedService<PumpCollectorService>();

WebApplication app = builder.Build();

// Optional migration on startup, for the home server.
if (app.Configuration.GetValue<bool>(
    "Rabbit:ApplyMigrationsOnStartup")) {
    using IServiceScope scope = app.Services.CreateScope();

    RabbitDatabaseContext database =
        scope.ServiceProvider
            .GetRequiredService<RabbitDatabaseContext>();

    await database.Database.MigrateAsync();
}

// Protect /api endpoints.
byte[] expectedKey = Encoding.UTF8.GetBytes(apiKey);

app.Use(async (context, next) => {
    if (context.Request.Path.StartsWithSegments("/api")) {
        string suppliedKey =
            context.Request.Headers["X-Rabbit-Key"].ToString();

        byte[] suppliedBytes =
            Encoding.UTF8.GetBytes(suppliedKey);

        bool valid =
            suppliedBytes.Length == expectedKey.Length &&
            CryptographicOperations.FixedTimeEquals(
                suppliedBytes, expectedKey);

        if (!valid) {
            context.Response.StatusCode = 401;
            return;
        }
    }

    await next(context);
});

// Public health check.
app.MapGet("/health", () => Results.Ok(new {
    Status = "Running",
    Application = "Rabbit"
}));

// Measurement and event endpoints (see Endpoints/).
app.MapMeasurementEndpoints();
app.MapEventEndpoints();
app.MapFoodEndpoints();
app.MapRestoreEndpoints();
app.MapBackupEndpoints();
app.MapReferenceFoodEndpoints();
app.MapAnalyticsEndpoints();
app.MapPumpEndpoints();

app.MapGet("/api/glucose/test", async (
    LibreLinkUpClient libre,
    CancellationToken cancellationToken) => {
        LibreGlucoseSnapshot snapshot =
            await libre.FetchAsync(cancellationToken);

        return Results.Ok(snapshot);
    });

app.MapPost("/api/glucose/collect", async (
    GlucoseCollectionService collector,
    CancellationToken cancellationToken) => {
        GlucoseCollectionResult result =
            await collector.CollectAsync(cancellationToken);

        return Results.Ok(result);
    });


app.MapGet("/api/glucose", async (
    RabbitDatabaseContext database,
    int? hours,
    CancellationToken cancellationToken) => {
        // Default to 24 hours.
        int requestedHours = hours ?? 24;

        // Limit queries to a maximum of 31 days (the app's Insights shows up to 30).
        if (requestedHours < 1 || requestedHours > 744)
            return Results.BadRequest(new {
                Error = "Hours must be between 1 and 744."
            });

        DateTimeOffset end = DateTimeOffset.UtcNow;
        DateTimeOffset start = end.AddHours(-requestedHours);

        long startMs = start.ToUnixTimeMilliseconds();
        long endMs = end.ToUnixTimeMilliseconds();

        // The display series: realtime readings as the phone shows them, gaps filled from Libre's 15-minute
        // history (Services/Glucose/GlucoseSeries).
        List<GlucoseSeries.Reading> records =
            await GlucoseSeries.DisplayAsync(
                database, startMs, endMs, cancellationToken);

        // Convert database records to API responses.
        var readings = records.Select(x => new {
            x.Source,
            x.Stream,

            Timestamp = DateTimeOffset
                .FromUnixTimeMilliseconds(x.TimestampUnixMs),

            x.GlucoseMgDl,

            GlucoseMmolL = Math.Round(
                x.GlucoseMgDl / 18.01559, 1)
        }).ToList();

        return Results.Ok(new {
            Start = start,
            End = end,
            Hours = requestedHours,
            Count = readings.Count,
            Series = GlucoseSeries.DisplayDescription,
            Readings = readings
        });
    });

app.MapGet("/api/glucose/status", async (
    RabbitDatabaseContext database,
    IOptions<GlucoseCollectorOptions> collectorOptions,
    CancellationToken cancellationToken) => {
        GlucoseCollectionStatus? status =
            await database.GlucoseCollectionStatuses
                .AsNoTracking()
                .SingleOrDefaultAsync(
                    x => x.ID == 1,
                    cancellationToken);

        static DateTimeOffset? ToTimestamp(long? unixMs) =>
            unixMs.HasValue
                ? DateTimeOffset.FromUnixTimeMilliseconds(unixMs.Value)
                : null;

        return Results.Ok(new {
            CollectorEnabled = collectorOptions.Value.Enabled,
            IntervalMinutes = collectorOptions.Value.IntervalMinutes,

            LastAttemptAt =
                ToTimestamp(status?.LastAttemptAtUnixMs),

            LastAttemptSucceeded = status?.LastAttemptSucceeded,
            LastTrigger = status?.LastTrigger,

            LastSuccessAt =
                ToTimestamp(status?.LastSuccessAtUnixMs),

            LastFailureAt =
                ToTimestamp(status?.LastFailureAtUnixMs),

            LatestMeasurementAt =
                ToTimestamp(status?.LatestMeasurementAtUnixMs),

            ConsecutiveFailures = status?.ConsecutiveFailures ?? 0,
            LastDurationMs = status?.LastDurationMs,

            LastHttpStatusCode = status?.LastHttpStatusCode,
            LastErrorType = status?.LastErrorType,

            LastSuccessfulCollection =
                status?.LastFetched is not null
                    ? new {
                        Fetched = status.LastFetched,
                        Inserted = status.LastInserted,
                        Updated = status.LastUpdated,
                        Unchanged = status.LastUnchanged
                    }
                    : null
        });
    });

app.Run();
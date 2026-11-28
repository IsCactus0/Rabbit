using Microsoft.Extensions.Options;
using System.Net;

namespace Rabbit.Api.Integrations.LibreLinkUp;

public sealed class GlucoseBackgroundService(
    IServiceScopeFactory scopeFactory,
    IOptions<GlucoseCollectorOptions> options,
    ILogger<GlucoseBackgroundService> logger) : BackgroundService {
    private readonly IServiceScopeFactory _scopeFactory = scopeFactory;
    private readonly GlucoseCollectorOptions _options = options.Value;
    private readonly ILogger<GlucoseBackgroundService> _logger = logger;

    protected override async Task ExecuteAsync(
        CancellationToken stoppingToken) {

        if (!_options.Enabled) {
            _logger.LogInformation(
                "Background glucose collection is disabled.");
            return;
        }

        if (_options.IntervalMinutes is < 5 or > 120) {
            _logger.LogError(
                "Glucose collection interval must be " +
                "between 5 and 120 minutes.");
            return;
        }

        _logger.LogInformation(
            "Background glucose collection started. " +
            "Interval: {Minutes} minutes.",
            _options.IntervalMinutes);

        // Allow the web host to finish starting before
        // performing the first collection.
        await Task.Yield();

        int consecutiveFailures = 0;

        while (!stoppingToken.IsCancellationRequested) {
            TimeSpan delay = TimeSpan.FromMinutes(
                _options.IntervalMinutes);

            try {
                await using AsyncServiceScope scope =
                    _scopeFactory.CreateAsyncScope();

                GlucoseCollectionService collector =
                    scope.ServiceProvider.GetRequiredService<
                        GlucoseCollectionService>();

                GlucoseCollectionResult result =
                    await collector.CollectAsync(
                        stoppingToken,
                        GlucoseCollectionTrigger.Background);

                consecutiveFailures = 0;

                _logger.LogInformation(
                    "Glucose collection completed. " +
                    "Fetched: {Fetched}, " +
                    "Inserted: {Inserted}, " +
                    "Updated: {Updated}, " +
                    "Unchanged: {Unchanged}.",
                    result.Fetched,
                    result.Inserted,
                    result.Updated,
                    result.Unchanged);
            } catch (OperationCanceledException)
                  when (stoppingToken.IsCancellationRequested) {
                break;
            } catch (HttpRequestException exception)
                  when (exception.StatusCode == HttpStatusCode.Forbidden) {
                _logger.LogError(
                    "LibreLinkUp denied access (HTTP 403). " +
                    "Background collection has stopped " +
                    "to avoid repeated rejected requests.");

                return;
            } catch (Exception exception) {
                consecutiveFailures++;

                // Exponential backoff, capped at 60 minutes.
                double multiplier = Math.Pow(
                    2, Math.Min(consecutiveFailures, 5));

                double minutes = Math.Min(
                    60,
                    _options.IntervalMinutes * multiplier);

                delay = TimeSpan.FromMinutes(minutes);

                _logger.LogWarning(
                    "Glucose collection failed ({ErrorType}). " +
                    "HTTP: {StatusCode}. " +
                    "Retrying in {Minutes} minutes.",
                    exception.GetType().Name,
                    (exception as HttpRequestException)?
                        .StatusCode?.ToString() ?? "N/A",
                    minutes);
            }

            try {
                await Task.Delay(delay, stoppingToken);
            } catch (OperationCanceledException)
                  when (stoppingToken.IsCancellationRequested) {
                break;
            }
        }

        _logger.LogInformation(
            "Background glucose collection stopped.");
    }
}

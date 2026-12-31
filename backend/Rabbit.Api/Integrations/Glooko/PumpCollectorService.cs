using Microsoft.Extensions.Options;
using System.Net;

namespace Rabbit.Api.Integrations.Glooko;

/// <summary>Runs <see cref="PumpCollector"/> on a schedule, backing off after failures.</summary>
public sealed class PumpCollectorService(
    IServiceProvider services,
    IOptions<GlookoOptions> options,
    TimeProvider time,
    ILogger<PumpCollectorService> logger) : BackgroundService {
    protected override async Task ExecuteAsync(CancellationToken stoppingToken) {
        int interval = options.Value.IntervalMinutes;
        if (!options.Value.Enabled) {
            logger.LogInformation("Pump collection is off: Glooko:Enabled isn't set.");
            return;
        }
        if (interval is < 15 or > 1440) {
            logger.LogError("Glooko:IntervalMinutes must be between 15 and 1440.");
            return;
        }
        await Task.Yield();

        int failures = 0;
        try {
            // Resolved here so that a bad setting stops this collector and not the server.
            PumpCollector collector = services.GetRequiredService<PumpCollector>();
            while (true) {
                TimeSpan wait = TimeSpan.FromMinutes(interval);
                try {
                    PumpCollectionResult result = await collector.CollectAsync(stoppingToken);
                    failures = 0;
                    logger.LogInformation("Pump collection completed. Inserted: {Inserted}, updated: {Updated}.",
                        result.Inserted, result.Updated);
                } catch (Exception e) when (e is GlookoSignInException ||
                                            (e as HttpRequestException)?.StatusCode == HttpStatusCode.Forbidden) {
                    // Repeating a refused sign-in could lock the account.
                    logger.LogError("Pump collection has stopped until the server restarts: {Reason}", e.Message);
                    return;
                } catch (Exception e) when (!stoppingToken.IsCancellationRequested) {
                    wait = TimeSpan.FromMinutes(Math.Min(1440, interval * Math.Pow(2, Math.Min(++failures, 5))));
                    logger.LogWarning("Pump collection failed ({ErrorType}, HTTP {Status}). Next try in {Minutes} minutes.",
                        e.GetType().Name, (int?)(e as HttpRequestException)?.StatusCode, wait.TotalMinutes);
                }
                await Task.Delay(wait, time, stoppingToken);
            }
        } catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) {
            // Shutting down.
        } catch (Exception e) {
            logger.LogError(e, "Pump collection couldn't start.");
        }
    }
}

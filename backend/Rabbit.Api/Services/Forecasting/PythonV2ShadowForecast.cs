using System.Diagnostics;
using System.Text;
using System.Text.Json;

namespace Rabbit.Api.Services.Forecasting;

/// <summary>
/// Invokes the frozen V2 15-minute Python bridge for shadow research only.
/// The caller supplies arrival-time-filtered measurements in raw mg/dL.
/// A skipped response is not a forecast; an invalid response is an error.
/// </summary>
public static class PythonV2ShadowForecast
{
    public const string ModelID = "rabbit-v2-dynamics-persistence-residual";
    public const string ModelVersion = "candidate-v2-1";
    public const string FeatureVersion = "glucose-landmarks-v2";
    public const int HorizonMinutes = 15;

    private const int MaxHistoryRows = 256;
    private const int MaxRequestBytes = 131_072;
    private const long MinuteMs = 60_000;

    public readonly record struct InputReading(
        long TimestampUnixMs, double GlucoseMgDl, long ReceivedAtUnixMs);

    public sealed record Prediction(double MmolL, double ResidualMmolL);

    public static async Task<Prediction?> PredictAsync(
        IReadOnlyList<InputReading> chronologicalHistory,
        long originUnixMs,
        long asOfUnixMs,
        ShadowForecastOptions options,
        CancellationToken cancellationToken)
    {
        if (originUnixMs <= 0 || asOfUnixMs < originUnixMs)
            throw new ArgumentOutOfRangeException(nameof(asOfUnixMs));
        if (chronologicalHistory.Count > MaxHistoryRows)
            throw new ArgumentException("Too many V2 history readings.", nameof(chronologicalHistory));
        if (options.V2InferenceTimeoutSeconds is < 1 or > 60)
            throw new InvalidOperationException("Invalid V2 inference timeout setting.");

        long previousMs = 0;
        foreach (InputReading reading in chronologicalHistory)
        {
            if (reading.TimestampUnixMs <= previousMs ||
                reading.TimestampUnixMs < originUnixMs - 64 * MinuteMs ||
                reading.TimestampUnixMs > originUnixMs ||
                reading.ReceivedAtUnixMs <= 0 || reading.ReceivedAtUnixMs > asOfUnixMs ||
                !double.IsFinite(reading.GlucoseMgDl) || reading.GlucoseMgDl <= 0)
                throw new ArgumentException("Invalid V2 input history or arrival-time snapshot.");
            previousMs = reading.TimestampUnixMs;
        }

        string payload = JsonSerializer.Serialize(new
        {
            schema_version = 1,
            model_id = ModelID,
            model_version = ModelVersion,
            feature_version = FeatureVersion,
            horizon_minutes = HorizonMinutes,
            origin_timestamp_unix_ms = originUnixMs,
            as_of_unix_ms = asOfUnixMs,
            history = chronologicalHistory.Select(reading => new
            {
                timestamp_unix_ms = reading.TimestampUnixMs,
                glucose_mg_dl = reading.GlucoseMgDl,
                received_at_unix_ms = reading.ReceivedAtUnixMs
            })
        });
        if (Encoding.UTF8.GetByteCount(payload) > MaxRequestBytes)
            throw new InvalidOperationException("V2 inference request exceeds Python input limit.");

        ProcessStartInfo start = new()
        {
            FileName = options.PythonExecutable,
            UseShellExecute = false,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            CreateNoWindow = true
        };
        start.ArgumentList.Add(options.V2InferenceScript);
        start.ArgumentList.Add("--mode");
        start.ArgumentList.Add("infer");

        using Process process = new() { StartInfo = start };
        if (!process.Start())
            throw new InvalidOperationException("Could not start Rabbit V2 Python inference process.");

        using CancellationTokenSource timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(options.V2InferenceTimeoutSeconds));
        try
        {
            // Read both pipes before waiting, preventing pipe-buffer deadlocks.
            Task<string> stdoutTask = process.StandardOutput.ReadToEndAsync(timeout.Token);
            Task<string> stderrTask = process.StandardError.ReadToEndAsync(timeout.Token);
            await process.StandardInput.WriteAsync(payload.AsMemory(), timeout.Token);
            process.StandardInput.Close();
            await process.WaitForExitAsync(timeout.Token);
            string stdout = await stdoutTask;
            string stderr = await stderrTask;

            if (process.ExitCode != 0)
                throw new InvalidOperationException(
                    $"V2 inference exited {process.ExitCode}: {stderr.Trim()}");
            using JsonDocument json = JsonDocument.Parse(stdout);
            JsonElement response = json.RootElement;
            ValidateIdentity(response, originUnixMs, asOfUnixMs);

            string? status = response.GetProperty("status").GetString();
            if (status == "skipped")
            {
                string? reason = response.GetProperty("reason").GetString();
                if (reason is not ("origin_unavailable" or "incomplete_landmarks"))
                    throw new InvalidOperationException("Unknown V2 skip reason.");
                return null;
            }
            if (status != "ok")
                throw new InvalidOperationException("Unexpected V2 inference response status.");
            if (response.GetProperty("input_max_timestamp_unix_ms").GetInt64() != originUnixMs)
                throw new InvalidOperationException("V2 inference response input origin mismatch.");

            // Check that every reported anchor is within the transmitted snapshot.
            JsonElement anchors = response.GetProperty("landmark_timestamps_unix_ms");
            foreach (int landmark in new[] { 15, 30, 60 })
            {
                long anchorMs = anchors.GetProperty(landmark.ToString()).GetInt64();
                if (anchorMs > originUnixMs || anchorMs < originUnixMs - 64 * MinuteMs ||
                    !chronologicalHistory.Any(reading => reading.TimestampUnixMs == anchorMs))
                    throw new InvalidOperationException("V2 landmark timestamp is not in the input history.");
            }

            double prediction = response.GetProperty("prediction_mmol_l").GetDouble();
            double residual = response.GetProperty("residual_mmol_l").GetDouble();
            if (!double.IsFinite(prediction) || prediction < 0 || !double.IsFinite(residual))
                throw new InvalidOperationException("V2 inference returned an invalid prediction.");
            return new Prediction(prediction, residual);
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            TryKill(process);
            throw new TimeoutException("V2 inference timed out; baseline forecasts remain unaffected.");
        }
        catch
        {
            TryKill(process);
            throw;
        }
    }

    private static void ValidateIdentity(JsonElement response, long originUnixMs, long asOfUnixMs)
    {
        if (response.ValueKind != JsonValueKind.Object ||
            response.GetProperty("schema_version").GetInt32() != 1 ||
            response.GetProperty("model_id").GetString() != ModelID ||
            response.GetProperty("model_version").GetString() != ModelVersion ||
            response.GetProperty("feature_version").GetString() != FeatureVersion ||
            response.GetProperty("horizon_minutes").GetInt32() != HorizonMinutes ||
            response.GetProperty("origin_timestamp_unix_ms").GetInt64() != originUnixMs ||
            response.GetProperty("as_of_unix_ms").GetInt64() != asOfUnixMs)
            throw new InvalidOperationException("V2 inference response identity mismatch.");
    }

    private static void TryKill(Process process)
    {
        try
        {
            if (!process.HasExited)
                process.Kill(entireProcessTree: true);
        }
        catch (InvalidOperationException) { }
    }
}

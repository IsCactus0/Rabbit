using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;

namespace Rabbit.Monitor;

public sealed record MonitorSnapshot(
    DateTime TimestampUtc,
    string ApiHealth,
    string ServiceState,
    string ServiceSubState,
    int? RestartCount,
    double? CpuPercent,
    double? MemoryPercent,
    double? DiskPercent,
    long? MemoryUsedBytes,
    long? MemoryTotalBytes,
    long? DiskUsedBytes,
    long? DiskTotalBytes,
    double? HostUptimeSeconds);

public sealed record JournalResponse(bool Enabled, string? Message, IReadOnlyList<string> Lines);

public sealed class MonitorReader(IHttpClientFactory clients, IConfiguration configuration)
{
    private sealed record UnitState(string State, string SubState, int? RestartCount);
    private sealed record CpuCounters(long Total, long Idle);

    public async Task<MonitorSnapshot> GetStatusAsync(CancellationToken cancellationToken)
    {
        Task<string> healthTask = CheckRabbitHealthAsync(cancellationToken);
        Task<UnitState> unitTask = ReadUnitStateAsync(cancellationToken);
        Task<double?> cpuTask = ReadCpuPercentAsync(cancellationToken);

        await Task.WhenAll(healthTask, unitTask, cpuTask);

        (long? memoryUsed, long? memoryTotal) = ReadMemory();
        (long? diskUsed, long? diskTotal) = ReadDisk();
        UnitState unit = await unitTask;

        return new MonitorSnapshot(
            DateTime.UtcNow,
            await healthTask,
            unit.State,
            unit.SubState,
            unit.RestartCount,
            await cpuTask,
            memoryUsed.HasValue && memoryTotal > 0
                ? Math.Round(100.0 * memoryUsed.Value / memoryTotal.Value, 1)
                : null,
            diskUsed.HasValue && diskTotal > 0
                ? Math.Round(100.0 * diskUsed.Value / diskTotal.Value, 1)
                : null,
            memoryUsed,
            memoryTotal,
            diskUsed,
            diskTotal,
            ReadHostUptimeSeconds());
    }

    public async Task<JournalResponse> GetLogsAsync(CancellationToken cancellationToken)
    {
        if (!configuration.GetValue<bool>("Monitor:EnableLogs"))
            return new JournalResponse(false, "Journal access is disabled by default.", []);

        if (!OperatingSystem.IsLinux())
            return new JournalResponse(true, "Journal logs are only available on the Ubuntu host.", []);

        string? output = await RunCommandAsync("/usr/bin/journalctl", [
            "--unit=rabbit-api.service", "--lines=60", "--no-pager", "--output=short-iso"
        ], cancellationToken);

        if (output is null)
            return new JournalResponse(true, "Could not read Rabbit's journal. Check service permissions.", []);

        string[] lines = output.Split('\n', StringSplitOptions.RemoveEmptyEntries)
            .TakeLast(60)
            .Select(line => line.Length > 1500 ? line[..1500] + "…" : line)
            .ToArray();
        return new JournalResponse(true, null, lines);
    }

    private async Task<string> CheckRabbitHealthAsync(CancellationToken cancellationToken)
    {
        try
        {
            HttpClient client = clients.CreateClient("rabbit");
            using HttpResponseMessage response = await client.GetAsync("health", cancellationToken);
            return response.IsSuccessStatusCode ? "Reachable" : $"HTTP {(int)response.StatusCode}";
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            return "Timed out";
        }
        catch (HttpRequestException)
        {
            return "Unavailable";
        }
    }

    private static async Task<UnitState> ReadUnitStateAsync(CancellationToken cancellationToken)
    {
        if (!OperatingSystem.IsLinux())
            return new UnitState("Not available locally", "", null);

        string? output = await RunCommandAsync("/usr/bin/systemctl", [
            "show", "rabbit-api.service", "--no-pager",
            "--property=ActiveState", "--property=SubState", "--property=NRestarts"
        ], cancellationToken);

        if (output is null)
            return new UnitState("Unknown", "", null);

        Dictionary<string, string> properties = output.Split('\n', StringSplitOptions.RemoveEmptyEntries)
            .Select(line => line.Split('=', 2))
            .Where(parts => parts.Length == 2)
            .ToDictionary(parts => parts[0], parts => parts[1]);

        properties.TryGetValue("ActiveState", out string? state);
        properties.TryGetValue("SubState", out string? subState);
        properties.TryGetValue("NRestarts", out string? restarts);
        int? restartCount = int.TryParse(restarts, out int parsed) ? parsed : null;
        return new UnitState(state ?? "Unknown", subState ?? "", restartCount);
    }

    private static async Task<double?> ReadCpuPercentAsync(CancellationToken cancellationToken)
    {
        if (!OperatingSystem.IsLinux())
            return null;

        try
        {
            CpuCounters first = ReadCpuCounters();
            await Task.Delay(200, cancellationToken);
            CpuCounters second = ReadCpuCounters();
            long total = second.Total - first.Total;
            long idle = second.Idle - first.Idle;
            return total > 0 ? Math.Round(Math.Clamp(100.0 * (total - idle) / total, 0, 100), 1) : null;
        }
        catch (IOException)
        {
            return null;
        }
    }

    private static CpuCounters ReadCpuCounters()
    {
        string line = File.ReadLines("/proc/stat").First();
        string[] parts = line.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        long[] values = parts.Skip(1)
            .Select(part => long.Parse(part, CultureInfo.InvariantCulture))
            .ToArray();
        return new CpuCounters(values.Sum(), values[3] + values[4]);
    }

    private static (long? Used, long? Total) ReadMemory()
    {
        if (!OperatingSystem.IsLinux())
            return (null, null);

        try
        {
            Dictionary<string, long> values = File.ReadLines("/proc/meminfo")
                .Select(line => line.Split(':', 2))
                .Where(parts => parts.Length == 2)
                .ToDictionary(parts => parts[0], parts => long.Parse(
                    parts[1].Split(' ', StringSplitOptions.RemoveEmptyEntries)[0],
                    CultureInfo.InvariantCulture) * 1024L);

            if (!values.TryGetValue("MemTotal", out long total) ||
                !values.TryGetValue("MemAvailable", out long available))
                return (null, null);

            return (total - available, total);
        }
        catch (Exception exception) when (exception is IOException or FormatException or IndexOutOfRangeException)
        {
            return (null, null);
        }
    }

    private static (long? Used, long? Total) ReadDisk()
    {
        if (!OperatingSystem.IsLinux())
            return (null, null);

        try
        {
            DriveInfo drive = new("/");
            return (drive.TotalSize - drive.AvailableFreeSpace, drive.TotalSize);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            return (null, null);
        }
    }

    private static double? ReadHostUptimeSeconds()
    {
        if (!OperatingSystem.IsLinux())
            return null;

        try
        {
            string first = File.ReadAllText("/proc/uptime")
                .Split(' ', StringSplitOptions.RemoveEmptyEntries)[0];
            return double.Parse(first, CultureInfo.InvariantCulture);
        }
        catch (Exception exception) when (exception is IOException or FormatException)
        {
            return null;
        }
    }

    private static async Task<string?> RunCommandAsync(
        string executable, IReadOnlyList<string> arguments, CancellationToken cancellationToken)
    {
        ProcessStartInfo startInfo = new(executable)
        {
            RedirectStandardOutput = true,
            UseShellExecute = false,
            CreateNoWindow = true
        };

        foreach (string argument in arguments)
            startInfo.ArgumentList.Add(argument);

        using Process process = new() { StartInfo = startInfo };
        try
        {
            if (!process.Start())
                return null;

            Task<string> outputTask = process.StandardOutput.ReadToEndAsync();
            await process.WaitForExitAsync(cancellationToken)
                .WaitAsync(TimeSpan.FromSeconds(3), cancellationToken);
            return process.ExitCode == 0 ? await outputTask : null;
        }
        catch (Exception exception) when (exception is Win32Exception or TimeoutException or InvalidOperationException)
        {
            return null;
        }
        finally
        {
            if (process.StartInfo is not null)
            {
                try
                {
                    if (!process.HasExited)
                        process.Kill(entireProcessTree: true);
                }
                catch (InvalidOperationException)
                {
                    // The process already exited.
                }
            }
        }
    }
}

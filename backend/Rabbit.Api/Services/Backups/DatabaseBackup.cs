using System.Diagnostics;
using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;
using Microsoft.Data.Sqlite;

namespace Rabbit.Api.Services.Backups;

/// <summary>Settings for nightly backups of rabbit.db (configuration section Rabbit:Backups).</summary>
public sealed class BackupOptions {
    /// <summary>
    /// Where backups go, e.g. /mnt/rabbit-backup/rabbit on the backup drive. Backups are off until it's set. The folder
    /// must already exist: it is never created, so an unmounted drive fails the backup instead of filling the system disk.
    /// </summary>
    public string? Folder { get; set; }

    /// <summary>When the nightly backup runs, in the server's local time.</summary>
    public TimeSpan TimeOfDay { get; set; } = new(3, 30, 0);

    /// <summary>The newest backup of each of the latest this many days is kept…</summary>
    public int KeepDaily { get; set; } = 7;

    /// <summary>…and of each of the latest this many weeks (ISO weeks)…</summary>
    public int KeepWeekly { get; set; } = 4;

    /// <summary>…and of each of the latest this many months. Everything else Rabbit made is deleted.</summary>
    public int KeepMonthly { get; set; } = 12;

    /// <summary>After a failed nightly backup, how long until it tries again.</summary>
    public double RetryHours { get; set; } = 1;

    public bool Configured => !string.IsNullOrWhiteSpace(Folder);
}

/// <summary>One backup attempt and what its checks found.</summary>
public sealed record BackupRun(
    DateTimeOffset At,
    // schedule or manual.
    string Trigger,
    bool Succeeded,
    string Message,
    string? File,
    long? Bytes,
    string? Sha256,
    long DurationMs,
    // The newest EF migration in the backup, so it's clear which build can open it.
    string? Migration,
    // Rows in every table of the backup.
    IReadOnlyDictionary<string, long> Tables,
    IReadOnlyList<string> Warnings,
    // Older backups deleted by retention after this one.
    IReadOnlyList<string> Pruned);

/// <summary>Backup history, kept as backup-state.json beside rabbit.db (not on the backup drive, which may be missing).</summary>
public sealed record BackupState(BackupRun? LastRun, BackupRun? LastSuccess, IReadOnlyList<BackupRun> History) {
    public static readonly BackupState Empty = new(null, null, []);
}

/// <summary>A backup file in the backup folder.</summary>
public sealed record BackupFile(string Name, DateTime TakenAt, long Bytes);

/// <summary>Which backups to keep: the newest of each recent day, week and month that has any (grandfather-father-son).</summary>
public static class BackupRetention {
    /// <summary>
    /// The names to keep from <paramref name="files"/>. Buckets are the latest days, weeks and months that have a
    /// backup, not calendar windows, so while backups are failing nothing old is thrown away. The newest is always kept.
    /// </summary>
    public static HashSet<string> Keep(IEnumerable<BackupFile> files, BackupOptions options) {
        List<BackupFile> newestFirst = files.OrderByDescending(x => x.TakenAt).ThenByDescending(x => x.Name, StringComparer.Ordinal).ToList();
        HashSet<string> keep = new(StringComparer.Ordinal);
        if (newestFirst.Count == 0) return keep;
        keep.Add(newestFirst[0].Name);
        KeepNewestPerBucket(newestFirst, x => x.TakenAt.Date.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture), options.KeepDaily, keep);
        KeepNewestPerBucket(newestFirst, x => $"{ISOWeek.GetYear(x.TakenAt)}-W{ISOWeek.GetWeekOfYear(x.TakenAt):00}", options.KeepWeekly, keep);
        KeepNewestPerBucket(newestFirst, x => x.TakenAt.ToString("yyyy-MM", CultureInfo.InvariantCulture), options.KeepMonthly, keep);
        return keep;
    }

    private static void KeepNewestPerBucket(List<BackupFile> newestFirst, Func<BackupFile, string> bucket, int buckets, HashSet<string> keep) {
        HashSet<string> seen = new(StringComparer.Ordinal);
        foreach (BackupFile file in newestFirst) {
            if (seen.Count >= buckets && !seen.Contains(bucket(file))) break;
            if (seen.Add(bucket(file))) keep.Add(file.Name);
        }
    }
}

/// <summary>
/// Backs up rabbit.db to the backup folder (<see cref="BackupOptions.Folder"/>):
/// <list type="number">
/// <item><c>VACUUM INTO</c> a temporary file: a consistent, compact snapshot taken while the server keeps running;</item>
/// <item>flushes it to the drive, then tests it as a restore would: opens it, runs <c>PRAGMA integrity_check</c>,
/// counts every table's rows, reads its newest migration, and compares the counts with the last backup (a table that
/// shrank is a warning);</item>
/// <item>names it <c>rabbit-yyyyMMdd-HHmmss.db</c> (local time) and records its size and SHA-256;</item>
/// <item>applies retention (<see cref="BackupRetention"/>) to the files it made. Other files in the folder are left alone.</item>
/// </list>
/// A backup that fails a check is deleted rather than kept, and the run is recorded as failed. One run at a time.
/// </summary>
public sealed class DatabaseBackup(string databasePath, BackupOptions options, TimeProvider time, ILogger<DatabaseBackup> logger) {
    private const int HistoryLength = 30;
    private static readonly Regex FileName = new(@"^rabbit-(\d{8}-\d{6})\.db$", RegexOptions.CultureInvariant);
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web) { WriteIndented = true };

    private readonly SemaphoreSlim gate = new(1, 1);

    public BackupOptions Options => options;
    public bool Running => gate.CurrentCount == 0;
    private string StatePath => Path.Combine(Path.GetDirectoryName(Path.GetFullPath(databasePath))!, "backup-state.json");

    public BackupState ReadState() {
        try {
            return File.Exists(StatePath)
                ? JsonSerializer.Deserialize<BackupState>(File.ReadAllText(StatePath), Json) ?? BackupState.Empty
                : BackupState.Empty;
        } catch (JsonException e) {
            logger.LogWarning(e, "Backup state at {Path} is unreadable; starting from empty.", StatePath);
            return BackupState.Empty;
        }
    }

    /// <summary>The backups Rabbit made in the folder, newest first; empty when the folder isn't there.</summary>
    public IReadOnlyList<BackupFile> List() {
        if (!options.Configured || !Directory.Exists(options.Folder)) return [];
        return new DirectoryInfo(options.Folder!).EnumerateFiles("rabbit-*.db")
            .Select(f => FileName.Match(f.Name) is { Success: true } m &&
                DateTime.TryParseExact(m.Groups[1].Value, "yyyyMMdd-HHmmss", CultureInfo.InvariantCulture, DateTimeStyles.None, out DateTime at)
                    ? new BackupFile(f.Name, at, f.Length) : null)
            .OfType<BackupFile>()
            .OrderByDescending(x => x.TakenAt)
            .ToList();
    }

    /// <summary>Backs up now. Null when a backup is already running.</summary>
    public async Task<BackupRun?> RunAsync(string trigger, CancellationToken cancellationToken) {
        if (!await gate.WaitAsync(0, cancellationToken)) return null;
        try {
            BackupState state = ReadState();
            BackupRun run = await Task.Run(() => Backup(trigger, state.LastSuccess), cancellationToken);
            Save(state with {
                LastRun = run,
                LastSuccess = run.Succeeded ? run : state.LastSuccess,
                History = [run, .. state.History.Take(HistoryLength - 1)],
            });
            if (run.Succeeded) logger.LogInformation("Backed up rabbit.db to {File}: {Message}", run.File, run.Message);
            else logger.LogWarning("Backup of rabbit.db failed: {Message}", run.Message);
            return run;
        } finally {
            gate.Release();
        }
    }

    private BackupRun Backup(string trigger, BackupRun? previous) {
        Stopwatch watch = Stopwatch.StartNew();
        DateTimeOffset at = time.GetUtcNow();
        BackupRun Failed(string message) =>
            new(at, trigger, false, message, null, null, null, watch.ElapsedMilliseconds, null, new Dictionary<string, long>(), [], []);

        if (!options.Configured) return Failed("Backups aren't set up: set Rabbit:Backups:Folder to a folder on the backup drive.");
        string folder = options.Folder!;
        if (!Directory.Exists(folder)) return Failed($"The backup folder {folder} isn't there. Is the backup drive mounted?");
        if (!File.Exists(databasePath)) return Failed($"There's no database at {databasePath} to back up.");

        string name = $"rabbit-{TimeZoneInfo.ConvertTime(at, time.LocalTimeZone):yyyyMMdd-HHmmss}.db";
        string final = Path.Combine(folder, name);
        string partial = Path.Combine(folder, $".{name}.partial");
        try {
            if (File.Exists(final)) return Failed($"{name} already exists.");
            File.Delete(partial);

            // VACUUM INTO only reads the live database. (Not a read-only connection: one can't always open a WAL
            // database, e.g. when nothing else has it open.)
            using (SqliteConnection live = Open(databasePath, readOnly: false)) {
                using SqliteCommand vacuum = live.CreateCommand();
                vacuum.CommandText = "VACUUM INTO $path";
                vacuum.Parameters.AddWithValue("$path", partial);
                vacuum.ExecuteNonQuery();
            }
            // VACUUM INTO keeps the live database's WAL mode. Switch the copy out of it, so a backup is one
            // self-contained file that can be opened read-only and restored by copying it.
            using (SqliteConnection copy = Open(partial, readOnly: false)) {
                using SqliteCommand journal = copy.CreateCommand();
                journal.CommandText = "PRAGMA journal_mode = DELETE";
                journal.ExecuteNonQuery();
            }
            // VACUUM INTO doesn't sync its output; make sure it's on the drive before calling it a backup.
            using (FileStream stream = new(partial, FileMode.Open, FileAccess.ReadWrite)) stream.Flush(flushToDisk: true);

            (string integrity, Dictionary<string, long> tables, string? migration) = Inspect(partial);
            if (integrity != "ok") {
                File.Delete(partial);
                return Failed($"The backup failed SQLite's integrity check ({integrity}), so it was deleted.");
            }
            List<string> warnings = Compare(previous?.Tables, tables);

            long bytes = new FileInfo(partial).Length;
            string sha256;
            using (FileStream stream = File.OpenRead(partial)) sha256 = Convert.ToHexStringLower(SHA256.HashData(stream));
            File.Move(partial, final);

            List<string> pruned = Prune();
            string message = $"Backed up {Size(bytes)}; it passed its checks ({tables.Values.Sum():N0} rows in {tables.Count} tables)." +
                (warnings.Count > 0 ? $" {warnings.Count} warning{(warnings.Count == 1 ? "" : "s")}." : "");
            return new BackupRun(at, trigger, true, message, name, bytes, sha256, watch.ElapsedMilliseconds, migration, tables, warnings, pruned);
        } catch (Exception e) when (e is IOException or UnauthorizedAccessException or SqliteException) {
            TryDelete(partial);
            return Failed($"The backup failed: {e.Message}");
        }
    }

    /// <summary>Opens a backup as a restore would and reads its integrity check, row counts and newest migration.</summary>
    public static (string Integrity, Dictionary<string, long> Tables, string? Migration) Inspect(string path) {
        using SqliteConnection backup = Open(path, readOnly: true);
        string integrity;
        using (SqliteCommand check = backup.CreateCommand()) {
            check.CommandText = "PRAGMA integrity_check";
            using SqliteDataReader reader = check.ExecuteReader();
            List<string> lines = [];
            while (reader.Read() && lines.Count < 5) lines.Add(reader.GetString(0));
            integrity = string.Join("; ", lines);
        }

        List<string> names = [];
        using (SqliteCommand list = backup.CreateCommand()) {
            list.CommandText = "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name";
            using SqliteDataReader reader = list.ExecuteReader();
            while (reader.Read()) names.Add(reader.GetString(0));
        }
        Dictionary<string, long> tables = new(StringComparer.Ordinal);
        foreach (string table in names) {
            using SqliteCommand count = backup.CreateCommand();
            count.CommandText = $"SELECT COUNT(*) FROM \"{table.Replace("\"", "\"\"")}\"";
            tables[table] = (long)count.ExecuteScalar()!;
        }

        string? migration = null;
        if (names.Contains("__EFMigrationsHistory")) {
            using SqliteCommand latest = backup.CreateCommand();
            latest.CommandText = "SELECT MigrationId FROM \"__EFMigrationsHistory\" ORDER BY MigrationId DESC LIMIT 1";
            migration = latest.ExecuteScalar() as string;
        }
        return (integrity, tables, migration);
    }

    /// <summary>
    /// Tables that lost more than 10% of their rows (and at least 10) since the last backup, or disappeared. Data is
    /// rarely deleted, so this catches loss while older backups still have it. A warning, not a failure.
    /// </summary>
    public static List<string> Compare(IReadOnlyDictionary<string, long>? before, IReadOnlyDictionary<string, long> after) {
        List<string> warnings = [];
        if (before is null) return warnings;
        foreach ((string table, long was) in before) {
            if (table == "__EFMigrationsHistory") continue;
            if (!after.TryGetValue(table, out long now)) warnings.Add($"{table} is missing (it had {was:N0} rows).");
            else if (was - now >= 10 && now < was * 0.9) warnings.Add($"{table} has {now:N0} rows, down from {was:N0}.");
        }
        return warnings;
    }

    /// <summary>Deletes Rabbit's backups that retention doesn't keep, and leftovers of interrupted backups.</summary>
    private List<string> Prune() {
        List<string> pruned = [];
        IReadOnlyList<BackupFile> files = List();
        HashSet<string> keep = BackupRetention.Keep(files, options);
        foreach (BackupFile file in files.Where(x => !keep.Contains(x.Name))) {
            if (TryDelete(Path.Combine(options.Folder!, file.Name))) pruned.Add(file.Name);
        }
        foreach (FileInfo leftover in new DirectoryInfo(options.Folder!).EnumerateFiles(".rabbit-*.db.partial")) {
            if (leftover.LastWriteTimeUtc < time.GetUtcNow().UtcDateTime.AddDays(-1)) TryDelete(leftover.FullName);
        }
        return pruned;
    }

    /// <summary>The drive holding the backup folder (the mount with the longest matching path), for free space.</summary>
    public (long Free, long Total)? DriveSpace() {
        if (!options.Configured || !Directory.Exists(options.Folder)) return null;
        try {
            string folder = Path.GetFullPath(options.Folder!);
            DriveInfo? drive = DriveInfo.GetDrives()
                .Where(d => d.IsReady && folder.StartsWith(d.RootDirectory.FullName, StringComparison.Ordinal))
                .MaxBy(d => d.RootDirectory.FullName.Length);
            return drive is null ? null : (drive.AvailableFreeSpace, drive.TotalSize);
        } catch (Exception e) when (e is IOException or UnauthorizedAccessException) {
            return null;
        }
    }

    /// <summary>
    /// When the next scheduled backup is due: now, if today's slot (<see cref="BackupOptions.TimeOfDay"/>, local time)
    /// has passed without a successful backup since; after <see cref="BackupOptions.RetryHours"/> if that was just
    /// tried and failed; otherwise the next slot. A manual backup after the slot counts as that night's.
    /// </summary>
    public static DateTimeOffset NextRun(BackupState state, BackupOptions options, DateTimeOffset now, TimeZoneInfo zone) {
        DateTimeOffset slot = LatestSlot(now, options.TimeOfDay, zone);
        if (state.LastSuccess is { } success && success.At >= slot) return Slot(TimeZoneInfo.ConvertTime(slot, zone).Date.AddDays(1), options.TimeOfDay, zone);
        if (state.LastRun is { Succeeded: false } failed && failed.At >= slot) {
            DateTimeOffset retry = failed.At + TimeSpan.FromHours(Math.Max(0.1, options.RetryHours));
            return retry > now ? retry : now;
        }
        return now;
    }

    /// <summary>The latest time-of-day slot at or before <paramref name="now"/>.</summary>
    public static DateTimeOffset LatestSlot(DateTimeOffset now, TimeSpan timeOfDay, TimeZoneInfo zone) {
        DateTime today = TimeZoneInfo.ConvertTime(now, zone).Date;
        DateTimeOffset slot = Slot(today, timeOfDay, zone);
        return slot <= now ? slot : Slot(today.AddDays(-1), timeOfDay, zone);
    }

    private static DateTimeOffset Slot(DateTime day, TimeSpan timeOfDay, TimeZoneInfo zone) {
        DateTime local = DateTime.SpecifyKind(day.Date + timeOfDay, DateTimeKind.Unspecified);
        return new DateTimeOffset(local, zone.GetUtcOffset(local));
    }

    private static SqliteConnection Open(string path, bool readOnly) {
        // No pooling, so every file handle is closed when the connection is, before the file is hashed or moved.
        SqliteConnection connection = new(new SqliteConnectionStringBuilder {
            DataSource = path, Mode = readOnly ? SqliteOpenMode.ReadOnly : SqliteOpenMode.ReadWrite, Pooling = false,
        }.ToString());
        connection.Open();
        return connection;
    }

    private bool TryDelete(string path) {
        try {
            File.Delete(path);
            return true;
        } catch (Exception e) when (e is IOException or UnauthorizedAccessException) {
            logger.LogWarning(e, "Couldn't delete {Path}.", path);
            return false;
        }
    }

    private void Save(BackupState state) {
        string temporary = StatePath + ".tmp";
        File.WriteAllText(temporary, JsonSerializer.Serialize(state, Json));
        File.Move(temporary, StatePath, overwrite: true);
    }

    public static string Size(long bytes) =>
        bytes >= 1024 * 1024 ? $"{bytes / 1024d / 1024d:0.0} MB" : $"{bytes / 1024d:0} KB";
}

/// <summary>Runs <see cref="DatabaseBackup"/> nightly (<see cref="DatabaseBackup.NextRun"/>), catching up after downtime.</summary>
public sealed class BackupService(DatabaseBackup backup, TimeProvider time, ILogger<BackupService> logger) : BackgroundService {
    protected override async Task ExecuteAsync(CancellationToken stoppingToken) {
        if (!backup.Options.Configured) {
            logger.LogInformation("Nightly backups are off: Rabbit:Backups:Folder isn't set.");
            return;
        }
        try {
            // Let startup (migrations, the first requests) settle before a catch-up backup.
            await Task.Delay(TimeSpan.FromMinutes(1), time, stoppingToken);
            while (!stoppingToken.IsCancellationRequested) {
                DateTimeOffset due = DatabaseBackup.NextRun(backup.ReadState(), backup.Options, time.GetUtcNow(), time.LocalTimeZone);
                TimeSpan wait = due - time.GetUtcNow();
                if (wait > TimeSpan.Zero) {
                    // In steps of at most an hour, so a changed clock or a manual backup is noticed.
                    await Task.Delay(wait < TimeSpan.FromHours(1) ? wait : TimeSpan.FromHours(1), time, stoppingToken);
                    continue;
                }
                try {
                    if (await backup.RunAsync("schedule", stoppingToken) is null)
                        await Task.Delay(TimeSpan.FromMinutes(1), time, stoppingToken); // A manual one is running.
                } catch (Exception e) when (e is not OperationCanceledException) {
                    logger.LogError(e, "Backup failed unexpectedly.");
                    await Task.Delay(TimeSpan.FromHours(1), time, stoppingToken);
                }
            }
        } catch (OperationCanceledException) {
            // Shutting down.
        }
    }
}

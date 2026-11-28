using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging.Abstractions;
using Rabbit.Api.Data;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Backups;
using Rabbit.Api.Tests.FoodReference;

namespace Rabbit.Api.Tests.Backups;

public sealed class DatabaseBackupTests : IDisposable {
    /// <summary>UTC+8 without daylight saving, like Perth.</summary>
    private static readonly TimeZoneInfo Zone = TimeZoneInfo.CreateCustomTimeZone("Test+8", TimeSpan.FromHours(8), "Test+8", "Test+8");

    private sealed class Clock(DateTimeOffset now) : TimeProvider {
        public DateTimeOffset Now { get; set; } = now;
        public override DateTimeOffset GetUtcNow() => Now.ToUniversalTime();
        public override TimeZoneInfo LocalTimeZone => Zone;
    }

    private static DateTimeOffset Local(int month, int day, int hour, int minute = 0) => new(2026, month, day, hour, minute, 0, TimeSpan.FromHours(8));

    private readonly Fixtures.TemporaryFolder temp = new();
    private string DatabasePath => Path.Combine(temp.Path, "data", "rabbit.db");
    private string BackupFolder => Path.Combine(temp.Path, "drive", "rabbit");

    public void Dispose() => temp.Dispose();

    private async Task CreateDatabase(int foods) {
        Directory.CreateDirectory(Path.GetDirectoryName(DatabasePath)!);
        await using RabbitDatabaseContext database = new(new DbContextOptionsBuilder<RabbitDatabaseContext>()
            .UseSqlite($"Data Source={DatabasePath};Pooling=False").Options);
        await database.Database.EnsureCreatedAsync();
        for (int i = 0; i < foods; i++)
            database.Foods.Add(new Food { FoodID = $"f{i}", Name = $"Food {i}", CreatedAtUnixMs = 1, UpdatedAtUnixMs = 1 });
        await database.SaveChangesAsync();
    }

    private DatabaseBackup Backup(Clock clock, BackupOptions? options = null) =>
        new(DatabasePath, options ?? new BackupOptions { Folder = BackupFolder }, clock, NullLogger<DatabaseBackup>.Instance);

    [Fact]
    public async Task A_backup_is_a_checked_copy() {
        await CreateDatabase(foods: 3);
        Directory.CreateDirectory(BackupFolder);
        Clock clock = new(Local(10, 19, 3, 30));
        DatabaseBackup backup = Backup(clock);

        BackupRun run = (await backup.RunAsync("schedule", CancellationToken.None))!;

        Assert.True(run.Succeeded, run.Message);
        Assert.Equal("rabbit-20261019-033000.db", run.File);
        Assert.Equal(3L, run.Tables["Foods"]);
        Assert.Equal(64, run.Sha256!.Length);
        Assert.Empty(run.Warnings);
        string file = Path.Combine(BackupFolder, run.File!);
        Assert.Equal(run.Bytes, new FileInfo(file).Length);
        Assert.Equal("ok", DatabaseBackup.Inspect(file).Integrity);
        Assert.Empty(Directory.GetFiles(BackupFolder, "*.partial"));

        BackupState state = backup.ReadState();
        Assert.Equal(run, state.LastSuccess, new RunComparer());
        Assert.Single(backup.List());
    }

    [Fact]
    public async Task A_missing_folder_fails_and_is_never_created() {
        await CreateDatabase(foods: 1);
        DatabaseBackup backup = Backup(new Clock(Local(10, 19, 3, 30)));

        BackupRun run = (await backup.RunAsync("schedule", CancellationToken.None))!;

        Assert.False(run.Succeeded);
        Assert.Contains("mounted", run.Message);
        Assert.False(Directory.Exists(BackupFolder));
        Assert.Equal(run.At, backup.ReadState().LastRun!.At);
        Assert.Null(backup.ReadState().LastSuccess);
    }

    [Fact]
    public async Task Fewer_rows_than_last_time_is_a_warning() {
        await CreateDatabase(foods: 20);
        Directory.CreateDirectory(BackupFolder);
        Clock clock = new(Local(10, 19, 3, 30));
        DatabaseBackup backup = Backup(clock);
        Assert.True((await backup.RunAsync("schedule", CancellationToken.None))!.Succeeded);

        File.Delete(DatabasePath);
        await CreateDatabase(foods: 5);
        clock.Now = clock.Now.AddDays(1);
        BackupRun run = (await backup.RunAsync("schedule", CancellationToken.None))!;

        Assert.True(run.Succeeded);
        Assert.Equal(new[] { "Foods has 5 rows, down from 20." }, run.Warnings);
    }

    [Fact]
    public async Task Old_backups_are_pruned_but_other_files_are_left() {
        await CreateDatabase(foods: 1);
        Directory.CreateDirectory(BackupFolder);
        // A month of nightly backups, plus a file of the person's own.
        for (int day = 1; day <= 30; day++)
            File.WriteAllText(Path.Combine(BackupFolder, $"rabbit-202609{day:00}-033000.db"), "old");
        File.WriteAllText(Path.Combine(BackupFolder, "rabbit-before-move.db"), "mine");

        BackupRun run = (await Backup(new Clock(Local(10, 1, 3, 30))).RunAsync("schedule", CancellationToken.None))!;

        Assert.True(run.Succeeded, run.Message);
        Assert.True(File.Exists(Path.Combine(BackupFolder, "rabbit-before-move.db")));
        Assert.Contains("rabbit-20260901-033000.db", run.Pruned);
        Assert.DoesNotContain("rabbit-20260930-033000.db", run.Pruned); // A daily one, and September's newest.
    }

    private static List<BackupFile> Nightly(DateTime from, DateTime to) {
        List<BackupFile> files = [];
        for (DateTime day = from; day <= to; day = day.AddDays(1)) {
            DateTime at = day.AddHours(3.5);
            files.Add(new BackupFile($"rabbit-{at:yyyyMMdd-HHmmss}.db", at, 1));
        }
        return files;
    }

    [Fact]
    public void Retention_keeps_days_weeks_and_months() {
        List<BackupFile> files = Nightly(new DateTime(2026, 1, 1), new DateTime(2026, 10, 18)); // 18 Oct is a Sunday.
        HashSet<string> keep = BackupRetention.Keep(files, new BackupOptions());

        string[] expected = [
            // The last 7 days.
            "20261012", "20261013", "20261014", "20261015", "20261016", "20261017", "20261018",
            // The newest of each of the last 4 ISO weeks (Sundays).
            "20261011", "20261004", "20260927",
            // The newest of each month (only 10 so far this year).
            "20260930", "20260831", "20260731", "20260630", "20260531", "20260430", "20260331", "20260228", "20260131",
        ];
        Assert.Equal(expected.Select(x => $"rabbit-{x}-033000.db").Order(), keep.Order());
    }

    [Fact]
    public void Retention_never_drops_the_last_backups_while_new_ones_fail() {
        // Nothing for months: the latest buckets with a backup are kept, however old.
        List<BackupFile> files = Nightly(new DateTime(2026, 3, 1), new DateTime(2026, 3, 3));
        Assert.Equal(3, BackupRetention.Keep(files, new BackupOptions()).Count);
    }

    [Fact]
    public void Retention_keeps_the_newest_of_a_day() {
        List<BackupFile> files = [
            new("rabbit-20261018-033000.db", new DateTime(2026, 10, 18, 3, 30, 0), 1),
            new("rabbit-20261018-220000.db", new DateTime(2026, 10, 18, 22, 0, 0), 1),
        ];
        Assert.Equal(new[] { "rabbit-20261018-220000.db" }, BackupRetention.Keep(files, new BackupOptions()));
    }

    private static BackupRun Run(DateTimeOffset at, bool succeeded) =>
        new(at, "schedule", succeeded, "", null, null, null, 0, null, new Dictionary<string, long>(), [], []);

    [Fact]
    public void The_schedule_runs_each_night_and_catches_up() {
        BackupOptions options = new();
        DateTimeOffset evening = Local(10, 18, 23, 0);

        // Never backed up: now.
        Assert.Equal(evening, DatabaseBackup.NextRun(BackupState.Empty, options, evening, Zone));
        // Backed up this morning: tomorrow at 3:30.
        BackupState done = new(Run(Local(10, 18, 3, 30), true), Run(Local(10, 18, 3, 30), true), []);
        Assert.Equal(Local(10, 19, 3, 30), DatabaseBackup.NextRun(done, options, evening, Zone));
        // Backed up yesterday, before tonight's slot: tonight's slot.
        BackupState yesterday = new(Run(Local(10, 17, 3, 30), true), Run(Local(10, 17, 3, 30), true), []);
        Assert.Equal(Local(10, 18, 3, 30), DatabaseBackup.NextRun(yesterday, options, Local(10, 18, 1, 0), Zone));
        // The server was off at 3:30: as soon as it's back.
        Assert.Equal(Local(10, 18, 9, 0), DatabaseBackup.NextRun(yesterday, options, Local(10, 18, 9, 0), Zone));
        // Tonight's failed 20 minutes ago: an hour after it failed.
        BackupState failed = new(Run(Local(10, 18, 3, 30), false), Run(Local(10, 17, 3, 30), true), []);
        Assert.Equal(Local(10, 18, 4, 30), DatabaseBackup.NextRun(failed, options, Local(10, 18, 3, 50), Zone));
        // A manual backup after the slot counts as tonight's.
        BackupState manual = new(Run(Local(10, 18, 21, 0), true), Run(Local(10, 18, 21, 0), true), []);
        Assert.Equal(Local(10, 19, 3, 30), DatabaseBackup.NextRun(manual, options, evening, Zone));
    }

    [Fact]
    public void Missing_tables_and_big_drops_are_warned_about() {
        Dictionary<string, long> before = new() { ["Foods"] = 100, ["Notes"] = 5, ["Moods"] = 12, ["__EFMigrationsHistory"] = 9 };
        Dictionary<string, long> after = new() { ["Foods"] = 95, ["Moods"] = 1, ["__EFMigrationsHistory"] = 1 };
        Assert.Equal(new[] { "Notes is missing (it had 5 rows).", "Moods has 1 rows, down from 12." }, DatabaseBackup.Compare(before, after));
        Assert.Empty(DatabaseBackup.Compare(null, after));
    }

    /// <summary>Runs read back from JSON have fresh collections; compare what matters.</summary>
    private sealed class RunComparer : IEqualityComparer<BackupRun?> {
        public bool Equals(BackupRun? x, BackupRun? y) =>
            x?.At == y?.At && x?.File == y?.File && x?.Sha256 == y?.Sha256 && x?.Succeeded == y?.Succeeded;
        public int GetHashCode(BackupRun? obj) => obj?.At.GetHashCode() ?? 0;
    }
}

using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.Data.Sqlite;

namespace Rabbit.Api.Integrations.FoodReference;

/// <summary>Settings for keeping reference.db current (configuration section Rabbit:ReferenceUpdates).</summary>
public sealed class ReferenceUpdaterOptions {
    /// <summary>Check FSANZ automatically. Checks requested through the API run either way.</summary>
    public bool Enabled { get; set; } = true;

    /// <summary>How often to check. FSANZ revises files every few months; weekly catches a revision soon enough.</summary>
    public double IntervalHours { get; set; } = 168;

    /// <summary>The AUSNUT data-files page.</summary>
    public string PageUrl { get; set; } = AusnutDownloadPage.DefaultUrl.ToString();

    /// <summary>The AFCD data-files page. Empty leaves AFCD out of builds.</summary>
    public string? AfcdPageUrl { get; set; } = AfcdDownloadPage.DefaultUrl.ToString();

    public bool AfcdEnabled => !string.IsNullOrWhiteSpace(AfcdPageUrl);

    /// <summary>Largest file accepted, in MB (the AUSNUT files are 1.5 MB each).</summary>
    public int MaxFileMegabytes { get; set; } = 50;
}

/// <summary>One downloaded source file of a build.</summary>
public sealed record ReferenceBuildFile(string Role, string Url, string Sha256, long Bytes, string? ETag, string? LastModified);

/// <summary>
/// A built reference.db: what it was built from and what it holds. <see cref="Release"/> names every provider's
/// release, most preferred first ("AUSNUT 2023 + AFCD Release 3"); <see cref="FoodCount"/> counts each key once.
/// </summary>
public sealed record ReferenceBuild(string Release, DateTimeOffset BuiltAt, int FoodCount, IReadOnlyList<ReferenceBuildFile> Files) {
    /// <summary>Provider id → release, from <see cref="Release"/>: "AUSNUT 2023 + AFCD Release 3" → ausnut, afcd.</summary>
    public static Dictionary<string, string> Releases(string release) =>
        release.Split(" + ", StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .GroupBy(x => x.Split(' ')[0].ToLowerInvariant())
            .ToDictionary(g => g.Key, g => g.First(), StringComparer.Ordinal);
}

/// <summary>How a build differs from the one before it.</summary>
public sealed record ReferenceDiff(int Added, int Removed, int Changed, IReadOnlyList<string> Examples);

/// <summary>The outcome of one check.</summary>
public sealed record ReferenceCheck(
    DateTimeOffset At,
    string Trigger,
    // unchanged, installed, pending-review or failed.
    string Outcome,
    string Message,
    string? Release,
    ReferenceDiff? Diff,
    IReadOnlyList<string> Problems,
    IReadOnlyList<string> Warnings);

/// <summary>
/// The updater's state, kept as state.json beside reference.db rather than in rabbit.db: it describes files in that
/// folder, and keeping it there means reference data never needs a migration of the personal database.
/// </summary>
public sealed record ReferenceUpdateState(
    ReferenceBuild? Active,
    ReferenceBuild? Previous,
    // A build of a new release, waiting to be activated. Same release revisions are installed directly.
    ReferenceBuild? Pending,
    ReferenceCheck? LastCheck,
    IReadOnlyList<ReferenceCheck> History) {
    public static readonly ReferenceUpdateState Empty = new(null, null, null, null, []);
}

/// <summary>
/// Keeps reference.db current with FSANZ's files: AUSNUT's three, and AFCD's two beside them (unless
/// <see cref="ReferenceUpdaterOptions.AfcdPageUrl"/> is empty). One build holds both.
/// <list type="number">
/// <item>reads both data-files pages and finds the files (<see cref="AusnutDownloadPage"/>, <see cref="AfcdDownloadPage"/>);</item>
/// <item>fetches each with its last ETag, so an unchanged file costs a 304 rather than a download;</item>
/// <item>if any file's content changed, imports and validates both datasets (AFCD's food groups are named from
/// AUSNUT's classification), builds them into one database, and compares it with the active build;</item>
/// <item>installs it when nothing looks wrong, or keeps it as a pending build when a provider has a new release or one
/// of them changed a lot, until it's activated. A provider new to the build (AFCD, the first time) isn't a concern.</item>
/// </list>
/// A failed check never touches the active build. The build it replaces is kept for <see cref="RollbackAsync"/>.
/// One operation runs at a time.
/// </summary>
public sealed class ReferenceUpdater(
    IHttpClientFactory httpClients,
    ReferenceUpdaterOptions options,
    ReferenceFoodStore store,
    TimeProvider time,
    ILogger<ReferenceUpdater> logger,
    ReferenceValidator.Options? validation = null,
    ReferenceValidator.Options? afcdValidation = null) {
    public const string HttpClientName = "FSANZ";
    private const int HistoryLength = 20;
    private const double MaxCountChange = 0.10;
    private const double MaxRemoved = 0.20;

    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web) { WriteIndented = true };

    private readonly SemaphoreSlim gate = new(1, 1);
    private readonly ReferenceValidator.Options validation = validation ?? ReferenceValidator.Options.Ausnut2023;
    private readonly ReferenceValidator.Options afcdValidation = afcdValidation ?? ReferenceValidator.Options.Afcd3;

    /// <summary>Every file role a build needs with the current options.</summary>
    private IEnumerable<string> RequiredRoles =>
        AusnutDownloadPage.Roles.Concat(options.AfcdEnabled ? AfcdDownloadPage.Roles : Array.Empty<AusnutDownloadPage.FileRole>()).Select(x => x.Role);

    /// <summary>
    /// Whether the sources Rabbit uses have changed since the last build (AFCD added or turned off): neither the active
    /// nor the pending build was made from exactly the files now needed, so a check is due now rather than next week.
    /// </summary>
    public bool SourcesChanged(ReferenceUpdateState state) {
        HashSet<string> required = RequiredRoles.ToHashSet(StringComparer.Ordinal);
        bool Matches(ReferenceBuild? build) => build is not null && build.Files.Select(x => x.Role).ToHashSet(StringComparer.Ordinal).SetEquals(required);
        return state.Active is not null && !Matches(state.Active) && !Matches(state.Pending);
    }

    private string Folder => Path.GetDirectoryName(store.DatabasePath)!;
    private string ActivePath => store.DatabasePath;
    private string PreviousPath => Sibling("previous");
    private string PendingPath => Sibling("pending");
    private string CandidatePath => Sibling("candidate");
    private string StatePath => Path.Combine(Folder, "state.json");
    private string Downloads => Path.Combine(Folder, "downloads");

    private string Sibling(string suffix) =>
        Path.Combine(Folder, $"{Path.GetFileNameWithoutExtension(store.DatabasePath)}.{suffix}{Path.GetExtension(store.DatabasePath)}");

    public ReferenceUpdateState ReadState() {
        try {
            return File.Exists(StatePath)
                ? JsonSerializer.Deserialize<ReferenceUpdateState>(File.ReadAllText(StatePath), Json) ?? ReferenceUpdateState.Empty
                : ReferenceUpdateState.Empty;
        } catch (JsonException e) {
            logger.LogWarning(e, "Reference update state at {Path} is unreadable; starting from empty.", StatePath);
            return ReferenceUpdateState.Empty;
        }
    }

    /// <summary>Checks FSANZ now. <paramref name="trigger"/> is recorded with the outcome (startup, schedule, manual).</summary>
    public async Task<ReferenceCheck> CheckAsync(string trigger, CancellationToken cancellationToken) {
        await gate.WaitAsync(cancellationToken);
        try {
            ReferenceUpdateState state = ReadState();
            ReferenceCheck check;
            try {
                check = await CheckCoreAsync(trigger, state, cancellationToken);
            } catch (Exception e) when (e is HttpRequestException or TaskCanceledException or IOException or InvalidDataException or SqliteException
                                            && !cancellationToken.IsCancellationRequested) {
                logger.LogWarning(e, "Reference data check failed.");
                check = Check(trigger, "failed", $"The check failed: {e.Message}", null);
            }
            Save(Record(ReadState(), check));
            logger.LogInformation("Reference data check ({Trigger}): {Outcome}. {Message}", trigger, check.Outcome, check.Message);
            return check;
        } finally {
            gate.Release();
        }
    }

    private async Task<ReferenceCheck> CheckCoreAsync(string trigger, ReferenceUpdateState state, CancellationToken cancellationToken) {
        HttpClient http = httpClients.CreateClient(HttpClientName);
        Uri pageUrl = new(options.PageUrl);
        AusnutDownloadPage.Result page = AusnutDownloadPage.Parse(await GetPageAsync(http, pageUrl, cancellationToken), pageUrl);
        if (page.Problems.Count > 0 || page.Release is null)
            return Check(trigger, "failed", "The AUSNUT data-files page didn't offer a complete set of files.", null, problems: page.Problems);

        List<(string Role, Uri Url)> wanted = AusnutDownloadPage.Roles.Select(x => (x.Role, page.Files[x.Role])).ToList();
        string release = page.Release;
        AusnutDownloadPage.Result? afcdPage = null;
        if (options.AfcdEnabled) {
            Uri afcdUrl = new(options.AfcdPageUrl!);
            afcdPage = AfcdDownloadPage.Parse(await GetPageAsync(http, afcdUrl, cancellationToken), afcdUrl);
            if (afcdPage.Problems.Count > 0 || afcdPage.Release is null)
                return Check(trigger, "failed", "The AFCD data-files page didn't offer a complete set of files.", null, problems: afcdPage.Problems);
            wanted.AddRange(AfcdDownloadPage.Roles.Select(x => (x.Role, afcdPage.Files[x.Role])));
            release = $"{page.Release} + {afcdPage.Release}";
        }

        // The build the new files are compared with: a pending one of the same release, else the active one.
        ReferenceBuild? baseline = state.Pending is { } p && p.Release == release ? p : state.Active;
        List<ReferenceBuildFile> files = [];
        foreach ((string role, Uri url) in wanted) {
            ReferenceBuildFile? known = baseline?.Files.FirstOrDefault(x => x.Role == role);
            files.Add(await FetchAsync(http, role, url, known, cancellationToken));
        }

        if (baseline is not null && baseline.Release == release && baseline.Files.Count == files.Count &&
            files.All(f => baseline.Files.Any(b => b.Role == f.Role && b.Sha256 == f.Sha256))) {
            // Same content. Keep the newest URLs and validators so the next check can still use a 304.
            ReferenceBuild refreshed = baseline with { Files = files };
            Save(baseline == state.Pending ? state with { Pending = refreshed } : state with { Active = refreshed });
            return Check(trigger, "unchanged",
                baseline == state.Pending
                    ? $"{release} is unchanged and still waiting to be activated."
                    : $"{release} is unchanged.",
                release);
        }

        ReferenceDataset ausnut;
        await using (FileStream d = File.OpenRead(DownloadPath(files, "details")))
        await using (FileStream n = File.OpenRead(DownloadPath(files, "nutrients")))
        await using (FileStream m = File.OpenRead(DownloadPath(files, "measures"))) {
            ausnut = AusnutImporter.Import(d, n, m, ReferenceSourceInfo.Ausnut(page.Release));
        }
        List<string> problems = ReferenceValidator.Validate(ausnut, validation);
        List<string> warnings = [.. ausnut.Warnings];
        List<ReferenceBuildSource> sources = [new(ausnut, Sources(files, AusnutDownloadPage.Roles))];
        if (afcdPage is not null) {
            ReferenceDataset afcd;
            await using (FileStream d = File.OpenRead(DownloadPath(files, "afcd-details")))
            await using (FileStream n = File.OpenRead(DownloadPath(files, "afcd-nutrients"))) {
                afcd = AfcdImporter.Import(d, n, ReferenceSourceInfo.Afcd(afcdPage.Release!), AfcdImporter.FoodGroups(ausnut));
            }
            problems.AddRange(ReferenceValidator.Validate(afcd, afcdValidation).Select(x => $"AFCD: {x}"));
            warnings.AddRange(afcd.Warnings.Select(x => $"AFCD: {x}"));
            sources.Add(new ReferenceBuildSource(afcd, Sources(files, AfcdDownloadPage.Roles)));
        }
        if (problems.Count > 0)
            return Check(trigger, "failed", $"The new {release} files didn't pass the checks; the current build is unchanged.",
                release, problems: problems, warnings: warnings);

        DateTimeOffset now = time.GetUtcNow();
        int listed = ReferenceDatabaseWriter.Write(sources, CandidatePath, now);
        ReferenceBuild build = new(release, now, listed, files);
        bool comparable = state.Active is not null && File.Exists(ActivePath);
        ReferenceDiff? diff = comparable ? Compare(ActivePath, CandidatePath) : null;

        // Install revisions; hold a provider's new release, or a big change to one, for a person to look at.
        List<string> concerns = [];
        Dictionary<string, string> before = state.Active is { } active ? ReferenceBuild.Releases(active.Release) : new Dictionary<string, string>(StringComparer.Ordinal);
        Dictionary<string, string> after = ReferenceBuild.Releases(release);
        foreach ((string provider, string next) in after) {
            if (before.TryGetValue(provider, out string? current) && current != next)
                concerns.Add($"{next} is a new release (the active one is {current}); its columns may have changed meaning.");
        }
        if (comparable) {
            foreach ((string provider, (int old, int @new, int removed)) in CompareProviders(ActivePath, CandidatePath)) {
                if (old == 0) continue; // New to this build.
                string name = after.TryGetValue(provider, out string? n) ? n : before.TryGetValue(provider, out string? b) ? b : provider;
                double countChange = Math.Abs(@new - old) / (double)old;
                if (countChange > MaxCountChange)
                    concerns.Add($"The number of {name} foods changed by {countChange:P0} ({old} → {@new}).");
                if (removed / (double)old > MaxRemoved)
                    concerns.Add($"{removed} of {old} foods were removed ({name}).");
            }
        }

        if (concerns.Count > 0) {
            MoveDatabase(CandidatePath, PendingPath);
            Save(state with { Pending = build });
            PruneDownloads(state with { Pending = build });
            return Check(trigger, "pending-review",
                $"{release} was built but not installed: {string.Join(" ", concerns)} Activate it to use it.",
                release, diff, concerns, warnings);
        }

        Install(CandidatePath);
        ReferenceUpdateState installed = state with {
            Active = build,
            Previous = state.Active ?? state.Previous,
            Pending = state.Pending?.Release == release ? null : state.Pending,
        };
        Save(installed);
        PruneDownloads(installed);
        List<string> added = after.Where(x => !before.ContainsKey(x.Key)).Select(x => x.Value).ToList();
        return Check(trigger, "installed",
            state.Active is null
                ? $"{release} installed: {listed} foods."
                : added.Count > 0
                    ? $"{string.Join(" and ", added)} added to the build: {diff?.Added ?? 0} foods added, {diff?.Removed ?? 0} removed, {diff?.Changed ?? 0} changed."
                    : $"{release} revision installed: {diff?.Added ?? 0} foods added, {diff?.Removed ?? 0} removed, {diff?.Changed ?? 0} changed.",
            release, diff, warnings: warnings);
    }

    /// <summary>The build's files of one dataset, as recorded in its provider row.</summary>
    private static List<ReferenceSourceFile> Sources(List<ReferenceBuildFile> files, IReadOnlyList<AusnutDownloadPage.FileRole> roles) =>
        files.Where(f => roles.Any(r => r.Role == f.Role))
            .Select(f => new ReferenceSourceFile(Path.GetFileName(new Uri(f.Url).LocalPath), f.Sha256, f.Bytes, f.Url))
            .ToList();

    /// <summary>Makes the pending build active (the active one becomes previous).</summary>
    public async Task<(bool Done, string Message)> ActivateAsync(CancellationToken cancellationToken) {
        await gate.WaitAsync(cancellationToken);
        try {
            ReferenceUpdateState state = ReadState();
            if (state.Pending is null || !File.Exists(PendingPath)) return (false, "There is no pending build to activate.");
            Install(PendingPath);
            Save(state with { Active = state.Pending, Previous = state.Active ?? state.Previous, Pending = null });
            logger.LogInformation("Reference data: activated {Release}.", state.Pending.Release);
            return (true, $"{state.Pending.Release} is now active.");
        } finally {
            gate.Release();
        }
    }

    /// <summary>Swaps the active and previous builds.</summary>
    public async Task<(bool Done, string Message)> RollbackAsync(CancellationToken cancellationToken) {
        await gate.WaitAsync(cancellationToken);
        try {
            ReferenceUpdateState state = ReadState();
            if (state.Previous is null || !File.Exists(PreviousPath)) return (false, "There is no previous build to go back to.");
            string swap = Sibling("swap");
            File.Copy(ActivePath, swap, overwrite: true);
            MoveDatabase(PreviousPath, ActivePath);
            MoveDatabase(swap, PreviousPath);
            Save(state with { Active = state.Previous, Previous = state.Active });
            logger.LogInformation("Reference data: rolled back to {Release} built {BuiltAt}.", state.Previous.Release, state.Previous.BuiltAt);
            return (true, $"Back to the {state.Previous.Release} build from {state.Previous.BuiltAt:yyyy-MM-dd HH:mm} UTC.");
        } finally {
            gate.Release();
        }
    }

    private static async Task<string> GetPageAsync(HttpClient http, Uri url, CancellationToken cancellationToken) {
        using HttpResponseMessage response = await http.GetAsync(url, cancellationToken);
        response.EnsureSuccessStatusCode();
        return await response.Content.ReadAsStringAsync(cancellationToken);
    }

    /// <summary>
    /// Fetches one file, or confirms it hasn't changed: with the last ETag (or date) when it's the same URL and the
    /// download is still on disk, so FSANZ can answer 304. Downloads are kept by their SHA-256.
    /// </summary>
    private async Task<ReferenceBuildFile> FetchAsync(
        HttpClient http, string role, Uri url, ReferenceBuildFile? known, CancellationToken cancellationToken) {
        using HttpRequestMessage request = new(HttpMethod.Get, url);
        bool reusable = known is not null && known.Url == url.AbsoluteUri && File.Exists(Path.Combine(Downloads, known.Sha256 + ".xlsx"));
        if (reusable) {
            if (known!.ETag is { } etag && EntityTagHeaderValue.TryParse(etag, out EntityTagHeaderValue? tag)) {
                request.Headers.IfNoneMatch.Add(tag);
            } else if (known.LastModified is { } modified && DateTimeOffset.TryParse(modified, out DateTimeOffset since)) {
                request.Headers.IfModifiedSince = since;
            }
        }

        using HttpResponseMessage response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
        if (response.StatusCode == HttpStatusCode.NotModified && reusable) return known!;
        response.EnsureSuccessStatusCode();

        long limit = options.MaxFileMegabytes * 1024L * 1024L;
        if (response.Content.Headers.ContentLength is long length && length > limit)
            throw new InvalidDataException($"{url} is {length} bytes, over the {options.MaxFileMegabytes} MB limit.");

        Directory.CreateDirectory(Downloads);
        string temporary = Path.Combine(Downloads, $"{role}.{Guid.NewGuid():N}.part");
        long bytes = 0;
        string sha256;
        try {
            await using (Stream source = await response.Content.ReadAsStreamAsync(cancellationToken))
            await using (FileStream target = File.Create(temporary)) {
                using IncrementalHash hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
                byte[] buffer = new byte[81920];
                int read;
                while ((read = await source.ReadAsync(buffer, cancellationToken)) > 0) {
                    bytes += read;
                    if (bytes > limit) throw new InvalidDataException($"{url} is over the {options.MaxFileMegabytes} MB limit.");
                    hash.AppendData(buffer, 0, read);
                    await target.WriteAsync(buffer.AsMemory(0, read), cancellationToken);
                }
                sha256 = Convert.ToHexStringLower(hash.GetHashAndReset());
            }
            File.Move(temporary, Path.Combine(Downloads, sha256 + ".xlsx"), overwrite: true);
        } finally {
            if (File.Exists(temporary)) File.Delete(temporary);
        }

        return new ReferenceBuildFile(
            role, url.AbsoluteUri, sha256, bytes,
            response.Headers.ETag?.ToString(),
            response.Content.Headers.LastModified?.ToString("R"));
    }

    private string DownloadPath(List<ReferenceBuildFile> files, string role) =>
        Path.Combine(Downloads, files.Single(x => x.Role == role).Sha256 + ".xlsx");

    /// <summary>
    /// Per provider: how many foods each build lists, and how many of the old build's are gone from the new one. A
    /// provider in only one build has 0 on the other side.
    /// </summary>
    public static Dictionary<string, (int Before, int After, int Removed)> CompareProviders(string oldPath, string newPath) {
        static Dictionary<string, HashSet<string>> Read(string path) {
            Dictionary<string, HashSet<string>> foods = new(StringComparer.Ordinal);
            using SqliteConnection connection = new(new SqliteConnectionStringBuilder {
                DataSource = path, Mode = SqliteOpenMode.ReadOnly, Pooling = false,
            }.ToString());
            connection.Open();
            using SqliteCommand command = connection.CreateCommand();
            command.CommandText = "SELECT provider, key FROM reference_foods;";
            using SqliteDataReader reader = command.ExecuteReader();
            while (reader.Read()) {
                string provider = reader.GetString(0);
                if (!foods.TryGetValue(provider, out HashSet<string>? keys)) foods[provider] = keys = new(StringComparer.Ordinal);
                keys.Add(reader.GetString(1));
            }
            return foods;
        }

        Dictionary<string, HashSet<string>> before = Read(oldPath);
        Dictionary<string, HashSet<string>> after = Read(newPath);
        Dictionary<string, (int, int, int)> result = new(StringComparer.Ordinal);
        foreach (string provider in before.Keys.Union(after.Keys)) {
            HashSet<string> old = before.TryGetValue(provider, out HashSet<string>? o) ? o : new HashSet<string>();
            HashSet<string> @new = after.TryGetValue(provider, out HashSet<string>? n) ? n : new HashSet<string>();
            result[provider] = (old.Count, @new.Count, old.Count(x => !@new.Contains(x)));
        }
        return result;
    }

    /// <summary>Foods added, removed, and changed (carbohydrate or energy) between two builds.</summary>
    public static ReferenceDiff Compare(string oldPath, string newPath) {
        Dictionary<string, (double? Carbohydrate, double? Energy)> Read(string path) {
            Dictionary<string, (double?, double?)> foods = new(StringComparer.Ordinal);
            using SqliteConnection connection = new(new SqliteConnectionStringBuilder {
                DataSource = path, Mode = SqliteOpenMode.ReadOnly, Pooling = false,
            }.ToString());
            connection.Open();
            using SqliteCommand command = connection.CreateCommand();
            command.CommandText = "SELECT provider || ':' || key, carbohydrate, json_extract(document, '$.facts.values.energy_kj') FROM reference_foods;";
            using SqliteDataReader reader = command.ExecuteReader();
            while (reader.Read()) {
                foods[reader.GetString(0)] = (reader.IsDBNull(1) ? null : reader.GetDouble(1), reader.IsDBNull(2) ? null : reader.GetDouble(2));
            }
            return foods;
        }

        Dictionary<string, (double? Carbohydrate, double? Energy)> before = Read(oldPath);
        Dictionary<string, (double? Carbohydrate, double? Energy)> after = Read(newPath);
        int added = after.Keys.Count(x => !before.ContainsKey(x));
        int removed = before.Keys.Count(x => !after.ContainsKey(x));
        List<string> changed = [];
        foreach ((string key, (double? carbohydrate, double? energy)) in after) {
            if (!before.TryGetValue(key, out (double? Carbohydrate, double? Energy) old)) continue;
            if (Differs(old.Carbohydrate, carbohydrate) || Differs(old.Energy, energy))
                changed.Add($"{key}: carbohydrate {old.Carbohydrate} → {carbohydrate} g, energy {old.Energy} → {energy} kJ");
        }
        return new ReferenceDiff(added, removed, changed.Count, changed.Take(10).ToList());

        static bool Differs(double? a, double? b) => a is null != b is null || (a is { } x && b is { } y && Math.Abs(x - y) > 0.05);
    }

    /// <summary>
    /// Makes <paramref name="source"/> the active database, keeping a copy of the current one as previous. The active
    /// file is replaced in one rename, so a request never finds it missing.
    /// </summary>
    private void Install(string source) {
        if (File.Exists(ActivePath)) File.Copy(ActivePath, PreviousPath, overwrite: true);
        MoveDatabase(source, ActivePath);
    }

    private static void MoveDatabase(string from, string to) {
        // On Windows a reader can briefly hold the file open; connections are short-lived, so retry a few times.
        for (int attempt = 1; ; attempt++) {
            try {
                File.Move(from, to, overwrite: true);
                return;
            } catch (IOException) when (attempt < 5) {
                Thread.Sleep(200 * attempt);
            }
        }
    }

    /// <summary>Removes downloads no build refers to.</summary>
    private void PruneDownloads(ReferenceUpdateState state) {
        if (!Directory.Exists(Downloads)) return;
        HashSet<string> keep = new[] { state.Active, state.Previous, state.Pending }
            .Where(x => x is not null)
            .SelectMany(x => x!.Files)
            .Select(x => x.Sha256 + ".xlsx")
            .ToHashSet(StringComparer.OrdinalIgnoreCase);
        foreach (string file in Directory.GetFiles(Downloads, "*.xlsx")) {
            if (!keep.Contains(Path.GetFileName(file))) File.Delete(file);
        }
    }

    private ReferenceCheck Check(
        string trigger, string outcome, string message, string? release,
        ReferenceDiff? diff = null, IReadOnlyList<string>? problems = null, IReadOnlyList<string>? warnings = null) =>
        new(time.GetUtcNow(), trigger, outcome, message, release, diff, problems ?? [], warnings ?? []);

    private static ReferenceUpdateState Record(ReferenceUpdateState state, ReferenceCheck check) =>
        state with { LastCheck = check, History = [check, .. state.History.Take(HistoryLength - 1)] };

    private void Save(ReferenceUpdateState state) {
        Directory.CreateDirectory(Folder);
        string temporary = StatePath + ".tmp";
        File.WriteAllText(temporary, JsonSerializer.Serialize(state, Json));
        File.Move(temporary, StatePath, overwrite: true);
    }
}

/// <summary>
/// Runs <see cref="ReferenceUpdater"/> on a schedule: at startup when there's no build yet (so a fresh server sets
/// itself up), then whenever the last check is older than the interval, with up to 30 minutes' jitter. Times come
/// from state.json, so a restart doesn't cause an extra check.
/// </summary>
public sealed class ReferenceUpdaterService(
    ReferenceUpdater updater,
    ReferenceFoodStore store,
    ReferenceUpdaterOptions options,
    TimeProvider time,
    ILogger<ReferenceUpdaterService> logger) : BackgroundService {
    protected override async Task ExecuteAsync(CancellationToken stoppingToken) {
        if (!options.Enabled) {
            logger.LogInformation("Automatic reference data checks are off (Rabbit:ReferenceUpdates:Enabled).");
            return;
        }
        TimeSpan interval = TimeSpan.FromHours(Math.Max(1, options.IntervalHours));
        TimeSpan retry = TimeSpan.FromHours(Math.Min(6, interval.TotalHours));
        TimeSpan jitter = TimeSpan.FromMinutes(Random.Shared.Next(0, 30));

        while (!stoppingToken.IsCancellationRequested) {
            ReferenceUpdateState state = updater.ReadState();
            ReferenceCheck? last = state.LastCheck;
            DateTimeOffset due =
                last is null ? time.GetUtcNow().AddSeconds(30) // Never checked: shortly after startup.
                : last.Outcome == "failed" ? last.At + retry // Failed: try again sooner, but not in a tight loop.
                : updater.SourcesChanged(state) ? time.GetUtcNow().AddSeconds(30) // A source added or removed: rebuild now.
                : last.At + interval + jitter;
            TimeSpan wait = due - time.GetUtcNow();
            if (wait > TimeSpan.Zero) {
                try {
                    // In steps of at most a day, so a changed clock or a long interval can't overflow the delay.
                    await Task.Delay(wait < TimeSpan.FromDays(1) ? wait : TimeSpan.FromDays(1), time, stoppingToken);
                } catch (OperationCanceledException) {
                    return;
                }
                continue;
            }
            try {
                await updater.CheckAsync(last is null && !store.Available ? "startup" : updater.SourcesChanged(state) ? "sources" : "schedule", stoppingToken);
            } catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested) {
                return;
            } catch (Exception e) {
                logger.LogError(e, "Reference data check failed unexpectedly.");
                try {
                    await Task.Delay(TimeSpan.FromHours(1), time, stoppingToken);
                } catch (OperationCanceledException) {
                    return;
                }
            }
        }
    }
}

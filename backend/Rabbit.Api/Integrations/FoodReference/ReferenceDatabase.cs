using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Microsoft.Data.Sqlite;

namespace Rabbit.Api.Integrations.FoodReference;

/// <summary>A downloaded or supplied source file, recorded with the build so it can be traced and reproduced.</summary>
public sealed record ReferenceSourceFile(string Name, string Sha256, long Bytes, string? Url = null);

/// <summary>One dataset in a build, with the files it came from.</summary>
public sealed record ReferenceBuildSource(ReferenceDataset Dataset, IReadOnlyList<ReferenceSourceFile> Files);

/// <summary>
/// Writes reference.db: a read-only SQLite file, separate from rabbit.db, that a new build replaces whole. It is
/// written beside the target and moved into place only once complete and checked; the build it replaces is kept as
/// reference.previous.db.
/// <para>
/// A build can hold several providers, in order of preference (AUSNUT, then AFCD). A food whose key an earlier
/// provider already has isn't listed again: FSANZ's keys mean the same food in every dataset, so it would only be a
/// duplicate in search. Its published values are still stored, under its own provider, so the earlier provider's food
/// can show them too (AFCD's laboratory values beside AUSNUT's). Values from different providers are never merged.
/// </para>
/// </summary>
public static class ReferenceDatabaseWriter {
    public const int SchemaVersion = 1;

    // The FTS index uses reference_foods as its content table, so it holds only the index.
    private const string Schema = """
        CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL);
        CREATE TABLE providers (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            release TEXT NOT NULL,
            attribution TEXT NOT NULL,
            licence TEXT NOT NULL,
            licence_url TEXT NOT NULL,
            food_count INTEGER NOT NULL,
            built_at TEXT NOT NULL,
            source_files TEXT NOT NULL);
        CREATE TABLE reference_foods (
            id INTEGER PRIMARY KEY,
            provider TEXT NOT NULL,
            key TEXT NOT NULL,
            survey_id INTEGER,
            name TEXT NOT NULL,
            description TEXT,
            derivation TEXT NOT NULL,
            classification TEXT,
            food_group TEXT,
            carbohydrate REAL,
            document TEXT NOT NULL,
            UNIQUE (provider, key));
        CREATE TABLE reference_measures (
            id INTEGER PRIMARY KEY,
            provider TEXT NOT NULL,
            key TEXT NOT NULL,
            measure_id INTEGER,
            kind TEXT NOT NULL,
            label TEXT NOT NULL,
            grams REAL NOT NULL,
            volume REAL);
        CREATE INDEX ix_reference_measures_food ON reference_measures (provider, key);
        CREATE TABLE reference_nutrients_raw (
            provider TEXT NOT NULL,
            key TEXT NOT NULL,
            name TEXT NOT NULL,
            unit TEXT NOT NULL,
            value REAL NOT NULL);
        CREATE INDEX ix_reference_nutrients_raw_food ON reference_nutrients_raw (provider, key);
        CREATE VIRTUAL TABLE reference_foods_fts USING fts5(
            name, food_group,
            content = 'reference_foods', content_rowid = 'id',
            tokenize = 'unicode61 remove_diacritics 2');
        """;

    /// <summary>
    /// Writes the dataset to <paramref name="path"/> (replacing what's there, which is kept as *.previous.db).
    /// The dataset must already have passed <see cref="ReferenceValidator"/>.
    /// </summary>
    public static void Write(ReferenceDataset dataset, string path, IReadOnlyList<ReferenceSourceFile> files, DateTimeOffset builtAt) =>
        Write([new ReferenceBuildSource(dataset, files)], path, builtAt);

    /// <summary>
    /// Writes every provider in <paramref name="sources"/> (most preferred first) to <paramref name="path"/>, replacing
    /// what's there (kept as *.previous.db). Each dataset must already have passed <see cref="ReferenceValidator"/>.
    /// Returns how many foods the build lists (each key once).
    /// </summary>
    public static int Write(IReadOnlyList<ReferenceBuildSource> sources, string path, DateTimeOffset builtAt) {
        if (sources.Count == 0) throw new ArgumentException("A build needs at least one dataset.", nameof(sources));
        if (sources.Select(x => x.Dataset.Source.Provider).Distinct().Count() != sources.Count)
            throw new ArgumentException("Each provider can only be in a build once.", nameof(sources));
        string target = Path.GetFullPath(path);
        Directory.CreateDirectory(Path.GetDirectoryName(target)!);
        string temporary = target + ".new";
        DeleteDatabase(temporary);

        try {
            int listed;
            using (SqliteConnection connection = new(new SqliteConnectionStringBuilder {
                       DataSource = temporary,
                       Mode = SqliteOpenMode.ReadWriteCreate,
                       Pooling = false,
                   }.ToString())) {
                connection.Open();
                Execute(connection, null, Schema);
                using (SqliteTransaction transaction = connection.BeginTransaction()) {
                    listed = Insert(connection, transaction, sources, builtAt);
                    transaction.Commit();
                }
                Execute(connection, null, "INSERT INTO reference_foods_fts (reference_foods_fts) VALUES ('rebuild');");
                Execute(connection, null, "VACUUM;");

                using SqliteCommand check = connection.CreateCommand();
                check.CommandText = "PRAGMA quick_check;";
                string? result = check.ExecuteScalar() as string;
                if (result != "ok") throw new InvalidOperationException($"The new reference database failed quick_check: {result}.");
            }
            Install(temporary, target);
            return listed;
        } catch {
            DeleteDatabase(temporary);
            throw;
        }
    }

    /// <summary>The food document the app stores: the same shape it uploads to /api/foods, without id or timestamps.</summary>
    public static JsonObject Document(ReferenceFood food, ReferenceSourceInfo source) {
        JsonObject values = new();
        foreach ((string code, double value) in food.Nutrients) values[code] = value;

        // A few foods have two portions with the same description and different weights (two sizes of "1 can,
        // large (Heinz)"); those labels get their weight so they can be told apart.
        List<ReferenceMeasure> portions = food.Measures.Where(x => x.Kind == "portion").ToList();
        HashSet<string> ambiguous = portions
            .GroupBy(x => x.Label, StringComparer.Ordinal)
            .Where(g => g.Select(x => x.Grams).Distinct().Count() > 1)
            .Select(g => g.Key)
            .ToHashSet(StringComparer.Ordinal);
        JsonArray servings = new();
        HashSet<(string, double)> seen = [];
        foreach (ReferenceMeasure measure in portions) {
            if (!seen.Add((measure.Label, measure.Grams))) continue;
            servings.Add(new JsonObject {
                ["label"] = ambiguous.Contains(measure.Label)
                    ? $"{measure.Label}, {AusnutImporter.Format(measure.Grams)} g"
                    : measure.Label,
                ["amount"] = measure.Grams,
                ["unit"] = "g",
            });
        }

        return new JsonObject {
            ["name"] = food.Name,
            ["brand"] = null,
            ["facts"] = new JsonObject {
                ["v"] = 1,
                ["perAmount"] = 100,
                ["perUnit"] = "g",
                ["carbBasis"] = "available",
                ["values"] = values,
            },
            ["servings"] = servings,
            ["source"] = new JsonObject {
                ["type"] = "import",
                ["provider"] = source.Name,
                ["externalId"] = food.Key,
                ["note"] = $"{source.Release}, Food Standards Australia New Zealand",
            },
        };
    }

    private static int Insert(
        SqliteConnection connection,
        SqliteTransaction transaction,
        IReadOnlyList<ReferenceBuildSource> sources,
        DateTimeOffset builtAt) {
        string built = builtAt.ToUniversalTime().ToString("O");

        using (SqliteCommand metadata = Command(connection, transaction,
                   "INSERT INTO metadata (key, value) VALUES ($key, $value);", "$key", "$value")) {
            foreach ((string key, string value) in new[] {
                         ("schema_version", SchemaVersion.ToString()),
                         ("built_at", built),
                     }) {
                metadata.Parameters["$key"].Value = key;
                metadata.Parameters["$value"].Value = value;
                metadata.ExecuteNonQuery();
            }
        }

        using SqliteCommand provider = Command(connection, transaction,
            """
            INSERT INTO providers (id, name, release, attribution, licence, licence_url, food_count, built_at, source_files)
            VALUES ($id, $name, $release, $attribution, $licence, $licenceUrl, $count, $built, $files);
            """,
            "$id", "$name", "$release", "$attribution", "$licence", "$licenceUrl", "$count", "$built", "$files");
        using SqliteCommand food = Command(connection, transaction,
            """
            INSERT INTO reference_foods (id, provider, key, survey_id, name, description, derivation, classification, food_group, carbohydrate, document)
            VALUES ($id, $provider, $key, $surveyId, $name, $description, $derivation, $classification, $foodGroup, $carbohydrate, $document);
            """,
            "$id", "$provider", "$key", "$surveyId", "$name", "$description", "$derivation", "$classification", "$foodGroup",
            "$carbohydrate", "$document");
        using SqliteCommand measure = Command(connection, transaction,
            """
            INSERT INTO reference_measures (provider, key, measure_id, kind, label, grams, volume)
            VALUES ($provider, $key, $measureId, $kind, $label, $grams, $volume);
            """,
            "$provider", "$key", "$measureId", "$kind", "$label", "$grams", "$volume");
        using SqliteCommand raw = Command(connection, transaction,
            "INSERT INTO reference_nutrients_raw (provider, key, name, unit, value) VALUES ($provider, $key, $name, $unit, $value);",
            "$provider", "$key", "$name", "$unit", "$value");

        long id = 0;
        HashSet<string> listed = new(StringComparer.Ordinal);
        foreach ((ReferenceDataset dataset, IReadOnlyList<ReferenceSourceFile> files) in sources) {
            ReferenceSourceInfo source = dataset.Source;
            int count = 0;
            foreach (ReferenceFood f in dataset.Foods) {
                // Every published value is kept under its own provider, even for a food an earlier provider lists.
                foreach (RawNutrient r in f.Raw) {
                    raw.Parameters["$provider"].Value = source.Provider;
                    raw.Parameters["$key"].Value = f.Key;
                    raw.Parameters["$name"].Value = r.Name;
                    raw.Parameters["$unit"].Value = r.Unit;
                    raw.Parameters["$value"].Value = r.Value;
                    raw.ExecuteNonQuery();
                }
                if (!listed.Add(f.Key)) continue;
                count++;

                food.Parameters["$id"].Value = ++id;
                food.Parameters["$provider"].Value = source.Provider;
                food.Parameters["$key"].Value = f.Key;
                food.Parameters["$surveyId"].Value = (object?)f.SurveyId ?? DBNull.Value;
                food.Parameters["$name"].Value = f.Name;
                food.Parameters["$description"].Value = (object?)f.Description ?? DBNull.Value;
                food.Parameters["$derivation"].Value = f.Derivation;
                food.Parameters["$classification"].Value = (object?)f.Classification ?? DBNull.Value;
                food.Parameters["$foodGroup"].Value = (object?)f.FoodGroup ?? DBNull.Value;
                food.Parameters["$carbohydrate"].Value = (object?)f.Nutrient("carbohydrate") ?? DBNull.Value;
                food.Parameters["$document"].Value = Document(f, source).ToJsonString();
                food.ExecuteNonQuery();

                foreach (ReferenceMeasure m in f.Measures) {
                    measure.Parameters["$provider"].Value = source.Provider;
                    measure.Parameters["$key"].Value = f.Key;
                    measure.Parameters["$measureId"].Value = (object?)m.MeasureId ?? DBNull.Value;
                    measure.Parameters["$kind"].Value = m.Kind;
                    measure.Parameters["$label"].Value = m.Label;
                    measure.Parameters["$grams"].Value = m.Grams;
                    measure.Parameters["$volume"].Value = (object?)m.Volume ?? DBNull.Value;
                    measure.ExecuteNonQuery();
                }
            }

            provider.Parameters["$id"].Value = source.Provider;
            provider.Parameters["$name"].Value = source.Name;
            provider.Parameters["$release"].Value = source.Release;
            provider.Parameters["$attribution"].Value = source.Attribution;
            provider.Parameters["$licence"].Value = source.Licence;
            provider.Parameters["$licenceUrl"].Value = source.LicenceUrl;
            // The foods it lists; a later provider's shared foods are counted under the earlier one.
            provider.Parameters["$count"].Value = count;
            provider.Parameters["$built"].Value = built;
            provider.Parameters["$files"].Value = JsonSerializer.Serialize(files, new JsonSerializerOptions(JsonSerializerDefaults.Web));
            provider.ExecuteNonQuery();
        }
        return listed.Count;
    }

    /// <summary>Moves the finished file into place, keeping the build it replaces as *.previous.db.</summary>
    private static void Install(string temporary, string target) {
        if (File.Exists(target)) {
            string previous = Path.Combine(
                Path.GetDirectoryName(target)!,
                Path.GetFileNameWithoutExtension(target) + ".previous" + Path.GetExtension(target));
            File.Move(target, previous, overwrite: true);
        }
        File.Move(temporary, target);
    }

    private static void DeleteDatabase(string path) {
        foreach (string file in new[] { path, path + "-journal", path + "-wal", path + "-shm" }) {
            if (File.Exists(file)) File.Delete(file);
        }
    }

    private static SqliteCommand Command(SqliteConnection connection, SqliteTransaction transaction, string sql, params string[] parameters) {
        SqliteCommand command = connection.CreateCommand();
        command.Transaction = transaction;
        command.CommandText = sql;
        foreach (string name in parameters) command.Parameters.Add(new SqliteParameter(name, null));
        command.Prepare();
        return command;
    }

    private static void Execute(SqliteConnection connection, SqliteTransaction? transaction, string sql) {
        using SqliteCommand command = connection.CreateCommand();
        command.Transaction = transaction;
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }
}

/// <summary>A search result: enough to list the food and show its carbohydrate (and, for a product, its brand).</summary>
public sealed record ReferenceSearchResult(
    string Provider,
    string Key,
    string Name,
    string? FoodGroup,
    double? CarbohydratePer100,
    string ReferenceUnit,
    string ProviderLabel,
    string? Brand = null);

/// <summary>A published value as given: the column's name and unit, and the value per 100 g.</summary>
public sealed record PublishedValue(string Name, string Unit, double Value);

/// <summary>Every value one provider publishes for a food (its own first, then other providers with the same key).</summary>
public sealed record PublishedNutrients(string Provider, string Source, IReadOnlyList<PublishedValue> Values);

/// <summary>
/// One reference food in full: its document (ready for the app to save as a Food), its credit, and every published
/// value for it from each provider that has it. The app keeps only the document's basic nutrients; the rest stays here.
/// </summary>
public sealed record ReferenceFoodDetail(
    string Provider,
    string Key,
    string Name,
    string? Description,
    string Derivation,
    string? FoodGroup,
    JsonNode Food,
    string Attribution,
    string Licence,
    string LicenceUrl,
    IReadOnlyList<PublishedNutrients> Published);

/// <summary>A provider in the active build.</summary>
public sealed record ReferenceProviderStatus(
    string Provider,
    string Name,
    string Release,
    int FoodCount,
    DateTimeOffset BuiltAt,
    string Attribution,
    string Licence,
    string LicenceUrl,
    JsonNode? SourceFiles);

/// <summary>
/// Reads the active reference.db. Each call opens its own read-only connection, without pooling, so a new build
/// moved into place is used by the next request and the old file is never held open.
/// </summary>
public sealed partial class ReferenceFoodStore(string path) {
    public const int MaxLimit = 50;
    private const int MaxTerms = 8;
    private const int MaxCandidates = 500;

    public string DatabasePath { get; } = Path.GetFullPath(path);

    public bool Available => File.Exists(DatabasePath);

    [GeneratedRegex(@"[\p{L}\p{N}]+")]
    private static partial Regex Term();

    /// <summary>Common spellings that differ from FSANZ's names; each side also finds the other.</summary>
    private static readonly Dictionary<string, string[]> Variants = new(StringComparer.OrdinalIgnoreCase) {
        ["yogurt"] = ["yoghurt"],
        ["yoghurt"] = ["yogurt"],
        ["donut"] = ["doughnut"],
        ["doughnut"] = ["donut"],
        ["chili"] = ["chilli"],
        ["chilli"] = ["chili"],
        ["coke"] = ["cola"],
    };

    /// <summary>What was typed as words, each with its spelling variants (lower case), up to <see cref="MaxTerms"/>.</summary>
    public static List<string[]> Terms(string query) =>
        Term().Matches(query)
            .Select(x => x.Value.ToLowerInvariant())
            .Distinct()
            .Take(MaxTerms)
            .Select(t => Variants.TryGetValue(t, out string[]? v) ? v.Prepend(t).ToArray() : new[] { t })
            .ToList();

    /// <summary>
    /// The FTS5 query for what was typed: every word as a prefix, all required, any spelling variant allowed
    /// ("white bre" → "white"* "bre"*; "yogurt" → ("yogurt"* OR "yoghurt"*)). Only letters and digits survive, so
    /// nothing typed can change the query's syntax. Null when there are no words.
    /// </summary>
    public static string? MatchExpression(string query) {
        List<string[]> terms = Terms(query);
        if (terms.Count == 0) return null;
        return string.Join(' ', terms.Select(t => t.Length == 1
            ? $"\"{t[0]}\"*"
            : "(" + string.Join(" OR ", t.Select(x => $"\"{x}\"*")) + ")"));
    }

    /// <summary>
    /// Foods matching every word, best first. FTS5 finds the candidates by prefix (so "bre" finds bread); they are
    /// then ordered by how many words match whole ("milk" puts Milk before Milkshake), whether the name starts with
    /// one of them, FTS5's bm25 rank (name weighted above food group), and finally shorter names first.
    /// </summary>
    public async Task<List<ReferenceSearchResult>> SearchAsync(string query, int limit, CancellationToken cancellationToken) {
        string? match = MatchExpression(query);
        if (match is null) return [];
        List<string[]> terms = Terms(query);

        List<(ReferenceSearchResult Result, int Rank)> candidates = [];
        await using (SqliteConnection connection = await OpenAsync(cancellationToken))
        await using (SqliteCommand command = connection.CreateCommand()) {
            command.CommandText = """
                SELECT f.provider, f.key, f.name, f.food_group, f.carbohydrate, p.name
                FROM reference_foods_fts
                JOIN reference_foods f ON f.id = reference_foods_fts.rowid
                JOIN providers p ON p.id = f.provider
                WHERE reference_foods_fts MATCH $match
                ORDER BY bm25(reference_foods_fts, 10.0, 1.0)
                LIMIT $candidates;
                """;
            command.Parameters.AddWithValue("$match", match);
            command.Parameters.AddWithValue("$candidates", MaxCandidates);
            await using SqliteDataReader reader = await command.ExecuteReaderAsync(cancellationToken);
            while (await reader.ReadAsync(cancellationToken)) {
                candidates.Add((new ReferenceSearchResult(
                    Provider: reader.GetString(0),
                    Key: reader.GetString(1),
                    Name: reader.GetString(2),
                    FoodGroup: reader.IsDBNull(3) ? null : reader.GetString(3),
                    CarbohydratePer100: reader.IsDBNull(4) ? null : reader.GetDouble(4),
                    ReferenceUnit: "g",
                    ProviderLabel: reader.GetString(5)), candidates.Count));
            }
        }

        return candidates
            .Select(c => (c.Result, c.Rank, Score: Score(c.Result.Name, terms)))
            .OrderByDescending(c => c.Score.WholeWords)
            .ThenByDescending(c => c.Score.Leading)
            .ThenBy(c => c.Rank)
            .ThenBy(c => c.Result.Name.Length)
            .Take(Math.Clamp(limit, 1, MaxLimit))
            .Select(c => c.Result)
            .ToList();
    }

    /// <summary>How many typed words appear whole in the name, and whether the name starts with one of them.</summary>
    private static (int WholeWords, bool Leading) Score(string name, List<string[]> terms) {
        List<string> words = Term().Matches(name).Select(x => RemoveDiacritics(x.Value.ToLowerInvariant())).ToList();
        int whole = terms.Count(t => t.Any(x => words.Contains(RemoveDiacritics(x))));
        bool leading = words.Count > 0 && terms.Any(t => t.Any(x => RemoveDiacritics(x) == words[0]));
        return (whole, leading);
    }

    private static string RemoveDiacritics(string text) {
        string decomposed = text.Normalize(System.Text.NormalizationForm.FormD);
        System.Text.StringBuilder result = new(decomposed.Length);
        foreach (char c in decomposed) {
            if (System.Globalization.CharUnicodeInfo.GetUnicodeCategory(c) != System.Globalization.UnicodeCategory.NonSpacingMark)
                result.Append(c);
        }
        return result.ToString().Normalize(System.Text.NormalizationForm.FormC);
    }

    public async Task<ReferenceFoodDetail?> GetAsync(string provider, string key, CancellationToken cancellationToken) {
        await using SqliteConnection connection = await OpenAsync(cancellationToken);
        await using SqliteCommand command = connection.CreateCommand();
        command.CommandText = """
            SELECT f.name, f.description, f.derivation, f.food_group, f.document, p.attribution, p.licence, p.licence_url
            FROM reference_foods f
            JOIN providers p ON p.id = f.provider
            WHERE f.provider = $provider AND f.key = $key;
            """;
        command.Parameters.AddWithValue("$provider", provider);
        command.Parameters.AddWithValue("$key", key);
        ReferenceFoodDetail detail;
        await using (SqliteDataReader reader = await command.ExecuteReaderAsync(cancellationToken)) {
            if (!await reader.ReadAsync(cancellationToken)) return null;
            detail = new ReferenceFoodDetail(
                Provider: provider,
                Key: key,
                Name: reader.GetString(0),
                Description: reader.IsDBNull(1) ? null : reader.GetString(1),
                Derivation: reader.GetString(2),
                FoodGroup: reader.IsDBNull(3) ? null : reader.GetString(3),
                Food: JsonNode.Parse(reader.GetString(4))!,
                Attribution: reader.GetString(5),
                Licence: reader.GetString(6),
                LicenceUrl: reader.GetString(7),
                Published: []);
        }
        return detail with { Published = await PublishedAsync(connection, provider, key, cancellationToken) };
    }

    /// <summary>Every provider's published values for <paramref name="key"/>, <paramref name="provider"/>'s first, in published order.</summary>
    private static async Task<List<PublishedNutrients>> PublishedAsync(
        SqliteConnection connection, string provider, string key, CancellationToken cancellationToken) {
        await using SqliteCommand command = connection.CreateCommand();
        // "provider IN (…)" lets the (provider, key) index find the rows.
        command.CommandText = """
            SELECT r.provider, p.name, r.name, r.unit, r.value
            FROM reference_nutrients_raw r
            JOIN providers p ON p.id = r.provider
            WHERE r.provider IN (SELECT id FROM providers) AND r.key = $key
            ORDER BY r.provider <> $provider, r.provider, r.rowid;
            """;
        command.Parameters.AddWithValue("$key", key);
        command.Parameters.AddWithValue("$provider", provider);
        List<PublishedNutrients> sets = [];
        List<PublishedValue>? values = null;
        await using SqliteDataReader reader = await command.ExecuteReaderAsync(cancellationToken);
        while (await reader.ReadAsync(cancellationToken)) {
            string from = reader.GetString(0);
            if (sets.Count == 0 || sets[^1].Provider != from) {
                values = [];
                sets.Add(new PublishedNutrients(from, reader.GetString(1), values));
            }
            values!.Add(new PublishedValue(reader.GetString(2), reader.GetString(3), reader.GetDouble(4)));
        }
        return sets;
    }

    public async Task<List<ReferenceProviderStatus>> ProvidersAsync(CancellationToken cancellationToken) {
        List<ReferenceProviderStatus> providers = [];
        await using SqliteConnection connection = await OpenAsync(cancellationToken);
        await using SqliteCommand command = connection.CreateCommand();
        command.CommandText = """
            SELECT id, name, release, food_count, built_at, attribution, licence, licence_url, source_files
            FROM providers ORDER BY id;
            """;
        await using SqliteDataReader reader = await command.ExecuteReaderAsync(cancellationToken);
        while (await reader.ReadAsync(cancellationToken)) {
            providers.Add(new ReferenceProviderStatus(
                Provider: reader.GetString(0),
                Name: reader.GetString(1),
                Release: reader.GetString(2),
                FoodCount: reader.GetInt32(3),
                BuiltAt: DateTimeOffset.Parse(reader.GetString(4), System.Globalization.CultureInfo.InvariantCulture),
                Attribution: reader.GetString(5),
                Licence: reader.GetString(6),
                LicenceUrl: reader.GetString(7),
                SourceFiles: JsonNode.Parse(reader.GetString(8))));
        }
        return providers;
    }

    private async Task<SqliteConnection> OpenAsync(CancellationToken cancellationToken) {
        SqliteConnection connection = new(new SqliteConnectionStringBuilder {
            DataSource = DatabasePath,
            Mode = SqliteOpenMode.ReadOnly,
            Pooling = false,
        }.ToString());
        await connection.OpenAsync(cancellationToken);
        return connection;
    }
}

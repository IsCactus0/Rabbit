using System.Security.Cryptography;

namespace Rabbit.Api.Integrations.FoodReference;

/// <summary>
/// Builds reference.db from FSANZ's files on disk, without starting the web server:
/// <code>
/// dotnet Rabbit.Api.dll build-reference --folder <folder holding the files> [--out /var/lib/rabbit/reference/reference.db]
/// dotnet Rabbit.Api.dll build-reference --details "AUSNUT 2023 - Food details.xlsx"
///     --nutrients "AUSNUT 2023 - Food nutrient profiles.xlsx" --measures "AUSNUT 2023 - Food measures.xlsx"
///     [--afcd-details "AFCD Release 3 - Food Details.xlsx" --afcd-nutrients "AFCD Release 3 - Nutrient profiles.xlsx"]
/// </code>
/// With --folder, the files are found by name, as FSANZ names them: AUSNUT's three (any .xlsx naming AUSNUT and "Food
/// details", "nutrient profiles" or "Food measures") and, when both are there, AFCD's two (naming AFCD and "Food
/// details" or "Nutrient profiles"). AFCD is optional; without it the build is AUSNUT's alone.
/// Nothing is written unless the files pass every check. The automatic updater downloads the same files and calls the
/// same importers, validator and writer.
/// </summary>
public static class ReferenceBuildCommand {
    public const string Name = "build-reference";

    /// <summary>Each file's option, its dataset's name and the words FSANZ's file name contains.</summary>
    private static readonly (string Option, string Dataset, string Words)[] AusnutFiles = [
        ("details", "ausnut", "food details"),
        ("nutrients", "ausnut", "nutrient profiles"),
        ("measures", "ausnut", "food measures"),
    ];

    private static readonly (string Option, string Dataset, string Words)[] AfcdFiles = [
        ("afcd-details", "afcd", "food details"),
        ("afcd-nutrients", "afcd", "nutrient profiles"),
    ];

    public static async Task<int> RunAsync(string[] args, string defaultOutput, TextWriter output) {
        Dictionary<string, string> options;
        try {
            options = Parse(args);
        } catch (ArgumentException e) {
            await output.WriteLineAsync(e.Message);
            await output.WriteLineAsync(Usage);
            return 2;
        }
        if (options.TryGetValue("folder", out string? folder)) {
            if (!Directory.Exists(folder)) {
                await output.WriteLineAsync($"Folder not found: {Path.GetFullPath(folder)}");
                return 2;
            }
            string[] candidates = Directory.GetFiles(folder, "*.xlsx");
            foreach ((string option, string dataset, string words) in AusnutFiles.Concat(AfcdFiles)) {
                if (options.ContainsKey(option)) continue;
                string[] matches = candidates.Where(x => Names(x, dataset, words)).ToArray();
                if (matches.Length > 1) {
                    await output.WriteLineAsync(
                        $"More than one .xlsx file naming {dataset.ToUpperInvariant()} and '{words}' in {Path.GetFullPath(folder)}; pass --{option} instead.");
                    return 2;
                }
                if (matches.Length == 1) {
                    options[option] = matches[0];
                } else if (dataset == "ausnut") {
                    await output.WriteLineAsync($"No .xlsx file naming AUSNUT and '{words}' in {Path.GetFullPath(folder)}.");
                    return 2;
                }
            }
        }
        if (!options.TryGetValue("details", out string? details) ||
            !options.TryGetValue("nutrients", out string? nutrients) ||
            !options.TryGetValue("measures", out string? measures)) {
            await output.WriteLineAsync(Usage);
            return 2;
        }
        options.TryGetValue("afcd-details", out string? afcdDetails);
        options.TryGetValue("afcd-nutrients", out string? afcdNutrients);
        if (afcdDetails is null != afcdNutrients is null) {
            await output.WriteLineAsync("AFCD needs both files: its Food Details and its Nutrient profiles.");
            return 2;
        }
        string target = options.TryGetValue("out", out string? o) ? o : defaultOutput;

        List<string> paths = [details, nutrients, measures];
        if (afcdDetails is not null && afcdNutrients is not null) paths.AddRange([afcdDetails, afcdNutrients]);
        foreach (string file in paths) {
            if (!File.Exists(file)) {
                await output.WriteLineAsync($"File not found: {Path.GetFullPath(file)}");
                return 2;
            }
        }

        ReferenceDataset ausnut;
        await using (FileStream d = File.OpenRead(details))
        await using (FileStream n = File.OpenRead(nutrients))
        await using (FileStream m = File.OpenRead(measures)) {
            ausnut = AusnutImporter.Import(d, n, m);
        }
        List<string> problems = ReferenceValidator.Validate(ausnut, ReferenceValidator.Options.Ausnut2023);
        List<string> warnings = [.. ausnut.Warnings];
        List<ReferenceBuildSource> sources = [
            new(ausnut, [await Describe(details), await Describe(nutrients), await Describe(measures)]),
        ];

        if (afcdDetails is not null && afcdNutrients is not null) {
            string release = AfcdImporter.ReleaseFromFileName(Path.GetFileName(afcdNutrients))
                             ?? AfcdImporter.ReleaseFromFileName(Path.GetFileName(afcdDetails))
                             ?? ReferenceSourceInfo.Afcd3.Release;
            ReferenceDataset afcd;
            await using (FileStream d = File.OpenRead(afcdDetails))
            await using (FileStream n = File.OpenRead(afcdNutrients)) {
                afcd = AfcdImporter.Import(d, n, ReferenceSourceInfo.Afcd(release), AfcdImporter.FoodGroups(ausnut));
            }
            problems.AddRange(ReferenceValidator.Validate(afcd, ReferenceValidator.Options.Afcd3).Select(x => $"AFCD: {x}"));
            warnings.AddRange(afcd.Warnings.Select(x => $"AFCD: {x}"));
            sources.Add(new ReferenceBuildSource(afcd, [await Describe(afcdDetails), await Describe(afcdNutrients)]));
        }

        foreach (string warning in warnings) await output.WriteLineAsync($"Warning: {warning}");
        if (problems.Count > 0) {
            await output.WriteLineAsync($"Not built: {problems.Count} problem(s).");
            foreach (string problem in problems) await output.WriteLineAsync($"  {problem}");
            return 1;
        }

        int listed = ReferenceDatabaseWriter.Write(sources, target, DateTimeOffset.UtcNow);
        string releases = string.Join(" + ", sources.Select(x => x.Dataset.Source.Release));
        await output.WriteLineAsync($"Built {Path.GetFullPath(target)}: {listed} foods ({releases}).");
        if (sources.Count > 1) {
            HashSet<string> primary = ausnut.Foods.Select(x => x.Key).ToHashSet(StringComparer.Ordinal);
            ReferenceDataset afcd = sources[1].Dataset;
            int shared = afcd.Foods.Count(x => primary.Contains(x.Key));
            await output.WriteLineAsync($"  AFCD: {afcd.Foods.Count - shared} foods of its own, and its values for {shared} AUSNUT foods.");
        }
        return 0;
    }

    /// <summary>Whether a file's name names the dataset and the file ("AFCD Release 3 - Food Details.xlsx").</summary>
    private static bool Names(string path, string dataset, string words) {
        string name = AusnutDownloadPage.Words(Path.GetFileName(path));
        return name.Split(' ').Contains(dataset) && name.Contains(words, StringComparison.Ordinal);
    }

    private const string Usage =
        $"Usage: {Name} --folder <folder with the AUSNUT (and optionally AFCD) files> [--out <reference.db>]\n" +
        $"   or: {Name} --details <Food details.xlsx> --nutrients <Food nutrient profiles.xlsx> --measures <Food measures.xlsx>\n" +
        "       [--afcd-details <AFCD Food Details.xlsx> --afcd-nutrients <AFCD Nutrient profiles.xlsx>] [--out <reference.db>]";

    private static Dictionary<string, string> Parse(string[] args) {
        Dictionary<string, string> options = new(StringComparer.OrdinalIgnoreCase);
        for (int i = 0; i < args.Length; i++) {
            string arg = args[i];
            if (!arg.StartsWith("--", StringComparison.Ordinal) || i + 1 >= args.Length)
                throw new ArgumentException($"Unexpected argument '{arg}'.");
            options[arg[2..]] = args[++i];
        }
        return options;
    }

    private static async Task<ReferenceSourceFile> Describe(string path) {
        await using FileStream stream = File.OpenRead(path);
        byte[] hash = await SHA256.HashDataAsync(stream);
        return new ReferenceSourceFile(Path.GetFileName(path), Convert.ToHexStringLower(hash), stream.Length);
    }
}

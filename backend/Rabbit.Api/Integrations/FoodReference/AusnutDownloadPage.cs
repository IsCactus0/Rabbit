using System.Net;
using System.Text.RegularExpressions;

namespace Rabbit.Api.Integrations.FoodReference;

/// <summary>
/// Finds the three AUSNUT files on FSANZ's data-files page. File URLs change whenever FSANZ re-uploads a file
/// (/sites/default/files/2026-03/AUSNUT-2023-Food-details-4.xlsx), so only the page's address is fixed. A link counts
/// only when both its text and its file name say what it is: the page has at least one link whose text doesn't
/// match its file ("Dietary supplement details" points at the Dietary Guidelines recipes file), so neither is trusted
/// alone. Each file must be found exactly once.
/// </summary>
public static partial class AusnutDownloadPage {
    public static readonly Uri DefaultUrl = new("https://www.foodstandards.gov.au/science-data/food-nutrient-databases/ausnut/data-files");

    /// <summary>A file the importer needs: its role, and the words its link text and its file name must contain.</summary>
    public sealed record FileRole(string Role, string TextWords, string FileWords);

    public static readonly IReadOnlyList<FileRole> Roles = [
        new("details", "food details", "food details"),
        new("nutrients", "food nutrient profiles", "food nutrient profiles"),
        new("measures", "food measures", "food measures"),
    ];

    /// <summary>A link on the page: its absolute URL, its text, and its file name (decoded, without the query).</summary>
    public sealed record Link(Uri Url, string Text, string FileName);

    /// <summary>What the page offers: a URL for each role and the release they belong to, or problems.</summary>
    public sealed record Result(IReadOnlyDictionary<string, Uri> Files, string? Release, IReadOnlyList<string> Problems);

    [GeneratedRegex(@"<a\b(?<attributes>[^>]*)>(?<text>.*?)</a\s*>", RegexOptions.IgnoreCase | RegexOptions.Singleline)]
    private static partial Regex Anchor();

    [GeneratedRegex(@"\bhref\s*=\s*(?:""(?<href>[^""]*)""|'(?<href>[^']*)')", RegexOptions.IgnoreCase)]
    private static partial Regex Href();

    [GeneratedRegex(@"<[^>]*>")]
    private static partial Regex Tag();

    /// <summary>"ausnut 2023 - food measures.xlsx" → 2023; also "ausnut 2011 13".</summary>
    [GeneratedRegex(@"\bausnut (?<year>\d{4}(?: \d{2})?)\b")]
    private static partial Regex ReleaseYear();

    /// <summary>Every link to an .xlsx file on the page.</summary>
    public static List<Link> Links(string html, Uri pageUrl) {
        List<Link> links = [];
        foreach (Match anchor in Anchor().Matches(html)) {
            Match href = Href().Match(anchor.Groups["attributes"].Value);
            if (!href.Success) continue;
            string value = WebUtility.HtmlDecode(href.Groups["href"].Value).Trim();
            if (!Uri.TryCreate(pageUrl, value, out Uri? url) || url.Scheme is not ("https" or "http")) continue;
            string fileName = Uri.UnescapeDataString(url.AbsolutePath.Split('/')[^1]);
            if (!fileName.EndsWith(".xlsx", StringComparison.OrdinalIgnoreCase)) continue;
            string text = Readable(Tag().Replace(anchor.Groups["text"].Value, " "));
            links.Add(new Link(url, text, fileName));
        }
        return links;
    }

    public static Result Parse(string html, Uri pageUrl) =>
        Parse(html, pageUrl, Roles, "AUSNUT", fileName => ReleaseYear().Match(Words(fileName)) is { Success: true } year
            ? "AUSNUT " + year.Groups["year"].Value.Replace(' ', '-')
            : null);

    /// <summary>
    /// Finds <paramref name="roles"/> on a FSANZ data-files page (AUSNUT's, or AFCD's with <see cref="AfcdDownloadPage"/>),
    /// and the one release their file names share (<paramref name="releaseOf"/> reads it from a decoded file name).
    /// </summary>
    internal static Result Parse(string html, Uri pageUrl, IReadOnlyList<FileRole> roles, string dataset, Func<string, string?> releaseOf) {
        List<Link> links = Links(html, pageUrl);
        Dictionary<string, Uri> files = new(StringComparer.Ordinal);
        List<string> problems = [];

        foreach (FileRole role in roles) {
            List<Uri> matches = links
                .Where(x => Words(x.Text).Contains(role.TextWords, StringComparison.Ordinal) &&
                            Words(x.FileName).Contains(role.FileWords, StringComparison.Ordinal))
                .Select(x => x.Url)
                .Distinct()
                .ToList();
            if (matches.Count == 1) {
                files[role.Role] = matches[0];
            } else {
                problems.Add(matches.Count == 0
                    ? $"The page has no link to the '{role.TextWords}' file."
                    : $"The page has {matches.Count} different links to the '{role.TextWords}' file.");
            }
        }

        // The release is in the file names ("AUSNUT 2023 - Food measures.xlsx", "AUSNUT-2023-Food-details-4.xlsx",
        // "AFCD Release 3 - Food Details.xlsx"). They must all agree, so a page part-way through an update isn't mixed
        // into one build.
        HashSet<string> releases = [];
        foreach (Uri url in files.Values) {
            releases.Add(releaseOf(Uri.UnescapeDataString(url.AbsolutePath.Split('/')[^1])) ?? "unknown");
        }
        string? release = null;
        if (files.Count == roles.Count) {
            if (releases.Count == 1 && !releases.Contains("unknown")) {
                release = releases.Single();
            } else {
                problems.Add($"The files don't name one {dataset} release ({string.Join(", ", releases.Order())}).");
            }
        }

        return new Result(files, release, problems);
    }

    /// <summary>Entities decoded and spacing collapsed: "Food nutrient profiles&amp;nbsp;(Excel)" → "Food nutrient profiles (Excel)".</summary>
    private static string Readable(string html) =>
        string.Join(' ', WebUtility.HtmlDecode(html).Replace('\u00a0', ' ').Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));

    /// <summary>
    /// Lower case, entities decoded, and every run of anything but letters and digits as one space, so
    /// "Food&amp;nbsp;nutrient profiles", "AUSNUT 2023 - Food" and "AUSNUT-2023-Food" compare as words.
    /// </summary>
    public static string Words(string text) {
        string decoded = WebUtility.HtmlDecode(text).ToLowerInvariant();
        System.Text.StringBuilder result = new(decoded.Length);
        bool space = true;
        foreach (char c in decoded) {
            if (char.IsLetterOrDigit(c)) {
                result.Append(c);
                space = false;
            } else if (!space) {
                result.Append(' ');
                space = true;
            }
        }
        return result.ToString().TrimEnd();
    }
}

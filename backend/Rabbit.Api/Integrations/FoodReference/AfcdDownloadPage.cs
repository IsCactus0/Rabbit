namespace Rabbit.Api.Integrations.FoodReference;

/// <summary>
/// Finds AFCD's two files on FSANZ's AFCD data-files page, by the same rules as <see cref="AusnutDownloadPage"/>: a link
/// counts only when its text and its file name both say what it is, and each file must be found exactly once. The
/// page also links Recipes, Nutrient details, Food group information and a Reference list, which aren't needed. The
/// release comes from the file names ("AFCD Release 3 - Food Details.xlsx" → "AFCD Release 3").
/// </summary>
public static class AfcdDownloadPage {
    public static readonly Uri DefaultUrl = new("https://www.foodstandards.gov.au/science-data/food-nutrient-databases/afcd/data-files");

    /// <summary>Roles are prefixed "afcd-" so they stay distinct from AUSNUT's in a build's file list.</summary>
    public static readonly IReadOnlyList<AusnutDownloadPage.FileRole> Roles = [
        new("afcd-details", "food details", "food details"),
        new("afcd-nutrients", "nutrient profiles", "nutrient profiles"),
    ];

    public static AusnutDownloadPage.Result Parse(string html, Uri pageUrl) =>
        AusnutDownloadPage.Parse(html, pageUrl, Roles, "AFCD", AfcdImporter.ReleaseFromFileName);
}

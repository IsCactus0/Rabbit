using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

public class AfcdDownloadPageTests {
    private static readonly string RealPage = File.ReadAllText(Path.Combine(Fixtures.Folder, "afcd-data-files.html"));

    [Fact]
    public void Finds_the_two_files_on_the_real_page() {
        AusnutDownloadPage.Result result = AfcdDownloadPage.Parse(RealPage, AfcdDownloadPage.DefaultUrl);

        Assert.Empty(result.Problems);
        Assert.Equal("AFCD Release 3", result.Release);
        Assert.Equal(2, result.Files.Count);
        Assert.Equal("https://www.foodstandards.gov.au/sites/default/files/2025-12/AFCD%20Release%203%20-%20Food%20Details.xlsx",
            result.Files["afcd-details"].AbsoluteUri);
        Assert.Equal("https://www.foodstandards.gov.au/sites/default/files/2025-12/AFCD%20Release%203%20-%20Nutrient%20profiles.xlsx",
            result.Files["afcd-nutrients"].AbsoluteUri);
    }

    [Fact]
    public void Nutrient_details_is_not_taken_for_the_nutrient_profiles() {
        // "Nutrient details" shares a word with each file; only text and file name together pick the right one.
        string page = RealPage.Replace("AFCD%20Release%203%20-%20Nutrient%20profiles.xlsx", "AFCD%20Release%203%20-%20Nutrient%20details-2.xlsx");
        AusnutDownloadPage.Result result = AfcdDownloadPage.Parse(page, AfcdDownloadPage.DefaultUrl);
        Assert.Contains("The page has no link to the 'nutrient profiles' file.", result.Problems);
        Assert.Null(result.Release);
    }

    [Fact]
    public void Files_from_different_releases_are_a_problem() {
        string page = RealPage.Replace("AFCD%20Release%203%20-%20Food%20Details.xlsx", "AFCD%20Release%204%20-%20Food%20Details.xlsx");
        AusnutDownloadPage.Result result = AfcdDownloadPage.Parse(page, AfcdDownloadPage.DefaultUrl);
        Assert.Null(result.Release);
        Assert.Contains(result.Problems, x => x.Contains("AFCD release") && x.Contains("AFCD Release 3") && x.Contains("AFCD Release 4"));
    }

    [Fact]
    public void The_AUSNUT_page_offers_no_AFCD_files() {
        string ausnut = File.ReadAllText(Path.Combine(Fixtures.Folder, "ausnut-data-files.html"));
        AusnutDownloadPage.Result result = AfcdDownloadPage.Parse(ausnut, AfcdDownloadPage.DefaultUrl);
        Assert.NotEmpty(result.Problems);
        Assert.Null(result.Release);
    }
}

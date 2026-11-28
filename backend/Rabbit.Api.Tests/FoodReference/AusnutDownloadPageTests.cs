using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

public class AusnutDownloadPageTests {
    private static readonly string RealPage = File.ReadAllText(Path.Combine(Fixtures.Folder, "ausnut-data-files.html"));

    [Fact]
    public void Finds_the_three_files_on_the_real_page() {
        AusnutDownloadPage.Result result = AusnutDownloadPage.Parse(RealPage, AusnutDownloadPage.DefaultUrl);

        Assert.Empty(result.Problems);
        Assert.Equal("AUSNUT 2023", result.Release);
        Assert.Equal("https://www.foodstandards.gov.au/sites/default/files/2026-03/AUSNUT-2023-Food-details-4.xlsx",
            result.Files["details"].ToString());
        Assert.Equal("https://www.foodstandards.gov.au/sites/default/files/2025-09/AUSNUT%202023%20-%20Food%20nutrient%20profiles.xlsx?v=20250903",
            result.Files["nutrients"].AbsoluteUri);
        Assert.Equal("https://www.foodstandards.gov.au/sites/default/files/2025-08/AUSNUT%202023%20-%20Food%20measures.xlsx?v=20250829",
            result.Files["measures"].AbsoluteUri);
    }

    [Fact]
    public void Lists_only_spreadsheet_links_with_decoded_text() {
        List<AusnutDownloadPage.Link> links = AusnutDownloadPage.Links(RealPage, AusnutDownloadPage.DefaultUrl);
        Assert.Equal(16, links.Count); // The page's 16 files; the ZIP and page links aren't spreadsheets.
        AusnutDownloadPage.Link nutrients = links.Single(x => x.FileName == "AUSNUT 2023 - Food nutrient profiles.xlsx");
        Assert.Equal("Food nutrient profiles (Excel, 1.4MB)", nutrients.Text);
    }

    [Fact]
    public void A_link_whose_text_and_file_disagree_is_not_used() {
        // "Dietary supplement details" points at the Dietary Guidelines recipes file on the real page; a "Food
        // details" link to the wrong file must not be accepted either.
        string page = """
            <a href="/files/AUSNUT%202023%20-%20Australian%20Dietary%20Guidelines%20recipes.xlsx">Food details (Excel)</a>
            <a href="/files/AUSNUT%202023%20-%20Food%20nutrient%20profiles.xlsx">Food nutrient profiles</a>
            <a href="/files/AUSNUT%202023%20-%20Food%20measures.xlsx">Food measures</a>
            """;
        AusnutDownloadPage.Result result = AusnutDownloadPage.Parse(page, AusnutDownloadPage.DefaultUrl);
        Assert.False(result.Files.ContainsKey("details"));
        Assert.Contains("The page has no link to the 'food details' file.", result.Problems);
        Assert.Null(result.Release);
    }

    [Fact]
    public void Two_different_links_for_one_file_is_a_problem() {
        string page = RealPage.Replace("</article>",
            """<a href="/sites/default/files/2026-04/AUSNUT-2023-Food-details-5.xlsx">Food details (Excel, 1.5MB)</a></article>""");
        AusnutDownloadPage.Result result = AusnutDownloadPage.Parse(page, AusnutDownloadPage.DefaultUrl);
        Assert.Contains("The page has 2 different links to the 'food details' file.", result.Problems);
    }

    [Fact]
    public void The_same_link_twice_is_fine() {
        string page = RealPage.Replace("</article>",
            """<a href="/sites/default/files/2026-03/AUSNUT-2023-Food-details-4.xlsx">Food details</a></article>""");
        Assert.Empty(AusnutDownloadPage.Parse(page, AusnutDownloadPage.DefaultUrl).Problems);
    }

    [Fact]
    public void Files_from_different_releases_are_a_problem() {
        string page = RealPage.Replace("AUSNUT%202023%20-%20Food%20measures.xlsx", "AUSNUT%202027%20-%20Food%20measures.xlsx");
        AusnutDownloadPage.Result result = AusnutDownloadPage.Parse(page, AusnutDownloadPage.DefaultUrl);
        Assert.Null(result.Release);
        Assert.Contains(result.Problems, x => x.Contains("AUSNUT 2023") && x.Contains("AUSNUT 2027"));
    }

    [Theory]
    [InlineData("Food&nbsp;nutrient profiles", "food nutrient profiles")]
    [InlineData("AUSNUT-2023-Food-details-4.xlsx", "ausnut 2023 food details 4 xlsx")]
    [InlineData("AUSNUT 2023 – Food measures", "ausnut 2023 food measures")]
    public void Words(string text, string expected) => Assert.Equal(expected, AusnutDownloadPage.Words(text));
}

using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

public class AfcdImporterTests {
    [Fact]
    public void The_fixture_imports_and_passes_the_checks() {
        ReferenceDataset dataset = Fixtures.ImportAfcd();

        Assert.Empty(dataset.Problems);
        Assert.Equal(Fixtures.AfcdFoodCount, dataset.Foods.Count);
        Assert.Equal("afcd", dataset.Source.Provider);
        Assert.Equal("AFCD Release 3", dataset.Source.Release);
        Assert.Empty(ReferenceValidator.Validate(dataset, Fixtures.AfcdOptions));
    }

    [Fact]
    public void Values_are_per_100_g_not_per_100_mL() {
        // The fixture's per-100 mL sheet comes first; red wine is 332 kJ per 100 g and 328 kJ per 100 mL.
        ReferenceFood wine = Fixtures.ImportAfcd().Foods.Single(x => x.Key == "F009572");
        Assert.Equal(332.0, wine.Nutrient("energy_kj"));
    }

    [Fact]
    public void Columns_map_to_the_same_codes_as_AUSNUT() {
        ReferenceDataset dataset = Fixtures.ImportAfcd();
        ReferenceFood milk = dataset.Foods.Single(x => x.Key == "F005634");

        Assert.Equal(AusnutMapping.Columns.Select(x => x.Code).Append(AusnutMapping.SugarAlcohols), milk.Nutrients.Select(x => x.Key));
        Assert.Equal(270.0, milk.Nutrient("energy_kj"));
        Assert.Equal(3.4, milk.Nutrient("fat"));
        Assert.Equal(5.4, milk.Nutrient("carbohydrate"));
        Assert.Equal(0.0, milk.Nutrient(AusnutMapping.SugarAlcohols));

        // 11.8 g with sugar alcohols, 9 g without.
        ReferenceFood pear = dataset.Foods.Single(x => x.Key == "F006612");
        Assert.Equal(11.8, pear.Nutrient("carbohydrate"));
        Assert.Equal(2.8, pear.Nutrient(AusnutMapping.SugarAlcohols)!.Value, 3);
    }

    [Fact]
    public void Every_published_value_is_kept_and_blanks_are_left_out() {
        ReferenceFood beef = Fixtures.ImportAfcd().Foods.Single(x => x.Key == "F000564");
        Assert.Contains(beef.Raw, x => x is { Name: "Fat, total", Unit: "g", Value: 3.9 });
        Assert.Contains(beef.Raw, x => x is { Name: "Total monounsaturated fatty acids, equated", Unit: "g", Value: 1.62 });
        Assert.Equal(86, beef.Raw.Count); // Far more than the 15 mapped values, though AFCD hasn't analysed everything.
        Assert.DoesNotContain(beef.Raw, x => x.Name == "Erythritol"); // Blank for beef.
    }

    [Fact]
    public void Liquids_get_mL_servings_from_their_specific_gravity() {
        ReferenceDataset dataset = Fixtures.ImportAfcd();

        ReferenceFood wine = dataset.Foods.Single(x => x.Key == "F009572");
        Assert.Equal(new[] { ("100 mL", 99.0), ("1 cup (250 mL)", 247.5) },
            wine.Measures.Where(x => x.Kind == "portion").Select(x => (x.Label, x.Grams)));
        Assert.Equal(0.99, wine.Measures.Single(x => x.Kind == "density").Grams);

        Assert.Empty(dataset.Foods.Single(x => x.Key == "F000564").Measures); // Solids: grams only.
    }

    [Fact]
    public void Food_groups_are_named_from_AUSNUT_classifications() {
        Dictionary<string, string> groups = new() { ["18101"] = "Beef, sheep and pork, unprocessed" };
        ReferenceDataset dataset = Fixtures.ImportAfcd(groups);

        ReferenceFood beef = dataset.Foods.Single(x => x.Key == "F000564");
        Assert.Equal("18101", beef.Classification);
        Assert.Equal("Beef, sheep and pork, unprocessed", beef.FoodGroup);
        Assert.Null(dataset.Foods.Single(x => x.Key == "F002021").FoodGroup); // 13307 isn't one of AUSNUT's.
        Assert.Contains(dataset.Warnings, x => x.Contains("classification AUSNUT doesn't name"));

        Assert.Null(Fixtures.ImportAfcd().Foods.Single(x => x.Key == "F000564").FoodGroup); // Without names, none.
    }

    [Fact]
    public void AUSNUT_names_its_classifications() {
        ReferenceDataset ausnut = Fixtures.Import();
        Dictionary<string, string> groups = AfcdImporter.FoodGroups(ausnut);

        ReferenceFood milk = ausnut.Foods.Single(x => x.Key == "F005634");
        Assert.Equal("19101", milk.Classification);
        Assert.Equal(milk.FoodGroup, groups["19101"]);
        Assert.Equal(milk.FoodGroup, Fixtures.ImportAfcd(groups).Foods.Single(x => x.Key == "F005634").FoodGroup);
    }

    [Fact]
    public void The_AUSNUT_files_are_not_mistaken_for_AFCD() {
        ReferenceDataset dataset;
        using (FileStream d = File.OpenRead(Fixtures.Details))
        using (FileStream n = File.OpenRead(Fixtures.Nutrients)) {
            dataset = AfcdImporter.Import(d, n, ReferenceSourceInfo.Afcd3);
        }
        Assert.Contains(dataset.Problems, x => x.Contains("'Energy with dietary fibre, equated (kJ)' is missing"));
        Assert.Empty(dataset.Foods);
    }

    [Theory]
    [InlineData("AFCD Release 3 - Food Details.xlsx", "AFCD Release 3")]
    [InlineData("AFCD-Release-4-Nutrient-profiles-2.xlsx", "AFCD Release 4")]
    [InlineData("AUSNUT 2023 - Food details.xlsx", null)]
    [InlineData("AFCD - Food Details.xlsx", null)]
    public void The_release_comes_from_the_file_name(string fileName, string? release) =>
        Assert.Equal(release, AfcdImporter.ReleaseFromFileName(fileName));
}

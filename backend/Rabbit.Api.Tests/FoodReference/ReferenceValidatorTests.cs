using Rabbit.Api.Integrations.FoodReference;

namespace Rabbit.Api.Tests.FoodReference;

public class ReferenceValidatorTests {
    [Fact]
    public void The_fixture_dataset_passes() =>
        Assert.Empty(ReferenceValidator.Validate(Fixtures.Import(), Fixtures.Options));

    [Fact]
    public void Too_few_foods_fails() {
        List<string> problems = ReferenceValidator.Validate(Fixtures.Import(), ReferenceValidator.Options.Ausnut2023);
        Assert.Contains(problems, x => x.Contains("at least 3000 were expected"));
    }

    [Fact]
    public void A_check_food_out_of_range_fails() {
        // As if the carbohydrate column had moved: white bread with 5 g/100 g.
        ReferenceDataset dataset = Fixtures.Import();
        ReferenceFood bread = dataset.Foods.Single(x => x.Key == "F001463");
        ReferenceFood moved = bread with {
            Nutrients = bread.Nutrients.Select(x => x.Key == "carbohydrate" ? new KeyValuePair<string, double>(x.Key, 5) : x).ToList(),
        };
        ReferenceDataset changed = dataset with { Foods = dataset.Foods.Select(x => x == bread ? moved : x).ToList() };

        List<string> problems = ReferenceValidator.Validate(changed, Fixtures.Options);
        Assert.Contains(problems, x => x.Contains("F001463") && x.Contains("carbohydrate 5"));
    }

    [Fact]
    public void A_missing_check_food_fails() {
        ReferenceDataset dataset = Fixtures.Import();
        ReferenceDataset without = dataset with { Foods = dataset.Foods.Where(x => x.Key != "F008402").ToList() };
        List<string> problems = ReferenceValidator.Validate(without, Fixtures.Options with { MinimumFoods = 1 });
        Assert.Contains(problems, x => x.Contains("F008402") && x.Contains("missing"));
    }

    [Fact]
    public void Importer_problems_are_included() {
        ReferenceDataset dataset = Fixtures.Import() with { Problems = ["Something was wrong."] };
        Assert.Contains("Something was wrong.", ReferenceValidator.Validate(dataset, Fixtures.Options));
    }
}

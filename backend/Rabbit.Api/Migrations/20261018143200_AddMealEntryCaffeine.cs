using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <summary>
    /// Meal entries get a CaffeineMilligrams column (from their totals' caffeine_mg), for looking at caffeine beside
    /// glucose. Meals already uploaded are filled in from the totals they were stored with; unknown stays null.
    /// </summary>
    public partial class AddMealEntryCaffeine : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<double>(
                name: "CaffeineMilligrams",
                table: "MealEntries",
                type: "REAL",
                nullable: true);

            migrationBuilder.Sql(
                "UPDATE MealEntries SET CaffeineMilligrams = json_extract(TotalsJson, '$.values.caffeine_mg') " +
                "WHERE json_valid(TotalsJson) AND json_type(TotalsJson, '$.values.caffeine_mg') IN ('integer', 'real');");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "CaffeineMilligrams",
                table: "MealEntries");
        }
    }
}

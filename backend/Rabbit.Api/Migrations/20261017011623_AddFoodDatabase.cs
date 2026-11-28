using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <inheritdoc />
    public partial class AddFoodDatabase : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "Meals");

            migrationBuilder.CreateTable(
                name: "Foods",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    FoodID = table.Column<string>(type: "TEXT", nullable: false),
                    Name = table.Column<string>(type: "TEXT", nullable: false),
                    Brand = table.Column<string>(type: "TEXT", nullable: true),
                    FactsJson = table.Column<string>(type: "TEXT", nullable: false),
                    ServingsJson = table.Column<string>(type: "TEXT", nullable: false),
                    SourceType = table.Column<string>(type: "TEXT", nullable: false),
                    SourceProvider = table.Column<string>(type: "TEXT", nullable: true),
                    SourceExternalID = table.Column<string>(type: "TEXT", nullable: true),
                    SourceNote = table.Column<string>(type: "TEXT", nullable: true),
                    Favourite = table.Column<bool>(type: "INTEGER", nullable: false),
                    CreatedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    UpdatedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    DeletedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Foods", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "MealEntries",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    MealEntryID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Category = table.Column<string>(type: "TEXT", nullable: false),
                    Name = table.Column<string>(type: "TEXT", nullable: true),
                    Notes = table.Column<string>(type: "TEXT", nullable: true),
                    Method = table.Column<string>(type: "TEXT", nullable: false),
                    ItemsJson = table.Column<string>(type: "TEXT", nullable: false),
                    TotalsJson = table.Column<string>(type: "TEXT", nullable: false),
                    CarbohydrateGrams = table.Column<double>(type: "REAL", nullable: true),
                    ProteinGrams = table.Column<double>(type: "REAL", nullable: true),
                    FatGrams = table.Column<double>(type: "REAL", nullable: true),
                    CarbohydrateBasis = table.Column<string>(type: "TEXT", nullable: false),
                    SavedMealID = table.Column<string>(type: "TEXT", nullable: true),
                    Servings = table.Column<double>(type: "REAL", nullable: true),
                    Revision = table.Column<int>(type: "INTEGER", nullable: false),
                    CreatedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    UpdatedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    DeletedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_MealEntries", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "SavedMeals",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    SavedMealID = table.Column<string>(type: "TEXT", nullable: false),
                    Name = table.Column<string>(type: "TEXT", nullable: false),
                    Notes = table.Column<string>(type: "TEXT", nullable: true),
                    Favourite = table.Column<bool>(type: "INTEGER", nullable: false),
                    YieldServings = table.Column<double>(type: "REAL", nullable: false),
                    ItemsJson = table.Column<string>(type: "TEXT", nullable: false),
                    LastUsedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    CreatedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    UpdatedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    DeletedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_SavedMeals", x => x.ID);
                });

            migrationBuilder.CreateIndex(
                name: "IX_Foods_FoodID",
                table: "Foods",
                column: "FoodID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_MealEntries_MealEntryID",
                table: "MealEntries",
                column: "MealEntryID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_MealEntries_TimestampUnixMs",
                table: "MealEntries",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_SavedMeals_SavedMealID",
                table: "SavedMeals",
                column: "SavedMealID",
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "Foods");

            migrationBuilder.DropTable(
                name: "MealEntries");

            migrationBuilder.DropTable(
                name: "SavedMeals");

            migrationBuilder.CreateTable(
                name: "Meals",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    CarbsGrams = table.Column<double>(type: "REAL", nullable: false),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Meals", x => x.ID);
                });

            migrationBuilder.CreateIndex(
                name: "IX_Meals_EventID",
                table: "Meals",
                column: "EventID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Meals_TimestampUnixMs",
                table: "Meals",
                column: "TimestampUnixMs");
        }
    }
}

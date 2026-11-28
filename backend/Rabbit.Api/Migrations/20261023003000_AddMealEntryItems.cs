using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <summary>
    /// MealEntryItems: one row per food eaten, indexed from each meal entry's ItemsJson so foods can be found and
    /// compared across meals. Derived: Services/Meals/MealItems rebuilds a meal's rows whenever it's saved, and the
    /// backfill below fills them for existing meals the same way (strings only when the JSON value is a string,
    /// numbers only when it's a number; deleted meals, quick entries and unreadable items have none).
    /// </summary>
    public partial class AddMealEntryItems : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "MealEntryItems",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    MealEntryID = table.Column<string>(type: "TEXT", nullable: false),
                    Position = table.Column<int>(type: "INTEGER", nullable: false),
                    ItemID = table.Column<string>(type: "TEXT", nullable: true),
                    FoodID = table.Column<string>(type: "TEXT", nullable: true),
                    Name = table.Column<string>(type: "TEXT", nullable: false),
                    Brand = table.Column<string>(type: "TEXT", nullable: true),
                    QuantityAmount = table.Column<double>(type: "REAL", nullable: true),
                    QuantityUnit = table.Column<string>(type: "TEXT", nullable: true),
                    ServingLabel = table.Column<string>(type: "TEXT", nullable: true),
                    CarbohydrateGrams = table.Column<double>(type: "REAL", nullable: true),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    SavedMealID = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_MealEntryItems", x => x.ID);
                });

            migrationBuilder.CreateIndex(
                name: "IX_MealEntryItems_FoodID",
                table: "MealEntryItems",
                column: "FoodID");

            migrationBuilder.CreateIndex(
                name: "IX_MealEntryItems_MealEntryID",
                table: "MealEntryItems",
                column: "MealEntryID");

            migrationBuilder.CreateIndex(
                name: "IX_MealEntryItems_TimestampUnixMs",
                table: "MealEntryItems",
                column: "TimestampUnixMs");

            migrationBuilder.Sql(
                "INSERT INTO MealEntryItems (MealEntryID, Position, ItemID, FoodID, Name, Brand, QuantityAmount, " +
                "QuantityUnit, ServingLabel, CarbohydrateGrams, TimestampUnixMs, SavedMealID) " +
                "SELECT m.MealEntryID, CAST(j.key AS INTEGER), " +
                "CASE WHEN json_type(j.value, '$.id') = 'text' THEN json_extract(j.value, '$.id') END, " +
                "CASE WHEN json_type(j.value, '$.foodId') = 'text' THEN json_extract(j.value, '$.foodId') END, " +
                "COALESCE(CASE WHEN json_type(j.value, '$.name') = 'text' THEN json_extract(j.value, '$.name') END, ''), " +
                "CASE WHEN json_type(j.value, '$.brand') = 'text' THEN json_extract(j.value, '$.brand') END, " +
                "CASE WHEN json_type(j.value, '$.quantity.amount') IN ('integer', 'real') THEN json_extract(j.value, '$.quantity.amount') END, " +
                "CASE WHEN json_type(j.value, '$.quantity.unit') = 'text' THEN json_extract(j.value, '$.quantity.unit') END, " +
                "CASE WHEN json_type(j.value, '$.quantity.serving.label') = 'text' THEN json_extract(j.value, '$.quantity.serving.label') END, " +
                "CASE WHEN json_type(j.value, '$.nutrients.carbohydrate') IN ('integer', 'real') THEN json_extract(j.value, '$.nutrients.carbohydrate') END, " +
                "m.TimestampUnixMs, m.SavedMealID " +
                // JSON functions raise errors on malformed text, so they only ever see valid JSON (CASE runs in order), and
                // elements are told apart by json_each's type column (a string element's value is unquoted text).
                "FROM MealEntries AS m, json_each(CASE WHEN json_valid(m.ItemsJson) THEN m.ItemsJson ELSE '[]' END) AS j " +
                "WHERE m.DeletedAtUnixMs IS NULL " +
                "AND (CASE WHEN json_valid(m.ItemsJson) THEN json_type(m.ItemsJson) END) = 'array' " +
                "AND j.type = 'object';");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "MealEntryItems");
        }
    }
}

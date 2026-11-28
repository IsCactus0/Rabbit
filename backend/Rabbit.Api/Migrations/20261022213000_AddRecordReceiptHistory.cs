using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <summary>
    /// Meal entries and logged events record when the server received them (ReceivedAtUnixMs, first arrival, never
    /// changed; VersionReceivedAtUnixMs, the current version), and RecordRevisions keeps every version an upload
    /// replaced, so what Rabbit knew at any moment can be rebuilt (Services/History/RecordHistory).
    ///
    /// When existing rows arrived wasn't recorded. Meal entries get estimates from the phone's clock, marked as
    /// such: received when logged (createdAt, which for a backdated meal is later than it was eaten), with the
    /// current version from updatedAt. A deleted meal also gets its version from before the deletion back as a
    /// revision (logged at createdAt, replaced at updatedAt), assuming it wasn't edited in between: true of every
    /// meal when this was written except possibly one. Events have no logging time, so theirs stay null.
    /// </summary>
    public partial class AddRecordReceiptHistory : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<long>(
                name: "ReceivedAtUnixMs",
                table: "MealEntries",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "VersionReceivedAtUnixMs",
                table: "MealEntries",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "ReceivedAtUnixMs",
                table: "InsulinDoses",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "VersionReceivedAtUnixMs",
                table: "InsulinDoses",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "ReceivedAtUnixMs",
                table: "Ketones",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "VersionReceivedAtUnixMs",
                table: "Ketones",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "ReceivedAtUnixMs",
                table: "Moods",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "VersionReceivedAtUnixMs",
                table: "Moods",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "ReceivedAtUnixMs",
                table: "Illnesses",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "VersionReceivedAtUnixMs",
                table: "Illnesses",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "ReceivedAtUnixMs",
                table: "Notes",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "VersionReceivedAtUnixMs",
                table: "Notes",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.AddColumn<bool>(
                name: "ReceivedAtEstimated",
                table: "MealEntries",
                type: "INTEGER",
                nullable: false,
                defaultValue: false);

            migrationBuilder.AddColumn<bool>(
                name: "VersionReceivedAtEstimated",
                table: "MealEntries",
                type: "INTEGER",
                nullable: false,
                defaultValue: false);

            migrationBuilder.CreateTable(
                name: "RecordRevisions",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Kind = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    DocumentJson = table.Column<string>(type: "TEXT", nullable: false),
                    ReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    SupersededAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    ReceivedAtEstimated = table.Column<bool>(type: "INTEGER", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_RecordRevisions", x => x.ID);
                });

            migrationBuilder.CreateIndex(
                name: "IX_RecordRevisions_Kind_RecordID",
                table: "RecordRevisions",
                columns: new[] { "Kind", "RecordID" });

            migrationBuilder.CreateIndex(
                name: "IX_RecordRevisions_Kind_SupersededAtUnixMs",
                table: "RecordRevisions",
                columns: new[] { "Kind", "SupersededAtUnixMs" });

            // Each deleted meal's version from before its deletion, in the shape RecordVersions.Document writes.
            migrationBuilder.Sql(
                "INSERT INTO RecordRevisions (Kind, RecordID, DocumentJson, ReceivedAtUnixMs, SupersededAtUnixMs, ReceivedAtEstimated) " +
                "SELECT 'MEAL', MealEntryID, json_object(" +
                "'MealEntryID', MealEntryID, 'TimestampUnixMs', TimestampUnixMs, 'Category', Category, 'Name', Name, " +
                "'Notes', Notes, 'Method', Method, 'ItemsJson', ItemsJson, 'TotalsJson', TotalsJson, " +
                "'CarbohydrateGrams', CarbohydrateGrams, 'ProteinGrams', ProteinGrams, 'FatGrams', FatGrams, " +
                "'CaffeineMilligrams', CaffeineMilligrams, 'CarbohydrateBasis', CarbohydrateBasis, " +
                "'SavedMealID', SavedMealID, 'Servings', Servings, 'Revision', 1, " +
                "'CreatedAtUnixMs', CreatedAtUnixMs, 'UpdatedAtUnixMs', CreatedAtUnixMs, 'DeletedAtUnixMs', NULL), " +
                "CreatedAtUnixMs, UpdatedAtUnixMs, 1 " +
                "FROM MealEntries WHERE DeletedAtUnixMs IS NOT NULL AND UpdatedAtUnixMs > CreatedAtUnixMs;");

            migrationBuilder.Sql(
                "UPDATE MealEntries SET ReceivedAtUnixMs = CreatedAtUnixMs, " +
                "VersionReceivedAtUnixMs = MAX(CreatedAtUnixMs, UpdatedAtUnixMs), " +
                "ReceivedAtEstimated = 1, VersionReceivedAtEstimated = 1;");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "RecordRevisions");

            migrationBuilder.DropColumn(
                name: "ReceivedAtEstimated",
                table: "MealEntries");

            migrationBuilder.DropColumn(
                name: "VersionReceivedAtEstimated",
                table: "MealEntries");

            migrationBuilder.DropColumn(
                name: "ReceivedAtUnixMs",
                table: "MealEntries");

            migrationBuilder.DropColumn(
                name: "VersionReceivedAtUnixMs",
                table: "MealEntries");

            migrationBuilder.DropColumn(
                name: "ReceivedAtUnixMs",
                table: "InsulinDoses");

            migrationBuilder.DropColumn(
                name: "VersionReceivedAtUnixMs",
                table: "InsulinDoses");

            migrationBuilder.DropColumn(
                name: "ReceivedAtUnixMs",
                table: "Ketones");

            migrationBuilder.DropColumn(
                name: "VersionReceivedAtUnixMs",
                table: "Ketones");

            migrationBuilder.DropColumn(
                name: "ReceivedAtUnixMs",
                table: "Moods");

            migrationBuilder.DropColumn(
                name: "VersionReceivedAtUnixMs",
                table: "Moods");

            migrationBuilder.DropColumn(
                name: "ReceivedAtUnixMs",
                table: "Illnesses");

            migrationBuilder.DropColumn(
                name: "VersionReceivedAtUnixMs",
                table: "Illnesses");

            migrationBuilder.DropColumn(
                name: "ReceivedAtUnixMs",
                table: "Notes");

            migrationBuilder.DropColumn(
                name: "VersionReceivedAtUnixMs",
                table: "Notes");
        }
    }
}

using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <inheritdoc />
    public partial class AddPumpRecords : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "PumpBasals",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    OriginalTimestampLocal = table.Column<string>(type: "TEXT", nullable: true),
                    OriginalUtcOffset = table.Column<string>(type: "TEXT", nullable: true),
                    SourceSyncedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    ReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    VersionReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    DeletedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    DocumentJson = table.Column<string>(type: "TEXT", nullable: false),
                    Kind = table.Column<string>(type: "TEXT", nullable: false),
                    UnitsPerHour = table.Column<double>(type: "REAL", nullable: true),
                    DurationSeconds = table.Column<long>(type: "INTEGER", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_PumpBasals", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "PumpBoluses",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    OriginalTimestampLocal = table.Column<string>(type: "TEXT", nullable: true),
                    OriginalUtcOffset = table.Column<string>(type: "TEXT", nullable: true),
                    SourceSyncedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    ReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    VersionReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    DeletedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    DocumentJson = table.Column<string>(type: "TEXT", nullable: false),
                    Units = table.Column<double>(type: "REAL", nullable: false),
                    ProgrammedUnits = table.Column<double>(type: "REAL", nullable: true),
                    CarbohydrateGrams = table.Column<double>(type: "REAL", nullable: true),
                    InsulinOnBoardUnits = table.Column<double>(type: "REAL", nullable: true),
                    Type = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_PumpBoluses", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "PumpCollectionStatuses",
                columns: table => new
                {
                    ID = table.Column<int>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    LastAttemptAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    LastSuccessAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    LastFailureAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    ConsecutiveFailures = table.Column<int>(type: "INTEGER", nullable: false),
                    LastHttpStatusCode = table.Column<int>(type: "INTEGER", nullable: true),
                    LastErrorType = table.Column<string>(type: "TEXT", nullable: true),
                    LastInserted = table.Column<int>(type: "INTEGER", nullable: true),
                    LastUpdated = table.Column<int>(type: "INTEGER", nullable: true),
                    LastUnavailable = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_PumpCollectionStatuses", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "PumpDailyTotals",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    LocalDate = table.Column<string>(type: "TEXT", nullable: false),
                    TotalUnits = table.Column<double>(type: "REAL", nullable: true),
                    BasalUnits = table.Column<double>(type: "REAL", nullable: true),
                    BolusUnits = table.Column<double>(type: "REAL", nullable: true),
                    DocumentJson = table.Column<string>(type: "TEXT", nullable: false),
                    ReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    UpdatedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_PumpDailyTotals", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "PumpEvents",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    OriginalTimestampLocal = table.Column<string>(type: "TEXT", nullable: true),
                    OriginalUtcOffset = table.Column<string>(type: "TEXT", nullable: true),
                    SourceSyncedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    ReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    VersionReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    DeletedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    DocumentJson = table.Column<string>(type: "TEXT", nullable: false),
                    Kind = table.Column<string>(type: "TEXT", nullable: false),
                    Type = table.Column<string>(type: "TEXT", nullable: false),
                    Severity = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_PumpEvents", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "PumpFeedCursors",
                columns: table => new
                {
                    Feed = table.Column<string>(type: "TEXT", nullable: false),
                    LastUpdatedAt = table.Column<string>(type: "TEXT", nullable: false),
                    LastGuid = table.Column<string>(type: "TEXT", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_PumpFeedCursors", x => x.Feed);
                });

            migrationBuilder.CreateTable(
                name: "PumpIntervals",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    Kind = table.Column<string>(type: "TEXT", nullable: false),
                    StartUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    EndUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    ReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_PumpIntervals", x => x.ID);
                });

            migrationBuilder.CreateIndex(
                name: "IX_PumpBasals_Source_RecordID",
                table: "PumpBasals",
                columns: new[] { "Source", "RecordID" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_PumpBasals_TimestampUnixMs",
                table: "PumpBasals",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_PumpBoluses_Source_RecordID",
                table: "PumpBoluses",
                columns: new[] { "Source", "RecordID" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_PumpBoluses_TimestampUnixMs",
                table: "PumpBoluses",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_PumpDailyTotals_Source_LocalDate",
                table: "PumpDailyTotals",
                columns: new[] { "Source", "LocalDate" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_PumpEvents_Source_RecordID",
                table: "PumpEvents",
                columns: new[] { "Source", "RecordID" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_PumpEvents_TimestampUnixMs",
                table: "PumpEvents",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_PumpIntervals_Source_Kind_StartUnixMs",
                table: "PumpIntervals",
                columns: new[] { "Source", "Kind", "StartUnixMs" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_PumpIntervals_StartUnixMs",
                table: "PumpIntervals",
                column: "StartUnixMs");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "PumpBasals");

            migrationBuilder.DropTable(
                name: "PumpBoluses");

            migrationBuilder.DropTable(
                name: "PumpCollectionStatuses");

            migrationBuilder.DropTable(
                name: "PumpDailyTotals");

            migrationBuilder.DropTable(
                name: "PumpEvents");

            migrationBuilder.DropTable(
                name: "PumpFeedCursors");

            migrationBuilder.DropTable(
                name: "PumpIntervals");
        }
    }
}

using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <inheritdoc />
    public partial class AddGlucoseCollectionStatus : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "GlucoseCollectionStatuses",
                columns: table => new
                {
                    ID = table.Column<int>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    LastAttemptAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    LastSuccessAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    LastFailureAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    LatestMeasurementAtUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    LastAttemptSucceeded = table.Column<bool>(type: "INTEGER", nullable: true),
                    LastTrigger = table.Column<string>(type: "TEXT", nullable: true),
                    LastDurationMs = table.Column<long>(type: "INTEGER", nullable: true),
                    ConsecutiveFailures = table.Column<int>(type: "INTEGER", nullable: false),
                    LastHttpStatusCode = table.Column<int>(type: "INTEGER", nullable: true),
                    LastErrorType = table.Column<string>(type: "TEXT", nullable: true),
                    LastFetched = table.Column<int>(type: "INTEGER", nullable: true),
                    LastInserted = table.Column<int>(type: "INTEGER", nullable: true),
                    LastUpdated = table.Column<int>(type: "INTEGER", nullable: true),
                    LastUnchanged = table.Column<int>(type: "INTEGER", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_GlucoseCollectionStatuses", x => x.ID);
                });
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "GlucoseCollectionStatuses");
        }
    }
}

using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <summary>
    /// LibreLinkUp readings record which stream they came from (realtime: the connection's current reading;
    /// historic: the graph's 15-minute points), and a value the source later changes keeps its earlier versions in
    /// GlucoseMeasurementRevisions instead of being overwritten along with its arrival time.
    ///
    /// Existing LibreLinkUp rows are labelled by how late they arrived: the current reading is fetched within a
    /// few minutes of its timestamp and graph points about 17-22 minutes after theirs (up to 12 hours after for the
    /// backlog on the collector's first run), so 10 minutes separates them. The rare exceptions (a current reading
    /// that only arrived late, because the phone or collector was offline, or a row whose arrival time an update
    /// overwrote) are labelled historic.
    /// </summary>
    public partial class LabelGlucoseStreams : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "Stream",
                table: "GlucoseMeasurements",
                type: "TEXT",
                nullable: true);

            migrationBuilder.AddColumn<long>(
                name: "ValueUpdatedAtUnixMs",
                table: "GlucoseMeasurements",
                type: "INTEGER",
                nullable: true);

            migrationBuilder.CreateTable(
                name: "GlucoseMeasurementRevisions",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    GlucoseMeasurementID = table.Column<long>(type: "INTEGER", nullable: false),
                    GlucoseMgDl = table.Column<double>(type: "REAL", nullable: false),
                    ReceivedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    SupersededAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_GlucoseMeasurementRevisions", x => x.ID);
                    table.ForeignKey(
                        name: "FK_GlucoseMeasurementRevisions_GlucoseMeasurements_GlucoseMeasurementID",
                        column: x => x.GlucoseMeasurementID,
                        principalTable: "GlucoseMeasurements",
                        principalColumn: "ID",
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.CreateIndex(
                name: "IX_GlucoseMeasurementRevisions_GlucoseMeasurementID",
                table: "GlucoseMeasurementRevisions",
                column: "GlucoseMeasurementID");

            migrationBuilder.Sql(
                "UPDATE GlucoseMeasurements SET Stream = CASE " +
                "WHEN ReceivedAtUnixMs - TimestampUnixMs >= 600000 THEN 'historic' ELSE 'realtime' END " +
                "WHERE Source = 'LibreLinkUp';");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "GlucoseMeasurementRevisions");

            migrationBuilder.DropColumn(
                name: "Stream",
                table: "GlucoseMeasurements");

            migrationBuilder.DropColumn(
                name: "ValueUpdatedAtUnixMs",
                table: "GlucoseMeasurements");
        }
    }
}

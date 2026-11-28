using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <inheritdoc />
    public partial class AddShadowForecastTables : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "ShadowForecasts",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    ModelID = table.Column<string>(type: "TEXT", nullable: false),
                    ModelVersion = table.Column<string>(type: "TEXT", nullable: false),
                    FeatureVersion = table.Column<string>(type: "TEXT", nullable: false),
                    OriginTimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    GeneratedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    TargetTimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    InputMaxTimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    HorizonMinutes = table.Column<int>(type: "INTEGER", nullable: false),
                    PredictedGlucoseMmolL = table.Column<double>(type: "REAL", nullable: false),
                    OriginSource = table.Column<string>(type: "TEXT", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_ShadowForecasts", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "ShadowForecastEvaluations",
                columns: table => new
                {
                    ForecastID = table.Column<long>(type: "INTEGER", nullable: false),
                    Status = table.Column<string>(type: "TEXT", nullable: false),
                    EvaluatedAtUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    ActualTimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: true),
                    ActualGlucoseMmolL = table.Column<double>(type: "REAL", nullable: true),
                    ErrorMmolL = table.Column<double>(type: "REAL", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_ShadowForecastEvaluations", x => x.ForecastID);
                    table.ForeignKey(
                        name: "FK_ShadowForecastEvaluations_ShadowForecasts_ForecastID",
                        column: x => x.ForecastID,
                        principalTable: "ShadowForecasts",
                        principalColumn: "ID",
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.CreateIndex(
                name: "IX_ShadowForecasts_ModelID_ModelVersion_OriginTimestampUnixMs_HorizonMinutes",
                table: "ShadowForecasts",
                columns: new[] { "ModelID", "ModelVersion", "OriginTimestampUnixMs", "HorizonMinutes" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_ShadowForecasts_TargetTimestampUnixMs",
                table: "ShadowForecasts",
                column: "TargetTimestampUnixMs");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "ShadowForecastEvaluations");

            migrationBuilder.DropTable(
                name: "ShadowForecasts");
        }
    }
}

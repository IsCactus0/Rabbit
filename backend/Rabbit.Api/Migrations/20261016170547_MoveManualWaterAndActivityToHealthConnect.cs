using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <inheritdoc />
    public partial class MoveManualWaterAndActivityToHealthConnect : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "Activities");

            migrationBuilder.DropTable(
                name: "WaterIntakes");

            migrationBuilder.AddColumn<int>(
                name: "RecordingMethod",
                table: "Hydration",
                type: "INTEGER",
                nullable: false,
                defaultValue: 0);

            migrationBuilder.AddColumn<int>(
                name: "RecordingMethod",
                table: "ExerciseSessions",
                type: "INTEGER",
                nullable: false,
                defaultValue: 0);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "RecordingMethod",
                table: "Hydration");

            migrationBuilder.DropColumn(
                name: "RecordingMethod",
                table: "ExerciseSessions");

            migrationBuilder.CreateTable(
                name: "Activities",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    DurationMinutes = table.Column<double>(type: "REAL", nullable: false),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Activities", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "WaterIntakes",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    VolumeMilliliters = table.Column<double>(type: "REAL", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_WaterIntakes", x => x.ID);
                });

            migrationBuilder.CreateIndex(
                name: "IX_Activities_EventID",
                table: "Activities",
                column: "EventID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Activities_TimestampUnixMs",
                table: "Activities",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_WaterIntakes_EventID",
                table: "WaterIntakes",
                column: "EventID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_WaterIntakes_TimestampUnixMs",
                table: "WaterIntakes",
                column: "TimestampUnixMs");
        }
    }
}

using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <inheritdoc />
    public partial class AddLibreViewGlucoseProvenance : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "Device",
                table: "GlucoseMeasurements",
                type: "TEXT",
                nullable: true);

            migrationBuilder.AddColumn<double>(
                name: "OriginalGlucoseMmolL",
                table: "GlucoseMeasurements",
                type: "REAL",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "OriginalTimestampLocal",
                table: "GlucoseMeasurements",
                type: "TEXT",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "OriginalUtcOffset",
                table: "GlucoseMeasurements",
                type: "TEXT",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "SerialNumber",
                table: "GlucoseMeasurements",
                type: "TEXT",
                nullable: true);

            migrationBuilder.AddColumn<int>(
                name: "SourceRow",
                table: "GlucoseMeasurements",
                type: "INTEGER",
                nullable: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "Device",
                table: "GlucoseMeasurements");

            migrationBuilder.DropColumn(
                name: "OriginalGlucoseMmolL",
                table: "GlucoseMeasurements");

            migrationBuilder.DropColumn(
                name: "OriginalTimestampLocal",
                table: "GlucoseMeasurements");

            migrationBuilder.DropColumn(
                name: "OriginalUtcOffset",
                table: "GlucoseMeasurements");

            migrationBuilder.DropColumn(
                name: "SerialNumber",
                table: "GlucoseMeasurements");

            migrationBuilder.DropColumn(
                name: "SourceRow",
                table: "GlucoseMeasurements");
        }
    }
}

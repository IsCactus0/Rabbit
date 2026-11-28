using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Rabbit.Api.Migrations
{
    /// <inheritdoc />
    public partial class InitialCreate : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "Activities",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    DurationMinutes = table.Column<double>(type: "REAL", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Activities", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "Calories",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    StartUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    EndUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Kilocalories = table.Column<double>(type: "REAL", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Calories", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "Distances",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    StartUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    EndUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Meters = table.Column<double>(type: "REAL", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Distances", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "ExerciseSessions",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    StartUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    EndUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    ExerciseType = table.Column<int>(type: "INTEGER", nullable: false),
                    Title = table.Column<string>(type: "TEXT", nullable: true),
                    Notes = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_ExerciseSessions", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "HeartRates",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    SampleIndex = table.Column<int>(type: "INTEGER", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    BeatsPerMinute = table.Column<long>(type: "INTEGER", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_HeartRates", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "Hydration",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    StartUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    EndUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    VolumeMilliliters = table.Column<double>(type: "REAL", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Hydration", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "Illnesses",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Phase = table.Column<string>(type: "TEXT", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Illnesses", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "InsulinDoses",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Units = table.Column<double>(type: "REAL", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_InsulinDoses", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "Ketones",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    MillimolesPerLiter = table.Column<double>(type: "REAL", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Ketones", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "Meals",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    CarbsGrams = table.Column<double>(type: "REAL", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Meals", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "Moods",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Mood = table.Column<string>(type: "TEXT", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Moods", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "Notes",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Text = table.Column<string>(type: "TEXT", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Notes", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "SleepSessions",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    StartUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    EndUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Title = table.Column<string>(type: "TEXT", nullable: true),
                    Notes = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_SleepSessions", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "Steps",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    Source = table.Column<string>(type: "TEXT", nullable: false),
                    RecordID = table.Column<string>(type: "TEXT", nullable: false),
                    StartUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    EndUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Count = table.Column<long>(type: "INTEGER", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_Steps", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "WaterIntakes",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    EventID = table.Column<string>(type: "TEXT", nullable: false),
                    TimestampUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    VolumeMilliliters = table.Column<double>(type: "REAL", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_WaterIntakes", x => x.ID);
                });

            migrationBuilder.CreateTable(
                name: "SleepStages",
                columns: table => new
                {
                    ID = table.Column<long>(type: "INTEGER", nullable: false)
                        .Annotation("Sqlite:Autoincrement", true),
                    SleepSessionID = table.Column<long>(type: "INTEGER", nullable: false),
                    Ordinal = table.Column<int>(type: "INTEGER", nullable: false),
                    StartUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    EndUnixMs = table.Column<long>(type: "INTEGER", nullable: false),
                    Stage = table.Column<int>(type: "INTEGER", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_SleepStages", x => x.ID);
                    table.ForeignKey(
                        name: "FK_SleepStages_SleepSessions_SleepSessionID",
                        column: x => x.SleepSessionID,
                        principalTable: "SleepSessions",
                        principalColumn: "ID",
                        onDelete: ReferentialAction.Cascade);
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
                name: "IX_Calories_Source_RecordID",
                table: "Calories",
                columns: new[] { "Source", "RecordID" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Calories_StartUnixMs",
                table: "Calories",
                column: "StartUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_Distances_Source_RecordID",
                table: "Distances",
                columns: new[] { "Source", "RecordID" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Distances_StartUnixMs",
                table: "Distances",
                column: "StartUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_ExerciseSessions_Source_RecordID",
                table: "ExerciseSessions",
                columns: new[] { "Source", "RecordID" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_ExerciseSessions_StartUnixMs",
                table: "ExerciseSessions",
                column: "StartUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_HeartRates_Source_RecordID_SampleIndex",
                table: "HeartRates",
                columns: new[] { "Source", "RecordID", "SampleIndex" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_HeartRates_TimestampUnixMs",
                table: "HeartRates",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_Hydration_Source_RecordID",
                table: "Hydration",
                columns: new[] { "Source", "RecordID" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Hydration_StartUnixMs",
                table: "Hydration",
                column: "StartUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_Illnesses_EventID",
                table: "Illnesses",
                column: "EventID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Illnesses_TimestampUnixMs",
                table: "Illnesses",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_InsulinDoses_EventID",
                table: "InsulinDoses",
                column: "EventID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_InsulinDoses_TimestampUnixMs",
                table: "InsulinDoses",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_Ketones_EventID",
                table: "Ketones",
                column: "EventID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Ketones_TimestampUnixMs",
                table: "Ketones",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_Meals_EventID",
                table: "Meals",
                column: "EventID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Meals_TimestampUnixMs",
                table: "Meals",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_Moods_EventID",
                table: "Moods",
                column: "EventID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Moods_TimestampUnixMs",
                table: "Moods",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_Notes_EventID",
                table: "Notes",
                column: "EventID",
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Notes_TimestampUnixMs",
                table: "Notes",
                column: "TimestampUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_SleepSessions_Source_RecordID",
                table: "SleepSessions",
                columns: new[] { "Source", "RecordID" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_SleepSessions_StartUnixMs",
                table: "SleepSessions",
                column: "StartUnixMs");

            migrationBuilder.CreateIndex(
                name: "IX_SleepStages_SleepSessionID_Ordinal",
                table: "SleepStages",
                columns: new[] { "SleepSessionID", "Ordinal" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Steps_Source_RecordID",
                table: "Steps",
                columns: new[] { "Source", "RecordID" },
                unique: true);

            migrationBuilder.CreateIndex(
                name: "IX_Steps_StartUnixMs",
                table: "Steps",
                column: "StartUnixMs");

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

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "Activities");

            migrationBuilder.DropTable(
                name: "Calories");

            migrationBuilder.DropTable(
                name: "Distances");

            migrationBuilder.DropTable(
                name: "ExerciseSessions");

            migrationBuilder.DropTable(
                name: "HeartRates");

            migrationBuilder.DropTable(
                name: "Hydration");

            migrationBuilder.DropTable(
                name: "Illnesses");

            migrationBuilder.DropTable(
                name: "InsulinDoses");

            migrationBuilder.DropTable(
                name: "Ketones");

            migrationBuilder.DropTable(
                name: "Meals");

            migrationBuilder.DropTable(
                name: "Moods");

            migrationBuilder.DropTable(
                name: "Notes");

            migrationBuilder.DropTable(
                name: "SleepStages");

            migrationBuilder.DropTable(
                name: "Steps");

            migrationBuilder.DropTable(
                name: "WaterIntakes");

            migrationBuilder.DropTable(
                name: "SleepSessions");
        }
    }
}

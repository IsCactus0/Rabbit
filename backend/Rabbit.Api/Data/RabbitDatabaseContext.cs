using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Models;
using Rabbit.Api.Services.Forecasting;

namespace Rabbit.Api.Data;

public class RabbitDatabaseContext(
    DbContextOptions<RabbitDatabaseContext> options) :
    DbContext(options) {

    public DbSet<HeartRateMeasurement> HeartRates => Set<HeartRateMeasurement>();
    public DbSet<StepMeasurement> Steps => Set<StepMeasurement>();
    public DbSet<SleepSession> SleepSessions => Set<SleepSession>();
    public DbSet<SleepStage> SleepStages => Set<SleepStage>();
    public DbSet<ExerciseSession> ExerciseSessions => Set<ExerciseSession>();
    public DbSet<HydrationMeasurement> Hydration => Set<HydrationMeasurement>();
    public DbSet<DistanceMeasurement> Distances => Set<DistanceMeasurement>();
    public DbSet<CaloriesMeasurement> Calories => Set<CaloriesMeasurement>();
    public DbSet<GlucoseMeasurement> GlucoseMeasurements => Set<GlucoseMeasurement>();
    public DbSet<GlucoseMeasurementRevision> GlucoseMeasurementRevisions => Set<GlucoseMeasurementRevision>();
    public DbSet<GlucoseCollectionStatus> GlucoseCollectionStatuses => Set<GlucoseCollectionStatus>();

    // Log Event entries, one table per kind.
    // The food database: definitions and meal snapshots (Models/FoodRecords.cs).
    public DbSet<Food> Foods => Set<Food>();
    public DbSet<SavedMeal> SavedMeals => Set<SavedMeal>();
    public DbSet<MealEntry> MealEntries => Set<MealEntry>();
    // One row per food eaten, rebuilt from MealEntries (Models/MealEntryItem.cs).
    public DbSet<MealEntryItem> MealEntryItems => Set<MealEntryItem>();
    public DbSet<InsulinLog> InsulinDoses => Set<InsulinLog>();
    public DbSet<MedicationLog> Medications => Set<MedicationLog>();
    public DbSet<KetoneLog> Ketones => Set<KetoneLog>();
    public DbSet<MoodLog> Moods => Set<MoodLog>();
    public DbSet<IllnessLog> Illnesses => Set<IllnessLog>();
    public DbSet<NoteLog> Notes => Set<NoteLog>();
    // Earlier versions of meal entries and logged events (Models/RecordHistory.cs).
    public DbSet<RecordRevision> RecordRevisions => Set<RecordRevision>();

    // Copies of the insulin pump's records (Models/PumpRecords.cs), separate from the InsulinDoses logged by hand.
    public DbSet<PumpBolus> PumpBoluses => Set<PumpBolus>();
    public DbSet<PumpBasal> PumpBasals => Set<PumpBasal>();
    public DbSet<PumpEvent> PumpEvents => Set<PumpEvent>();
    public DbSet<PumpInterval> PumpIntervals => Set<PumpInterval>();
    public DbSet<PumpDailyTotal> PumpDailyTotals => Set<PumpDailyTotal>();
    public DbSet<PumpFeedCursor> PumpFeedCursors => Set<PumpFeedCursor>();
    public DbSet<PumpCollectionStatus> PumpCollectionStatuses => Set<PumpCollectionStatus>();

    protected override void OnModelCreating(ModelBuilder modelBuilder) {
        modelBuilder.Entity<HeartRateMeasurement>().HasKey(x => x.ID);
        modelBuilder.Entity<HeartRateMeasurement>().HasIndex(x => new { x.Source, x.RecordID, x.SampleIndex }).IsUnique();
        modelBuilder.Entity<HeartRateMeasurement>().HasIndex(x => x.TimestampUnixMs);
        modelBuilder.Entity<StepMeasurement>().HasKey(x => x.ID);
        modelBuilder.Entity<StepMeasurement>().HasIndex(x => new { x.Source, x.RecordID }).IsUnique();
        modelBuilder.Entity<StepMeasurement>().HasIndex(x => x.StartUnixMs);

        // Sourced records: one row per (Source, RecordID), found by time.
        Sourced<SleepSession>(modelBuilder);
        Sourced<ExerciseSession>(modelBuilder);
        Sourced<HydrationMeasurement>(modelBuilder);
        Sourced<DistanceMeasurement>(modelBuilder);
        Sourced<CaloriesMeasurement>(modelBuilder);

        modelBuilder.Entity<SleepSession>().HasMany(x => x.Stages).WithOne().HasForeignKey(x => x.SleepSessionID).OnDelete(DeleteBehavior.Cascade);
        modelBuilder.Entity<SleepStage>().HasIndex(x => new { x.SleepSessionID, x.Ordinal }).IsUnique();
        modelBuilder.Entity<GlucoseMeasurement>().HasKey(x => x.ID);
        modelBuilder.Entity<GlucoseMeasurement>().HasIndex(x => new { x.Source, x.TimestampUnixMs }).IsUnique();
        modelBuilder.Entity<GlucoseMeasurementRevision>().HasKey(x => x.ID);
        modelBuilder.Entity<GlucoseMeasurementRevision>().HasOne<GlucoseMeasurement>().WithMany()
            .HasForeignKey(x => x.GlucoseMeasurementID).OnDelete(DeleteBehavior.Cascade);
        modelBuilder.Entity<GlucoseCollectionStatus>().HasKey(x => x.ID);

        // Logged entries: one row per app event ID, found by time.
        modelBuilder.Entity<Food>().HasIndex(x => x.FoodID).IsUnique();
        modelBuilder.Entity<SavedMeal>().HasIndex(x => x.SavedMealID).IsUnique();
        modelBuilder.Entity<MealEntry>().HasIndex(x => x.MealEntryID).IsUnique();
        modelBuilder.Entity<MealEntry>().HasIndex(x => x.TimestampUnixMs);
        modelBuilder.Entity<MealEntryItem>().HasKey(x => x.ID);
        modelBuilder.Entity<MealEntryItem>().HasIndex(x => x.MealEntryID);
        modelBuilder.Entity<MealEntryItem>().HasIndex(x => x.FoodID);
        modelBuilder.Entity<MealEntryItem>().HasIndex(x => x.TimestampUnixMs);

        modelBuilder.ApplyConfiguration(new ShadowForecastConfiguration());
        modelBuilder.ApplyConfiguration(new ShadowForecastEvaluationConfiguration());

        Logged<InsulinLog>(modelBuilder);
        Logged<MedicationLog>(modelBuilder);
        Logged<KetoneLog>(modelBuilder);
        Logged<MoodLog>(modelBuilder);
        Logged<IllnessLog>(modelBuilder);
        Logged<NoteLog>(modelBuilder);

        modelBuilder.Entity<RecordRevision>().HasKey(x => x.ID);
        modelBuilder.Entity<RecordRevision>().HasIndex(x => new { x.Kind, x.RecordID });
        modelBuilder.Entity<RecordRevision>().HasIndex(x => new { x.Kind, x.SupersededAtUnixMs });

        Pumped<PumpBolus>(modelBuilder);
        Pumped<PumpBasal>(modelBuilder);
        Pumped<PumpEvent>(modelBuilder);
        modelBuilder.Entity<PumpInterval>().HasKey(x => x.ID);
        modelBuilder.Entity<PumpInterval>().HasIndex(x => new { x.Source, x.Kind, x.StartUnixMs }).IsUnique();
        modelBuilder.Entity<PumpInterval>().HasIndex(x => x.StartUnixMs);
        modelBuilder.Entity<PumpDailyTotal>().HasKey(x => x.ID);
        modelBuilder.Entity<PumpDailyTotal>().HasIndex(x => new { x.Source, x.LocalDate }).IsUnique();
        modelBuilder.Entity<PumpFeedCursor>().HasKey(x => x.Feed);
        modelBuilder.Entity<PumpCollectionStatus>().HasKey(x => x.ID);
    }
    private static void Pumped<T>(ModelBuilder modelBuilder)
        where T : class, IPumpRecord {
        modelBuilder.Entity<T>().HasKey(nameof(IPumpRecord.ID));
        modelBuilder.Entity<T>().HasIndex(nameof(IPumpRecord.Source), nameof(IPumpRecord.RecordID)).IsUnique();
        modelBuilder.Entity<T>().HasIndex(nameof(IPumpRecord.TimestampUnixMs));
    }
    private static void Logged<T>(ModelBuilder modelBuilder)
        where T : class, ILoggedEntry {
        modelBuilder.Entity<T>().HasKey(nameof(ILoggedEntry.ID));
        modelBuilder.Entity<T>().HasIndex(nameof(ILoggedEntry.EventID)).IsUnique();
        modelBuilder.Entity<T>().HasIndex(nameof(ILoggedEntry.TimestampUnixMs));
    }
    private static void Sourced<T>(ModelBuilder modelBuilder)
        where T : class, ISourcedRecord {
        // By name: a generic interface member can't be used in an index expression.
        modelBuilder.Entity<T>().HasIndex(nameof(ISourcedRecord.Source), nameof(ISourcedRecord.RecordID)).IsUnique();
        modelBuilder.Entity<T>().HasIndex("StartUnixMs");
    }
}

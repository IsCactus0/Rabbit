using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using Rabbit.Api.Models;

namespace Rabbit.Api.Services.Forecasting;

public sealed class ShadowForecastOptions
{
    public bool Enabled { get; set; } = false;
    // The V2 15-minute experimental model; baselines run whenever Enabled.
    public bool EnableV2ML { get; set; } = false;
    public string V2InferenceScript { get; set; } =
        "/var/lib/rabbit/imports/infer_glucose_v2_bridge.py";
    public int V2InferenceTimeoutSeconds { get; set; } = 15;
    public string PythonExecutable { get; set; } = "/var/lib/rabbit/ml-venv/bin/python";
    public int PollSeconds { get; set; } = 60;
    public int MaxOriginAgeMinutes { get; set; } = 12;
    public int MaxArrivalAgeMinutes { get; set; } = 3;
    public int EvaluationGraceMinutes { get; set; } = 30;
    public int TargetToleranceSeconds { get; set; } = 150;
}

// In your EXISTING DbContext.OnModelCreating(ModelBuilder modelBuilder):
// modelBuilder.ApplyConfiguration(new ShadowForecastConfiguration());
// modelBuilder.ApplyConfiguration(new ShadowForecastEvaluationConfiguration());
public sealed class ShadowForecastConfiguration : IEntityTypeConfiguration<ShadowForecast>
{
    public void Configure(EntityTypeBuilder<ShadowForecast> entity)
    {
        entity.ToTable("ShadowForecasts");
        entity.HasKey(item => item.ID);
        entity.Property(item => item.ID).ValueGeneratedOnAdd();
        entity.Property(item => item.ModelID).IsRequired();
        entity.Property(item => item.ModelVersion).IsRequired();
        entity.Property(item => item.FeatureVersion).IsRequired();
        entity.Property(item => item.OriginSource).IsRequired();
        entity.HasIndex(item => new
        {
            item.ModelID, item.ModelVersion, item.OriginTimestampUnixMs, item.HorizonMinutes
        }).IsUnique();
        entity.HasIndex(item => item.TargetTimestampUnixMs);
    }
}

public sealed class ShadowForecastEvaluationConfiguration : IEntityTypeConfiguration<ShadowForecastEvaluation>
{
    public void Configure(EntityTypeBuilder<ShadowForecastEvaluation> entity)
    {
        entity.ToTable("ShadowForecastEvaluations");
        entity.HasKey(item => item.ForecastID);
        entity.Property(item => item.ForecastID).ValueGeneratedNever();
        entity.Property(item => item.Status).IsRequired();
        entity.HasOne<ShadowForecast>()
            .WithOne()
            .HasForeignKey<ShadowForecastEvaluation>(item => item.ForecastID)
            .OnDelete(DeleteBehavior.Cascade);
    }
}

namespace Rabbit.Api.Models;

public record HeartRateInput(
    string Source,
    string RecordID,
    int SampleIndex,
    DateTimeOffset Timestamp,
    long BeatsPerMinute);

public record StepInput(
    string Source,
    string RecordID,
    DateTimeOffset StartTime,
    DateTimeOffset EndTime,
    long Count);

/// <summary>A whole heart-rate record. Uploading it replaces every stored sample of the record.</summary>
public record HeartRateRecordInput(
    string Source,
    string RecordID,
    List<HeartRateSampleInput> Samples);

public record HeartRateSampleInput(
    DateTimeOffset Timestamp,
    long BeatsPerMinute);

public record SleepInput(
    string Source,
    string RecordID,
    DateTimeOffset StartTime,
    DateTimeOffset EndTime,
    string? Title,
    string? Notes,
    List<SleepStageInput> Stages);

public record SleepStageInput(
    DateTimeOffset StartTime,
    DateTimeOffset EndTime,
    int Stage);

public record ExerciseInput(
    string Source,
    string RecordID,
    DateTimeOffset StartTime,
    DateTimeOffset EndTime,
    int ExerciseType,
    string? Title,
    string? Notes,
    int RecordingMethod = 0);

public record HydrationInput(
    string Source,
    string RecordID,
    DateTimeOffset StartTime,
    DateTimeOffset EndTime,
    double VolumeMilliliters,
    int RecordingMethod = 0);

public record DistanceInput(
    string Source,
    string RecordID,
    DateTimeOffset StartTime,
    DateTimeOffset EndTime,
    double Meters);

public record CaloriesInput(
    string Source,
    string RecordID,
    DateTimeOffset StartTime,
    DateTimeOffset EndTime,
    double Kilocalories);

/// <summary>
/// A record deleted at its source. Kind is the app's measurement kind: heart, steps, sleep,
/// exercise, hydration, distance or calories.
/// </summary>
public record DeletionInput(
    string Kind,
    string Source,
    string RecordID);

public record EventInput(
    string ID,
    string Type,
    DateTimeOffset Timestamp,
    double? Amount,
    string? Note,
    string? Mood,
    string? Illness,
    MedicationInput? Medication = null,
    DateTimeOffset? DeletedAt = null);

/// <summary>What a MEDICATION event was of; its Amount is how many Units were taken.</summary>
public record MedicationInput(
    string Name,
    string? Strength,
    string Unit);

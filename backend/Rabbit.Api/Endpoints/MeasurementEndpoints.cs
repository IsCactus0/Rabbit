using Microsoft.EntityFrameworkCore;
using Rabbit.Api.Data;
using Rabbit.Api.Models;

namespace Rabbit.Api.Endpoints;

/// <summary>
/// Upload and read endpoints for every measurement the Android app collects from Health
/// Connect. Each POST takes an array (1 to 1,000 items), validates all of it before saving
/// anything, saves it in one transaction, and returns { received } so the app can check the
/// whole batch was acknowledged. Uploading the same record again updates it in place.
/// </summary>
public static class MeasurementEndpoints {
    public static void MapMeasurementEndpoints(this WebApplication app) {
        // Stored measurement counts. The first two names are what the app's Server
        // Connection test reads.
        app.MapGet("/api/status", async (RabbitDatabaseContext database) =>
            Results.Ok(new {
                HeartRateSamples = await database.HeartRates.CountAsync(),
                StepRecords = await database.Steps.CountAsync(),
                SleepSessions = await database.SleepSessions.CountAsync(),
                ExerciseSessions = await database.ExerciseSessions.CountAsync(),
                HydrationRecords = await database.Hydration.CountAsync(),
                DistanceRecords = await database.Distances.CountAsync(),
                CaloriesRecords = await database.Calories.CountAsync(),
                Events = await EventEndpoints.CountAll(database),
                Meals = await database.MealEntries.CountAsync(x => x.DeletedAtUnixMs == null),
                Foods = await database.Foods.CountAsync(x => x.DeletedAtUnixMs == null),
                SavedMeals = await database.SavedMeals.CountAsync(x => x.DeletedAtUnixMs == null),
                InsulinDoses = await database.InsulinDoses.CountAsync(),
                Medications = await database.Medications.CountAsync(x => x.DeletedAtUnixMs == null),
                Ketones = await database.Ketones.CountAsync(),
                Moods = await database.Moods.CountAsync(),
                Illnesses = await database.Illnesses.CountAsync(),
                Notes = await database.Notes.CountAsync()
            }));

        MapHeartRate(app);
        MapSteps(app);
        MapSleep(app);
        MapExercise(app);
        MapSimple(app);
        MapDeletions(app);
    }

    private static void MapHeartRate(WebApplication app) {
        // Individual samples, keyed by (Source, RecordID, SampleIndex). Kept for older app
        // versions; prefer /api/heart-rate/records, which also removes samples a record lost.
        app.MapPost("/api/heart-rate", async Task<IResult> (
            List<HeartRateInput> input,
            RabbitDatabaseContext database) => {
                if (Batches.CheckSize(input) is { } size) return size;

                foreach (HeartRateInput item in input) {
                    if (!Batches.HasIdentity(item.Source, item.RecordID) ||
                        item.SampleIndex < 0 ||
                        item.BeatsPerMinute <= 0)
                        return Results.BadRequest("Invalid heart-rate measurement.");
                }

                if (Batches.CheckUnique(input, x => (x.Source, x.RecordID, x.SampleIndex)) is { } duplicate)
                    return duplicate;

                List<string> ids = input.Select(x => x.RecordID).Distinct().ToList();
                Dictionary<(string, string, int), HeartRateMeasurement> existing =
                    (await database.HeartRates
                        .Where(x => ids.Contains(x.RecordID))
                        .ToListAsync())
                    .ToDictionary(x => (x.Source, x.RecordID, x.SampleIndex));

                foreach (HeartRateInput item in input) {
                    if (!existing.TryGetValue((item.Source, item.RecordID, item.SampleIndex),
                            out HeartRateMeasurement? record)) {
                        record = new HeartRateMeasurement {
                            Source = item.Source,
                            RecordID = item.RecordID,
                            SampleIndex = item.SampleIndex
                        };

                        database.HeartRates.Add(record);
                    }

                    record.TimestampUnixMs = item.Timestamp.ToUnixTimeMilliseconds();
                    record.BeatsPerMinute = item.BeatsPerMinute;
                }

                await database.SaveChangesAsync();
                return Results.Ok(new { Received = input.Count });
            });

        // Whole records: each replaces every stored sample of that record, so a record that
        // was updated with fewer samples doesn't keep its old extra ones.
        app.MapPost("/api/heart-rate/records", async Task<IResult> (
            List<HeartRateRecordInput> input,
            RabbitDatabaseContext database) => {
                if (Batches.CheckSize(input) is { } size) return size;

                if (input.Sum(x => x.Samples?.Count ?? 0) > Batches.MaxSamples)
                    return Results.BadRequest($"A batch can hold at most {Batches.MaxSamples} samples.");

                foreach (HeartRateRecordInput item in input) {
                    if (!Batches.HasIdentity(item.Source, item.RecordID) ||
                        item.Samples is null ||
                        item.Samples.Any(s => s.BeatsPerMinute <= 0))
                        return Results.BadRequest("Invalid heart-rate record.");
                }

                if (Batches.CheckUnique(input, x => (x.Source, x.RecordID)) is { } duplicate)
                    return duplicate;

                List<string> ids = input.Select(x => x.RecordID).Distinct().ToList();
                List<HeartRateMeasurement> stored = await database.HeartRates
                    .Where(x => ids.Contains(x.RecordID))
                    .ToListAsync();

                foreach (HeartRateRecordInput item in input) {
                    Dictionary<int, HeartRateMeasurement> samples = stored
                        .Where(x => x.Source == item.Source && x.RecordID == item.RecordID)
                        .ToDictionary(x => x.SampleIndex);

                    for (int index = 0; index < item.Samples.Count; index++) {
                        if (!samples.Remove(index, out HeartRateMeasurement? sample)) {
                            sample = new HeartRateMeasurement {
                                Source = item.Source,
                                RecordID = item.RecordID,
                                SampleIndex = index
                            };

                            database.HeartRates.Add(sample);
                        }

                        sample.TimestampUnixMs = item.Samples[index].Timestamp.ToUnixTimeMilliseconds();
                        sample.BeatsPerMinute = item.Samples[index].BeatsPerMinute;
                    }

                    // Whatever is left was in the old version of the record but not the new one.
                    database.HeartRates.RemoveRange(samples.Values);
                }

                await database.SaveChangesAsync();
                return Results.Ok(new { Received = input.Count });
            });

        app.MapGet("/api/heart-rate", async (RabbitDatabaseContext database) => {
            List<HeartRateMeasurement> records = await database.HeartRates
                .AsNoTracking()
                .OrderByDescending(x => x.TimestampUnixMs)
                .Take(100)
                .ToListAsync();

            return Results.Ok(records.Select(x => new {
                x.Source,
                x.RecordID,
                x.SampleIndex,
                Timestamp = DateTimeOffset.FromUnixTimeMilliseconds(x.TimestampUnixMs),
                x.BeatsPerMinute
            }));
        });
    }

    private static void MapSteps(WebApplication app) {
        app.MapPost("/api/steps", async Task<IResult> (
            List<StepInput> input,
            RabbitDatabaseContext database) => {
                if (Batches.CheckSize(input) is { } size) return size;

                foreach (StepInput item in input) {
                    if (!Batches.HasIdentity(item.Source, item.RecordID) ||
                        item.EndTime <= item.StartTime ||
                        item.Count < 0)
                        return Results.BadRequest("Invalid step measurement.");
                }

                if (Batches.CheckUnique(input, x => (x.Source, x.RecordID)) is { } duplicate)
                    return duplicate;

                await Batches.Upsert(database.Steps, input, x => (x.Source, x.RecordID), (item, record) => {
                    record.StartUnixMs = item.StartTime.ToUnixTimeMilliseconds();
                    record.EndUnixMs = item.EndTime.ToUnixTimeMilliseconds();
                    record.Count = item.Count;
                });

                await database.SaveChangesAsync();
                return Results.Ok(new { Received = input.Count });
            });

        app.MapGet("/api/steps", async (RabbitDatabaseContext database) => {
            List<StepMeasurement> records = await database.Steps
                .AsNoTracking()
                .OrderByDescending(x => x.StartUnixMs)
                .Take(100)
                .ToListAsync();

            return Results.Ok(records.Select(x => new {
                x.Source,
                x.RecordID,
                StartTime = DateTimeOffset.FromUnixTimeMilliseconds(x.StartUnixMs),
                EndTime = DateTimeOffset.FromUnixTimeMilliseconds(x.EndUnixMs),
                x.Count
            }));
        });
    }

    private static void MapSleep(WebApplication app) {
        // Sleep sessions with every stage; uploading a session again replaces its stages.
        app.MapPost("/api/sleep", async Task<IResult> (
            List<SleepInput> input,
            RabbitDatabaseContext database) => {
                if (Batches.CheckSize(input) is { } size) return size;

                foreach (SleepInput item in input) {
                    if (!Batches.HasIdentity(item.Source, item.RecordID) ||
                        item.EndTime <= item.StartTime ||
                        item.Stages is null ||
                        item.Stages.Any(s => s.EndTime < s.StartTime))
                        return Results.BadRequest("Invalid sleep session.");
                }

                if (Batches.CheckUnique(input, x => (x.Source, x.RecordID)) is { } duplicate)
                    return duplicate;

                IQueryable<SleepSession> sessions = database.SleepSessions.Include(x => x.Stages);
                Dictionary<(string, string), SleepSession> existing =
                    await Batches.Existing(sessions, input.Select(x => (x.Source, x.RecordID)));

                foreach (SleepInput item in input) {
                    if (!existing.TryGetValue((item.Source, item.RecordID), out SleepSession? session)) {
                        session = new SleepSession {
                            Source = item.Source,
                            RecordID = item.RecordID
                        };

                        database.SleepSessions.Add(session);
                    }

                    session.StartUnixMs = item.StartTime.ToUnixTimeMilliseconds();
                    session.EndUnixMs = item.EndTime.ToUnixTimeMilliseconds();
                    session.Title = item.Title;
                    session.Notes = item.Notes;

                    database.SleepStages.RemoveRange(session.Stages);
                    session.Stages = item.Stages.Select((stage, index) => new SleepStage {
                        Ordinal = index,
                        StartUnixMs = stage.StartTime.ToUnixTimeMilliseconds(),
                        EndUnixMs = stage.EndTime.ToUnixTimeMilliseconds(),
                        Stage = stage.Stage
                    }).ToList();
                }

                await database.SaveChangesAsync();
                return Results.Ok(new { Received = input.Count });
            });

        app.MapGet("/api/sleep", async (RabbitDatabaseContext database) => {
            List<SleepSession> records = await database.SleepSessions
                .AsNoTracking()
                .Include(x => x.Stages)
                .OrderByDescending(x => x.StartUnixMs)
                .Take(30)
                .ToListAsync();

            return Results.Ok(records.Select(x => new {
                x.Source,
                x.RecordID,
                StartTime = DateTimeOffset.FromUnixTimeMilliseconds(x.StartUnixMs),
                EndTime = DateTimeOffset.FromUnixTimeMilliseconds(x.EndUnixMs),
                x.Title,
                x.Notes,
                Stages = x.Stages.OrderBy(s => s.Ordinal).Select(s => new {
                    StartTime = DateTimeOffset.FromUnixTimeMilliseconds(s.StartUnixMs),
                    EndTime = DateTimeOffset.FromUnixTimeMilliseconds(s.EndUnixMs),
                    s.Stage
                })
            }));
        });
    }

    private static void MapExercise(WebApplication app) {
        app.MapPost("/api/exercise", async Task<IResult> (
            List<ExerciseInput> input,
            RabbitDatabaseContext database) => {
                if (Batches.CheckSize(input) is { } size) return size;

                foreach (ExerciseInput item in input) {
                    if (!Batches.HasIdentity(item.Source, item.RecordID) ||
                        item.EndTime <= item.StartTime ||
                        item.ExerciseType < 0)
                        return Results.BadRequest("Invalid exercise session.");
                }

                if (Batches.CheckUnique(input, x => (x.Source, x.RecordID)) is { } duplicate)
                    return duplicate;

                await Batches.Upsert(database.ExerciseSessions, input, x => (x.Source, x.RecordID), (item, record) => {
                    record.StartUnixMs = item.StartTime.ToUnixTimeMilliseconds();
                    record.EndUnixMs = item.EndTime.ToUnixTimeMilliseconds();
                    record.ExerciseType = item.ExerciseType;
                    record.RecordingMethod = item.RecordingMethod;
                    record.Title = item.Title;
                    record.Notes = item.Notes;
                });

                await database.SaveChangesAsync();
                return Results.Ok(new { Received = input.Count });
            });

        app.MapGet("/api/exercise", async (RabbitDatabaseContext database) => {
            List<ExerciseSession> records = await database.ExerciseSessions
                .AsNoTracking()
                .OrderByDescending(x => x.StartUnixMs)
                .Take(100)
                .ToListAsync();

            return Results.Ok(records.Select(x => new {
                x.Source,
                x.RecordID,
                StartTime = DateTimeOffset.FromUnixTimeMilliseconds(x.StartUnixMs),
                EndTime = DateTimeOffset.FromUnixTimeMilliseconds(x.EndUnixMs),
                x.ExerciseType,
                x.RecordingMethod,
                x.Title,
                x.Notes
            }));
        });
    }

    /// <summary>Hydration, distance and calories: an interval and one value each.</summary>
    private static void MapSimple(WebApplication app) {
        app.MapPost("/api/hydration", async Task<IResult> (
            List<HydrationInput> input,
            RabbitDatabaseContext database) => {
                if (Batches.CheckSize(input) is { } size) return size;

                foreach (HydrationInput item in input) {
                    if (!Batches.HasIdentity(item.Source, item.RecordID) ||
                        item.EndTime < item.StartTime ||
                        item.VolumeMilliliters < 0 ||
                        !double.IsFinite(item.VolumeMilliliters))
                        return Results.BadRequest("Invalid hydration record.");
                }

                if (Batches.CheckUnique(input, x => (x.Source, x.RecordID)) is { } duplicate)
                    return duplicate;

                await Batches.Upsert(database.Hydration, input, x => (x.Source, x.RecordID), (item, record) => {
                    record.StartUnixMs = item.StartTime.ToUnixTimeMilliseconds();
                    record.EndUnixMs = item.EndTime.ToUnixTimeMilliseconds();
                    record.VolumeMilliliters = item.VolumeMilliliters;
                    record.RecordingMethod = item.RecordingMethod;
                });

                await database.SaveChangesAsync();
                return Results.Ok(new { Received = input.Count });
            });

        app.MapPost("/api/distance", async Task<IResult> (
            List<DistanceInput> input,
            RabbitDatabaseContext database) => {
                if (Batches.CheckSize(input) is { } size) return size;

                foreach (DistanceInput item in input) {
                    if (!Batches.HasIdentity(item.Source, item.RecordID) ||
                        item.EndTime <= item.StartTime ||
                        item.Meters < 0 ||
                        !double.IsFinite(item.Meters))
                        return Results.BadRequest("Invalid distance record.");
                }

                if (Batches.CheckUnique(input, x => (x.Source, x.RecordID)) is { } duplicate)
                    return duplicate;

                await Batches.Upsert(database.Distances, input, x => (x.Source, x.RecordID), (item, record) => {
                    record.StartUnixMs = item.StartTime.ToUnixTimeMilliseconds();
                    record.EndUnixMs = item.EndTime.ToUnixTimeMilliseconds();
                    record.Meters = item.Meters;
                });

                await database.SaveChangesAsync();
                return Results.Ok(new { Received = input.Count });
            });

        app.MapPost("/api/calories", async Task<IResult> (
            List<CaloriesInput> input,
            RabbitDatabaseContext database) => {
                if (Batches.CheckSize(input) is { } size) return size;

                foreach (CaloriesInput item in input) {
                    if (!Batches.HasIdentity(item.Source, item.RecordID) ||
                        item.EndTime <= item.StartTime ||
                        item.Kilocalories < 0 ||
                        !double.IsFinite(item.Kilocalories))
                        return Results.BadRequest("Invalid calories record.");
                }

                if (Batches.CheckUnique(input, x => (x.Source, x.RecordID)) is { } duplicate)
                    return duplicate;

                await Batches.Upsert(database.Calories, input, x => (x.Source, x.RecordID), (item, record) => {
                    record.StartUnixMs = item.StartTime.ToUnixTimeMilliseconds();
                    record.EndUnixMs = item.EndTime.ToUnixTimeMilliseconds();
                    record.Kilocalories = item.Kilocalories;
                });

                await database.SaveChangesAsync();
                return Results.Ok(new { Received = input.Count });
            });
    }

    /// <summary>
    /// Records deleted at their source. Each is removed (heart rate: every sample of the
    /// record). Deleting something the server never had is fine, so retries are safe.
    /// </summary>
    private static void MapDeletions(WebApplication app) {
        app.MapPost("/api/deletions", async Task<IResult> (
            List<DeletionInput> input,
            RabbitDatabaseContext database) => {
                if (Batches.CheckSize(input) is { } size) return size;

                foreach (DeletionInput item in input) {
                    if (!Batches.HasIdentity(item.Source, item.RecordID) ||
                        !DeletionKinds.Contains(item.Kind))
                        return Results.BadRequest("Invalid deletion.");
                }

                int deleted = 0;
                foreach (IGrouping<string, DeletionInput> kind in input.GroupBy(x => x.Kind)) {
                    List<string> ids = kind.Select(x => x.RecordID).Distinct().ToList();
                    HashSet<(string, string)> keys = kind.Select(x => (x.Source, x.RecordID)).ToHashSet();

                    switch (kind.Key) {
                        case "heart":
                            List<HeartRateMeasurement> samples = (await database.HeartRates
                                .Where(x => ids.Contains(x.RecordID)).ToListAsync())
                                .Where(x => keys.Contains((x.Source, x.RecordID))).ToList();
                            database.HeartRates.RemoveRange(samples);
                            deleted += samples.Count;
                            break;
                        case "steps":
                            deleted += await Remove(database.Steps, kind);
                            break;
                        case "sleep":
                            // Stages go with their session (cascade).
                            deleted += await Remove(database.SleepSessions, kind);
                            break;
                        case "exercise":
                            deleted += await Remove(database.ExerciseSessions, kind);
                            break;
                        case "hydration":
                            deleted += await Remove(database.Hydration, kind);
                            break;
                        case "distance":
                            deleted += await Remove(database.Distances, kind);
                            break;
                        case "calories":
                            deleted += await Remove(database.Calories, kind);
                            break;
                    }
                }

                await database.SaveChangesAsync();
                return Results.Ok(new { Received = input.Count, Deleted = deleted });
            });
    }

    /// <summary>The app's measurement kinds (its MeasurementType ids).</summary>
    private static readonly HashSet<string> DeletionKinds =
        ["heart", "steps", "sleep", "exercise", "hydration", "distance", "calories"];

    private static async Task<int> Remove<T>(DbSet<T> set, IEnumerable<DeletionInput> items)
        where T : class, ISourcedRecord {
        Dictionary<(string, string), T> rows =
            await Batches.Existing(set, items.Select(x => (x.Source, x.RecordID)));

        set.RemoveRange(rows.Values);
        return rows.Count;
    }
}

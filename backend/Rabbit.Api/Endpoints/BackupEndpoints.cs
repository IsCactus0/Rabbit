using Rabbit.Api.Services.Backups;

namespace Rabbit.Api.Endpoints;

/// <summary>
/// Nightly backups of rabbit.db (Services/Backups): GET /api/backups for their status, POST /api/backups/run to back
/// up now. The backup folder's path is reported so it's clear where they are.
/// </summary>
public static class BackupEndpoints {
    public static void MapBackupEndpoints(this WebApplication app) {
        app.MapGet("/api/backups", (DatabaseBackup backup, TimeProvider time) => {
            BackupOptions options = backup.Options;
            BackupState state = backup.ReadState();
            IReadOnlyList<BackupFile> files = backup.List();
            (long Free, long Total)? space = backup.DriveSpace();
            return Results.Ok(new {
                options.Configured,
                options.Folder,
                // Whether the folder is there right now (false when the drive isn't mounted).
                FolderAvailable = options.Configured && Directory.Exists(options.Folder),
                TimeOfDay = options.TimeOfDay.ToString(@"hh\:mm"),
                Keep = new { Daily = options.KeepDaily, Weekly = options.KeepWeekly, Monthly = options.KeepMonthly },
                NextRunAt = options.Configured ? DatabaseBackup.NextRun(state, options, time.GetUtcNow(), time.LocalTimeZone) : (DateTimeOffset?)null,
                backup.Running,
                state.LastRun,
                state.LastSuccess,
                Files = files.Select(x => new { x.Name, x.TakenAt, x.Bytes }),
                TotalBytes = files.Sum(x => x.Bytes),
                Drive = space is { } s ? new { FreeBytes = s.Free, TotalBytes = s.Total } : null,
                RecentRuns = state.History.Take(10).Select(x => new { x.At, x.Trigger, x.Succeeded, x.Message, x.File, x.Bytes }),
            });
        });

        app.MapPost("/api/backups/run", async Task<IResult> (DatabaseBackup backup, CancellationToken cancellationToken) => {
            if (!backup.Options.Configured)
                return Results.Json(new { Error = "Backups aren't set up: set Rabbit:Backups:Folder." }, statusCode: StatusCodes.Status503ServiceUnavailable);
            BackupRun? run = await backup.RunAsync("manual", cancellationToken);
            return run is null ? Results.Conflict(new { Error = "A backup is already running." }) : Results.Ok(run);
        });
    }
}

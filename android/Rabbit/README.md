# Rabbit for Android

The Android app collects heart rate, steps, sleep, exercise and hydration from Health Connect, logs meals, insulin and other events, keeps a catalogue of ingredients and recipes, and shows it all on Today, History and Insights. Everything is stored in an app-private Room database and queued for upload to the Rabbit server, which can also restore it to a phone.

## Screens

- **Today:** the latest glucose with a chart, steps, resting heart rate (estimated from the day's samples, since Samsung Health doesn't share it), sleep, and recent events.
- **History:** one day at a time, with filters by kind.
- **Insights:** 7, 14 or 30 days of glucose, heart rate, sleep, activity, exercise, water, ketones, mood and illness, plus food summaries and glucose after meals from the server's meal analysis.
- **Snacks:** the ingredient and recipe catalogue, with search of the Australian food databases, a barcode scanner (Open Food Facts) and a nutrition-panel scanner (on-device text recognition).
- **Log Event:** a sheet for meals, insulin, water, activity, ketones, mood, illness and notes.
- **Sources and Settings:** connections, the server, uploads, backups, restore, reminders and alerts.

## Code layout

All code is in `app/src/main/java/com/this_way_up/rabbit/`.

| Package | What it holds |
|---|---|
| `health/` | Health Connect access (`HealthRepository`), the `MeasurementType` registry, sync (`health/sync`), Room storage (`health/local`), glucose (`health/glucose`) and writes to Health Connect (`health/write`). |
| `events/` | Logged events and meal entries (`EventLog`) and the timeline. |
| `food/` | Foods, saved meals, meal entries, nutrition, reference food search, barcodes, nutrition-panel parsing and restore rules. |
| `data/remote/` | The Rabbit server client, uploads, restore and server status. |
| `notifications/` | Glucose alerts, reminders and check-ins. |
| `settings/` | App settings and UI preferences. |
| `text/` | `UiText`, for text built outside Compose. |
| `ui/` | The screens, shared components (`ui/components`) and theme (`ui/theme`). |

## Text and string resources

Every piece of text the app shows lives in `app/src/main/res/values/strings.xml`, grouped by screen with a comment above each group, so wording is edited in one place (and the app could be translated by adding a `values-xx` folder).

- Compose code reads text with `stringResource(R.string.…)` and `pluralStringResource(R.plurals.…)`; classes with a `Context` (workers, notifications, view models) use `getString`.
- Code without a `Context` (the event and food models, timeline builders, enums) returns `UiText` (`text/UiText.kt`): a resource id with its arguments, resolved where it's shown with `.resolve()` in Compose or `.resolve(resources)` elsewhere. Enum labels are `@StringRes` ids.
- Strings with `%1$s`, `%2$d`… are filled in by the app; keep the placeholders when rewording. Counts that change the wording ("1 event", "3 events") are `<plurals>`.
- Deliberately left in code: JSON keys, database values, stored codes and preference keys; the CSV export's columns and values (a data format); developer diagnostics such as HTTP and sync error details; date and time patterns; and number formatting (including the " · " separator, `UiText.SEPARATOR`).

## Incremental synchronisation

`HealthSynchronizer` coordinates `HealthRepository` (the provider), `LocalMeasurementStore` (measurements), and Room's sync tables. `SyncSource` is the small provider boundary used for deterministic failure tests.

Record types are listed once in `MeasurementType` (`Measurements.kt`). Its `id` is the value stored in every table and must never change. Adding a type to the enum makes the compiler point at the code that must handle it (the Health Connect record class in `HealthRepository`, the change mapping, and storage). Store a new type's values in its own child table, like `heart_rate_samples`, rather than adding columns to `health_records`. Sleep follows this rule. (`stepCount` is the one exception and stays on `health_records`.) Adding a type also adds its read permission to the set Rabbit requires, so existing installs ask for the new permission before syncing again.

Heart rate and steps have separate tokens. Health Connect deletion changes carry only a record ID; a per-type token supplies the missing record type. A deletion marks the matching record ID within that type as deleted (see below); it is not removed.

For a new collection:

1. Capture and persist a changes token **before** reading the snapshot. Historical imports initialise both tokens before their first provider read.
2. Read the initial snapshot in pages of 500. Persist records, the seen-ID set, and each snapshot cursor in one transaction.
3. At the end of the snapshot, mark as deleted any live records absent from it and fully inside its safely accessible time window. Preserve boundary intervals and older inaccessible archives.
4. Replay changes from the token captured before the snapshot. This covers inserts, modifications, and deletions occurring while the snapshot/import ran.
5. Apply each changes page, its sample replacements/deletions, and the next changes token in **one Room transaction**. Only a page with `hasMore = false` advances that type's last-success timestamp.

A process restart resumes the persisted phase and cursor. A failed/cancelled transaction advances neither records nor checkpoint. A committed page is not lost even if the process dies immediately afterwards. Empty pages with continuation are followed. Repeated pagination tokens fail visibly instead of looping. A failed later page leaves earlier committed pages intact. Updates are idempotent by type, origin package, and record ID: an identical version is skipped, and older source modification times cannot overwrite newer saved versions. Each record type syncs independently; one type's failure is recorded against it and reported after the others have run, while access problems stop all types at once.

Manual imports, manual sync, background sync, and clear share a process-wide mutex. WorkManager uses the app's default process. Provider calls occur outside database transactions; local mutations and checkpoints are atomic. The low-level `LocalMeasurementStore.save` is a storage operation only; application-level imports must go through `HealthSynchronizer.importHistory` to preserve ordering with changes and clear.

### Manual imports

`importHistory(range)` captures both change tokens, then reads each type's range with the same paged provider call as a sync snapshot (500 records per page), committing each page in its own transaction. An interrupted import keeps the pages it saved, and re-running it is cheap because unchanged records are skipped. Imports never mark records deleted: only a full sync snapshot can show that a record is gone. After the pages, the import writes a receipt and runs the normal catch-up sync.

### Deleted records and the upload queue

Records deleted at their source, whether by a Health Connect deletion change or by reconciliation after a snapshot, are kept with `deletedAt` set to when Rabbit learned of the deletion. Their values and samples are preserved; normal reads, counts, and history views exclude them. A later version of the same record (or the same version, after a reconciliation sweep) restores it.

`upload_queue` holds one row per record whose current state has not yet been uploaded: new, updated, deleted, and restored records are all queued in the same transaction as the change. Each re-queue gives the record a higher `seq`. The uploader reads `pendingUploads`, sends each record's current state (including deletions), then calls `acknowledgeUpload` with the `seq` it read; a record changed in the meantime has a newer `seq` and stays queued.

### Expiry and access changes

An expired/invalid changes token starts a fresh token-before-snapshot recovery. Invalid resumed snapshot cursors similarly restart the snapshot. Repeated immediate invalidations are bounded and reported for a later retry. No destructive database reset is used.

With extended-history permission, the snapshot requests history from the Unix epoch to its captured end. Without it, Rabbit conservatively imports/reconciles the recent **29 days**, inside Health Connect's default pre-grant access allowance. Older data can still be imported manually when accessible. Regular changes accumulate data beyond this initial window; the archive does not age out.

Recovery reconciles only fully contained intervals in verified accessible coverage. The UI explicitly warns when older archived deletions cannot be verified after token expiry or restricted access. Health Connect cannot supply an expired change log, so Rabbit cannot guarantee reconstruction of inaccessible historical changes after an extended outage. Older data is retained rather than guessed to be deleted. Permission changes during snapshot reads prevent reconciliation until a fresh snapshot is started under the new access level.

References: [Health Connect synchronisation](https://developer.android.com/health-and-fitness/health-connect/sync-data), [reading data and background permissions](https://developer.android.com/health-and-fitness/health-connect/read-data).

## Background execution

`HealthSyncWorker` uses `CoroutineWorker` with unique periodic work, an immediate catch-up request, and exponential backoff for transient errors. It rechecks provider availability, both record permissions, and the background-read feature/permission before accessing Health Connect and between pages. Workers never launch permission dialogs. Revoked/unsupported access leaves a diagnostic and waits for a later periodic run or foreground action; checkpoints remain intact.

A run has an eight-minute budget. On timeout it retries from saved progress; WorkManager cancellation propagates. Manual collection also checks whether the app is still in the foreground or has permission to continue reading in the background. Work does not require a network connection because Health Connect is local.

Hourly execution is approximate, subject to Android scheduling, Doze, battery restrictions, and force-stop behaviour. WorkManager persists scheduled work across ordinary app restarts/reboots. On opening Rabbit, stored background intent is reconciled with the unique schedule. A force-stopped app must be opened again. Background permission and extended-history permission are separate.

## Storage

`rabbit.db` uses Room and KSP. It holds the Health Connect archive (`health_records`, heart-rate samples, sleep sessions and stages, exercise sessions, import receipts), sync checkpoints, the food catalogue (`foods`, `saved_meals`, `meal_entries`), logged events in one table per type (`event_insulin`, `event_ketones`, `event_moods`, `event_illness`, `event_notes`), the `upload_queue` and the `health_writes` outbox. Saving an event or meal queues it for upload in the same transaction. Every schema change needs an explicit migration in `RabbitDatabase.ALL_MIGRATIONS`, and Room exports each version's schema to `app/schemas/`; commit it with the source.

Records preserve IDs, source package, last modification, client ID/version, recording method, device information, original intervals, nullable offsets, and every heart-rate sample. Seconds and nanoseconds are stored separately, avoiding truncation. Sample ordinal preserves original order and multiple samples at identical timestamps. Local queries use half-open interval overlap and return original records whole. Missing time-zone offsets remain null.

Backups and device transfer exclude databases, including WorkManager state. Android app-private storage protects access; there is no additional database-level encryption. Revoking permissions stops reads but does not erase saved records. Clearing app storage or uninstalling removes local data.

## Building and testing

```powershell
./gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:lintDebug
```

JVM tests (`app/src/test`) cover nutrition, reference foods, barcodes, nutrition panels, restore, meal drafts, server models, history and insights. Device tests (`app/src/androidTest`) use synthetic records, fake provider responses and isolated databases. They cover sync (imports, change races, pagination, deletions, rollback, cancellation, expired tokens, permissions, clearing), the upload queue, event and food storage, and migrations. No test reads or changes real Health Connect data.

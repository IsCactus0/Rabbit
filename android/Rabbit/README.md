# Rabbit: local health-data collection

Rabbit collects heart-rate, step and sleep records from Health Connect into an app-private Room database. It never writes to Health Connect, controls devices, or uploads data. Every local change is queued for a future backend upload, but no uploader exists yet.

## Home screen

The home screen follows the Figma "Home" frame: a fixed `rabbit.` header over a scrolling body with today's date, the latest-glucose card, and steps, heart rate and sleep. It refreshes within about a second whenever saved records change. While Rabbit is on screen it quietly catches up with Health Connect on opening (skipped if it did so in the last minute, e.g. after rotation) and then every 5 minutes (`LIVE_SYNC_INTERVAL`), and it refreshes just after midnight so the date and today's steps roll over. Leaving the app stops the loop without cutting short a sync in progress. Errors appear on Data & sync. Data can only be as fresh as Samsung Health's own writes to Health Connect. If Health Connect is unavailable or access is missing, a **Connect** prompt requests permissions.

- **Glucose card:** latest reading in mmol/L, the reading's age, an arrow button in the corner that opens the blood sugar and insulin screen (a placeholder for now), a 6/12/24-hour selector, and a chart from the window start to one hour past now. The chart draws readings (with gaps over 20 minutes), dashed predictions joined to the latest reading, and an optional uncertainty band. No glucose source exists yet (`NoGlucoseSource`), so the card shows its empty state; the Android Studio preview of `HomeScreen` shows it with sample data. The two-squares button is drawn but has no action yet. `glucoseTrend()` (0.055 and 0.11 mmol/L per minute over about 15 minutes) is kept for the future glucose screen but is not shown on the card.
- **Steps:** today's total from Health Connect's aggregate, which de-duplicates overlapping sources, against a 10,000 goal (`DAILY_STEP_GOAL`).
- **Heart rate (resting, estimated):** Samsung Health does not share resting heart rate through Health Connect, so Rabbit shows the 10th percentile of the past 24 hours' stored samples (at least 20 samples).
- **Sleep (last night):** the longest sleep session that ended in the past 24 hours, as time asleep (light, deep, REM and generic sleeping stages; the whole session when no stages were recorded).

Styling lives in `ui/theme`: `RabbitColors`, the `RabbitType` text tokens measured from the design, and `Fonts.kt` for Zain. Icons are gathered in `ui/home/RabbitIcons.kt`.

## Navigation, logging and the food catalogue

The footer has four tabs: Today, History, Insights and Snacks (the prototype's Catalogue). Sources opens from the Connections button beside the date on every other screen (`LocalOpenSources`), and Settings from the gear; both slide over the tabs, as does logging an ingredient or recipe.

- **Log Event sheet** (`ui/log/LogEventSheet.kt`): two steps, as in the v12 prototype: a list of event types, then the chosen type's form (Back returns to the list). Reminders and Insights' log buttons open straight on their type.
- **Meal form** (`QuickMealForm.kt`): quick entry (carbohydrate required; protein, fat, other nutrients, category and notes under More details; "eaten" chips instead of a date). Its **Log from Snacks** link closes the sheet and opens the Snacks tab.
- **Snacks tab** (`ui/catalogue/CatalogueScreen.kt`): a Catalogue page whose two rows open the Ingredients and Recipes pages, each with a + in its card header, search, and a list that scrolls inside its card. An item's popup has **Log it**, Pin and Edit; Log it opens `MealLogScreen.kt` for the amount (grams, mL, a serving, or servings of a recipe), nutrition and details. Logging stores a snapshot, so edits never change logged meals.
- **Logged meals** open from History and Recent Events in `MealDetailSheet.kt`. Edit opens a quick entry in the sheet, and a meal from ingredients or a recipe on `MealLogScreen`, rescaling from the meal's own copies.

## Text and string resources

Every piece of text the app shows lives in `app/src/main/res/values/strings.xml`, grouped by screen with a comment above each group, so wording is edited in one place (and the app could be translated by adding a `values-xx` folder).

- Compose code reads text with `stringResource(R.string.…)` and `pluralStringResource(R.plurals.…)`; classes with a `Context` (workers, notifications, view models) use `getString`.
- Code without a `Context` (the event and food models, timeline builders, enums) returns `UiText` (`text/UiText.kt`): a resource id with its arguments, resolved where it's shown with `.resolve()` in Compose or `.resolve(resources)` elsewhere. Enum labels are `@StringRes` ids.
- Strings with `%1$s`, `%2$d`… are filled in by the app; keep the placeholders when rewording. Counts that change the wording ("1 event", "3 events") are `<plurals>`.
- Deliberately left in code: JSON keys, database values, stored codes and preference keys; the CSV export's columns and values (a data format); developer diagnostics such as HTTP and sync error details; date and time patterns; and number formatting (including the " · " separator, `UiText.SEPARATOR`).

## Data & sync screen

The original screen, reached from **Data & sync** at the bottom of the home screen:

- **Connect / Refresh** imports the selected inclusive date range page by page, then catches up with incremental changes. Dates use the phone's current time zone. Historical imports remain available independently of automatic collection.
- **Sync now** resumes initial collection or consumes new changes without re-reading the selected date range. It works in the foreground with read access to every collected type.
- **Load saved** queries Room without contacting Health Connect for the dates entered. Opening the screen also loads saved history, and the shown history then refreshes itself whenever saved records change.
- **Allow older history** requests extended historical access on supported devices. Granting or revoking it causes a new accessible snapshot on the next sync.
- **Enable background sync** requests background-read permission, enables persistent hourly WorkManager work, and schedules an immediate catch-up. This control appears only when Health Connect supports background reads. Enablement is stored in Room.
- **Disable background sync** cancels background work without deleting records or checkpoints.
- **Clear saved data**, followed by confirmation, disables background work and clears records (including deleted markers), samples, imports, the upload queue, and checkpoints. Health Connect remains unchanged. A later manual sync starts a new collection.

Screen state and foreground work live in `HealthViewModel`, so rotating the phone or changing theme during an import or sync no longer cancels it or clears the loaded history. Leaving Rabbit with Back still cancels foreground work; committed pages are kept. The date range and pending permission action also survive Android killing the app while the Health Connect permission screen is open.

Today's step total is a live Health Connect aggregate read after an import; it is not stored as an authoritative total. The latest heart rate comes from the local archive, which the import's catch-up sync has just updated. Local step intervals are never summed across sources.

The UI observes stored record/sample counts, records deleted at source, records waiting to upload, per-type sync phase, last successful sync, recovery warnings, background enablement, and errors from Room. These diagnostics and the shown history update during background work (history at most once a second). A previous successful timestamp remains visible during an interrupted catch-up; errors and phase indicate unfinished work.

## Incremental synchronisation

`HealthSynchronizer` coordinates `HealthRepository` (the provider), `LocalMeasurementStore` (measurements), and Room's sync tables. `SyncSource` is the small provider boundary used for deterministic failure tests. No backend transport is implemented.

Record types are listed once in `MeasurementType` (`Measurements.kt`). Its `id` is the value stored in every table and must never change. Adding a type to the enum makes the compiler point at the code that must handle it (the Health Connect record class in `HealthRepository`, the change mapping, and storage). Store a new type's values in its own child table, like `heart_rate_samples`, rather than adding columns to `health_records`. Sleep follows this rule. (`stepCount` predates it and stays where it is.) Adding a type also adds its read permission to the set Rabbit requires, so existing installs ask for the new permission before syncing again.

Heart rate and steps have separate tokens. Health Connect deletion changes carry only a record ID; a per-type token supplies the missing record type. A deletion marks the matching record ID within that type as deleted (see below); it is not removed.

For a new collection:

1. Capture and persist a changes token **before** reading the snapshot. Historical imports initialise both tokens before their first provider read.
2. Read the initial snapshot in pages of 500. Persist records, the seen-ID set, and each snapshot cursor in one transaction.
3. At the end of the snapshot, mark as deleted any live records absent from it and fully inside its safely accessible time window. Preserve boundary intervals and older inaccessible archives.
4. Replay changes from the token captured before the snapshot. This covers inserts, modifications, and deletions occurring while the snapshot/import ran.
5. Apply each changes page, its sample replacements/deletions, and the next changes token in **one Room transaction**. Only a page with `hasMore = false` advances that type's last-success timestamp.

A process restart resumes the persisted phase and cursor. A failed/cancelled transaction advances neither records nor checkpoint. A committed page is not lost even if the process dies immediately afterwards. Empty pages with continuation are followed. Repeated pagination tokens fail visibly instead of looping. A failed later page leaves earlier committed pages intact. Updates are idempotent by type, origin package, and record ID: an identical version is skipped, and older source modification times cannot overwrite newer saved versions. Each record type syncs independently; one type's failure is recorded against it and reported after the others have run, while access problems stop all types at once.

Manual imports, manual sync, background sync, and clear share a process-wide mutex. WorkManager uses the app's default process. Provider calls occur outside database transactions; local mutations and checkpoints are atomic. The original low-level `LocalMeasurementStore.save` remains a storage operation; application-level imports must go through `HealthSynchronizer.importHistory` to preserve ordering with changes and clear.

### Manual imports

`importHistory(range)` captures both change tokens, then reads each type's range with the same paged provider call as a sync snapshot (500 records per page), committing each page in its own transaction. An interrupted import keeps the pages it saved, and re-running it is cheap because unchanged records are skipped. Imports never mark records deleted: only a full sync snapshot can show that a record is gone. After the pages, the import writes a receipt and runs the normal catch-up sync.

### Deleted records and the upload queue

Records deleted at their source, whether by a Health Connect deletion change or by reconciliation after a snapshot, are kept with `deletedAt` set to when Rabbit learned of the deletion. Their values and samples are preserved; normal reads, counts, and history views exclude them. A later version of the same record (or the same version, after a reconciliation sweep) restores it.

`upload_queue` holds one row per record whose current state has not yet been uploaded: new, updated, deleted, and restored records are all queued in the same transaction as the change. Each re-queue gives the record a higher `seq`. A future uploader should read `pendingUploads`, send each record's current state (including deletions), then call `acknowledgeUpload` with the `seq` it read; a record changed in the meantime has a newer `seq` and stays queued.

### Expiry and access changes

An expired/invalid changes token starts a fresh token-before-snapshot recovery. Invalid resumed snapshot cursors similarly restart the snapshot. Repeated immediate invalidations are bounded and reported for a later retry. No destructive database reset is used.

With extended-history permission, the snapshot requests history from the Unix epoch to its captured end. Without it, Rabbit conservatively imports/reconciles the recent **29 days**, inside Health Connect's default pre-grant access allowance. Older data can still be imported manually when accessible. Regular changes accumulate data beyond this initial window; the archive does not age out.

Recovery reconciles only fully contained intervals in verified accessible coverage. The UI explicitly warns when older archived deletions cannot be verified after token expiry or restricted access. Health Connect cannot supply an expired change log, so Rabbit cannot guarantee reconstruction of inaccessible historical changes after an extended outage. Older data is retained rather than guessed to be deleted. Permission changes during snapshot reads prevent reconciliation until a fresh snapshot is started under the new access level.

References: [Health Connect synchronisation](https://developer.android.com/health-and-fitness/health-connect/sync-data), [reading data and background permissions](https://developer.android.com/health-and-fitness/health-connect/read-data).

## Background execution

`HealthSyncWorker` uses `CoroutineWorker` with unique periodic work, an immediate catch-up request, and exponential backoff for transient errors. It rechecks provider availability, both record permissions, and the background-read feature/permission before accessing Health Connect and between pages. Workers never launch permission dialogs. Revoked/unsupported access leaves a diagnostic and waits for a later periodic run or foreground action; checkpoints remain intact.

A run has an eight-minute budget. On timeout it retries from saved progress; WorkManager cancellation propagates. Manual collection also checks whether the app is still in the foreground or has permission to continue reading in the background. Work does not require a network connection because Health Connect is local.

Hourly execution is approximate, subject to Android scheduling, Doze, battery restrictions, and force-stop behaviour. WorkManager persists scheduled work across ordinary app restarts/reboots. On opening Rabbit, stored background intent is reconciled with the unique schedule. A force-stopped app must be opened again. Background permission and extended-history permission are separate.

## Storage and migration

`rabbit.db` uses Room 2.8.4 and KSP. Its schema was reset to version 1 on 17 October 2026 (replacing `rabbit-health.db`, versions 1–6, which the app deletes on first launch; Health Connect sync then re-reads everything). It holds the Health Connect archive (`health_records`, heart-rate samples, sleep sessions and stages, exercise sessions, import receipts), sync checkpoints, the `upload_queue`, and logged events in one table per type (`event_insulin`, `event_ketones`, `event_moods`, `event_illness`, `event_notes`). Saving an event queues it for upload (kind `event`) in the same transaction. Drinks and activity logged in Rabbit are not events: they're written to Health Connect as manual entries and come back through sync into `health_records`; until then they wait in the `health_writes` outbox (`health/write/ManualHealthLog.kt`). Version 2 (`MIGRATION_1_2`) moved the old `event_water` and `event_activity` rows into that outbox. Version 4 (`MIGRATION_3_4`) adds the food database (`foods`, `saved_meals`, `meal_entries`; see `food/`): meal entries are nutrition snapshots (each item keeps a copy of its food's nutrition and servings, and totals are stored), and the old `event_meals` rows became quick meal entries with the same IDs, re-queued for upload as kind `meal_entry`. Events from the old `events.json` file are imported once and the file is renamed `events.json.imported`. Exported schemas under `app/schemas/` are part of the source; every future version needs an explicit migration in `RabbitDatabase.ALL_MIGRATIONS`. There is no destructive fallback.

Records preserve IDs, source package, last modification, client ID/version, recording method, device information, original intervals, nullable offsets, and every heart-rate sample. Seconds and nanoseconds are stored separately, avoiding truncation. Sample ordinal preserves original order and multiple samples at identical timestamps. Local queries use half-open interval overlap and return original records whole. Missing time-zone offsets remain null.

Backups and device transfer exclude databases, including WorkManager state. Android app-private storage protects access; there is no additional database-level encryption. Revoking permissions stops reads but does not erase saved records. Clearing app storage or uninstalling removes local data.

## Validation

```powershell
./gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:lintDebug
```

Device tests use synthetic records, fake provider responses, and isolated databases. They cover import/change races, page-by-page imports (a later failed page keeps earlier pages; repeated page tokens fail), repeated sync, updates and sample replacement, deleted markers and type isolation, restoring a swept record from a replayed change, one type failing while the other syncs, interrupted change and snapshot pagination, rollback of records plus checkpoint, cancellation, expired-token reconciliation, permission denial, clearing, the upload queue's acknowledgement rule, persistence across reopening, and migration from version 1 to the current version. JVM unit tests cover model mapping, ranges, and the stability of `MeasurementType` ids.

JVM tests also cover sleep mapping and stage values, the glucose trend, the resting-heart-rate estimate, last night's sleep selection, and home-screen text formatting; device tests cover sleep round-trips, sleep sync and deletion, and migration from version 1 to 4.

After building a new database version, Room exports `app/schemas/.../<version>.json`; commit it with the source.

On this Windows environment, stray quotes in inherited PATH caused the JVM runner to fail before tests started. The process-only verification workaround is:

```powershell
$env:Path = $env:Path.Replace('"', '')
./gradlew.bat :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:lintDebug --no-daemon --max-workers=2
```

Real-provider checks still require granting permissions in Rabbit: run initial sync, change/delete a provider record, sync again, restart, enable background reads, and verify diagnostics after a scheduled run. Test denial/revocation and an unsupported Health Connect device separately. Automated tests do not read or alter personal Health Connect data.

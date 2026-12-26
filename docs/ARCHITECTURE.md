# Architecture

Hikari (`cafe.miafetta.hikari`, `compileSdk = 36.1`, `targetSdk = 36`, `minSdk = 31`) is organized around a compact set of Android components with explicit cancellation, atomic settings snapshots, and fail-closed credential handling:

- `HikariApplication`: Applies Material You dynamic colors to activities (`DynamicColors.applyToActivitiesIfAvailable`).
- `MainActivity`: Displays Shizuku status, sync controls, manual upload status (`WorkManager` `LiveData`), and upload preview. Uses a dedicated `previewExecutor` with monotonic request sequence and `UploadCancellationToken` guards so late results never overwrite newer refreshes or stricter privacy state. Automatically refreshes on first-time authorization, immediately applies privacy/filter updates on `onResume()`, and clears sensitive values when private mode is enabled or Shizuku is unavailable.
- `SettingsActivity`: Manages Shizuku authorization and configuration with independent persistence boundaries: privacy mode and foreground filter (mode + packages via `ActivityResultContracts.StartActivityForResult`) persist immediately; upload interval and display delay validate and save independently within bounds; connection URL and token are edited as drafts and committed atomically via **Save connection** with a discard confirmation dialog on exit. Resolves package labels off the main thread with generation/lifecycle guards.
- `AppPickerActivity`: Loads installed apps on a managed `ExecutorService` using a UI-thread snapshot of initial selections, preserves selections and filters across configuration changes, renders previously selected uninstalled packages so they can be removed, shows explicit empty/error states, and always dismisses its loading dialog on completion, failure, or destruction.
- `AppSettings` serializes access to `SettingsSnapshot` under one lock. It copies an allowlist of ordinary preferences from `hikari_settings` to `hikari_preferences`. One synchronous commit to `hikari_connection` records the URL, token state, migration marker and `connectionVersion`. Cleanup of legacy credentials waits for that commit. Failure restores the previous in-memory values and prevents uploads during incomplete migration. Backup and device transfer exclude both credential-bearing files and their `.bak` copies. `configVersion` combines the ordinary and connection counters. `privacyVersion` tracks changes to private mode and foreground filters.
- Before writing a privacy change, `AppSettings` removes the empty `privacy/saved` file under `noBackupFilesDir`. If the write fails or the process stops before the file is recreated, the existing directory without its approval file blocks collection and upload. Only explicit confirmation of the complete privacy configuration can clear that state. No credentials or app names go into the file.
- `TokenCipher` / `AndroidKeystoreTokenCipher`: Encapsulates Android Keystore AES-256-GCM encryption/decryption (`v1:<iv>:<ciphertext>`) with synchronized key management and strict payload validation.
- `UploadCancellationToken`: Thread-safe idempotent cancellation token (`isCancelled`, `cancel()`, `onCancel`) shared across shell execution, status collection, preview refreshes, WorkManager stops, and foreground service shutdown.
- `ShizukuShell`: Centralizes `ShizukuStatus` (`AUTHORIZED`, `NEEDS_PERMISSION`, `UNAVAILABLE`) and executes `IShizukuService` shell commands with immediate stdin close, concurrent bounded stdout/stderr draining (`131,072` chars per stream) before `waitForTimeout`, cancellation hook, and descriptor/process cleanup in `finally`.
- `DeviceStatusCollector` / `DeviceStatusSnapshot`: Executes the six Shizuku status commands in parallel under a shared total deadline (`12s`), short-circuiting all shell commands when `settings.privateMode` is enabled. Applies `SettingsSnapshot` privacy and foreground filter rules (null-safe on unextracted packages) and emits up to 7 JSON keys, omitting null optional foreground keys rather than serializing JSON `null`.
- `StatusUploader` validates the URL, token, connection version and Shizuku access. It applies current privacy settings before serialization. An OkHttp network interceptor checks privacy and connection versions, URL, token and permission again after connection setup. Each attempt uses a one-shot request body to prevent a second POST on `503` with `Retry-After: 0`. Redirects and automatic connection retries are disabled.
- `StatusWorker` runs `PhoneStatusUploadNow` and binds `onStopped()` to `UploadCancellationToken`. Missing or stale `KEY_ENQUEUED_CONNECTION_VERSION` values invalidate queued uploads. Attempts beyond the initial run and two retries stop before collection. Output includes `KEY_RESULT_MESSAGE`, `KEY_RESULT_CATEGORY` and `KEY_FINISHED_AT_MILLIS`.
- `StatusSyncService`: Runs the `specialUse` foreground sync loop with `runningState: LiveData<Boolean>`, generation-guarded loop control (`syncGeneration`), `activeToken` cancellation on stop/destroy, bounded `120s` `PARTIAL_WAKE_LOCK` scoped strictly to PowerKeeper and active uploads, synchronized anti-zombie notification updates, dynamic interval re-reading, and persisted `auto_sync_enabled` checks on `START_STICKY` null-intent restarts.
- `StatusSyncPowerKeeper`: Serializes best-effort Shizuku `deviceidle` and `appops` commands with a `60s` cooldown and cancellation support.
- `AppToast`: Centralizes short/long toast notifications.

## Sync Flow

### Manual upload

1. `MainActivity` checks Shizuku authorization, valid server URL, and readable token status, then enqueues `PhoneStatusUploadNow` (`ExistingWorkPolicy.REPLACE`) with `NetworkType.CONNECTED`, `30s` exponential backoff, and `KEY_ENQUEUED_CONNECTION_VERSION`.
2. `MainActivity` observes `WorkManager` `LiveData` for `PhoneStatusUploadNow` to render job status and show **Cancel manual upload** while active.
3. A transient failure (`408`, `429`, `5xx`, network I/O or call timeout) returns `Result.retry()` while `runAttemptCount < 2`. Cancellation, permanent errors and exhausted retries terminate the job. The Worker receives a zero-based attempt count. `WorkInfo` for a running job already includes the current attempt.

### Automatic sync

1. On Android 13 or later, `MainActivity` ensures `POST_NOTIFICATIONS` permission, verifies a valid server URL and readable token, cancels the legacy periodic job `PhoneStatusUpdate`, and starts `StatusSyncService` (without directly invoking `StatusSyncPowerKeeper`).
2. `StatusSyncService.start` records the request before starting the foreground service. `onStartCommand` checks that flag on both explicit starts and sticky restarts, so a late start after a stop cannot re-enable sync.
3. Under a bounded `120s` partial wake lock, the loop runs `StatusSyncPowerKeeper` once (respecting its `60s` cooldown) and then runs `StatusUploader.upload(...)` on each cycle, releasing the wake lock before sleeping.
4. Sleep intervals are measured from upload start and re-read `uploadIntervalMinutes` every 5-second sleep chunk.
5. The home button and notification action both invalidate the active sync generation and cancel its token immediately, before waiting for service destruction. They release the wake lock, remove the notification and disable automatic restart. Manual work and system keep-alive adjustments remain independent.

## Source Layout

```text
app/src/main/java/cafe/miafetta/hikari/   # Kotlin application sources
app/src/main/res/                         # Layouts, Material 3 styles, drawables, strings
app/src/main/res/xml/                     # data_extraction_rules.xml and backup_rules.xml
app/src/test/java/cafe/miafetta/hikari/   # JUnit 4 + Robolectric unit tests
app/src/test/resources/                   # robolectric.properties (sdk=34)
tools/                                    # Local PowerShell 7 release verification & publish scripts
```

# Architecture

Hikari (`cafe.miafetta.hikari`, `compileSdk = 36.1`, `targetSdk = 36`, `minSdk = 31`) is organized around a compact set of Android components with explicit cancellation, atomic settings snapshots, and fail-closed credential handling:

- `HikariApplication`: Applies Material You dynamic colors to activities (`DynamicColors.applyToActivitiesIfAvailable`).
- `MainActivity`: Displays Shizuku status, sync controls, manual upload status (`WorkManager` `LiveData`), and upload preview. Uses a dedicated `previewExecutor` with monotonic request sequence and `UploadCancellationToken` guards so late results never overwrite newer refreshes or stricter privacy state. Automatically refreshes on first-time authorization, immediately applies privacy/filter updates on `onResume()`, and clears sensitive values when private mode is enabled or Shizuku is unavailable.
- `SettingsActivity`: Manages Shizuku authorization and configuration with independent persistence boundaries: privacy mode and foreground filter (mode + packages via `ActivityResultContracts.StartActivityForResult`) persist immediately; upload interval and display delay validate and save independently within bounds; connection URL and token are edited as drafts and committed atomically via **Save connection** with a discard confirmation dialog on exit. Resolves package labels off the main thread with generation/lifecycle guards.
- `AppPickerActivity`: Loads installed apps on a managed `ExecutorService` using a UI-thread snapshot of initial selections, preserves selections and filters across configuration changes, renders previously selected uninstalled packages so they can be removed, shows explicit empty/error states, and always dismisses its loading dialog on completion, failure, or destruction.
- `AppSettings`: Synchronizes reads and synchronous `commit = true` writes under an internal lock, returning an immutable `SettingsSnapshot` with monotonic `configVersion`, `connectionVersion`, and `privacyVersion` counters plus `TokenStatus` (`EMPTY`, `READY`, `LEGACY_PLAINTEXT`, `UNREADABLE`). Splits non-sensitive preferences (`hikari_settings`) from backup/transfer-excluded connection credentials (`hikari_connection`), handles idempotent legacy migration, and provides OkHttp-backed URL validation helpers.
- `TokenCipher` / `AndroidKeystoreTokenCipher`: Encapsulates Android Keystore AES-256-GCM encryption/decryption (`v1:<iv>:<ciphertext>`) with synchronized key management and strict payload validation.
- `UploadCancellationToken`: Thread-safe idempotent cancellation token (`isCancelled`, `cancel()`, `onCancel`) shared across shell execution, status collection, preview refreshes, WorkManager stops, and foreground service shutdown.
- `ShizukuShell`: Centralizes `ShizukuStatus` (`AUTHORIZED`, `NEEDS_PERMISSION`, `UNAVAILABLE`) and executes `IShizukuService` shell commands with immediate stdin close, concurrent bounded stdout/stderr draining (`131,072` chars per stream) before `waitForTimeout`, cancellation hook, and descriptor/process cleanup in `finally`.
- `DeviceStatusCollector` / `DeviceStatusSnapshot`: Executes the six Shizuku status commands in parallel under a shared total deadline (`12s`), short-circuiting all shell commands when `settings.privateMode` is enabled. Applies `SettingsSnapshot` privacy and foreground filter rules (null-safe on unextracted packages) and emits up to 7 JSON keys, omitting null optional foreground keys rather than serializing JSON `null`.
- `StatusUploader`: Uses a hardened `OkHttpClient` (`followRedirects(false)`, `followSslRedirects(false)`, `retryOnConnectionFailure(false)`, explicit connect/write/read/call timeouts). Verifies Shizuku status, valid URL, `TokenStatus != UNREADABLE`, and `expectedConnectionVersion` before collection and again right before POST, re-applying the latest privacy settings prior to serialization and returning non-leaking categorized `StatusUploadResult` values.
- `StatusWorker`: Executes manual uploads (`PhoneStatusUploadNow`), wires `onStopped()` to `UploadCancellationToken`, enforces `KEY_ENQUEUED_CONNECTION_VERSION` expiry (while supporting legacy jobs without the key), bounds retries to `MAX_RETRY_ATTEMPTS = 2` (3 total attempts), and emits structured output metadata (`KEY_RESULT_MESSAGE`, `KEY_RESULT_CATEGORY`, `KEY_FINISHED_AT_MILLIS`).
- `StatusSyncService`: Runs the `specialUse` foreground sync loop with `runningState: LiveData<Boolean>`, generation-guarded loop control (`syncGeneration`), `activeToken` cancellation on stop/destroy, bounded `120s` `PARTIAL_WAKE_LOCK` scoped strictly to PowerKeeper and active uploads, synchronized anti-zombie notification updates, dynamic interval re-reading, and persisted `auto_sync_enabled` checks on `START_STICKY` null-intent restarts.
- `StatusSyncPowerKeeper`: Serializes best-effort Shizuku `deviceidle` and `appops` commands with a `60s` cooldown and cancellation support.
- `AppToast`: Centralizes short/long toast notifications.

## Sync Flow

### Manual upload

1. `MainActivity` checks Shizuku authorization, valid server URL, and readable token status, then enqueues `PhoneStatusUploadNow` (`ExistingWorkPolicy.REPLACE`) with `NetworkType.CONNECTED`, `30s` exponential backoff, and `KEY_ENQUEUED_CONNECTION_VERSION`.
2. `MainActivity` observes `WorkManager` `LiveData` for `PhoneStatusUploadNow` to render job status and show **Cancel manual upload** while active.
3. `StatusWorker` runs `StatusUploader.upload(...)` with a cancellation token bound to `onStopped()`. Transient failures (`408`, `429`, `5xx`, network I/O) return `Result.retry()` while `runAttemptCount < 2`; permanent failures (`3xx` redirect, `401`/`403`, other `4xx`, TLS error, invalid config, unreadable token, superseded connection version, cancelled) or exhausted retries return `Result.failure(...)` with structured output data.

### Automatic sync

1. On Android 13 or later, `MainActivity` ensures `POST_NOTIFICATIONS` permission, verifies a valid server URL and readable token, cancels the legacy periodic job `PhoneStatusUpdate`, and starts `StatusSyncService` (without directly invoking `StatusSyncPowerKeeper`).
2. `StatusSyncService` persists `auto_sync_enabled = true`, enters the foreground with `ic_hikari_status`, and starts a generation-tracked single-threaded sync loop.
3. Under a bounded `120s` partial wake lock, the loop runs `StatusSyncPowerKeeper` once (respecting its `60s` cooldown) and then runs `StatusUploader.upload(...)` on each cycle, releasing the wake lock before sleeping.
4. Sleep intervals are measured from upload start and re-read `uploadIntervalMinutes` every 5-second sleep chunk.
5. Stopping sync from the main screen (`stopService`) or notification (`ACTION_STOP`) persists `auto_sync_enabled = false`, increments `syncGeneration`, cancels the active `UploadCancellationToken`, releases the wake lock, removes the foreground notification, and updates `runningState` without touching `PhoneStatusUploadNow` or reverting system keep-alive commands.

## Source Layout

```text
app/src/main/java/cafe/miafetta/hikari/   # Kotlin application sources
app/src/main/res/                         # Layouts, Material 3 styles, drawables, strings
app/src/main/res/xml/                     # data_extraction_rules.xml and backup_rules.xml
app/src/test/java/cafe/miafetta/hikari/   # JUnit 4 + Robolectric unit tests
app/src/test/resources/                   # robolectric.properties (sdk=34)
tools/                                    # Local PowerShell 7 release verification & publish scripts
```

# Architecture

Hikari (`cafe.miafetta.hikari`, `compileSdk = 36.1`, `targetSdk = 36`, `minSdk = 31`) is organized around a small set of Android components:

- `HikariApplication` applies Material You dynamic colors to activities (`DynamicColors.applyToActivitiesIfAvailable`).
- `MainActivity` collects a preview on creation if authorized or on manual refresh. It summarizes battery output and truncates long display values at 360 characters. Resuming from Settings updates the controls without collecting a new sample.
- `SettingsActivity` manages Shizuku authorization and auto-saves the server, token, upload interval, display delay, private mode, and app filter together. An input error blocks the entire save.
- `AppPickerActivity` reads installed apps asynchronously with a loading dialog and lets the user pick packages for blacklist or whitelist filtering.
- `StatusSyncService` runs the long-lived `specialUse` foreground sync loop with a `PARTIAL_WAKE_LOCK` and ongoing notification.
- `StatusSyncPowerKeeper` attempts to run best-effort Shizuku `deviceidle` whitelist and `appops` commands to relax background restrictions.
- `StatusWorker` runs manual uploads as unique one-time WorkManager jobs with `NetworkType.CONNECTED`.
- `StatusUploader` checks Shizuku access and the saved URL on each attempt, collects fresh data, applies saved privacy settings, and uses OkHttp to POST JSON to the full configured URL. A nonblank token adds a Bearer header. The client appends no path and uses OkHttp's default redirect handling, which may involve another host.
- `DeviceStatusCollector` executes six Shizuku shell commands in parallel (full output for model/battery/network, `grep`-filtered output for Wi-Fi/location, and local `grep`-filtered window parsing for foreground package and app label), applies private mode and foreground filter rules, and builds a JSON payload of up to 7 fields (omitting null foreground app keys rather than emitting JSON `null`).
- `AppSettings` stores local preferences in app-private `SharedPreferences` (`hikari_settings`) without additional encryption. There is no explicit exclusion from system backup or device transfer.
- `ShizukuShell` executes shell commands through `IShizukuService` with timeouts.
- `AppToast` centralizes short/long toast notifications.

## Sync Flow

### Manual upload

`MainActivity` queues `PhoneStatusUploadNow` with `ExistingWorkPolicy.REPLACE`. A new job replaces unfinished work with the same name. Work waits for a network connection. Missing Shizuku access or a blank URL returns `Result.failure()`. An unsuccessful HTTP response or caught exception during collection or upload returns `Result.retry()`. A retry repeats the checks and uses the settings and device state at execution time.

### Automatic sync

1. On Android 13 or later, the main screen requests `POST_NOTIFICATIONS` if needed and waits for authorization before starting sync.
2. `MainActivity` cancels the legacy periodic job `PhoneStatusUpdate`, starts a background thread for `StatusSyncPowerKeeper`, and starts `StatusSyncService` without waiting for that thread.
3. The service enters the foreground with the `ic_hikari_status` notification icon, acquires a partial wake lock, and calls `StatusSyncPowerKeeper` before the single-threaded upload loop. Both callers may attempt `deviceidle` and `appops` changes. Success is not guaranteed.
4. Each iteration collects fresh status for upload. The next interval is measured from the start of the current attempt.
5. Stopping sync from the notification or main screen ends the service and releases the wake lock. It neither reverses system adjustments nor cancels queued manual uploads.

## Source Layout

```text
app/src/main/java/cafe/miafetta/hikari/
```

Android resources live under `app/src/main/res/`.

Local test source directories (`app/src/test`, `app/src/androidTest`) are omitted until the project has active automated tests.

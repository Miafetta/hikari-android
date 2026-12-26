# Usage

## Requirements

- Android 12 (API 31) or later
- [Shizuku](https://shizuku.rikka.app/) installed, running, and authorized for Hikari (`cafe.miafetta.hikari`)
- An HTTP/HTTPS server endpoint that accepts Hikari's JSON `POST` payload (for example, [Hikari API](https://github.com/Miafetta/hikari-api))
- Notification permission on Android 13 (API 33) or later if you use automatic foreground sync

## Configure the App

1. Open **Settings** from the top-right button on the main screen.
2. Under **Shizuku authorization**, grant Shizuku permission to Hikari.
3. Under **Connection & authentication**:
   - Enter the full **Server API URL** (`http://` or `https://`; HTTPS is recommended; plain `http://` displays a cleartext transmission warning in Settings). Blank is allowed to clear the saved URL, though uploads require a valid URL.
   - Enter an **Upload token** (Bearer token) according to your server setup. The client allows leaving the token blank, but a valid token is required if the server enforces authentication (for example, `auth.require_upload_token: true` in Hikari API's default config).
   - Review both fields before tapping **Save connection** (保存连接配置). When switching servers, replace or clear the previous token as appropriate. Saving commits the URL and the token shown in the form together. If saving fails, the draft remains available for another attempt.
4. Under **Upload policy**, set:
   - **Upload interval (minutes)**: integer between `1` and `10080` (default `15`). Validates and saves independently on change; invalid input shows an inline error and keeps the previous valid saved value.
   - **Display delay (minutes)**: integer between `0` and `10080` (default `0`). Validates and saves independently on change. As noted by its helper text, this setting **only appends a local label beside the home preview refresh timestamp**; it does **not** delay raw status uploads and is never sent to the server.
5. Under **Privacy (Private mode)**, toggle whether to replace all 7 status fields with `"none"`. This saves immediately and independently, even if the URL or numeric inputs contain draft errors.
6. Under **Foreground app filter**, choose **Off**, **Blacklist**, or **Whitelist**. Mode switches, package picker selections, and **Clear list** all save immediately and independently. **An empty blacklist or whitelist hides nothing**—Settings displays an explicit warning whenever Blacklist or Whitelist is selected with an empty package list.

If a privacy write fails or is interrupted, Hikari hides the preview and blocks uploads across restarts. Review the private mode switch, foreground filter and selected apps, then tap **Confirm and save privacy settings again** (确认并重新保存隐私设置). After a restart, the controls may show the previously saved values. Reapply any missing changes before confirming. Automatic sync can resume on its next cycle. Resubmit failed manual jobs.

When leaving Settings, you can discard a connection draft or invalid interval or delay without changing the saved privacy policy. Discarding a draft cannot lift a pending privacy block.

When opening the app picker to manage foreground filter packages, Hikari loads installed apps asynchronously on a background executor and displays a loading dialog until ready (or dismisses it and shows an error state if loading fails). You can search by app name or package name, toggle system components, and see or remove previously selected packages that have since been uninstalled. Selections and search filters survive screen rotation. The installed app list is only read locally and is never uploaded.

## Preview vs. Actual Upload

- **Upload preview (`MainActivity`)**:
  - Automatically refreshes on return from Settings after first-time Shizuku authorization (or after turning private mode back off).
  - Immediately updates the displayed preview on resume when privacy or filter settings change: turning private mode on purges cached sensitive fields and renders `"none"` without running shell commands; tightening a blacklist/whitelist hides matching foreground apps immediately and labels the timestamp as updated from current settings.
  - Immediately purges displayed sensitive fields when Shizuku is stopped or permission is revoked on resume.
  - Summarizes battery output into level, status, temperature, and power source lines, truncates values longer than 360 characters with `...`, and clearly distinguishes omitted foreground fields from `"none"`.
  - Uses sequence/cancellation guards so an older overlapping refresh or mid-flight collection can never overwrite newer preview data or stricter privacy settings.
- **Manual upload ("Upload now")**:
  - Requires Shizuku authorization, a valid non-blank server URL, and a readable upload token (if configured).
  - Enqueues a unique `WorkManager` job (`PhoneStatusUploadNow`, `ExistingWorkPolicy.REPLACE`) with `NetworkType.CONNECTED`, exponential backoff (`30s` initial), and the enqueued `connectionVersion`. If that version is missing or no longer matches, the job ends without uploading. Confirm the destination and tap **Upload now** again.
  - The sync card displays live manual upload state (queued, running, retrying `X/3`, succeeded with timestamp, failed with readable reason, or cancelled) and exposes **Cancel manual upload** while active. Cancelling manual upload does **not** stop automatic sync and cannot recall requests already transmitted.
- **Automatic sync**:
  - Runs in `StatusSyncService`, completely decoupled from `PhoneStatusUploadNow`. Stopping automatic sync cancels any in-flight automatic upload immediately, but does **not** cancel queued manual uploads. A network timeout reports a failed cycle. The service continues on its normal schedule.

Both manual uploads and automatic sync collect fresh state via `DeviceStatusCollector.collect(settings, cancellationToken)` (except when private mode is enabled, which skips all 6 shell commands) and send un-summarized, un-truncated values.

## Data Collection and Upload Payload

In normal mode, Hikari runs six Shizuku shell commands in parallel under a shared total deadline (`12s`, bounded per-stream stdout/stderr draining up to 131,072 chars to prevent pipe deadlocks):

| Source / Output Type | Shell Command | Upload Handling |
| --- | --- | --- |
| Full command output | `getprop ro.product.model` | Uploaded as `model` |
| Full command output | `dumpsys battery` | Uploaded as `battery_raw` (summarized only in preview) |
| Full command output | `getprop gsm.network.type` | Uploaded as `net_raw` |
| Shell-filtered raw text | `cmd wifi status \| grep -E 'Wifi is connected\|WifiInfo'` | Uploaded as `wifi_raw` (not the full `cmd wifi status` dump) |
| Shell-filtered raw text | `dumpsys location \| grep -A 1 'last location'` | Uploaded as `location_raw` (not the full `dumpsys location` dump) |
| Client-parsed local data | `dumpsys window \| grep -E 'mCurrentFocus\|mFocusedApp\|mFocusedWindow'` | Raw window lines are **not** uploaded; regex extracts `current_app_package` and `PackageManager` resolves `current_app_name` locally |

When **Private mode** is enabled, Hikari skips all six Shizuku shell commands completely (avoiding unnecessary reads of location, Wi-Fi, window focus, battery, model, and cellular state) and constructs the 7-field `"none"` snapshot directly.

Any further parsing, device/network aliasing, or location coarsening is performed by the server (such as Hikari API), not by the Android client.

Example upload payload when all fields are available (fictional placeholder data):

```json
{
  "model": "EXAMPLE_MODEL",
  "battery_raw": "Current Battery Service state:\n  level: 85\n  status: 3",
  "wifi_raw": "Wifi is connected to \"ExampleWiFi\"",
  "net_raw": "LTE,NR",
  "location_raw": "last location=Location[fused 0.000000,0.000000 hAcc=10]",
  "current_app_package": "com.example.demo",
  "current_app_name": "Example App"
}
```

### JSON Field Count and Value Semantics

The upload JSON contains **up to 7 status fields**. Hikari explicitly omits null optional foreground keys rather than emitting JSON `null`, distinguishing **key omission** from the literal string **`"none"`**:

- **Base 5 fields (`model`, `battery_raw`, `wifi_raw`, `net_raw`, `location_raw`)**: Always present as strings (if a Shizuku command times out, fails, or produces no output, a fallback status string is included).
- **Normal mode (private mode off, and foreground app not hidden)**:
  - If no foreground package name can be extracted (`currentAppPackage == null`), both `current_app_package` and `current_app_name` keys are **omitted** (5 keys sent).
  - If a foreground package name is extracted, but `PackageManager` cannot resolve a non-blank app label (`currentAppName == null`), `current_app_package` is included while `current_app_name` is **omitted** (6 keys sent).
  - When both package name and label resolve, all 7 keys are included.
- **Private mode enabled**:
  - Hikari skips shell collection and still sends the HTTP `POST` request with all 7 keys set to the literal string `"none"`.
- **Foreground app filter (Blacklist / Whitelist, non-private mode)**:
  - Only affects `current_app_package` and `current_app_name`; the other 5 fields remain unaffected.
  - **Empty package list**: Neither blacklist nor whitelist hides anything (behaves the same as filter off).
  - **Non-empty package list when the hide condition matches** (blacklist matches the extracted package, or whitelist does not contain the extracted package—including when extraction fails): both `current_app_package` and `current_app_name` are set to `"none"`.
  - **Non-empty package list when the hide condition does not match**: Follows normal mode rules (in blacklist mode, an unextracted package omits both foreground keys; an unresolvable label omits `current_app_name`).

## Server API and Network Transport

Hikari sends a JSON `POST` directly to the exact **Server API URL** saved in Settings without appending a path. For [Hikari API](https://github.com/Miafetta/hikari-api), the default upload route is `/hikari/upload`.

```http
POST https://status.example.com/hikari/upload HTTP/1.1
Content-Type: application/json; charset=utf-8
Authorization: Bearer example-upload-token
```

Transport and retry rules:

- **Optional Bearer header**: Included only when a non-blank upload token is configured.
- **Redirects disabled**: OkHttp is configured with `followRedirects(false)`, `followSslRedirects(false)`, and `retryOnConnectionFailure(false)` with explicit timeouts (`15s` connect/write, `20s` read, `30s` call). Any `3xx` response fails immediately as non-retryable without forwarding payloads to another host or downgrading HTTPS to HTTP.
- **HTTP & error classification**:
  - `2xx`: success.
  - `408`, `429`, `5xx`, network errors and call timeouts allow up to three manual attempts with exponential backoff. A `503` response with `Retry-After: 0` cannot cause an extra POST within one attempt.
  - `3xx` redirects, `401`/`403` auth errors, other `4xx` client errors, TLS certificate validation failures, invalid configuration, unreadable token, and superseded/cancelled jobs: permanent non-retryable failures.
- **Changes during upload** — The uploader checks the connection version before and after collection and applies current privacy settings when building the JSON. After connection setup, a final check rejects changes to the destination, token, privacy settings or Shizuku authorization before sending headers. Changes cannot recall data already sent.
- **Plain HTTP warning**: Trusted-LAN `http://` remains supported, and Settings warns when an `http://` URL is entered or saved; HTTPS is recommended for untrusted networks.

## Local Credential Storage and Backup Exclusion

- `hikari_preferences` holds the interval, display delay, private mode, foreground filter, sync preference and ordinary settings counters. These preferences are eligible for backup.
- The URL, token state and connection version are saved together in `hikari_connection`. Cloud backup and device transfer exclude `hikari_connection.xml`, `hikari_settings.xml` and both `.bak` files, including during migration.
- On upgrade from `v2.0.2`, Hikari copies only known ordinary settings to `hikari_preferences`. It removes the old URL and token from `hikari_settings` after the connection commit succeeds. A failed migration blocks uploads and preserves the original credentials for another attempt.
- Non-blank upload tokens are encrypted with Android Keystore AES-256-GCM (`v1:<iv>:<ciphertext>`) after a round-trip verify check. If Keystore is unavailable on a device, Hikari falls back to `hikari_connection` private storage (still backup-excluded) and automatically upgrades to Keystore encryption once available.
- **Fail-closed protection**: If a previously configured token cannot be decrypted (e.g., Keystore key invalidated or ciphertext corrupted), `tokenStatus` becomes `UNREADABLE`. Both `StatusUploader` and `MainActivity` block uploads rather than downgrading to anonymous requests, and Settings highlights the token field so you can save a replacement token or explicitly save a blank token to clear it.

## Automatic Sync and Background Keep-Alive

Automatic sync runs in a `specialUse` foreground service (`StatusSyncService`) that posts an ongoing low-priority notification and uploads on the configured interval (re-reading the interval dynamically during sleep chunks).

- On Android 13 (API 33) and later, Hikari requests `POST_NOTIFICATIONS` before starting the foreground service.
- `StatusSyncService` acquires a bounded `PARTIAL_WAKE_LOCK` (`120s` timeout) **only** while executing `StatusSyncPowerKeeper` and active upload cycles, releasing it in `finally` before sleeping between intervals.
- `StatusSyncService` persists `auto_sync_enabled` so an Android `START_STICKY` null-intent restart stops cleanly if automatic sync was already turned off.
- `StatusSyncPowerKeeper` is invoked exclusively by `StatusSyncService` (serialized with a `60s` cooldown and cancellation support) and attempts the following best-effort Shizuku commands; whether they take effect depends on the device and permissions:

```text
cmd deviceidle whitelist +cafe.miafetta.hikari
dumpsys deviceidle whitelist +cafe.miafetta.hikari
cmd appops set cafe.miafetta.hikari RUN_ANY_IN_BACKGROUND allow
cmd appops set cafe.miafetta.hikari RUN_IN_BACKGROUND allow
cmd appops set cafe.miafetta.hikari START_FOREGROUND allow
cmd appops set cafe.miafetta.hikari WAKE_LOCK allow
```

Stopping automatic sync from the notification or main screen cancels any in-flight automatic upload, removes the foreground notification without reposting a late zombie notification, and releases the wake lock. It does not automatically revert these `deviceidle` or `appops` changes and does not cancel queued manual uploads.

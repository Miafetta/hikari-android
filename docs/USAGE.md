# Usage

## Requirements

- Android 12 (API 31) or later
- [Shizuku](https://shizuku.rikka.app/) installed, running, and authorized for Hikari (`cafe.miafetta.hikari`)
- An HTTP/HTTPS server endpoint that accepts Hikari's JSON `POST` payload (for example, [Hikari API](https://github.com/Miafetta/hikari-api))
- Notification permission on Android 13 (API 33) or later if you use automatic foreground sync

## Configure the App

1. If sensitive data is involved, stop automatic sync before making changes. Open **Settings** from the top-right button on the main screen. A queued manual upload may still run.
2. Under **Shizuku authorization**, grant Shizuku permission to Hikari.
3. Under **Connection & authentication**, enter the full **Server API URL** (`http://` or `https://`; HTTPS is recommended) and configure an **Upload token** (Bearer token) according to your server setup. The client allows leaving the token blank, but a valid token is required if the server enforces authentication (for example, `auth.require_upload_token: true` in Hikari API's default config).
4. Under **Upload policy**, set:
   - **Upload interval (minutes)**: positive integer, default `15` minutes (minimum `1` minute).
   - **Display delay (minutes)**: `0` or greater, default `0`. This setting is currently saved locally and shown only as a label beside the preview refresh timestamp; it does **not** delay raw status uploads and is not sent to the server.
5. Under **Privacy (Private mode)**, toggle whether to replace all status fields with `"none"`.
6. Under **Foreground app filter**, choose **Off**, **Blacklist**, or **Whitelist**. In either list mode, tap **Add app** to select packages. **An empty blacklist or whitelist hides nothing.**

Check for inline errors before leaving Settings. Each edit saves the settings as a group. A malformed nonblank URL, a nonpositive upload interval, or an invalid display delay blocks the entire save, including changes to private mode and filters. Previously saved values remain in effect. A blank URL can be saved, but uploads require a server address.

When opening the app picker to manage foreground filter packages, Hikari loads installed apps asynchronously and displays a loading dialog until the list is ready. You can search by app name or package name and optionally toggle showing system components. The installed app list is only read locally and is never uploaded.

## Preview vs. Actual Upload

After changing settings or granting Shizuku access for the first time, return to the main screen and tap **Refresh current data** (刷新当前数据). Returning alone does not start a new collection, so you may see the previous sample or a waiting message. Check the refreshed sample and privacy filters before uploading.

- **Upload preview**: `MainActivity` collects a sample on creation if already authorized, or when you tap Refresh. It displays the result of `toUploadPreview(context)`.
  - Battery output is summarized into level, status, temperature, and power source lines for readability.
  - Other text values longer than 360 characters are truncated in the preview with `...`.
  - Dynamic values (such as the current foreground app, which is typically Hikari itself while viewing the preview) reflect the moment the preview was refreshed.
- **Manual upload ("Upload now")**: With Shizuku running and authorized, each tap enqueues one `WorkManager` job (`PhoneStatusUploadNow`). A new job replaces unfinished work with the same name. It waits for connectivity if offline. One job may make multiple attempts.
- **Automatic sync**: `StatusSyncService` runs a separate foreground loop. Stopping it on the main screen or from the notification does not cancel pending manual uploads.

For each manual attempt, including retries, `StatusWorker` calls `StatusUploader.upload(context)`. Missing Shizuku access or a blank server URL ends the job without retry. An unsuccessful HTTP response or a caught exception during collection or upload requests a retry through WorkManager.

Manual attempts and automatic sync read the current saved configuration at execution time. Once the initial checks pass, they collect a fresh sample with `DeviceStatusCollector.collect()`.

- Battery output and other fields are sent without the preview's summary or length limit, subject to the privacy rules below.
- Dynamic fields such as the current foreground app may differ between preview and upload.
- Both preview and upload pass through the same privacy mode and foreground app filter logic.

## Data Collection and Upload Payload

Hikari runs six Shizuku shell commands in parallel (`DeviceStatusCollector.collect()`):

| Source / Output Type | Shell Command | Upload Handling |
| --- | --- | --- |
| Full command output | `getprop ro.product.model` | Uploaded as `model` |
| Full command output | `dumpsys battery` | Uploaded as `battery_raw` (summarized only in preview) |
| Full command output | `getprop gsm.network.type` | Uploaded as `net_raw` |
| Shell-filtered raw text | `cmd wifi status \| grep -E 'Wifi is connected\|WifiInfo'` | Uploaded as `wifi_raw` (not the full `cmd wifi status` dump) |
| Shell-filtered raw text | `dumpsys location \| grep -A 1 'last location'` | Uploaded as `location_raw` (not the full `dumpsys location` dump) |
| Client-parsed local data | `dumpsys window \| grep -E 'mCurrentFocus\|mFocusedApp\|mFocusedWindow'` | Raw window lines are **not** uploaded; regex extracts `current_app_package` and `PackageManager` resolves `current_app_name` locally |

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

The upload JSON contains **up to 7 status fields**. Because Android's `org.json.JSONObject.put(key, null)` omits the key rather than serializing JSON `null`, Hikari distinguishes between **key omission** and the literal string **`"none"`**, and never emits JSON `null` for missing foreground app fields:

- **Base 5 fields (`model`, `battery_raw`, `wifi_raw`, `net_raw`, `location_raw`)**: Always present as strings (if a Shizuku command times out, fails, or produces no output, a fallback status string is included).
- **Normal mode (private mode off, and foreground app not hidden)**:
  - If no foreground package name can be extracted (`currentAppPackage == null`), both `current_app_package` and `current_app_name` keys are **omitted** (5 keys sent).
  - If a foreground package name is extracted, but `PackageManager` cannot resolve a non-blank app label (`currentAppName == null`), `current_app_package` is included while `current_app_name` is **omitted** (6 keys sent).
  - When both package name and label resolve, all 7 keys are included.
- **Private mode enabled**:
  - Hikari still sends the HTTP `POST` request, with all 7 keys present and set to the literal string `"none"`.
- **Foreground app filter (Blacklist / Whitelist, non-private mode)**:
  - Only affects `current_app_package` and `current_app_name`; the other 5 fields remain unaffected.
  - **Empty package list**: Neither blacklist nor whitelist hides anything (behaves the same as filter off).
  - **Non-empty package list when the hide condition matches** (blacklist matches the current package, or whitelist does not contain the current package—including when no package was extracted): both `current_app_package` and `current_app_name` are present with the literal string `"none"` (neither omitted nor JSON `null`).
  - **Non-empty package list when the hide condition does not match**: Follows normal mode rules (an unresolvable app label omits `current_app_name`).

## Server API

The first JSON `POST` uses the full **Server API URL** from Settings. Hikari does not append a path. OkHttp can follow redirects to other hosts. Use a trusted final HTTPS endpoint that needs no redirects. Plain HTTP may expose status data and the Bearer token in transit. For [Hikari API](https://github.com/Miafetta/hikari-api), the default upload route is `/hikari/upload`.

```http
POST https://status.example.com/hikari/upload HTTP/1.1
Content-Type: application/json
Authorization: Bearer example-upload-token
```

If the upload token is left blank, Hikari omits the `Authorization` header. If your server enforces authentication (such as Hikari API with `auth.require_upload_token: true`), a matching Bearer token must be configured in Hikari.

The server URL and upload token are stored in app-private `SharedPreferences` (`hikari_settings`) without additional encryption. The app does not explicitly exclude these settings from system backup or device transfer.

## Automatic Sync and Background Keep-Alive

Automatic sync runs in a `specialUse` foreground service (`StatusSyncService`) that acquires a `PARTIAL_WAKE_LOCK`, posts an ongoing low-priority notification, and uploads on the configured interval.

On Android 13 (API 33) and later, Hikari requests `POST_NOTIFICATIONS` before starting the foreground service. Sync can be stopped at any time from the notification action or the main screen.

During startup, `MainActivity` launches a background thread to call `StatusSyncPowerKeeper` without waiting for it to finish. The service calls it again before its upload loop. Both paths may try the following Shizuku commands. Whether they take effect depends on the device and permissions.

```text
cmd deviceidle whitelist +cafe.miafetta.hikari
dumpsys deviceidle whitelist +cafe.miafetta.hikari
cmd appops set cafe.miafetta.hikari RUN_ANY_IN_BACKGROUND allow
cmd appops set cafe.miafetta.hikari RUN_IN_BACKGROUND allow
cmd appops set cafe.miafetta.hikari START_FOREGROUND allow
cmd appops set cafe.miafetta.hikari WAKE_LOCK allow
```

Stopping automatic sync ends the foreground service and releases the wake lock, but does not automatically revert these `deviceidle` or `appops` changes. Pending manual jobs can still run or retry.

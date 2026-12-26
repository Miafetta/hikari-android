# Hikari

<p align="center">
  <img src="assets/Hikari.png" width="120" alt="Hikari icon">
</p>

<p align="center">
  <a href="https://github.com/Miafetta/hikari-android/releases/latest"><img src="https://img.shields.io/github/v/release/Miafetta/hikari-android?label=Release" alt="Latest release"></a>
  <a href="../LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue.svg" alt="License: GPL-3.0"></a>
  <a href="#requirements"><img src="https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white" alt="Android 12+"></a>
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin"></a>
</p>

<p align="center">
  English | <a href="../README.md">简体中文</a>
</p>

Hikari is an Android device status collector and uploader powered by Shizuku. It reports phone status to a self-hosted server for personal homepages, dashboards, and status pages.

> Hikari reads and uploads raw or shell-filtered device state—including device model, battery, network, Wi-Fi, recent location, and foreground app info—which may contain sensitive data. Check the home screen preview and privacy notes before enabling automatic sync, and only upload to a server you control and trust.

## Features

- **Device status collection**: Reads device model, battery, Wi-Fi, cellular network, recent location, and foreground app info through Shizuku.
- **Upload preview**: Shows the device status fields and privacy/filter effects on the home screen. Automatically refreshes after first-time Shizuku authorization and immediately reflects tightened privacy or foreground filter rules on return from Settings.
- **Manual upload and automatic sync**: Queue a manual upload (with live status and a **Cancel manual upload** control) or run a foreground service for scheduled uploads.
- **Foreground app filtering**: Offers off, blacklist, and whitelist modes to control whether the current foreground app name and package name are reported, with explicit empty-list warnings in Settings.
- **Privacy controls and credential protection**: Private mode skips all 6 sensitive Shizuku shell commands and uploads 7 `none` fields; connection URL and upload token are stored in backup/transfer-excluded preferences with Android Keystore AES-256-GCM encryption when available.
- **Dynamic theme and dark mode**: Built with Material 3 and Android 12+ dynamic colors (Material You), following the system light and dark theme automatically.

## Requirements

**Required**

- Android 12 (API 31) or later (current build configuration targets `arm64-v8a`)
- [Shizuku](https://shizuku.rikka.app/) installed, running, and authorized for Hikari
- A self-hosted HTTP/HTTPS server endpoint that accepts Hikari's JSON upload payload (such as [Hikari API](https://github.com/Miafetta/hikari-api))
- Notification permission on Android 13 (API 33) or later when using automatic sync so the foreground service notification can be displayed

**Optional and Server-Dependent**

- Configure an upload token (Bearer token) according to your server setup. The client allows leaving it blank, but a valid token is required if the server enforces authentication
- A backend processor and frontend display (such as [Hikari API](https://github.com/Miafetta/hikari-api) and a personal homepage) if you want to clean and publish the status publicly

## Installation

Download a signed release APK from the [latest release](https://github.com/Miafetta/hikari-android/releases/latest) or choose a specific tag on [GitHub Releases](https://github.com/Miafetta/hikari-android/releases) (see [Release Process](RELEASES.md)):

- `v2.0.1` and `v2.0.2` attach two byte-identical signed APK filenames: `hikari-android-v<version>.apk` and `app-release.apk`.
- Starting from the next formal release, tagged releases will also attach a byte-identical fixed alias `Hikari.apk` for long-term downloads.

Each `v1.x` release and `v2.0` provided one versioned APK. Their release notes omitted SHA-256 digests, though the GitHub assets API can still provide them. The separate historical `app-release` rolling tag has not been updated since `v2.0`. Check the download against the SHA-256 in the release notes when available.

In-place updates require the same application ID, compatible signatures, and an allowed version upgrade. The maintainer confirmed certificate continuity for `v2.0`, `v2.0.1`, and `v2.0.2`. The older `v1.x` package names differ from `cafe.miafetta.hikari`, so plan to reconfigure the app. Test [self-built APKs](#building) on another device or emulator when possible. If signatures conflict, **uninstalling the existing app may erase local settings**.

## Usage

1. Install and start Shizuku on your device.
2. Open Hikari, open Settings from the top-right button, and grant Shizuku authorization.
3. Under **Connection & authentication**, enter the full server API URL (`http://` or `https://`; HTTPS is recommended and cleartext `http://` shows a warning) and an upload token (Bearer token) if required, then tap **Save connection** (保存连接配置) to persist both atomically. Typing a new URL never pairs it prematurely with an old token, and leaving Settings with unsaved drafts or invalid numeric inputs prompts before discarding.
4. Under **Upload policy**, configure the upload interval (`1`–`10080` minutes) and display delay (`0`–`10080` minutes; a local-only label beside the home preview timestamp that never delays uploads and is never sent to the server). Each numeric field validates and saves independently while preserving the previous valid value on error.
5. Toggling **Private mode** or changing the **Foreground app filter** (Off / Blacklist / Whitelist and selected apps) persists immediately and independently, regardless of any draft URL or numeric validation error. An empty blacklist or whitelist hides nothing and displays an explicit warning in Settings. If saving fails, Hikari hides the preview and pauses manual and automatic uploads across restarts. Check the switch, filter mode and app list in Settings, then tap **Confirm and save privacy settings again** (确认并重新保存隐私设置). Resubmit any failed manual job.
6. Return to the main screen: first-time Shizuku authorization triggers an automatic preview refresh, and tightening privacy or foreground filter rules updates the preview immediately (clearing sensitive fields when private mode is enabled or Shizuku is unavailable). Tap **Refresh current data** (刷新当前数据) at any time to re-collect manually.
7. Tap **Upload now** to enqueue a manual upload (live status and **Cancel manual upload** appear in the sync card), or start automatic sync.

See the [Usage Guide](USAGE.md) for detailed UI behavior, upload JSON field rules, HTTP endpoint requirements, and background keep-alive details.

## Privacy

- **Shizuku scope**: Hikari uses Shizuku to read device status and, when automatic sync starts, to attempt relaxing some background execution restrictions. Because Shizuku provides elevated access, only grant permission if you understand its purpose.
- **Data read and uploaded**: In normal mode, the client reads device model, battery, cellular network, filtered Wi-Fi and recent location text, and the foreground app package/label parsed locally from window info, uploading up to 7 status fields (omitted when the foreground app package or label cannot be resolved; the preview distinguishes omitted fields from `none`). Data is uploaded without client-side scrubbing, so location and Wi-Fi output may reveal precise coordinates and network details; cleaning and coarsening are handled by the server. The app picker reads installed apps locally and does not upload the full installed app list.
- **Private mode and filter controls**: When private mode is enabled, Hikari skips all 6 sensitive Shizuku shell commands while still sending upload requests with all 7 status fields set to `none`. Foreground app blacklist and whitelist only affect the foreground app package and name, leaving other fields untouched; an empty list hides nothing in either mode and displays an explicit warning in Settings. The display delay (minutes) setting only appends a local label beside the preview refresh timestamp—it does not delay uploads and is not sent to the server.
- **Preview and upload** — The home screen summarizes battery output and truncates long values at 360 characters. Each upload collects fresh values and applies the latest privacy settings before serialization. A connection change while queued or collecting cancels the upload. The last check before sending also rejects changes to privacy or connection settings since serialization. Resubmit older jobs whose original destination cannot be confirmed after an upgrade.
- **Background sync, manual jobs, and transport security**: Automatic sync runs in a foreground service using a bounded `PARTIAL_WAKE_LOCK` only during keep-alive setup and active uploads. Stopping sync cancels any in-flight automatic upload immediately, but does not cancel queued manual uploads or undo system adjustments. Cancelling manual upload does not stop automatic sync and cannot recall requests already sent. Manual uploads use bounded exponential-backoff retries (up to 3 total attempts) only for network errors, including call timeouts, and HTTP `408`, `429` or `5xx`. Each attempt sends at most one POST. Other `4xx` responses, TLS verification failures and redirects end the job. Automatic HTTP redirect following (`301`/`302`/`307`/`308`) is disabled to prevent cross-host payload forwarding and HTTPS-to-HTTP downgrade.
- **Destination and local credentials** — There is no default server. Hikari sends `POST` requests to the full URL you enter. The URL, token and connection version are stored together in `hikari_connection`. Android backup and device transfer exclude that file, the legacy `hikari_settings` file and both `.bak` copies. Ordinary preferences migrate to `hikari_preferences` and remain eligible for backup. Hikari uses Android Keystore AES-256-GCM when available. When unavailable, newly saved tokens are stored in plaintext in the private connection file until encryption succeeds. An unreadable configured token blocks uploads. Settings warns about cleartext `http://` connections. Prefer HTTPS.

See the [Usage Guide](USAGE.md) and [Architecture](ARCHITECTURE.md) for exact shell commands, JSON field rules, and background keep-alive implementation details. Only upload device status to a server you control and trust.

## Building

Building requires **JDK 17** (required by the Gradle daemon; Java compilation targets Java 11 bytecode) along with **Android SDK Platform 36.1** (`compileSdk` 36.1, `targetSdk` 36, `minSdk` 31) and matching Build Tools. The Gradle Wrapper pins the verified official SHA-256 checksum for `gradle-9.4.1-all.zip` in `gradle/wrapper/gradle-wrapper.properties`. Before your first build, set `sdk.dir` in an untracked `local.properties` file at the repository root.

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:assembleDebug
```

macOS / Linux:

```bash
./gradlew :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Release signing credentials are kept outside the repository. An APK with an incompatible signature cannot replace the installed app. See the [Building Guide](BUILDING.md) for toolchain versions, signing options, and release build steps.

## Testing

The repository includes JUnit 4 and Robolectric (SDK 34) JVM unit tests under `app/src/test/` covering upload JSON contracts, status collection/timeouts/cancellation, settings persistence and privacy controls, anti-stale preview lifecycle, HTTP classification and redirect blocking, sync service keep-alive, app picker behavior, and Keystore token migration/fail-closed protection, plus offline simulation tests for the local release scripts (`tools/Test-ReleaseTools.ps1`).

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:lintRelease
pwsh -NoProfile -File tools/Test-ReleaseTools.ps1
```

macOS / Linux:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:lintRelease
pwsh -NoProfile -File tools/Test-ReleaseTools.ps1
```

See the [Testing Guide](TESTING.md) for the full test matrix and the runtime scenarios that still require manual verification on an Android 12+ device with Shizuku running.

## Project Structure

| Path | Description |
| --- | --- |
| `app/src/main/` | Android application source code, manifest, layouts, backup exclusion rules, icons, and resources |
| `app/src/test/` | JVM and Robolectric unit tests and Robolectric configuration |
| `tools/` | Local PowerShell 7 scripts for release verification, staged publishing, and offline simulation tests |
| `docs/` | English README and guides covering design system, usage, building, testing, architecture, and releases |
| `gradle/` | Gradle wrapper (with SHA-256 pinning), daemon JVM toolchain config, and dependency version catalog |
| `.github/` | Issue and pull request templates |

## Documentation

- [Design System](DESIGN_SYSTEM.md) (Chinese): UI specifications, visual language, and design tokens.
- [Usage Guide](USAGE.md): Detailed configuration steps, upload JSON field rules, endpoint requirements, and background keep-alive commands.
- [Building Guide](BUILDING.md): Toolchain versions, Gradle commands, and signed release build setup.
- [Testing Guide](TESTING.md): Automated test suites, lint checks, offline release-tool tests, and physical-device verification scope.
- [Architecture](ARCHITECTURE.md): Component overview, sync lifecycle, and source layout.
- [Release Process](RELEASES.md): Artifact naming conventions, local verification scripts, and staged release workflow.
- [Changelog](../CHANGELOG.md): Release history and change summaries.

## Related Projects

```mermaid
flowchart TD
    A["Hikari Android"] -->|"Uploads raw device status"| B["Hikari API"]
    B -->|"Outputs processed status data"| C["Miafetta Blog"]
```

| Project | Description |
| --- | --- |
| [Hikari](https://github.com/Miafetta/hikari-android) | Android device status collector and uploader (this repository) |
| [Hikari API](https://github.com/Miafetta/hikari-api) | Lightweight self-hosted backend that ingests raw status payloads and serves cleaned JSON |
| [Miafetta Blog](https://github.com/Miafetta/miafetta.github.io) | Personal blog frontend that displays the processed status data |

## Contributing

Issues and pull requests are welcome. Please read the [Contributing Guide](../CONTRIBUTING.md) before getting started.

To report a security issue privately, please follow the [Security Policy](../SECURITY.md).

## License

Hikari is licensed under the GNU General Public License v3.0. See [LICENSE](../LICENSE) for details.

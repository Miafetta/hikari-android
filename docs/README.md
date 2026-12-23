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
- **Upload preview**: Shows the device status fields collected on refresh so you can verify values and privacy/filter rules before syncing.
- **Manual upload and automatic sync**: Queue a manual upload or start a foreground service for scheduled uploads. A manual job can wait for connectivity or retry after a failure.
- **Foreground app filtering**: Offers off, blacklist, and whitelist modes to control whether the current foreground app name and package name are reported.
- **Privacy controls**: Includes a private mode that still sends requests while replacing status fields with `none`, plus Bearer token authentication support.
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

Download a signed release APK from the [latest release](https://github.com/Miafetta/hikari-android/releases/latest) or choose a specific tag on [GitHub Releases](https://github.com/Miafetta/hikari-android/releases). Under the current release convention (since `v2.0.1`; see [Release Process](RELEASES.md)), each tagged release provides two filenames:

- `hikari-android-v<version>.apk`: Versioned signed APK for tracking a specific build.
- `app-release.apk`: Fixed-filename APK identical to the versioned build in that same release (it does not automatically point to future releases).

Each `v1.x` release and `v2.0` provided one versioned APK. Their release notes omitted SHA-256 digests, though the GitHub assets API can still provide them. The separate historical `app-release` rolling tag has not been updated since `v2.0`. Check the download against the SHA-256 in the release notes when available.

In-place updates require the same application ID, compatible signatures, and an allowed version upgrade. The maintainer confirmed certificate continuity for `v2.0`, `v2.0.1`, and `v2.0.2`. The older `v1.x` package names differ from `cafe.miafetta.hikari`, so plan to reconfigure the app. Test [self-built APKs](#building) on another device or emulator when possible. If signatures conflict, **uninstalling the existing app may erase local settings**.

## Usage

1. Install and start Shizuku on your device.
2. Open Hikari, open Settings from the top-right button, and grant Shizuku authorization.
3. If you handle sensitive data, stop automatic sync before editing settings. Enter the full server API URL and an upload token (Bearer token) if required by your server.
4. Configure the upload interval, display delay label, private mode, and foreground app filter. Valid settings save automatically. Check for input errors. An invalid URL, interval, or display delay prevents the entire group of settings from being saved, including your privacy choices.
5. Return to the main screen and tap **Refresh current data** (刷新当前数据) to check the current sample and filters. Returning alone does not refresh the preview. You may also need to refresh after first granting access. Uploads collect fresh data.
6. Tap **Upload now** to queue a job, or start automatic sync. A manual job may wait for a connection or retry later. Each attempt uses the settings saved at that time.

See the [Usage Guide](USAGE.md) for detailed UI behavior, upload JSON field rules, HTTP endpoint requirements, and background keep-alive details.

## Privacy

- **Shizuku scope**: Hikari uses Shizuku to read device status and, when automatic sync starts, to attempt relaxing some background execution restrictions. Because Shizuku provides elevated access, only grant permission if you understand its purpose.
- **Data read and uploaded**: The client reads device model, battery, cellular network, filtered Wi-Fi and recent location text, and the foreground app package/label parsed locally from window info, uploading up to 7 status fields (in normal mode, omitted when the foreground app package or label cannot be resolved). Data is uploaded without client-side scrubbing, so location and Wi-Fi output may reveal precise coordinates and network details; cleaning and coarsening are handled by the server. The app picker reads installed apps locally and does not upload the full installed app list.
- **Preview vs. actual upload**: The home screen preview reflects device state at refresh time, summarizes battery output, and truncates long values; manual and automatic uploads re-collect fresh state and send un-summarized, un-truncated values. Dynamic state such as the foreground app may change between preview and upload, though both paths apply the same privacy and filter rules.
- **Privacy and filter controls**: When private mode is enabled, Hikari still sends upload requests, replacing all 7 status fields with the string `none`. Foreground app blacklist and whitelist only affect the foreground app package and name, leaving other fields untouched; an empty list hides nothing in either mode. The display delay (minutes) setting only appends a local label beside the preview refresh timestamp—it does not delay uploads and is not sent to the server.
- **Background sync and system adjustments**: Automatic sync runs in a foreground service and uses Shizuku to try to relax background restrictions. Stopping sync from the main screen or notification does not cancel queued manual uploads or undo system adjustments.
- **Destination and local storage**: There is no default server. The first POST uses your full URL without appending a path. Redirects can involve other hosts, so enter a trusted final HTTPS URL directly. Plain HTTP may expose status data and the Bearer token in transit. App-private shared preferences store the URL and token without additional encryption. The app does not explicitly exclude these settings from system backup or device transfer.

See the [Usage Guide](USAGE.md) and [Architecture](ARCHITECTURE.md) for exact shell commands, JSON field rules, and background keep-alive implementation details. Only upload device status to a server you control and trust.

## Building

Building requires **JDK 17** (required by the Gradle daemon; Java compilation targets Java 11 bytecode) along with **Android SDK Platform 36.1** (`compileSdk` 36.1, `targetSdk` 36, `minSdk` 31) and matching Build Tools. Before your first build, set `sdk.dir` in an untracked `local.properties` file at the repository root.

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

There are currently no unit or instrumented test sources (`app/src/test` and `app/src/androidTest`). Use Android Lint to check code and resources locally.

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:lintRelease
```

macOS / Linux:

```bash
./gradlew :app:lintDebug
./gradlew :app:lintRelease
```

Changes affecting status collection, foreground sync, or permission handling require manual verification on an Android 12+ device with Shizuku running and authorized.

## Project Structure

| Path | Description |
| --- | --- |
| `app/src/main/` | Android application source code, manifest, layouts, icons, and resources |
| `docs/` | English README and guides covering design system, usage, building, architecture, and releases |
| `gradle/` | Gradle wrapper, daemon JVM toolchain config, and dependency version catalog |
| `.github/` | Issue and pull request templates |

## Documentation

- [Design System](DESIGN_SYSTEM.md) (Chinese): UI specifications, visual language, and design tokens.
- [Usage Guide](USAGE.md): Detailed configuration steps, upload JSON field rules, endpoint requirements, and background keep-alive commands.
- [Building Guide](BUILDING.md): Toolchain versions, Gradle commands, and signed release build setup.
- [Architecture](ARCHITECTURE.md): Component overview, sync lifecycle, and source layout.
- [Release Process](RELEASES.md): Artifact naming conventions, verification steps, and release checklist.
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
| [Tsuki](https://github.com/Miafetta/tsuki-android) | Another standalone Android app by the author providing Arknights and Arknights: Endfield home-screen widgets for Xiaomi HyperOS |

## Contributing

Issues and pull requests are welcome. Please read the [Contributing Guide](../CONTRIBUTING.md) before getting started.

To report a security issue privately, please follow the [Security Policy](../SECURITY.md).

## License

Hikari is licensed under the GNU General Public License v3.0. See [LICENSE](../LICENSE) for details.

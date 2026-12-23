# Building

## Prerequisites

- Android Studio or a local Android command-line SDK toolchain
- **JDK 17** for running the Gradle daemon (configured in `gradle/gradle-daemon-jvm.properties`; Java compilation targets Java 11 bytecode via `compileOptions`)
- **Android SDK Platform 36.1** (`compileSdk` 36.1 via `release(36) { minorApiLevel = 1 }`) and matching Build Tools
- Project build toolchain: Gradle `9.4.1` (via wrapper) and Android Gradle Plugin `9.2.1`
- Shizuku on an Android 12+ device for runtime verification

Configure your Android SDK location in an untracked `local.properties` file at the repository root:

```properties
sdk.dir=/path/to/Android/Sdk
```

## Build and Check Commands

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:lintRelease
```

macOS / Linux:

```bash
./gradlew :app:assembleDebug
./gradlew :app:lintDebug
./gradlew :app:lintRelease
```

The project currently has no unit or instrumented test sources (`app/src/test` and `app/src/androidTest`).

## Signed Release Builds

For file-based signing, copy `release-signing.properties.example` to the ignored `release-signing.properties` **only if the local file does not already exist**. Preserve any existing values. Configure the credentials locally before running the release task.

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:assembleRelease
```

macOS / Linux:

```bash
./gradlew :app:assembleRelease
```

For each signing field independently, `app/build.gradle.kts` uses the first non-null value in this order. A blank value can prevent fallback to a lower-priority source.

1. Local `release-signing.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`)
2. Gradle properties (`hikari.signing.storeFile`, `hikari.signing.storePassword`, `hikari.signing.keyAlias`, `hikari.signing.keyPassword`)
3. Environment variables (`HIKARI_SIGNING_STORE_FILE`, `HIKARI_SIGNING_STORE_PASSWORD`, `HIKARI_SIGNING_KEY_ALIAS`, `HIKARI_SIGNING_KEY_PASSWORD`)

The release signing configuration is enabled when `storeFile` resolves to an existing file (relative paths start at the project root) and the other three fields are non-null. Otherwise, `:app:assembleRelease` produces an unsigned APK. Invalid credentials can still cause signing to fail.

## Outputs

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Unsigned release APK (without signing config): `app/build/outputs/apk/release/app-release-unsigned.apk`
- Signed release APK (with signing config): `app/build/outputs/apk/release/app-release.apk`

## Notes

- Application ID: `cafe.miafetta.hikari`
- SDK configuration: `compileSdk = 36.1` (`release(36)` + `minorApiLevel = 1`), `targetSdk = 36` (Android 16), `minSdk = 31` (Android 12), `abiFilters = ["arm64-v8a"]`
- Keep `hikari-release.jks`, `release-signing.properties`, and all signing credentials out of git.
- In-place updates require the same application ID, a compatible signature, and an allowed version upgrade. If your signing key differs from the maintainer’s, use another device or emulator for testing. Uninstalling the existing app may erase local settings.

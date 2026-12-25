# Testing

Hikari verification is organized into four layers so core logic, Android UI/lifecycle interactions, lint checks, and local release scripts are covered automatically while real-device boundaries remain explicit.

## 1. JVM & Robolectric Unit Tests

Unit tests live under `app/src/test/java/cafe/miafetta/hikari/` and run against Robolectric (`sdk=34`, configured in `app/src/test/resources/robolectric.properties`) with real Android `org.json.JSONObject`, `SharedPreferences`, `ShadowPackageManager`, `OkHttp MockWebServer`, and `androidx.work:work-testing`.

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:testDebugUnitTest
```

macOS / Linux:

```bash
./gradlew :app:testDebugUnitTest
```

### Test Suites (8 suites, 60 tests)

| Test Suite | Tests | Scope |
| --- | ---: | --- |
| `DeviceStatusSnapshotTest` | 8 | 5/6/7-key JSON contract, null omission vs `"none"`, private mode override, filter off, empty/non-empty blacklist & whitelist, null-safe unextracted package handling |
| `DeviceStatusCollectorTest` | 5 | Private mode skipping all 6 Shizuku shell commands, normal 6-command collection, shared total deadline, cancellation token propagation, `SettingsSnapshot` & end-of-line regex extraction |
| `SettingsPersistenceTest` | 11 | Independent immediate save for private mode/filter/packages, atomic connection save & invalid URL rejection, blank URL clear, HTTP cleartext warning, interval/delay bounds, dynamic empty-list hints, rotation draft preservation, discard-changes dialog |
| `MainActivityPreviewTest` | 7 | Immediate sensitive-data purge on Private Mode ON or Shizuku revocation, immediate blacklist update note, first-time Shizuku auto-refresh, out-of-order & mid-flight-private-mode anti-stale races, battery summary / 360-char truncation / delay suffix / omitted-field rendering |
| `StatusUploaderAndWorkerTest` | 10 | Cross-host & scheme-downgrade redirect blocking (`301`/`302`/`307`/`308`), verbatim custom paths & optional Bearer header, full HTTP status classification, read timeout & mid-flight cancellation, mid-flight private-mode & connection-change races, `StatusWorker` stale `connectionVersion`, legacy jobs, bounded 3-attempt retries, `onStopped()` cancellation |
| `StatusSyncServiceAndControlsTest` | 5 | `StatusSyncPowerKeeper` 60s cooldown & early cancellation, `StatusSyncService` `ACTION_STOP` cancellation / bounded WakeLock release / anti-zombie notification, `START_STICKY` null-intent disabled guard, `MainActivity` blank-URL guards, decoupling of auto-sync vs manual upload, `runningState` observation |
| `AppPickerActivityTest` | 5 | Multi-select & sorted result, rotation preservation of selections and search query, search/system toggle/empty state, uninstalled selected package rendering & removal, load failure dialog dismissal & error state |
| `TokenStorageMigrationTest` | 9 | Fresh install, legacy `v2.0.2` non-blank/blank migration, Keystore-unavailable fallback & opportunistic auto-upgrade, interrupted/idempotent migration, corrupted ciphertext & rotated-key fail-closed upload blocking + Settings error/recovery (replace or blank clear), `data_extraction_rules.xml` & `backup_rules.xml` parsing |

## 2. Build & Android Lint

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

## 3. Offline Release Tooling Simulation

The PowerShell 7 release scripts under `tools/` have an offline test harness (`tools/Test-ReleaseTools.ps1`, 11 test cases) that runs exclusively in a temporary directory using local mock `aapt2`, `zipalign`, `apksigner`, `git`, and `gh` handlers without touching real APKs, keystores, git state, or GitHub:

```powershell
pwsh -NoProfile -File tools/Test-ReleaseTools.ps1
```

## 4. Physical Android 12+ Device Verification (Manual)

JVM and Robolectric tests cannot verify hardware or OS daemon behavior. Before tagging a formal release, manually verify on a physical Android 12+ (`arm64-v8a`) device with Shizuku running:

- Real Shizuku daemon startup, binder ping, permission grant/revoke, and status command output under actual OEM ROMs.
- Hardware-backed `AndroidKeyStore` AES-256-GCM key creation, persistence across app restarts, and recovery behavior if key material is invalidated.
- In-place upgrade over the previous signed release (`v2.0.2 -> <new version>`) preserving settings and migrating `hikari_settings` credentials cleanly into `hikari_connection`.
- Android 13+ `POST_NOTIFICATIONS` permission flow, foreground service notification stop action, Doze/OEM background keep-alive behavior, and live self-hosted backend interoperability.

## Data Hygiene

Always use fictional placeholder values in tests, issues, pull requests, and logs (for example, `EXAMPLE_MODEL`, `ExampleWiFi`, `0.000000,0.000000`, `https://server-a.example/hikari/upload`, `token-a`). Never commit or paste real locations, SSIDs, server URLs, Bearer tokens, or signing materials.

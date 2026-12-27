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

### Test Suites (8 suites, 78 tests)

| Test Suite | Tests | Scope |
| --- | ---: | --- |
| `DeviceStatusSnapshotTest` | 8 | 5/6/7-key JSON contract, null omission vs `"none"`, private mode override, filter off, empty/non-empty blacklist & whitelist, null-safe unextracted package handling |
| `DeviceStatusCollectorTest` | 5 | Private mode skipping all 6 Shizuku shell commands, normal 6-command collection, shared total deadline, cancellation token propagation, `SettingsSnapshot` & end-of-line regex extraction |
| `SettingsPersistenceTest` | 16 | Privacy hint priority and invalid first address with enabled and disabled save states, independent immediate save for private mode/filter/packages, LTR and RTL filter indicator alignment, atomic connection save & invalid URL rejection, blank URL clear, HTTP and unreadable token warnings across failed saves and retries, interval/delay bounds, dynamic empty-list hints, rotation draft preservation, discard-changes dialog, explicit privacy recovery with an invalid URL draft |
| `MainActivityPreviewTest` | 10 | Consistent status and preview on permission loss, recovery and asynchronous completion, immediate sensitive-data purge on Private Mode ON or Shizuku revocation, immediate blacklist update note, first-time Shizuku auto-refresh, out-of-order & mid-flight-private-mode anti-stale races, battery summary / 360-char truncation / delay suffix / omitted-field rendering |
| `StatusUploaderAndWorkerTest` | 14 | HTTP cross-host redirects (`301`/`302`/`307`/`308`), paths and Bearer headers, status classification, read and call timeouts, single POST on `503` with `Retry-After: 0`, settings changes during collection and before headers, missing or stale job versions, three-attempt limit, cancellation and queued work after a simulated restart with a failed privacy write |
| `StatusSyncServiceAndControlsTest` | 8 | Power keeper cooldown, cancellation, wake lock and notification cleanup, next cycle after a call timeout, disabled sticky restart, home stop before request headers with delayed service destruction and a queued manual job, blank URL guards, independent manual and automatic controls and first-attempt display |
| `AppPickerActivityTest` | 5 | Multi-select & sorted result, rotation preservation of selections and search query, search/system toggle/empty state, uninstalled selected package rendering & removal, load failure dialog dismissal & error state |
| `TokenStorageMigrationTest` | 12 | Fresh install, legacy credentials, unavailable Keystore and later encryption, failed commit and interrupted migration, connection version recovery, inconsistent token metadata, damaged ciphertext, key rotation, explicit recovery, preference restore simulation and XML exclusions including `.bak` files |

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

The 14 offline cases in `tools/Test-ReleaseTools.ps1` use temporary APK fixtures and mock `aapt2`, `zipalign`, `apksigner`, `git` and `gh` commands. They cover build revision mismatches, certificate checks, read-only previews, asset consistency, pagination, duplicate drafts, promotion by ID and interruption after publication. The harness uses no real credentials or GitHub writes.

```powershell
pwsh -NoProfile -File tools/Test-ReleaseTools.ps1
```

## 4. Physical Android 12+ Device Verification (Manual)

JVM and Robolectric tests cannot verify hardware or OS daemon behavior. Before tagging a formal release, manually verify on a physical Android 12+ (`arm64-v8a`) device with Shizuku running:

- Real Shizuku daemon startup, binder ping, permission grant/revoke, and status command output under actual OEM ROMs.
- Hardware-backed `AndroidKeyStore` AES-256-GCM key creation, persistence across app restarts, and recovery behavior if key material is invalidated.
- Upgrade in place from `v2.0.2` and restart the app. Check that ordinary settings survive and the destination and token still match. Restore a backup made by the upgraded app on an isolated test device. Ordinary settings should survive without restoring credentials.
- Use controlled HTTPS and HTTP test servers with a trusted test certificate to exercise an HTTPS-to-HTTP redirect. Confirm that the HTTP server receives no request. The automated redirect tests use local HTTP servers only.
- Android 13+ `POST_NOTIFICATIONS` permission flow, foreground service notification stop action, Doze/OEM background keep-alive behavior, and live self-hosted backend interoperability.

## Data Hygiene

Always use fictional placeholder values in tests, issues, pull requests, and logs (for example, `EXAMPLE_MODEL`, `ExampleWiFi`, `0.000000,0.000000`, `https://server-a.example/hikari/upload`, `token-a`). Never commit or paste real locations, SSIDs, server URLs, Bearer tokens, or signing materials.

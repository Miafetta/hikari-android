# Contributing

Thanks for your interest in Hikari.

## Before You Start

- Reproduce the issue or feature request locally if possible.
- Keep changes focused.
- Update both `README.md` and `docs/README.md` when user-facing behavior changes.

## Local Checks

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:lintRelease
```

macOS / Linux:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
./gradlew :app:lintDebug
./gradlew :app:lintRelease
```

When modifying scripts under `tools/`, also run the offline release-tool test suite:

```powershell
pwsh -NoProfile -File tools/Test-ReleaseTools.ps1
```

See the [Testing Guide](docs/TESTING.md) for the test suite matrix and physical-device verification checklist. Report the checks you actually ran and explain any skipped checks.

## Pull Requests

- Describe what changed and why.
- Mention any behavior changes or migration notes.
- Include screenshots or logs when they help review (avoid including real location, Wi-Fi SSID, server URLs, or upload tokens).

## Style

- Follow the existing Kotlin, Android resource, and `.editorconfig` conventions.
- Prefer small, targeted edits over broad refactors.

# Contributing

Thanks for your interest in Hikari.

## Before You Start

- Reproduce the issue or feature request locally if possible.
- Keep changes focused.
- Update both `README.md` and `docs/README.md` when user-facing behavior changes.

## Local Checks

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:lintDebug
```

macOS / Linux:

```bash
./gradlew :app:assembleDebug
./gradlew :app:lintDebug
```

The project currently has no unit or instrumented test sources. Report the checks you actually ran and explain any skipped checks.

## Pull Requests

- Describe what changed and why.
- Mention any behavior changes or migration notes.
- Include screenshots or logs when they help review (avoid including real location, Wi-Fi SSID, server URLs, or upload tokens).

## Style

- Follow the existing Kotlin and Android resource style.
- Prefer small, targeted edits over broad refactors.

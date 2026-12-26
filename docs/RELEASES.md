# Releases

## Artifact Naming & Compatibility

- **`v2.0.1` and `v2.0.2`**: Attached two byte-identical signed APK filenames per tagged release: `hikari-android-v<version>.apk` and `app-release.apk`.
- **Next formal release onward**: Each tagged GitHub Release (`v<version>`) attaches three **byte-identical** signed APK filenames (same build, same size, same SHA-256):
  - `hikari-android-v<version>.apk`: versioned signed APK for archival and exact version matching.
  - `app-release.apk`: fixed-filename APK in that same release.
  - `Hikari.apk`: permanent fixed-alias APK for long-term downloads.

> Historical note: Earlier releases (`v2.0` and `v1.x`) provided a single versioned APK without SHA-256 digests in release notes, though the GitHub assets API may still expose digests. The repository also has a separate historical `app-release` rolling tag (last updated for `v2.0`) that is left untouched. New users should download from `releases/latest` or a specific tagged release.

### Upgrade & Migration Conditions

- **In-place upgrades**: Require the same application ID (`cafe.miafetta.hikari`), a matching trusted signing certificate (verified against the previous official release certificate SHA-256, never self-certified from a candidate build), and a higher `versionCode`. Signing continuity is confirmed for `v2.0` through `v2.0.2`.
- **`v1.x` packages**: Earlier `com.miafetta.statussyncandroid` and `com.miafetta.statussync` packages use different application IDs and cannot be upgraded in place; migrate configuration manually.
- **Credential migration** — The URL, token state and connection version are committed together in `hikari_connection`. Android backup and transfer exclude that file, the old `hikari_settings` file and their `.bak` copies. Ordinary preferences move to `hikari_preferences`. A failed migration or unreadable configured token blocks uploads.
- **Backend compatibility**: The Android client preserves the self-hosted JSON payload contract, but live compatibility with specific self-hosted server versions is not verified by offline release tooling—verify backend compatibility before upgrading production setups.

## Maintainer Release Workflow

Use PowerShell 7 for the scripts under `tools/`. Remote operations require a GitHub CLI version that supports `gh api --paginate --slurp`.

- `tools/Verify-Release.ps1` checks the package metadata, release flags, alignment and signature against `-TrustedCertSha256`. The signed APK must contain one `assets/hikari-build-sha.txt` matching the full expected Git commit. The verifier checks the APK hash before and after verification and checks byte identity across all three aliases.
- `tools/Publish-Release.ps1`: Staged release workflow (`-WhatIf` default read-only dry-run, `-VerifyOnly` local verification & staging, `-DraftOnly` draft creation & asset verification, `-Publish -ReleaseId <id>` explicit promotion). **Never executes `git push`, `git tag`, or `git commit`.**
- `tools/Test-ReleaseTools.ps1` runs 14 offline cases in a temporary directory.

### Step-by-Step Procedure

1. **Prepare release commit**:
   - Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
   - Update `CHANGELOG.md` and user-facing documentation as needed, then commit cleanly.
2. **Run automated checks and build the signed APK** from the clean release commit. A dirty checkout or a build from an archive embeds `unverified` and fails verification.
   ```powershell
   .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:lintRelease
   pwsh -NoProfile -File tools/Test-ReleaseTools.ps1
   .\gradlew.bat :app:assembleRelease
   ```
3. **Preview plan (read-only `-WhatIf`)**:
   ```powershell
   pwsh -NoProfile -File tools/Publish-Release.ps1 -Version <version> -WhatIf
   ```
   *(Omitting all mode switches also defaults safely to read-only `-WhatIf`.)*
4. **Verify APK and stage local release artifacts (`-VerifyOnly`, local only, zero remote calls)**:
   ```powershell
   pwsh -NoProfile -File tools/Publish-Release.ps1 `
     -Version <version> `
     -VerifyOnly `
     -TrustedCertSha256 <trusted-release-cert-sha256>
   ```
   Outputs to the git-ignored directory `release-artifacts/v<version>-<shortSha>/`:
   - `hikari-android-v<version>.apk`, `app-release.apk`, `Hikari.apk` (raw byte copies, re-verified byte-identical)
   - `checksums.sha256`
   - `release-notes.md` (Chinese primary + English summary, real git log commits, separated SHAs, explicit verified vs. manual items, tag-based CHANGELOG link)
   - `verification-checklist.md`
5. **Tag and single atomic push (executed manually outside release scripts)**:
   Create an annotated tag at the verified `HEAD` commit and push branch + tag atomically in a single command:
   ```powershell
   git tag -a v<version> -m "Release v<version>"
   git push --atomic origin main refs/tags/v<version>
   ```
   > Never force-push tags, never implicitly tag/push inside scripts, and if `--atomic` fails, resolve the underlying cause before retrying rather than splitting the branch and tag pushes.
6. **Create and verify GitHub Draft Release (`-DraftOnly`, remote write)**:
   ```powershell
   pwsh -NoProfile -File tools/Publish-Release.ps1 `
     -Version <version> `
     -DraftOnly `
     -TrustedCertSha256 <trusted-release-cert-sha256>
   ```
   Verifies clean working tree, remote `refs/tags/v<version>` peeled commit SHA == `HEAD`, absence of any existing release/draft for that tag, uploads the explicit 3-file whitelist with `--draft --verify-tag`, verifies all 3 remote asset names/sizes/SHA-256 digests (downloading to hash if server digests are absent), and prints the exact numeric `Draft Release ID`.
7. **Review draft on GitHub, then promote by explicit ID (`-Publish`, remote write)**:
   ```powershell
   pwsh -NoProfile -File tools/Publish-Release.ps1 `
     -Version <version> `
     -Publish `
     -ReleaseId <DraftId> `
     -TrustedCertSha256 <trusted-release-cert-sha256>
   ```
   The script checks the remote tag, scans all release pages for conflicts, and verifies the draft ID and three asset hashes. It promotes only that ID with `PATCH /repos/Miafetta/hikari-android/releases/<DraftId>`, setting `draft` to `false` and `make_latest` to `"true"`. It then checks the release ID, tag, published status, assets and `/releases/latest`.

### Failure Recovery

- **Failed before Step 5 (`-VerifyOnly` or build error)**: Fix locally, rebuild, and re-run `-VerifyOnly` (no remote state exists).
- **Failed during Step 6 (`-DraftOnly`)**: Inspect the error; if a partial draft was created on GitHub, review and delete the broken draft on GitHub before re-running `-DraftOnly` (the script refuses to duplicate or overwrite an existing draft).
- **Interrupted or failed promotion** — Treat the result as uncertain until you inspect `<DraftId>` on GitHub. If already published, check `/releases/latest` and the assets without repeating the request. If the release is still a draft, resolve the cause and verify its ID and assets again before retrying.

## Repository Release Security Posture (Publicly Observed)

The following repository configuration was observed via read-only GitHub API inspection on `Miafetta/hikari-android`:

- **Secret Scanning & Push Protection**: Enabled.
- **Dependabot Alerts & Security Updates**: Disabled.
- **Private Vulnerability Reporting**: Disabled.
- **Release Immutability**: `false` on `v2.0.2`.
- **Branch / Tag Protection & Rulesets**: Not configured on `main` or `v*` tags.
- **GitHub Actions Workflows**: 0 workflows present (pushing `main` and `v*` tags will not trigger duplicate automated release uploads).

Recommended maintainer hardening (manual GitHub repository settings):

- Configure a tag ruleset protecting `v*` tags against deletion and force-updates, and protect `main` against force-push.
- Enable Dependabot alerts and GitHub Private Vulnerability Reporting if desired for private security triage.

## Notes

- Keep release notes factual and separate what was verified automatically from what requires manual physical-device testing.
- Do not hardcode the latest release version in `README.md` or `docs/README.md`; badges and install links point to `releases/latest`.

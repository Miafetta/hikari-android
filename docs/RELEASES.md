# Releases

Under the current release convention (starting from `v2.0.1`), each tagged GitHub Release (`v<version>`) attaches two APK filenames:

- `hikari-android-v<version>.apk`: versioned APK for the tagged release
- `app-release.apk`: fixed-filename APK in that same release

Both uploaded APK files within a tagged release are byte-identical signed builds; `app-release.apk` inside a versioned release is a fixed filename for that release and does not automatically update to future versions.

> Historical note: Earlier releases (`v2.0` and `v1.x`) provided a single versioned APK without SHA-256 digests in release notes. GitHub may still expose a digest in the asset metadata. The repository also has a separate historical `app-release` rolling tag (last updated for `v2.0`). New users should download from `releases/latest` or a specific tagged release.

In-place updates require the same application ID, compatible signing certificates, and an allowed version upgrade. The maintainer confirmed signing continuity for `v2.0` through `v2.0.2`. The earlier `com.miafetta.statussyncandroid` and `com.miafetta.statussync` packages have different IDs from `cafe.miafetta.hikari`. Users of those packages should plan to reconfigure Hikari.

## Release Checklist

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Update `CHANGELOG.md`, and update documentation if user-facing behavior changed.
3. Run release checks and build the signed APK:
   - `:app:lintRelease`
   - `:app:assembleRelease`
4. Verify the signed APK before uploading:
   - Signature verification (`apksigner verify --verbose --print-certs`), confirming certificate continuity for in-place updates
   - Zip alignment check (`zipalign -c -v 4`)
   - Package metadata check (`aapt2 dump badging`)
   - Record the SHA-256 digest in the release notes
5. Copy the verified signed APK to `hikari-android-v<version>.apk` and `app-release.apk`, then publish both together on the `v<version>` GitHub Release.

## Notes

- Keep release notes short and factual.
- Match the published binary name to the documented version.
- Do not hardcode the latest release version in `README.md` or `docs/README.md`; the Release badge links directly to `releases/latest`.

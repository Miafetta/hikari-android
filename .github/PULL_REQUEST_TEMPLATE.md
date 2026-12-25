## Summary

## Verification

Check only what you ran. Include the results and explain any checks you skipped. See `docs/TESTING.md` for details.

- [ ] `.\gradlew.bat :app:testDebugUnitTest`
- [ ] `.\gradlew.bat :app:assembleDebug`
- [ ] `.\gradlew.bat :app:lintDebug`
- [ ] `.\gradlew.bat :app:lintRelease`
- [ ] `pwsh -NoProfile -File tools/Test-ReleaseTools.ps1` (required when modifying `tools/`)
- [ ] Physical Android 12+ device verification with Shizuku (when changing runtime collection, sync, Keystore, or UI behavior)

## Notes

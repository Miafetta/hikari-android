# Changelog

## 2.0.4

- Restored edge-to-edge scrolling on the home screen, in Settings and in the app picker. Content can scroll behind the gesture bar, while the last item stays within reach above the navigation controls or on-screen keyboard.

## 2.0.3

- Fixed a bug that hid the no-results message when you closed the keyboard, cleared the search and searched again. On small screens with large text, you can scroll to read loading errors and reach the last app.
- Preserved the search query and selected apps across rotation, and made the foreground app filter easier to use with large text and right-to-left layouts.
- Saved privacy changes independently of connection drafts. If a privacy change cannot be saved, Hikari hides the preview and pauses uploads until you confirm and save the settings again.
- Updated the preview when privacy rules change and cleared sensitive values when Shizuku access is lost.
- Saved the server address and upload token together, excluded connection credentials from backups and added Android Keystore protection for upload tokens.
- Limited upload retries and prevented queued uploads from using outdated settings.

## 2.0.2

- Updated the Hikari adaptive launcher icon, themed monochrome layer, and README icon asset to the warm porcelain/coral four-point starlight and corona orbit design (sibling series with Tsuki 2.3.8).
- Replaced the foreground sync service notification small icon with the dedicated `ic_hikari_status` vector icon.
- Removed the unused legacy `hikari_icon.png` raster drawable and `ic_schedule_24` notification icon.

## 2.0.1

- Updated OkHttp to 4.12.0 and its Okio dependency to 3.6.0 to fix CVE-2023-3635.

## 2.0

- Renamed the app to Hikari and the package to `cafe.miafetta.hikari`.
- Renamed the application entry point to `HikariApplication`.
- Reorganized the repository documentation into a more formal open-source layout.
- Added an in-app stop sync button.
- Added a loading dialog while reading the installed app list.
- Added the Hikari launcher icon and refreshed core screen icons.
- Refactored the interface around the Hikari design system.
- Removed obsolete Status Sync resources and empty source/resource directories.

## 1.3.0

- Foreground service automatic sync loop.
- Shizuku-powered status collection and upload preview.
- Foreground app filtering and settings updates.

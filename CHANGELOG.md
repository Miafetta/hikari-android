# Changelog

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

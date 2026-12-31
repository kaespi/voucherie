# AGENTS.md

Voucherie is an Android app for storing and sharing coupons, with a self-hosted PHP server for synchronisation.
Coupons may represent real money: **security and prevention of data loss take precedence over all other goals.**

## Documentation

| Document | To be consulted |
|---|---|
| [docs/requirements.md](docs/requirements.md) | before features are added or changed |
| [docs/SECURITY.md](docs/SECURITY.md) | before encryption, accounts, groups, storage, notifications or the server are changed |
| [README.md](README.md) | for server setup, usage and release signing |
| [docs/play-store.md](docs/play-store.md), [docs/privacy.md](docs/privacy.md) | before the data collected, permissions or account deletion are changed |
| [CHANGELOG.md](CHANGELOG.md) | before a version is released |

These documents are to be updated in the same commit as the behaviour they describe.

## Structure

| Path | Contents |
|---|---|
| `core/` | Pure Kotlin without Android dependencies: encryption, synchronisation, search, reminders, codes, image processing |
| `core/…/Repository.kt` | Central class: coupons, folders, groups, account and synchronisation |
| `core/…/CouponReader.kt` | Interpretation of the text on a photographed coupon |
| `app/` | Android app (Jetpack Compose, CameraX, WorkManager); one activity, navigation in `MainViewModel.kt` |
| `server/` | PHP 8.1+ without dependencies; MySQL/MariaDB or SQLite |
| `.github/workflows/` | `checks.yml` for pull requests; `release.yml`, started by a tag such as `v1.3` (see [README](README.md#releasing)) |

Logic that does not require Android belongs in `core`. Dependency versions are kept in `gradle/libs.versions.toml`.

## Commands

JDK 17+, the Android SDK (platform 36), and `php` with `pdo_sqlite` and `openssl` are required.

```bash
./gradlew :core:test                 # includes end-to-end tests against the real PHP server
./gradlew :app:testDebugUnitTest     # UI tests with Robolectric; no device is needed
./gradlew :app:lintRelease
./gradlew :app:assembleDebug
```

- Individual tests are selected with `--tests '*RepositoryTest'`.
- Screenshots are written by the UI tests if `SCREENSHOT_DIR` is set.
- After server changes, `RepositoryTest` and `CompatibilityTest` are also to be run against MySQL/MariaDB (see [README](README.md#tests)).
  **The Voucherie tables in that database are dropped.**

## Preservation of data

**All data of users must remain accessible at all times.** Updates of the app and of the server may translate data, but must
never destroy, invalidate or hide them. This applies to every change:

- Everything ever written by a released version must remain readable: coupons, pictures, documents, accounts, settings and the
  server database. Fields, tables, setting names, file locations, context strings and the Keystore alias must therefore not be
  renamed, removed or given another meaning. New fields need a default value.
- Migrations only add or translate. They must be complete or without effect (transaction), repeatable, and tolerate being skipped
  over several versions. The old form is removed at the earliest once the new one has been written and read back.
- `config.php` of existing servers must continue to work. New settings must be optional or be reported clearly.
- App and server are updated independently and in any order. Each must work with the previous version of the other, and
  phones with different versions share the same coupons.
- What is not understood must be kept: unknown fields of a coupon (`CouponData.unknown`), unreadable coupons
  (`Repository.unreadable`) and their files, and a database of a newer server (`database_newer`).
- Data must never be deleted as a reaction to an error. Only the user may decide on this, after a warning. Files are deleted
  only after the transaction has been completed.
- `CompatibilityTest` reads data written by released versions (`core/src/test/resources/compatibility`). These files must never
  be changed or removed. If anything is stored in a new way, those of the new version are added before its release, as described there.
- If a requirement cannot be met without loss of data, the user is to be asked before anything is implemented.

## Security rules

- Coupon contents, pictures, documents, folder names and group names must never reach the server, logs or notifications on the
  lock screen in readable form.
- Encryption is implemented in `Crypto.kt` only, except for the spare account keys on the server (`Reset.php`). The context strings bound to each ciphertext (for example
  `item|vault|id|revision`) must not be changed, as existing data would become unreadable.
- The spare key allows a password to be reset by e-mail (see [SECURITY.md](docs/SECURITY.md#forgotten-passwords)). It must be
  handed to the server only when the user registers or sets an address, never at the request of the server. The links
  must be built from `url` in `config.php`, and must not tell the app which server to use.
- `username` must not be changed once an account exists, as it is part of the encryption. The e-mail address may change.
- Decrypted documents are kept in memory only (`Documents.descriptor`) and must not be written to disk. They are passed to
  other apps only after confirmation by the user.
- Coupons are read on the phone only (`CouponScanner.kt`). Cloud services must not be used for this, and the components of
  ML Kit that report to Google must remain removed in `AndroidManifest.xml`.
- Only HTTPS is permitted. The exception for `127.0.0.1` in `ApiClient.kt` serves the tests; cleartext traffic is
  blocked in the app itself.
- Updates are downloaded from the releases of this repository only. No data about the user may be sent with the request.
- `FLAG_SECURE`, the app lock and the exclusion from Android backups must be preserved.
- The signing key must be available to the release workflow only, never to pull requests. Actions are pinned to commit IDs.
- `server/config.php`, `keystore.properties` and `*.jks` must never be committed.

## Behaviour to be preserved

- An update closes the app. It must not be installed in the background while the app is in use or a coupon is being entered
  (`Updates.inUse`).
- Edits are saved locally first; all functions except accounts and groups work offline.
- Each coupon belongs to exactly one vault: the private one or that of a group. It receives a new ID when moved.
- If an amount is changed on two phones, the lower one is kept. Conflicting edits are marked for review. Deletion prevails
  over edits.
- When a coupon is read from a picture, doubtful values are left empty, and values entered by the user are never replaced.
- The folder is stored as a name inside the coupon and is therefore shared with the group.

## Pitfalls

- **Server API:** every action is a POST to `index.php?a=<action>`, so that ordinary shared hosting suffices.
  The only pages for browsers are in `page.php`: those behind the links in e-mails, and the one for deleting an account. Status 401
  must not be returned, as it breaks the Java HTTP client; 403 is used. New error codes are to be mapped in
  `MainViewModel.errorText`.
- **Schema changes:** the server database is upgraded in `Db.php` (`SCHEMA_VERSION`); upgrades must tolerate simultaneous
  requests. No migration exists yet in `SqliteStore`.
- **Format changes:** unknown coupon fields are dropped when a coupon is edited by app version 1.4 or older; later versions keep
  them. The measures taken for `document` (`update_app` in `Api.php`, `@EncodeDefault` in `Coupon.kt`) serve as an example.
- **Language:** up to Android 12, the chosen language applies to the activity only. Texts shown elsewhere, such as in
  notifications, are to be obtained with `context.localized()` (`Language.kt`).
- **`androidx.fragment`:** the explicit dependency must be retained. The version supplied by `biometric` causes crashes
  when pictures are chosen or permissions are requested.
- **App lock:** the current screen is replaced when the app locks. Work that must continue is to be started with
  `MainViewModel.run`, not in a composable.
- **Updates:** they are installed silently only if the user has allowed the app to install apps (`canInstallSilently`). A release is installed on all phones within about a day (`Updates.kt`), often before the server is updated. Each version of
  the app must therefore work with the previous version of the server. The names of the tag (`v1.4`) and of the file
  (`voucherie-1.4.apk`) are expected by installed apps and must not change, nor may the package name or the signing key.
- **Robolectric:** the camera, ML Kit, Android Keystore and system dialogs are not covered. Related changes are to be checked on
  a device or emulator.

## Conventions

- Kotlin official code style; comments explain reasons rather than mechanics.
- The addresses of `docs/privacy.md` and `docs/delete-account.md` are stated in the app and must not change.
- Texts shown to users are kept in `strings.xml` and written in plain English. Every text is also translated in `values-de`
  (informal "du"); those containing "ß" are repeated with "ss" in `values-de-rCH`. For a further language, `values-…`,
  `locales_config.xml` and `Language.AVAILABLE` are to be extended. Texts of the server are given in both languages (`inLanguage`).
- Commits are authored by the GitHub user who is logged in (`gh api user`), not by the coding agent; co-author entries are
  permitted. The e-mail address is taken from that user's latest commit in this repository, otherwise from the GitHub
  profile, otherwise `<id>+<login>@users.noreply.github.com` is used.
- Every change noticeable to users is entered in `CHANGELOG.md`, in plain English and from the user's point of view. It is
  stated whether the server must be updated.
- For every app handed out, `versionCode` and `versionName` are increased in `app/build.gradle.kts`: the second number for new
  features, the third for corrections.
- Bug fixes are accompanied by a regression test where feasible.

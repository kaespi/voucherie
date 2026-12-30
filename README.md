# Voucherie

An Android app for coupons and vouchers: photograph the code, get reminded before it expires, show it
at the checkout at full brightness, and share it with your family. Coupons are encrypted on the phone before they
reach your server.

- **Coupons** with store, description, optional amount (or discount in percent) and expiration date, and a QR code, bar code,
  photo or text code. Partly used vouchers can be reduced by the amount spent.
- **Scan coupon**: photograph the whole coupon, and the form is filled in: name, description, amount, expiration date
  and code. The phone itself does the reading, without internet. Check the result before saving; doubtful values are
  left empty. Texts in English, German, French, Italian, Spanish and Dutch are understood.
- **Camera** inside the app: crop the picture, adjust brightness and contrast, or turn it into clean black
  and white. If the code is readable, the app also draws it afresh, which scans better than any photo.
- **Documents**: attach one PDF, picture or other file of up to 5 MB to each coupon. PDFs and pictures are shown
  inside the app, and a code in them is recognised.
- **Checkout view**: white background, full brightness, adjustable size.
- **Folders, search and sorting** by name, amount or expiration date, and a **compact list** with one line per coupon.
- **Reminders** two weeks and two days before expiration; days and time can be changed.
- **Groups** to share coupons. Works offline; changes are exchanged when there is a connection.
- **English and German**, as set on the phone or chosen in the app.

## Installing the app

1. On your Android phone (8.0 or newer), open the [latest release](https://github.com/kaespi/voucherie/releases/latest) and
   download `voucherie-….apk`.
2. Open the file. Android asks once whether your browser may install apps.

**Updates** are installed by the app itself, usually within a day, while you are not using it and the phone is on Wi-Fi. Allow this
once under *Settings → About Voucherie → Allow* (Android 12 or newer). Otherwise, and on older phones, a message tells you about
each new version, and you confirm it. Automatic updates can be switched off there as well.

What is new in each version is listed in the [changelog](CHANGELOG.md).

The app works without any server. You need one only for sharing, for several phones, or as a backup.

## Setting up the server

You need web space with HTTPS and PHP 8.1 or newer that can send e-mail (`mail()`), and a MySQL/MariaDB database (or SQLite).

1. Create an empty database and a database user for it.
2. Copy `server/config.sample.php` to `server/config.php` and fill in the database and a long
   `registration_code` of your choice. Strangers cannot create accounts without that code.
   Also fill in `url`, `mail_from` and `reset_key`, which are needed for resetting forgotten passwords.
3. Upload the **contents** of `server/` by FTP to a folder on your web space, for example `voucherie`.
   Include the two `.htaccess` files, which FTP programs may hide.
4. Open `https://example.com/voucherie/` in a browser. The answer `The Voucherie server is running`
   means that the server works. The tables are created automatically. If a setting for e-mail is missing, the answer says which.
   If you see `not_configured`, `config.php` is missing. For `server_error`, look at the PHP error log.

MySQL must accept requests of 8 MB for large documents (`max_allowed_packet`). This is usually the case.

**Updating:** upload the new files over the old ones, but keep your `config.php`. The database is upgraded on the
next request. Update the server first, then the app on all phones: version 1.0 of the app cannot change coupons
that have a document. When coming from version 1.2 or older, add `url`, `mail_from` and `reset_key` to `config.php`.
All data are kept, but do not upload older files again after an update: they refuse to work with the upgraded database.

Back up the database regularly, as with any other data. A copy of it does not reveal your coupons, **as long as the
`reset_key` is not next to it**: keep a copy of `config.php` in a different place. If the key is lost, everything goes
on working, but all users have to set their e-mail address again before they can reset a password.

## Sharing with someone

1. Each person opens *Groups → Create account* and enters the server address, the registration code, their
   e-mail address and a password, and then opens the link in the e-mail to confirm the address.
2. One person creates a group and taps *Invite → Scan their code*. The other one shows the code
   under *Groups*, and then accepts the invitation there.
3. Assign coupons to the group with the people icon, or while editing.

A coupon is either private or in one group. Everyone in the group can see, change and delete it.

**Lost phone?** Change your password on another phone, which signs out the lost one. If it was your only
phone, install the app on a new one and sign in, or use *Forgot password* to get a link by e-mail.

## Building

Requires JDK 17+ and the Android SDK (platform 36).

```bash
./gradlew :app:assembleDebug
```

For a release build that you can update later, create a signing key once and keep it safe:

```bash
keytool -genkeypair -keystore voucherie.jks -alias voucherie -keyalg RSA -keysize 4096 -validity 10000
```

Describe it in `keystore.properties` next to this file (git ignores both files):

```properties
storeFile=voucherie.jks
storePassword=...
keyAlias=voucherie
keyPassword=...
```

```bash
./gradlew :app:assembleRelease
```

The app is built for phones with ARM processors, as practically all are. Debug builds also run on x86-64 emulators.

Android only installs an update if it is signed with the same key as the installed app.

## Tests

```bash
./gradlew test
```

The tests in `core` start the real PHP server (`php` with `pdo_sqlite` and `openssl` must be installed) and let several
simulated phones synchronise through it. Set `VOUCHERIE_TEST_DSN`, `VOUCHERIE_TEST_USER` and
`VOUCHERIE_TEST_PASSWORD` to use an **empty** MySQL database instead. Its tables are dropped.
`CompatibilityTest` makes sure that data from all versions since 1.4 stay readable after an update, on the phone and on the server.

GitHub runs all tests, with SQLite and with MariaDB, for every pull request.

## Releasing

1. Increase `versionCode` and `versionName` in `app/build.gradle.kts`, describe the version in `CHANGELOG.md`, and
   merge both into `main`.
2. Push a tag with the same version:

   ```bash
   git tag v1.3 origin/main
   ```

   ```bash
   git push origin v1.3
   ```

   Creating a release with a new tag on the GitHub website works as well. The files are then added to it after a few minutes.

GitHub then runs all tests again and publishes a release with the signed app, the server files and the entry from the
changelog. Nothing is published if the tag does not match the version, a test fails or the key is not the usual one.

**A release reaches all phones within about a day.** A faulty one cannot be taken back, as Android does not install older versions;
publish a corrected version with a higher number. Mark a release as *pre-release* to try it out first: phones ignore it.

This needs two secrets, to be set once under *Settings → Secrets and variables → Actions*:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | the output of `base64 voucherie.jks` |
| `KEYSTORE_PROPERTIES` | the contents of `keystore.properties`, with `storeFile=voucherie.jks` |

If you publish your own version, use your own key, put the SHA-256 digest of its certificate into `.github/workflows/release.yml`,
and change `REPOSITORY` in `Releases.kt`, where the app looks for updates.

## Code

| Folder   | Contents |
|----------|----------|
| `core`   | Everything that does not need Android: encryption, synchronisation, search, reminders, reading and drawing codes, understanding the text on coupons, picture clean-up |
| `app`    | The Android app (Jetpack Compose) |
| `server` | The PHP server |
| `docs`   | [How the data is protected](docs/SECURITY.md), [privacy policy](docs/privacy.md), [publishing on Google Play](docs/play-store.md) (not in use) |
| `store`  | Pictures for Google Play |

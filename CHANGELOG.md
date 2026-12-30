# Changelog

All notable changes to Voucherie, newest first. The version number applies to the app; changes to the server are
mentioned where they matter.

## 1.5 – 2026-12-30

### Added
- **German**: the app uses the language of your phone. Another one can be chosen in the settings under *Display*. The e-mails and
  web pages of the server follow.
- **Compact list**: one line per coupon with store, validity and amount, so that many more fit on the screen. Switch it on in the menu of the
  list or in the settings.
- **Currencies to choose from**: tap the arrow next to the amount. Any other currency can still be typed.
- **Discounts in percent**: choose % instead of a currency.

### Changed
- When sorting by amount, percentages come after amounts of money.
- Your data are protected better against mishaps during updates. The app keeps coupons that it cannot read, for example those
  changed by a newer version on another phone, tells you about them, and shows them once it has been updated. If older server
  files are uploaded by mistake, the server refuses to work instead of touching the newer database.

### Update notes
- Phones with version 1.4 install this version by themselves if you allowed it. Your coupons stay.
- Update the server to get its e-mails and pages in German and for the protection above. The database and `config.php` stay as they are. The app
  also works with servers of versions 1.3 and 1.4.

## 1.4 – 2026-12-30

### Added
- **Voucherie updates itself**: new versions are downloaded from GitHub over Wi-Fi and installed while you are not using the app.
  Allow this once in the settings under *About Voucherie*. Otherwise, and up to Android 11, you are told about new versions and
  confirm them. It can also be switched off there.
- **Delete an account without the app**, for example after losing the phone: open `index.php?page=delete` on your server in a
  browser. [Instructions](docs/delete-account.md)
- The settings contain links to the [privacy policy](docs/privacy.md) and to the instructions for setting up a server.

### Changed
- Coupons that someone added to other people's groups no longer show that person's name after the account was deleted.

### Update notes
- This version has to be installed by hand one last time, over the old one. Your coupons stay.
- Update the server for deleting accounts in a browser and for the change above. `config.php` stays as it is. The app also works with a server of version 1.3.

## 1.3 – 2026-12-30

### Added
- **Reset a forgotten password by e-mail**: *Forgot password* sends you a link. Open it on your phone and choose a new
  password; your coupons are still there. The link is valid for one hour and works once.
- The e-mail address can be changed in the settings. The new one counts as soon as it is confirmed.

### Changed
- You create an account and sign in with your **e-mail address** instead of a user name.
- There are no recovery codes any more.
- For the link to work, the server keeps an encrypted spare key to your coupons. A stolen copy of the database still reveals
  nothing, but someone who controls the server or your mailbox could get at your coupons.
  [More about this](docs/SECURITY.md#forgotten-passwords)

### Update notes
- **The server must be updated first**, then the app on all phones. Three new settings are needed in `config.php`: `url`,
  `mail_from` and `reset_key` (see `config.sample.php`). Without them everything else works, but no accounts can be created.
- Existing accounts keep their user name, and nothing changes for them until you add an e-mail address in the settings.
  The app reminds you. Until then, a forgotten password can only be reset with version 1.2 of the app and the recovery code.

## 1.2.1 – 2026-12-30

### Added
- This changelog.

The app itself works as in 1.2. The server does not need an update.

## 1.2 – 2026-12-30

### Added
- **Scan coupon**: photograph the whole coupon or choose a picture, and the form is filled in with the name, description,
  amount, expiration date and code. The phone itself does the reading, without internet. Doubtful values are left empty,
  and nothing you typed is replaced.

### Changed
- The app is considerably larger (about 32 MB instead of 3.5 MB), because it contains the models for recognising texts and codes.
- Only phones with ARM processors are supported, as practically all are.

### Fixed
- A new coupon form opened at the scroll position of the previous one.

The server does not need an update.

## 1.1 – 2026-12-30

### Added
- **Documents**: one PDF, picture or other file of up to 5 MB can be attached to each coupon. PDFs and pictures are shown
  inside the app, and a code in them is recognised.

### Update notes
- Update the server first, then the app on all phones. The database is upgraded by itself.
- Version 1.0 of the app cannot change coupons that have a document.

## 1.0 – 2026-12-30

First version.

- Coupons with store, description, amount, expiration date and a QR code, bar code, photo or text code
- Camera with cropping, brightness and contrast; codes are recognised and drawn afresh
- Checkout view at full brightness with adjustable size
- Folders, search and sorting
- Reminders before coupons expire, at times of your choice
- Groups for sharing coupons, with end-to-end encryption and your own PHP server
- App lock with fingerprint, face or phone PIN

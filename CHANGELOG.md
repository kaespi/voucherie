# Changelog

All notable changes to Voucherie, newest first. The version number applies to the app; changes to the server are
mentioned where they matter.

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

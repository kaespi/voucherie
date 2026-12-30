# How Voucherie protects your coupons

A voucher code is money. Coupons are therefore encrypted on the phone, and **the server never decrypts them**. A copy of the
database is of no use to anybody. There is one deliberate exception to "only you hold the key": so that a forgotten
password can be reset by e-mail, the server keeps an encrypted [spare key](#forgotten-passwords).

## What is protected from whom

| Someone who… | …learns |
|---|---|
| copies the database or its backup, but not `config.php` | e-mail addresses, who shares a group with whom, number, size and time of changes. No store names, amounts, codes, pictures, documents, folder or group names |
| can also change the database | the same. They can delete or withhold data, but not read or forge coupons, pass off an old version of a coupon as a newer one, or make up a link for resetting a password |
| controls the whole server, or has the database **and** `config.php` | the coupons of everybody who has set an e-mail address, and those of the groups they are in |
| can read your e-mail | your coupons, by having a password reset. You notice, because your phones are signed out |
| listens on the network | nothing beyond the server's name; only HTTPS is accepted, by the app and by the server |
| finds your locked phone | that a coupon expires, if a reminder is on the lock screen, but not which one |
| gets hold of your unlocked phone | nothing without fingerprint, face or phone PIN, unless you opened the app within the last minute |

Not protected against: malware with full control over the phone, and people you invited to a group. Someone who
leaves a group may have copied the codes seen before. Their app no longer gets anything from the server,
but the group's key is not replaced. If you part on bad terms, create a new group and move the coupons.

## Keys

```
password ──Argon2id──┬─ login proof ──► server (stores only a hash of it)
                     └─ wrap key ─┐
reset_key (config.php) ── HKDF ───┴─► account key (random) ─► vault keys ─► coupons, pictures, documents, names
                                                          └─► private X25519 key
```

- Every user has a random **account key**. The server holds it twice: encrypted with a key
  derived from the password, and with one derived from `reset_key` on the server (the spare key).
- A **vault** is a set of coupons with its own random key: one private vault per user, one vault per group.
- Passwords go through Argon2id (64 MiB, 3 passes). The app refuses weaker parameters, even if
  the server asks for them.
- All encryption is AES-256-GCM. Each ciphertext is tied to its place (coupon, vault, revision), so encrypted
  values cannot be exchanged for one another.

## Forgotten passwords

Whoever wants to give back coupons without the password needs a key to them. The server therefore receives the account key
over HTTPS when an account is created or an e-mail address is set, encrypts it, and stores only the result. This is
limited as follows:

- The spare key is encrypted with `reset_key` from `config.php`, which is not in the database, and is tied to
  the account and the e-mail address. It cannot be redirected to another mailbox by changing the database.
- It is handed out only for a link sent to that address. The link contains 256 random bits, is valid for one hour and works
  once. Only a keyed hash of it is stored.
- The secret is behind the `#` of the link, so that it does not appear in the web server's log. The page behind the
  link passes it to Voucherie only. The app then uses the server that the user entered, never one named by a link.
- Links lead to the address in `config.php`, not to the one of the request, which could be forged.
- The answer does not tell whether an address has an account. The number of mails is limited.
- Setting another address requires the password. It counts once confirmed, and the old address is notified.
  After a reset, a notification is sent as well, and all phones have to sign in again.
- The app hands over the key only when the user creates an account or sets an address. Accounts from before version 1.3
  have no spare key until then, and the server cannot get at their private coupons.

## Inviting someone

The group key is encrypted with X25519 for the invited person, and authenticated with the inviting person's
key. The danger here is a manipulated server that hands out its own key in place of the
other person's. That is why the app has you scan a QR code on the other phone, or compare a safety code.
The confirmed key is remembered, and a later change is refused.

## On the phone

- Coupons, pictures and documents are stored encrypted. The account key is protected by a key in the Android Keystore,
  which cannot be copied off the phone.
- PDFs and pictures are shown inside the app, without a readable copy on the phone's storage. Other files can only be
  opened with another app. You are warned before, because that app may keep a copy. The original of an attached file
  stays where you took it from.
- Screenshots, screen recording and the preview among recent apps are blocked.
- Android's cloud backup and device transfer are switched off for the app.
- Photos are taken inside the app and never reach the gallery. Metadata such as the location is removed.
- Coupons are read by neural networks inside the app (Google ML Kit). Pictures and texts are not sent anywhere, and it works
  in flight mode. The usage statistics that ML Kit would report to Google are removed from the app.
- The app updates itself from the [releases on GitHub](https://github.com/kaespi/voucherie/releases). Android installs an
  update only if it is signed with the same key as the installed app, and is not older. Somebody who takes over the GitHub
  repository can therefore not distribute an app of their own, **unless they also get the signing key**, which the release workflow
  uses. Protect the GitHub account with two-factor authentication.
- Coupons that the app cannot read are never deleted by it, for example those saved by a newer version. It tells you about them,
  and they appear after the update.
- The app lock guards the user interface. It does not take part in the encryption, because reminders have to
  be able to read expiration dates while the phone is in your pocket.

## On the server

- Sign-in attempts are limited per user and address. Session tokens are stored only as hashes and expire
  after 180 days without use. Changing the password ends all other sessions.
- New accounts need the registration code from `config.php`.
- An account can also be deleted in a browser (`page.php`), with a link sent to its e-mail address, which works like the one for
  resetting the password. Groups of the deleted user are taken over by another member, so that nobody loses coupons.
- Deleting a coupon erases its contents, picture and document from the database. Only an empty marker remains, so that
  other phones learn about it. Your hosting provider's backups may keep the encrypted data for longer.

# How Voucherie protects your coupons

A voucher code is money. The guiding idea is therefore: **the server never sees a coupon**. Whoever
breaks into the web space, copies the database or runs the server gets only encrypted data.

## What is protected from whom

| Someone who… | …learns |
|---|---|
| copies the database or its backup | user names, who shares a group with whom, number, size and time of changes. No store names, amounts, codes, pictures, documents, folder or group names |
| controls the server | the same. They can also delete or withhold data, but not read or forge coupons, nor pass off an old version of a coupon as a newer one |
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
recovery code ──HKDF── wrap key ──┴─► account key (random) ─► vault keys ─► coupons, pictures, documents, names
                                                          └─► private X25519 key
```

- Every user has a random **account key**. The server holds it twice: encrypted with a key
  derived from the password, and with one derived from the recovery code.
- A **vault** is a set of coupons with its own random key: one private vault per user, one vault per group.
- Passwords go through Argon2id (64 MiB, 3 passes). The app refuses weaker parameters, even if
  the server asks for them.
- All encryption is AES-256-GCM. Each ciphertext is tied to its place (coupon, vault, revision), so encrypted
  values cannot be exchanged for one another.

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
- The app lock guards the user interface. It does not take part in the encryption, because reminders have to
  be able to read expiration dates while the phone is in your pocket.

## On the server

- Sign-in attempts are limited per user and address. Session tokens are stored only as hashes and expire
  after 180 days without use. Changing the password ends all other sessions.
- New accounts need the registration code from `config.php`.
- Deleting a coupon erases its contents, picture and document from the database. Only an empty marker remains, so that
  other phones learn about it. Your hosting provider's backups may keep the encrypted data for longer.

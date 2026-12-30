# Privacy policy of Voucherie

Last changed: 30 December 2026

Voucherie is an Android app for coupons and vouchers, developed by Kaspar Giger, Switzerland. It has no advertising, no
tracking and no analytics, and the developer receives no data from it.

## Without an account

Your coupons, pictures and documents are stored on your phone only, encrypted. They are not sent anywhere.

- The **camera** is used for photographing coupons and scanning codes, only when you ask for it. Pictures are read on the
  phone itself. The location and other details stored in a picture are removed.
- **Notifications** remind you before coupons expire. They do not show which coupon it is while the phone is locked.

## Updates

About twice a day, the app asks GitHub whether there is a new version, and downloads it from there. Nothing about you, your
phone or your coupons is sent, but GitHub sees your IP address, as with any website
([GitHub's privacy statement](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement)).
You can switch this off: *Settings → Install updates automatically*.

## With an account

An account is optional. It is created on a server that **you** choose, by entering its address. Such a server is run by
yourself or by someone you know; the developer offers no public server. Whoever runs it is responsible for the data on it.
The following is sent to that server, always over an encrypted connection:

| Data | Purpose |
|---|---|
| E-mail address | signing in, being found by people who want to share with you, resetting the password |
| Password | is not sent. The server only receives a value calculated from it and stores a hash of that |
| Coupons, pictures, documents, names of folders and groups | using several phones, backup and sharing. They are encrypted on the phone |
| A spare key, encrypted | giving you your coupons back when you reset a forgotten password |
| Who is in which group, and time and size of changes | sharing |

People in a group with you see your e-mail address (or user name) and the coupons in that group.

Someone who controls the whole server could use the spare key to read your coupons. Choose a server that you trust.
[How the data is protected](SECURITY.md) describes this in detail.

The server also sees the IP address of your phone, as with any website, and its web host may log it. It is told the language of the
app, for the e-mails, but does not store it. To prevent the
guessing of passwords, Voucherie keeps a hash of it for a short time.

Nothing is sold, or passed on to anyone else.

## How long data is kept, and how to delete it

- Coupons remain until you delete them. Their contents are then erased from the server as well.
- Uninstalling the app erases everything on the phone. An account on a server remains until you delete it.
- [Delete your account](delete-account.md) in the app or in a browser. Backups made by the server's web host may contain
  the encrypted data for longer.

## Contact

Questions about the app: [open an issue](https://github.com/kaespi/voucherie/issues) (visible to everyone, so do
not mention anything private). For questions about the data on a server,
please ask the person who runs it.

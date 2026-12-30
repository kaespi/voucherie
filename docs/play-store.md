# Publishing on Google Play

**Not in use at present:** the app is distributed through GitHub and updates itself. Google Play does not allow that. Before
publishing there, remove `Updates.kt` and its three permissions in `AndroidManifest.xml`, and adapt the
[privacy policy](privacy.md).

What to enter in the [Play Console](https://play.google.com/console). The pictures are in the folder [store](../store).
Google changes its forms from time to time; if a question is missing here, [SECURITY.md](SECURITY.md) and
[privacy.md](privacy.md) should contain the answer.

## Order of steps

1. Open a developer account and have your identity verified. Google shows your name, country and an e-mail address publicly.
2. Create the app: name *Voucherie*, language *English*, app, free of charge.
3. **Signing key:** before uploading anything, choose to use *your own* app signing key (*App integrity → App signing*)
   and follow the instructions for a Java keystore with `voucherie.jks`. If Google creates a new key instead, phones that
   have the app from GitHub cannot be updated. **They would have to uninstall it, and coupons not on a server would be lost.**
4. Build the app with `./gradlew :app:bundleRelease`, upload `app/build/outputs/bundle/release/app-release.aab` as an *internal
   test*, and try it on your own phone, once as an update of the installed app.
5. Fill in the forms below.
6. Personal accounts opened after November 2023 need a *closed test* with at least 12 people who take part for 14 days without
   interruption. Then apply for access to production.
7. Publish. For later versions, upload the new `.aab` file.

## Store listing

| Field | Text |
|---|---|
| App name | Voucherie |
| Short description | Store coupons and vouchers, get reminded in time, and share them with family. |
| Category | Shopping |
| Privacy policy | `https://github.com/kaespi/voucherie/blob/main/docs/privacy.md` |

Full description:

```text
Vouchers get lost, and coupons expire in a drawer. Voucherie keeps them in one place, reminds you in time, and shows the code when you need it at the checkout.

• Scan a coupon: photograph it, and name, amount, expiration date and code are filled in. This happens on your phone, without internet.
• QR codes, bar codes, passwords, photos and PDF documents
• Large and bright display for the scanner at the checkout
• Reminders two weeks and two days before a coupon expires, or whenever you like
• Reduce the amount when you have used only a part
• Folders, search and sorting

YOUR COUPONS ARE MONEY
Everything is stored encrypted. The app can be locked with your fingerprint, face or PIN. No advertising, no tracking, no analytics.

SHARING, IF YOU WANT
The app works without an account. To share coupons with your family or use several phones, you need a server of your own: ordinary web space with PHP is enough. There is no central server that collects everybody's coupons. The instructions and the source code are on GitHub.
```

## App content

| Form | Answer |
|---|---|
| Access to the app | Most functions need no account. For the others: address of your server, and e-mail address and password of an account made for the reviewers. Do not use an account with real coupons. |
| Advertising | None |
| Content rating | Category *utility*; no violence, gambling or similar. Users can exchange content with people they invited. |
| Target audience | 18 and over |
| Financial features | None: the app stores coupons, but does not sell or pay |
| Account deletion | `https://github.com/kaespi/voucherie/blob/main/docs/delete-account.md` |

## Data safety

An account is optional, and its data goes to a server chosen by the user. It is stated nevertheless, as it leaves the phone:

| Question | Answer |
|---|---|
| Does the app collect data? | Yes |
| Encrypted in transit? | Yes |
| Can users request deletion? | Yes |
| E-mail address, user IDs | collected, optional; app functionality, account management |
| Photos; files and documents; other content created by users | collected, optional; app functionality |
| Shared with third parties | None |
| Location, contacts, diagnostics, advertising ID and all others | not collected |

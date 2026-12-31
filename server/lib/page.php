<?php
/**
 * The pages for browsers: those behind the links in e-mails, and the one for deleting an account without the app.
 * The secret after the # stays in the browser until the button is tapped.
 */
declare(strict_types=1);
defined('VOUCHERIE') or exit;

function showPage(string $page): never
{
    [$title, $text, $button, $done] = match ($page) {
        'reset' => [
            inLanguage('Set a new password', 'Neues Passwort setzen'),
            inLanguage('Tap the button on the phone where Voucherie is installed. You can then choose a new password in the app.',
                'Tippe auf dem Telefon mit Voucherie auf die Schaltfläche. Danach kannst du in der App ein neues Passwort wählen.'),
            inLanguage('Open Voucherie', 'Voucherie öffnen'), ''],
        'confirm' => [
            inLanguage('Confirm your e-mail address', 'Bestätige deine E-Mail-Adresse'),
            inLanguage('If you forget your password, you can then reset it with a link sent to this address.',
                'Wenn du dein Passwort vergisst, kannst du es dann mit einem Link an diese Adresse zurücksetzen.'),
            inLanguage('Confirm', 'Bestätigen'),
            inLanguage('Thank you, your e-mail address is confirmed. You can close this page.',
                'Danke, deine E-Mail-Adresse ist bestätigt. Du kannst diese Seite schliessen.')],
        'delete' => [
            inLanguage('Delete your Voucherie account', 'Lösche dein Voucherie-Konto'),
            inLanguage('This deletes your account and your private coupons from this server, forever. Coupons you added to groups with '
                . 'other people stay there. Groups you own are passed on to another member, or deleted if there is none.',
                'Das löscht dein Konto und deine privaten Gutscheine endgültig von diesem Server. Gutscheine, die du in Gruppen mit '
                . 'anderen Personen gelegt hast, bleiben dort. Deine eigenen Gruppen gehen an ein anderes Mitglied über, oder werden gelöscht, wenn es keines gibt.'),
            inLanguage('Delete account', 'Konto löschen'),
            inLanguage('Your account was deleted. Coupons may remain on your phone until you uninstall the app.',
                'Dein Konto wurde gelöscht. Auf deinem Telefon können Gutscheine bleiben, bis du die App deinstallierst.')],
    };
    $language = inLanguage('en', 'de');
    $label = inLanguage('E-mail address of the account', 'E-Mail-Adresse des Kontos');
    $send = inLanguage('Send link', 'Link senden');
    $noScript = inLanguage('Please switch on JavaScript for this page.', 'Bitte schalte JavaScript für diese Seite ein.');
    $texts = json_encode([
        'done' => $done,
        'failed' => inLanguage('That did not work. Please try again later.', 'Das hat nicht geklappt. Bitte versuche es später nochmals.'),
        'linkFirst' => inLanguage(' To make sure that it is you, a link is sent to you first.', ' Damit sicher ist, dass du es bist, bekommst du zuerst einen Link.'),
        'linkSent' => inLanguage('If there is an account with this address, you will receive a link shortly. It is valid for one hour.',
            'Wenn es ein Konto mit dieser Adresse gibt, bekommst du gleich einen Link. Er ist eine Stunde lang gültig.'),
        'incomplete' => inLanguage('This link is incomplete. Please open it again from the e-mail.', 'Dieser Link ist unvollständig. Bitte öffne ihn nochmals aus der E-Mail.'),
        'onPhone' => inLanguage('Please open this link on the phone where Voucherie is installed.', 'Bitte öffne diesen Link auf dem Telefon, auf dem Voucherie installiert ist.'),
        'problems' => [
            'email_taken' => inLanguage('Another account already uses this e-mail address.', 'Ein anderes Konto verwendet diese E-Mail-Adresse bereits.'),
            'bad_email' => inLanguage('Please check the e-mail address.', 'Bitte prüfe die E-Mail-Adresse.'),
            'bad_link' => inLanguage('This link has expired or was already used. Please request a new one.',
                'Dieser Link ist abgelaufen oder wurde schon verwendet. Bitte fordere einen neuen an.'),
            'too_many_attempts' => inLanguage('Too many attempts. Please wait 15 minutes.', 'Zu viele Versuche. Bitte warte 15 Minuten.'),
            'mail_not_configured' => inLanguage('This server cannot send e-mail. Please delete the account in the app, or ask the person who runs the server.',
                'Dieser Server kann keine E-Mails senden. Bitte lösche das Konto in der App oder frage die Person, die den Server betreibt.'),
        ],
    ], JSON_HEX_TAG | JSON_UNESCAPED_UNICODE | JSON_THROW_ON_ERROR);
    $nonce = base64_encode(random_bytes(16));
    header('Content-Type: text/html; charset=utf-8');
    header("Content-Security-Policy: default-src 'none'; script-src 'nonce-$nonce'; style-src 'nonce-$nonce'; connect-src 'self'; "
        . "base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
    echo <<<HTML
        <!DOCTYPE html>
        <html lang="$language">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <meta name="robots" content="noindex">
        <title>Voucherie: $title</title>
        <style nonce="$nonce">
            :root { color-scheme: light dark }
            body { font: 1.1rem/1.5 system-ui, sans-serif; max-width: 28rem; margin: 15vh auto 0; padding: 0 1.5rem }
            h1 { font-size: 1.5rem }
            a, button { display: inline-block; font: inherit; color: #fff; background: #00695c; border: 0; border-radius: 2rem; padding: .7rem 1.6rem; text-decoration: none; cursor: pointer }
            .delete { background: #b3261e }
            input { display: block; box-sizing: border-box; width: 100%; font: inherit; padding: .6rem; margin: .3rem 0 1rem }
            [hidden] { display: none !important }
        </style>
        </head>
        <body>
        <h1>$title</h1>
        <p id="text">$text</p>
        <p id="request" hidden><label>$label <input id="email" type="email" autocomplete="email"></label>
            <button id="send" type="button">$send</button></p>
        <p><a id="go" class="$page" role="button" href="#" hidden>$button</a></p>
        <p id="note" role="status"></p>
        <noscript><p>$noScript</p></noscript>
        <script nonce="$nonce">
            const get = id => document.getElementById(id), page = '$page', token = location.hash.slice(1);
            const texts = $texts;
            const text = get('text'), go = get('go'), note = get('note');
            // The error code of the answer, or undefined if all is well
            async function call(action, data) {
                const answer = await fetch('index.php?a=' + action, { method: 'POST', body: JSON.stringify(data) });
                return (await answer.json()).error;
            }
            /** Runs on a tap only: programs that check e-mails for viruses open links, too. */
            async function run(button, action, data, success) {
                if (button.hidden) return;
                button.hidden = true;
                let error;
                try { error = await call(action, data); } catch (e) { error = 'failed'; }
                note.textContent = error ? texts.problems[error] || texts.failed : success;
                if (!error) text.hidden = true;
                button.parentElement.hidden = button.hidden = !error || error === 'bad_link' || error === 'email_taken';
            }
            if (page === 'delete' && token === '') {
                text.append(texts.linkFirst);
                get('request').hidden = false;
                get('send').onclick = () => run(get('send'), 'requestDeletion', { email: get('email').value.trim().toLowerCase() }, texts.linkSent);
            } else if (!/^[a-f0-9]{64}$/.test(token)) {
                text.textContent = texts.incomplete;
            } else if (page === 'reset') {
                // Names the app, so that no other one can receive the secret.
                go.href = 'intent://reset/' + token + '#Intent;scheme=voucherie;package=app.voucherie;end';
                go.hidden = !/Android/.test(navigator.userAgent);
                if (go.hidden) text.textContent = texts.onPhone;
            } else {
                go.hidden = false;
                go.onclick = event => {
                    event.preventDefault();
                    run(go, page === 'confirm' ? 'confirmEmail' : 'finishDeletion', { token }, texts.done);
                };
            }
        </script>
        </body>
        </html>
        HTML;
    exit;
}

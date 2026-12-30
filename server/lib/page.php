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
        'reset' => ['Set a new password', 'Tap the button on the phone where Voucherie is installed. You can then choose a new password in the app.', 'Open Voucherie', ''],
        'confirm' => ['Confirm your e-mail address', 'If you forget your password, you can then reset it with a link sent to this address.', 'Confirm',
            'Thank you, your e-mail address is confirmed. You can close this page.'],
        'delete' => ['Delete your Voucherie account', 'This deletes your account and your private coupons from this server, forever. Coupons you added to groups with '
            . 'other people stay there. Groups you own are passed on to another member, or deleted if there is none.', 'Delete account', 'Your account was deleted. Coupons may remain on your phone until you uninstall the app.'],
    };
    $nonce = base64_encode(random_bytes(16));
    header('Content-Type: text/html; charset=utf-8');
    header("Content-Security-Policy: default-src 'none'; script-src 'nonce-$nonce'; style-src 'nonce-$nonce'; connect-src 'self'; "
        . "base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
    echo <<<HTML
        <!DOCTYPE html>
        <html lang="en">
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
        <p id="request" hidden><label>E-mail address of the account <input id="email" type="email" autocomplete="email"></label>
            <button id="send" type="button">Send link</button></p>
        <p><a id="go" class="$page" role="button" href="#" hidden>$button</a></p>
        <p id="note" role="status"></p>
        <noscript><p>Please switch on JavaScript for this page.</p></noscript>
        <script nonce="$nonce">
            const get = id => document.getElementById(id), page = '$page', token = location.hash.slice(1);
            const text = get('text'), go = get('go'), note = get('note');
            // The error code of the answer, or undefined if all is well
            async function call(action, data) {
                const answer = await fetch('index.php?a=' + action, { method: 'POST', body: JSON.stringify(data) });
                return (await answer.json()).error;
            }
            const problems = {
                email_taken: 'Another account already uses this e-mail address.',
                bad_email: 'Please check the e-mail address.',
                bad_link: 'This link has expired or was already used. Please request a new one.',
                too_many_attempts: 'Too many attempts. Please wait 15 minutes.',
                mail_not_configured: 'This server cannot send e-mail. Please delete the account in the app, or ask the person who runs the server.',
            };
            /** Runs on a tap only: programs that check e-mails for viruses open links, too. */
            async function run(button, action, data, success) {
                if (button.hidden) return;
                button.hidden = true;
                let error;
                try { error = await call(action, data); } catch (e) { error = 'failed'; }
                note.textContent = error ? problems[error] || 'That did not work. Please try again later.' : success;
                if (!error) text.hidden = true;
                button.parentElement.hidden = button.hidden = !error || error === 'bad_link' || error === 'email_taken';
            }
            if (page === 'delete' && token === '') {
                text.append(' To make sure that it is you, a link is sent to you first.');
                get('request').hidden = false;
                get('send').onclick = () => run(get('send'), 'requestDeletion', { email: get('email').value.trim().toLowerCase() },
                    'If there is an account with this address, you will receive a link shortly. It is valid for one hour.');
            } else if (!/^[a-f0-9]{64}$/.test(token)) {
                text.textContent = 'This link is incomplete. Please open it again from the e-mail.';
            } else if (page === 'reset') {
                // Names the app, so that no other one can receive the secret.
                go.href = 'intent://reset/' + token + '#Intent;scheme=voucherie;package=app.voucherie;end';
                go.hidden = !/Android/.test(navigator.userAgent);
                if (go.hidden) text.textContent = 'Please open this link on the phone where Voucherie is installed.';
            } else {
                go.hidden = false;
                go.onclick = event => {
                    event.preventDefault();
                    run(go, page === 'confirm' ? 'confirmEmail' : 'finishDeletion', { token }, '$done');
                };
            }
        </script>
        </body>
        </html>
        HTML;
    exit;
}

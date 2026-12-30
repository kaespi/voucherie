<?php
/** The page behind the links in e-mails. The secret after the # stays in the browser until the button is tapped. */
declare(strict_types=1);
defined('VOUCHERIE') or exit;

function showPage(string $page): never
{
    $reset = $page === 'reset';
    $title = $reset ? 'Set a new password' : 'Confirm your e-mail address';
    $text = $reset
        ? 'Tap the button on the phone where Voucherie is installed. You can then choose a new password in the app.'
        : 'If you forget your password, you can then reset it with a link sent to this address.';
    $button = $reset ? 'Open Voucherie' : 'Confirm';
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
            #go { display: inline-block; font: inherit; color: #fff; background: #00695c; border: 0; border-radius: 2rem; padding: .7rem 1.6rem; text-decoration: none; cursor: pointer }
            [hidden] { display: none !important }
        </style>
        </head>
        <body>
        <h1>$title</h1>
        <p id="text">$text</p>
        <p><a id="go" role="button" href="#" hidden>$button</a></p>
        <noscript><p>Please switch on JavaScript for this page.</p></noscript>
        <script nonce="$nonce">
            const text = document.getElementById('text'), go = document.getElementById('go');
            const token = location.hash.slice(1);
            if (!/^[a-f0-9]{64}$/.test(token)) {
                text.textContent = 'This link is incomplete. Please open it again from the e-mail.';
            } else if ('$page' === 'reset') {
                // Names the app, so that no other one can receive the secret.
                go.href = 'intent://reset/' + token + '#Intent;scheme=voucherie;package=app.voucherie;end';
                go.hidden = false;
                if (!/Android/.test(navigator.userAgent)) {
                    go.hidden = true;
                    text.textContent = 'Please open this link on the phone where Voucherie is installed.';
                }
            } else {
                go.hidden = false;
                // Only on a tap: programs that check e-mails for viruses open links, too.
                go.onclick = async event => {
                    event.preventDefault();
                    if (go.hidden) return;
                    go.hidden = true;
                    try {
                        const answer = await fetch('index.php?a=confirmEmail', { method: 'POST', body: JSON.stringify({ token }) });
                        if (answer.status >= 500 || answer.status === 429) throw new Error();
                        const error = (await answer.json()).error;
                        text.textContent = !error ? 'Thank you, your e-mail address is confirmed. You can close this page.'
                            : error === 'email_taken' ? 'Another account already uses this e-mail address.'
                            : 'This link has expired or was already used. You can request a new one in the app.';
                    } catch (e) {
                        text.textContent = 'That did not work. Please try again later.';
                        go.hidden = false;
                    }
                };
            }
        </script>
        </body>
        </html>
        HTML;
    exit;
}

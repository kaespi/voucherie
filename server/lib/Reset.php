<?php
declare(strict_types=1);
defined('VOUCHERIE') or exit;

/** The text in the language that the app or browser asks for. German is written without "ß", so that it suits all countries. */
function inLanguage(string $english, string $german): string
{
    preg_match('/(?:^|,)\s*(en|de)\b/i', (string)($_SERVER['HTTP_ACCEPT_LANGUAGE'] ?? ''), $found);
    return strtolower($found[1] ?? 'en') === 'de' ? $german : $english;
}

/**
 * What is needed to reset a forgotten password by e-mail: the settings, the encryption of the spare
 * account keys, and the mails.
 *
 * Spare keys are encrypted with `reset_key` from config.php, which is not in the database. A stolen
 * database is therefore of no use, and nobody who can only change the database can forge a link.
 */
final class Reset
{
    private const CIPHER = 'aes-256-gcm';

    public function __construct(private array $config)
    {
    }

    /** What is missing in the configuration, or null if passwords can be reset. */
    public function problem(): ?string
    {
        $url = (string)($this->config['url'] ?? '');
        $scheme = empty($this->config['allow_insecure_http']) ? 'https' : 'https?';
        return match (true) {
            !extension_loaded('openssl') => 'PHP needs the openssl extension.',
            !function_exists('mail') => 'PHP is not allowed to send e-mail on this server.',
            !preg_match("~^$scheme://[^\\s?#]+$~D", $url) => "Set 'url' in config.php to the https address of this folder.",
            !filter_var($this->config['mail_from'] ?? '', FILTER_VALIDATE_EMAIL) => "Set 'mail_from' in config.php to an e-mail address of your domain.",
            strlen((string)($this->config['reset_key'] ?? '')) < 32 =>
                "Set 'reset_key' in config.php to a long random text that nobody knows, for example " . bin2hex(random_bytes(32)),
            default => null,
        };
    }

    /** Bound to the user and the address, so that a spare key cannot be moved to another account or mailbox. */
    public function seal(string $accountKey, string $username, string $email): string
    {
        $nonce = random_bytes(12);
        $cipher = openssl_encrypt($accountKey, self::CIPHER, $this->key('spare-key'), OPENSSL_RAW_DATA, $nonce, $tag, "$username|$email");
        return base64_encode($nonce . $tag . $cipher);
    }

    /** @return ?string null if there is no spare key, or if `reset_key` was changed since it was stored */
    public function open(?string $sealed, string $username, ?string $email): ?string
    {
        $raw = base64_decode((string)$sealed);
        if ($email === null || strlen($raw) !== 12 + 16 + 32 || $this->problem() !== null) {
            return null;
        }
        $key = openssl_decrypt(substr($raw, 28), self::CIPHER, $this->key('spare-key'), OPENSSL_RAW_DATA,
            substr($raw, 0, 12), substr($raw, 12, 16), "$username|$email");
        return $key === false ? null : $key;
    }

    /** Only this goes into the database. It depends on `reset_key`, so a link cannot be made up by writing to the database. */
    public function tokenHash(string $token): string
    {
        return hash_hmac('sha256', $token, $this->key('link'));
    }

    private function key(string $purpose): string
    {
        return hash_hkdf('sha256', (string)$this->config['reset_key'], 32, "voucherie/v1/$purpose");
    }

    public function mailConfirm(string $email, string $token): bool
    {
        $link = $this->link('confirm', $token);
        return $this->mail($email, inLanguage('Confirm your e-mail address', 'Bestätige deine E-Mail-Adresse'), inLanguage(
            "Hello,\n\nplease confirm that this is your e-mail address for Voucherie:\n\n$link" .
            "\n\nIf you forget your password, you can then reset it with a link sent to this address.\n" .
            "The link above is valid for 7 days. If you do not use Voucherie, please ignore this message.\n",
            "Hallo\n\nBitte bestätige, dass das deine E-Mail-Adresse für Voucherie ist:\n\n$link" .
            "\n\nWenn du dein Passwort vergisst, kannst du es dann mit einem Link an diese Adresse zurücksetzen.\n" .
            "Der Link oben ist 7 Tage lang gültig. Wenn du Voucherie nicht verwendest, ignoriere bitte diese Nachricht.\n"));
    }

    public function mailReset(string $email, string $token): bool
    {
        $link = $this->link('reset', $token);
        return $this->mail($email, inLanguage('Reset your password', 'Setze dein Passwort zurück'), inLanguage(
            "Hello,\n\nopen this link on the phone where Voucherie is installed to set a new password:\n\n$link" .
            "\n\nIt is valid for one hour and works once. Do not pass it on: whoever has it can get at your coupons.\n" .
            "If you did not ask for it, please ignore this message. Your password stays as it is.\n",
            "Hallo\n\nÖffne diesen Link auf dem Telefon mit Voucherie, um ein neues Passwort zu setzen:\n\n$link" .
            "\n\nEr ist eine Stunde lang gültig und funktioniert einmal. Gib ihn nicht weiter: Wer ihn hat, kommt an deine Gutscheine heran.\n" .
            "Wenn du ihn nicht angefordert hast, ignoriere bitte diese Nachricht. Dein Passwort bleibt, wie es ist.\n"));
    }

    public function mailPasswordWasReset(string $email): bool
    {
        return $this->mail($email, inLanguage('Your password was reset', 'Dein Passwort wurde zurückgesetzt'), inLanguage(
            "Hello,\n\na new password was set for your Voucherie account with a link sent to this address.\n" .
            "Your phones have to sign in again.\n\nIf this was not you, someone can read your e-mail. Change the password of your\n" .
            "mailbox first, and then reset the one of Voucherie.\n",
            "Hallo\n\nFür dein Voucherie-Konto wurde mit einem Link an diese Adresse ein neues Passwort gesetzt.\n" .
            "Deine Telefone müssen sich neu anmelden.\n\nWenn du das nicht warst, kann jemand deine E-Mails lesen. Ändere zuerst das Passwort\n" .
            "deines Postfachs und setze danach jenes von Voucherie zurück.\n"));
    }

    public function mailDeletion(string $email, string $token): bool
    {
        $link = $this->link('delete', $token);
        return $this->mail($email, inLanguage('Delete your account', 'Lösche dein Konto'), inLanguage(
            "Hello,\n\nopen this link to delete your Voucherie account and your private coupons from the server, forever:\n\n$link" .
            "\n\nIt is valid for one hour. If you did not ask for it, please ignore this message.\n",
            "Hallo\n\nÖffne diesen Link, um dein Voucherie-Konto und deine privaten Gutscheine endgültig vom Server zu löschen:\n\n$link" .
            "\n\nEr ist eine Stunde lang gültig. Wenn du ihn nicht angefordert hast, ignoriere bitte diese Nachricht.\n"));
    }

    public function mailDeleted(string $email): bool
    {
        return $this->mail($email, inLanguage('Your account was deleted', 'Dein Konto wurde gelöscht'), inLanguage(
            "Hello,\n\nyour Voucherie account and your private coupons were deleted from the server.\n",
            "Hallo\n\nDein Voucherie-Konto und deine privaten Gutscheine wurden vom Server gelöscht.\n"));
    }

    public function mailAddressChanged(string $email): bool
    {
        return $this->mail($email, inLanguage('Your e-mail address was changed', 'Deine E-Mail-Adresse wurde geändert'), inLanguage(
            "Hello,\n\nyour Voucherie account now uses another e-mail address. Links to reset the password are no longer sent here.\n\n" .
            "If this was not you, change your password in the app and set your address again.\n",
            "Hallo\n\nDein Voucherie-Konto verwendet jetzt eine andere E-Mail-Adresse. Links zum Zurücksetzen des Passworts kommen nicht mehr hierher.\n\n" .
            "Wenn du das nicht warst, ändere dein Passwort in der App und setze deine Adresse neu.\n"));
    }

    /** From the configuration, never from the request: otherwise links could be made to lead to another server. */
    private function link(string $page, string $token): string
    {
        // Behind the #, the secret is neither sent to the web server nor written to its log when the link is opened.
        return rtrim($this->config['url'], '/') . "/index.php?page=$page#$token";
    }

    /** $to must have passed Api::email(). */
    private function mail(string $to, string $subject, string $text): bool
    {
        $from = $this->config['mail_from'];
        $subject = preg_match('/[^ -~]/', $subject) ? '=?UTF-8?B?' . base64_encode($subject) . '?=' : $subject;
        $sent = mail($to, "Voucherie: $subject", str_replace("\n", "\r\n", $text), [
            'From' => "Voucherie <$from>",
            'MIME-Version' => '1.0',
            'Content-Type' => 'text/plain; charset=UTF-8',
            'Content-Transfer-Encoding' => '8bit',
            'Auto-Submitted' => 'auto-generated',
        ], "-f$from");
        if (!$sent) {
            error_log('voucherie: an e-mail could not be sent, see the settings for mail() in PHP');
        }
        return $sent;
    }
}

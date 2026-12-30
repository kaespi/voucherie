<?php
declare(strict_types=1);
defined('VOUCHERIE') or exit;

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
        return $this->mail($email, 'Confirm your e-mail address',
            "Hello,\n\nplease confirm that this is your e-mail address for Voucherie:\n\n" . $this->link('confirm', $token) .
            "\n\nIf you forget your password, you can then reset it with a link sent to this address.\n" .
            "The link above is valid for 7 days. If you do not use Voucherie, please ignore this message.\n");
    }

    public function mailReset(string $email, string $token): bool
    {
        return $this->mail($email, 'Reset your password',
            "Hello,\n\nopen this link on the phone where Voucherie is installed to set a new password:\n\n" . $this->link('reset', $token) .
            "\n\nIt is valid for one hour and works once. Do not pass it on: whoever has it can get at your coupons.\n" .
            "If you did not ask for it, please ignore this message. Your password stays as it is.\n");
    }

    public function mailPasswordWasReset(string $email): bool
    {
        return $this->mail($email, 'Your password was reset',
            "Hello,\n\na new password was set for your Voucherie account with a link sent to this address.\n" .
            "Your phones have to sign in again.\n\nIf this was not you, someone can read your e-mail. Change the password of your\n" .
            "mailbox first, and then reset the one of Voucherie.\n");
    }

    public function mailDeletion(string $email, string $token): bool
    {
        return $this->mail($email, 'Delete your account',
            "Hello,\n\nopen this link to delete your Voucherie account and your private coupons from the server, forever:\n\n" .
            $this->link('delete', $token) . "\n\nIt is valid for one hour. If you did not ask for it, please ignore this message.\n");
    }

    public function mailDeleted(string $email): bool
    {
        return $this->mail($email, 'Your account was deleted',
            "Hello,\n\nyour Voucherie account and your private coupons were deleted from the server.\n");
    }

    public function mailAddressChanged(string $email): bool
    {
        return $this->mail($email, 'Your e-mail address was changed',
            "Hello,\n\nyour Voucherie account now uses another e-mail address. Links to reset the password are no longer sent here.\n\n" .
            "If this was not you, change your password in the app and set your address again.\n");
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
        $sent = mail($to, "Voucherie: $subject", str_replace("\n", "\r\n", $text), [
            'From' => "Voucherie <$from>",
            'MIME-Version' => '1.0',
            'Content-Type' => 'text/plain; charset=UTF-8',
            'Auto-Submitted' => 'auto-generated',
        ], "-f$from");
        if (!$sent) {
            error_log('voucherie: an e-mail could not be sent, see the settings for mail() in PHP');
        }
        return $sent;
    }
}

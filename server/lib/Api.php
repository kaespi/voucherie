<?php
declare(strict_types=1);
defined('VOUCHERIE') or exit;

final class ApiError extends Exception
{
    public function __construct(public readonly int $status, string $code, public readonly array $extra = [])
    {
        parent::__construct($code);
    }
}

/**
 * All server actions.
 *
 * Vocabulary: a "vault" is a set of coupons with one encryption key. Each user has exactly one
 * private vault; every sharing group is a vault too. The server knows who may access which vault,
 * but only ever sees vault keys that are encrypted for a particular user.
 */
final class Api
{
    private const SESSION_IDLE_SECONDS = 180 * 86400;
    private const THROTTLE_WINDOW = 900;
    private const MAX_ITEMS_PER_VAULT = 5000;
    private const MAX_IMAGE = 4_000_000;
    private const MAX_DOCUMENT = 7_000_000; // 5 MB before encryption and Base64
    private const MAX_BLOB = 100_000;
    private const MAX_KEY = 500;

    private const LINK_SECONDS = 3600;
    private const CONFIRM_SECONDS = 7 * 86400;

    private const PUBLIC_ACTIONS = ['info', 'prelogin', 'register', 'login', 'recover', 'resetPassword', 'confirmEmail',
        'requestReset', 'openReset', 'finishReset', 'requestDeletion', 'finishDeletion'];
    private const USER_ACTIONS = ['logout', 'changePassword', 'setEmail', 'resendConfirmation', 'deleteAccount', 'sync', 'putItem', 'deleteItem',
        'getImage', 'putDocument', 'getDocument', 'createGroup', 'renameGroup', 'deleteGroup', 'lookupUser', 'invite', 'acceptInvite', 'removeMember'];

    private array $in = [];
    /** @var array the signed-in user's row */
    private array $user = [];
    private string $tokenHash = '';
    /** To be done after the answer has been sent. */
    public ?Closure $later = null;

    public function __construct(private Db $db, private array $config, private string $ip, private Reset $reset)
    {
    }

    public function handle(string $action, array $input, string $token): array
    {
        $this->in = $input;
        if (in_array($action, self::PUBLIC_ACTIONS, true)) {
            return $this->$action();
        }
        if (!in_array($action, self::USER_ACTIONS, true)) {
            throw new ApiError(404, 'unknown_action');
        }
        $this->authenticate($token);
        return $this->$action();
    }

    // ---- accounts -------------------------------------------------------------------------

    private function info(): array
    {
        return ['name' => 'voucherie', 'api' => 3];
    }

    /** Key-derivation parameters for a user. Unknown users get a stable fake answer. */
    private function prelogin(): array
    {
        $username = $this->username();
        $user = $this->findUser($username);
        if ($user) {
            return ['salt' => $user['salt'], 'kdf' => $user['kdf']];
        }
        $secret = $this->db->row('SELECT v FROM meta WHERE k = ?', ['secret'])['v'];
        $fake = substr(hash_hmac('sha256', $username, $secret, true), 0, 16);
        return ['salt' => base64_encode($fake), 'kdf' => (string)($this->config['default_kdf'] ?? 'argon2id:65536:3:1')];
    }

    private function register(): array
    {
        $this->throttle(['reg:' . $this->ip => 20]);
        $expected = (string)($this->config['registration_code'] ?? '');
        $given = $this->in['code'] ?? '';
        if ($expected === '' || !is_string($given) || !hash_equals($expected, $given)) {
            throw new ApiError(403, 'bad_registration_code');
        }
        if (!isset($this->in['email'])) {
            throw new ApiError(409, 'update_app'); // up to version 1.2, with a recovery code
        }
        $this->requireReset();
        // The first address also becomes the user name, which stays the same for good: it is part of the encryption.
        $username = $email = $this->email();
        $f = $this->credentialFields();
        $accountKey = $this->accountKey();
        $publicKey = $this->b64('publicKey', 64);
        $privateKey = $this->b64('wrappedPrivateKey', self::MAX_KEY);
        $vaultId = $this->id('vaultId');
        $vaultKey = $this->b64('wrappedVaultKey', self::MAX_KEY);
        try {
            $answer = $this->db->tx(function () use ($username, $email, $f, $accountKey, $publicKey, $privateKey, $vaultId, $vaultKey) {
                if ($this->findUser($email)) {
                    throw new ApiError(409, 'email_taken');
                }
                $this->db->run(
                    "INSERT INTO users (username, salt, kdf, auth_hash, recovery_hash, public_key, wrapped_private_key,
                        account_key_pw, account_key_rec, created_at) VALUES (?,?,?,?,'',?,?,?,'',?)",
                    [$username, $f['salt'], $f['kdf'], $f['auth_hash'], $publicKey, $privateKey, $f['account_key_pw'], time()]
                );
                $userId = (int)$this->db->row('SELECT id FROM users WHERE username = ?', [$username])['id'];
                $this->insertVault($vaultId, 'private', $userId, null, $vaultKey);
                $this->db->run('INSERT INTO emails (user_id, new_email, new_spare_key) VALUES (?,?,?)',
                    [$userId, $email, $this->reset->seal($accountKey, $username, $email)]);
                return ['userId' => $userId, 'token' => $this->newSession($userId)];
            });
        } catch (PDOException $e) {
            throw $this->db->isDuplicate($e) ? new ApiError(409, 'email_taken') : $e;
        }
        return $answer + ['mailSent' => $this->reset->mailConfirm($email, $this->newLink($answer['userId'], 'confirm', $email))];
    }

    private function login(): array
    {
        $user = $this->verifySecret('auth_hash', 'authKey');
        return [
            'token' => $this->newSession((int)$user['id']),
            'userId' => (int)$user['id'],
            'username' => $user['username'],
            'publicKey' => $user['public_key'],
            'wrappedPrivateKey' => $user['wrapped_private_key'],
            'accountKeyPw' => $user['account_key_pw'],
        ];
    }

    /** For versions up to 1.2 of the app: hands out the account key encrypted with the recovery code. */
    private function recover(): array
    {
        return ['accountKeyRec' => $this->verifySecret('recovery_hash', 'recoveryAuthKey')['account_key_rec']];
    }

    /** Likewise: sets a new password with the recovery code. All devices have to sign in again. */
    private function resetPassword(): array
    {
        $user = $this->verifySecret('recovery_hash', 'recoveryAuthKey');
        $f = $this->credentialFields();
        $this->db->tx(fn() => $this->storePassword((int)$user['id'], $f));
        return [];
    }

    private function changePassword(): array
    {
        $this->in['username'] = $this->user['username'];
        $this->verifySecret('auth_hash', 'oldAuthKey');
        $f = $this->credentialFields();
        $this->db->tx(fn() => $this->storePassword((int)$this->user['id'], $f, $this->tokenHash));
        return [];
    }

    private function storePassword(int $userId, array $f, string $keepSession = ''): void
    {
        $this->db->run('UPDATE users SET salt = ?, kdf = ?, auth_hash = ?, account_key_pw = ? WHERE id = ?',
            [$f['salt'], $f['kdf'], $f['auth_hash'], $f['account_key_pw'], $userId]);
        $this->db->run('DELETE FROM sessions WHERE user_id = ? AND token_hash <> ?', [$userId, $keepSession]);
        $this->db->run("DELETE FROM links WHERE user_id = ? AND kind = 'reset'", [$userId]);
    }

    // ---- e-mail address and forgotten passwords --------------------------------------------

    /** The new address replaces the old one only once it has been confirmed, so that a typing error locks nobody out. */
    private function setEmail(): array
    {
        $this->in['username'] = $this->user['username'];
        $this->verifySecret('auth_hash', 'authKey');
        $this->requireReset();
        $email = $this->email();
        $spareKey = $this->reset->seal($this->accountKey(), $this->user['username'], $email);
        $this->limitMails($email);
        $this->db->tx(function () use ($email, $spareKey) {
            $id = $this->user['id'];
            $this->requireFree($email, (int)$id);
            if (!$this->db->row('SELECT user_id FROM emails WHERE user_id = ?', [$id])) {
                $this->db->run('INSERT INTO emails (user_id) VALUES (?)', [$id]);
            }
            $this->db->run('UPDATE emails SET new_email = ?, new_spare_key = ? WHERE user_id = ?', [$email, $spareKey, $id]);
        });
        return $this->sendConfirmation($email);
    }

    private function resendConfirmation(): array
    {
        $this->requireReset();
        $email = $this->db->row('SELECT new_email FROM emails WHERE user_id = ?', [$this->user['id']])['new_email']
            ?? throw new ApiError(404, 'not_found');
        $this->limitMails($email);
        return $this->sendConfirmation($email);
    }

    private function sendConfirmation(string $email): array
    {
        return $this->reset->mailConfirm($email, $this->newLink((int)$this->user['id'], 'confirm', $email)) ? [] : throw new ApiError(503, 'mail_failed');
    }

    private function confirmEmail(): array
    {
        $this->throttle(['link:' . $this->ip => 60]);
        $link = $this->useLink('confirm', fn(array $link) => $this->confirm($link));
        $this->later = $this->notifyOldAddress($link);
        return [];
    }

    /** Within a transaction: makes the waiting address the valid one. */
    private function confirm(array $link): void
    {
        $this->requireFree($link['email'], (int)$link['user_id']);
        $this->db->run('UPDATE emails SET email = new_email, spare_key = new_spare_key WHERE user_id = ?', [$link['user_id']]);
        $this->db->run('UPDATE emails SET new_email = NULL, new_spare_key = NULL WHERE user_id = ?', [$link['user_id']]);
        $this->db->run("DELETE FROM links WHERE user_id = ? AND (kind = 'confirm' OR email <> ?)", [$link['user_id'], $link['email']]);
    }

    private function notifyOldAddress(array $link): ?Closure
    {
        $old = $link['confirmed_email'];
        return $old === null || $old === $link['email'] ? null : fn() => $this->reset->mailAddressChanged($old);
    }

    private function requestReset(): array
    {
        return $this->requestLink(function (array $user, string $email) {
            if ($this->reset->open($user['spare_key'] ?? $user['new_spare_key'], $user['username'], $email) === null) {
                error_log('voucherie: a password cannot be reset, because reset_key in config.php has changed');
                return;
            }
            $this->reset->mailReset($email, $this->newLink((int)$user['id'], 'reset', $email));
        });
    }

    /** For people who no longer have the app, see page.php. */
    private function requestDeletion(): array
    {
        return $this->requestLink(fn(array $user, string $email) =>
            $this->reset->mailDeletion($email, $this->newLink((int)$user['id'], 'delete', $email)));
    }

    /**
     * Unlike in the app, owning groups is no obstacle, as there would be no way to delete them: another member takes
     * them over. Groups without other members are deleted together with their coupons.
     */
    private function finishDeletion(): array
    {
        $this->throttle(['link:' . $this->ip => 60]);
        $link = $this->useLink('delete', function (array $link) {
            $id = (int)$link['user_id'];
            foreach ($this->db->all("SELECT id FROM vaults WHERE owner_id = ? AND kind = 'group'", [$id]) as $group) {
                $this->nextSeq($group['id']); // locks the group
                $heir = $this->db->row("SELECT user_id FROM members WHERE vault_id = ? AND user_id <> ? AND status = 'active' ORDER BY user_id LIMIT 1",
                    [$group['id'], $id]);
                if ($heir) {
                    $this->db->run('UPDATE vaults SET owner_id = ? WHERE id = ?', [$heir['user_id'], $group['id']]);
                }
            }
            $this->eraseUser($id, $link['username']);
        });
        $this->later = fn() => $this->reset->mailDeleted($link['email']);
        return [];
    }

    /**
     * Calls $send for the user with the given address, after the answer has been sent. That is always the same, so that
     * nobody can find out who has an account.
     */
    private function requestLink(Closure $send): array
    {
        $this->requireReset();
        $email = $this->email();
        $this->throttle(['link:' . $this->ip => 60]);
        $this->limitMails($email);
        // Someone who never confirmed the address can do so with this link just as well.
        $found = $this->db->row(
            'SELECT u.id, u.username, e.* FROM emails e JOIN users u ON u.id = e.user_id
                WHERE e.email = ? OR (e.email IS NULL AND e.new_email = ?) ORDER BY e.email IS NULL, u.username <> ? LIMIT 1',
            [$email, $email, $email]);
        $this->later = $found ? fn() => $send($found, $email) : null;
        return [];
    }

    /** Hands out the spare key, with which the app prepares the new password. The link stays valid until then. */
    private function openReset(): array
    {
        $this->throttle(['link:' . $this->ip => 60]);
        $link = $this->findLink('reset');
        return ['username' => $link['username'], 'email' => $link['email'], 'wrappedPrivateKey' => $link['wrapped_private_key'],
            'accountKey' => base64_encode($this->spareKey($link) ?? throw new ApiError(410, 'bad_link'))];
    }

    private function finishReset(): array
    {
        $this->throttle(['link:' . $this->ip => 60]);
        $f = $this->credentialFields();
        $link = $this->useLink('reset', function (array $link) use ($f) {
            if ($link['confirmed_email'] !== $link['email']) {
                $this->confirm($link);
            }
            $this->storePassword((int)$link['user_id'], $f);
        });
        $this->later = fn() => $this->reset->mailPasswordWasReset($link['email']);
        return [];
    }

    private function newLink(int $userId, string $kind, string $email): string
    {
        $token = bin2hex(random_bytes(32));
        $this->db->run('DELETE FROM links WHERE created_at < ?', [time() - self::CONFIRM_SECONDS]);
        $this->db->run('INSERT INTO links (token_hash, user_id, kind, email, created_at) VALUES (?,?,?,?,?)',
            [$this->reset->tokenHash($token), $userId, $kind, $email, time()]);
        return $token;
    }

    /** The link for $in['token'], provided that its address still belongs to the account. */
    private function findLink(string $kind): array
    {
        $this->requireReset();
        $token = $this->in['token'] ?? null;
        if (!is_string($token) || !preg_match('/^[a-f0-9]{64}$/D', $token)) {
            throw new ApiError(410, 'bad_link');
        }
        $link = $this->db->row(
            'SELECT l.*, u.username, u.wrapped_private_key, e.email AS confirmed_email, e.spare_key, e.new_email, e.new_spare_key
                FROM links l JOIN users u ON u.id = l.user_id JOIN emails e ON e.user_id = l.user_id
                WHERE l.token_hash = ? AND l.kind = ? AND l.created_at > ?',
            [$this->reset->tokenHash($token), $kind, time() - ($kind === 'confirm' ? self::CONFIRM_SECONDS : self::LINK_SECONDS)]);
        $valid = $link && ($kind === 'confirm' || $link['confirmed_email'] === null
            ? $link['new_email'] === $link['email'] : $link['confirmed_email'] === $link['email']);
        return $valid ? $link : throw new ApiError(410, 'bad_link');
    }

    /** Runs $action if the link is valid, and makes sure that it works only once. */
    private function useLink(string $kind, callable $action): array
    {
        return $this->db->tx(function () use ($kind, $action) {
            $link = $this->findLink($kind);
            if ($this->db->run('DELETE FROM links WHERE token_hash = ?', [$link['token_hash']])->rowCount() !== 1) {
                throw new ApiError(410, 'bad_link'); // used by another request at the same moment
            }
            $action($link);
            return $link;
        });
    }

    private function spareKey(array $link): ?string
    {
        return $this->reset->open($link['confirmed_email'] === $link['email'] ? $link['spare_key'] : $link['new_spare_key'],
            $link['username'], $link['email']);
    }

    /** Which address the password can be reset with, and which one waits for confirmation. */
    private function emailStatus(): ?array
    {
        if ($this->reset->problem() !== null) {
            return null;
        }
        $e = $this->db->row('SELECT * FROM emails WHERE user_id = ?', [$this->user['id']]);
        $usable = fn(string $email, string $key) => $e && $this->reset->open($e[$key], $this->user['username'], $e[$email]) !== null ? $e[$email] : null;
        return ['confirmed' => $usable('email', 'spare_key'), 'pending' => $usable('new_email', 'new_spare_key')];
    }

    private function requireReset(): void
    {
        if ($this->reset->problem() !== null) {
            throw new ApiError(503, 'mail_not_configured');
        }
    }

    private function requireFree(string $email, int $userId): void
    {
        $other = $this->findUser($email);
        if ($other && (int)$other['id'] !== $userId) {
            throw new ApiError(409, 'email_taken');
        }
    }

    private function limitMails(string $email): void
    {
        $this->throttle(['mail:' . $email => 4, 'mailip:' . $this->ip => 20]);
    }

    private function logout(): array
    {
        $this->db->run('DELETE FROM sessions WHERE token_hash = ?', [$this->tokenHash]);
        return [];
    }

    private function deleteAccount(): array
    {
        $this->in['username'] = $this->user['username'];
        $this->verifySecret('auth_hash', 'authKey');
        return $this->db->tx(function () {
            if ($this->db->row("SELECT id FROM vaults WHERE owner_id = ? AND kind = 'group'", [$this->user['id']])) {
                throw new ApiError(409, 'owns_groups');
            }
            $this->eraseUser((int)$this->user['id'], $this->user['username']);
            return [];
        });
    }

    /** Within a transaction: private coupons go with the user, those in other people's groups stay, but no longer name them. */
    private function eraseUser(int $id, string $username): void
    {
        $this->db->run("UPDATE items SET updated_by = '' WHERE updated_by = ?", [$username]);
        $this->db->run('DELETE FROM users WHERE id = ?', [$id]); // cascades
    }

    // ---- coupons --------------------------------------------------------------------------

    /**
     * Everything that changed. The client sends, per vault, the last sequence number it has seen.
     * A vault missing from the answer is one the user can no longer access.
     */
    private function sync(): array
    {
        $cursors = is_array($this->in['cursors'] ?? null) ? $this->in['cursors'] : [];
        return $this->db->tx(function () use ($cursors) {
            $vaults = $this->db->all(
                "SELECT v.id, v.kind, v.owner_id, v.name_blob, v.seq, m.wrapped_key FROM vaults v
                    JOIN members m ON m.vault_id = v.id WHERE m.user_id = ? AND m.status = 'active'",
                [$this->user['id']]
            );
            $outVaults = $items = [];
            foreach ($vaults as $v) {
                $members = $v['kind'] === 'private' ? [] : $this->db->all(
                    'SELECT u.id, u.username, u.public_key, m.status FROM members m JOIN users u ON u.id = m.user_id
                        WHERE m.vault_id = ? ORDER BY u.username', [$v['id']]);
                $outVaults[] = [
                    'id' => $v['id'], 'kind' => $v['kind'], 'nameBlob' => $v['name_blob'],
                    'wrappedKey' => $v['wrapped_key'], 'seq' => (int)$v['seq'],
                    'owned' => (int)$v['owner_id'] === (int)$this->user['id'],
                    'members' => array_map(fn($m) => [
                        'userId' => (int)$m['id'], 'username' => $m['username'], 'publicKey' => $m['public_key'],
                        'owner' => (int)$m['id'] === (int)$v['owner_id'], 'pending' => $m['status'] !== 'active',
                    ], $members),
                ];
                $since = $cursors[$v['id']] ?? 0;
                $since = is_int($since) ? $since : 0;
                $changed = $this->db->all('SELECT * FROM items WHERE vault_id = ? AND seq > ? ORDER BY seq', [$v['id'], $since]);
                foreach ($changed as $row) {
                    if ($since > 0 || !$row['deleted']) {
                        $items[] = $this->itemOut($row);
                    }
                }
            }
            $invites = $this->db->all(
                "SELECT m.vault_id, m.sealed_key, v.name_blob, u.username, u.public_key FROM members m
                    JOIN vaults v ON v.id = m.vault_id JOIN users u ON u.id = m.invited_by
                    WHERE m.user_id = ? AND m.status = 'invited'", [$this->user['id']]);
            return ['vaults' => $outVaults, 'items' => $items, 'invites' => array_map(fn($i) => [
                'vaultId' => $i['vault_id'], 'sealedKey' => $i['sealed_key'], 'nameBlob' => $i['name_blob'],
                'fromUsername' => $i['username'], 'fromPublicKey' => $i['public_key'],
            ], $invites), 'email' => $this->emailStatus()];
        });
    }

    /**
     * Creates or changes a coupon. The client states the new revision; it has to be exactly one
     * above what is stored, otherwise someone else was faster and the client must merge first.
     */
    private function putItem(): array
    {
        $vaultId = $this->id('vaultId');
        $id = $this->id('id');
        $rev = $this->int('rev');
        $blob = $this->b64('blob', self::MAX_BLOB);
        $imageId = isset($this->in['imageId']) ? $this->id('imageId') : null;
        $image = isset($this->in['image']) ? $this->b64('image', self::MAX_IMAGE) : null;
        $documentId = isset($this->in['documentId']) ? $this->id('documentId') : null;
        return $this->db->tx(function () use ($vaultId, $id, $rev, $blob, $imageId, $image, $documentId) {
            $this->requireMember($vaultId);
            $seq = $this->nextSeq($vaultId); // also locks the vault, so the checks below cannot race
            $old = $this->db->row('SELECT * FROM items WHERE id = ?' . $this->db->lock(), [$id]);
            if ($old && $old['vault_id'] !== $vaultId) {
                throw new ApiError(403, 'forbidden');
            }
            if ($old && $old['deleted']) {
                throw new ApiError(410, 'item_deleted');
            }
            if ($rev !== ($old ? (int)$old['rev'] : 0) + 1) {
                throw new ApiError(409, 'conflict', $old ? ['item' => $this->itemOut($old)] : []);
            }
            // Version 1.0 of the app does not know documents and would drop them with every edit.
            if (isset($old['document_id']) && !array_key_exists('documentId', $this->in)) {
                throw new ApiError(409, 'update_app');
            }
            if ($documentId !== null && !$this->db->row('SELECT item_id FROM documents WHERE vault_id = ? AND item_id = ? AND document_id = ?',
                [$vaultId, $id, $documentId])) {
                throw new ApiError(409, 'document_missing');
            }
            if (!$old) {
                $count = $this->db->row('SELECT COUNT(*) AS n FROM items WHERE vault_id = ? AND deleted = 0', [$vaultId]);
                if ((int)$count['n'] >= self::MAX_ITEMS_PER_VAULT) {
                    throw new ApiError(409, 'vault_full');
                }
                $this->db->run('INSERT INTO items (id, vault_id, rev, seq, deleted, item_blob, image_id, document_id, updated_by)
                    VALUES (?,?,?,?,0,?,?,?,?)', [$id, $vaultId, $rev, $seq, $blob, $imageId, $documentId, $this->user['username']]);
            } else {
                $this->db->run('UPDATE items SET rev = ?, seq = ?, item_blob = ?, image_id = ?, document_id = ?, updated_by = ? WHERE id = ?',
                    [$rev, $seq, $blob, $imageId, $documentId, $this->user['username'], $id]);
            }
            if ($imageId !== ($old['image_id'] ?? null)) {
                $this->db->run('DELETE FROM images WHERE item_id = ?', [$id]);
                if ($imageId !== null) {
                    if ($image === null) {
                        throw new ApiError(400, 'image_missing');
                    }
                    $this->db->run('INSERT INTO images (item_id, image_id, data) VALUES (?,?,?)', [$id, $imageId, $image]);
                }
            }
            if ($documentId !== ($old['document_id'] ?? null)) {
                $this->keepDocuments($vaultId, $id, $documentId);
            }
            return ['rev' => $rev];
        });
    }

    /** Deleting always wins over concurrent edits: a redeemed coupon must not come back. */
    private function deleteItem(): array
    {
        $id = $this->id('id');
        $vaultId = $this->id('vaultId');
        return $this->db->tx(function () use ($id, $vaultId) {
            $this->requireMember($vaultId);
            $seq = $this->nextSeq($vaultId);
            // Contents, image and document are erased; only the marker that tells other phones about it stays.
            $changed = $this->db->run('UPDATE items SET deleted = 1, rev = rev + 1, seq = ?, item_blob = NULL, image_id = NULL,
                document_id = NULL, updated_by = ? WHERE id = ? AND vault_id = ? AND deleted = 0', [$seq, $this->user['username'], $id, $vaultId]);
            if ($changed->rowCount() > 0) {
                $this->db->run('DELETE FROM images WHERE item_id = ?', [$id]);
            }
            $this->keepDocuments($vaultId, $id); // even if the coupon itself never arrived
            return [];
        });
    }

    /**
     * Stores a document ahead of the coupon that refers to it. It is a request of its own, because
     * together with an image it could exceed what web hosts accept.
     */
    private function putDocument(): array
    {
        $vaultId = $this->id('vaultId');
        $id = $this->id('id');
        $documentId = $this->id('documentId');
        $data = $this->b64('data', self::MAX_DOCUMENT);
        return $this->db->tx(function () use ($vaultId, $id, $documentId, $data) {
            $this->requireMember($vaultId);
            $this->nextSeq($vaultId); // locks the vault
            $item = $this->db->row('SELECT vault_id, deleted, document_id FROM items WHERE id = ?', [$id]);
            if ($item && $item['vault_id'] !== $vaultId) {
                throw new ApiError(403, 'forbidden');
            }
            if ($item && $item['deleted']) {
                throw new ApiError(410, 'item_deleted');
            }
            if ($documentId !== ($item['document_id'] ?? null)) {
                // The coupon's current document stays until the coupon refers to the new one.
                $this->keepDocuments($vaultId, $id, $item['document_id'] ?? null);
                $this->db->run('INSERT INTO documents (vault_id, item_id, document_id, data) VALUES (?,?,?,?)', [$vaultId, $id, $documentId, $data]);
            }
            return [];
        });
    }

    private function getDocument(): array
    {
        $row = $this->db->row(
            "SELECT d.data FROM documents d JOIN items i ON i.id = d.item_id AND i.vault_id = d.vault_id AND i.document_id = d.document_id
                JOIN members m ON m.vault_id = i.vault_id AND m.user_id = ? AND m.status = 'active'
                WHERE d.item_id = ? AND d.document_id = ?",
            [$this->user['id'], $this->id('id'), $this->id('documentId')]);
        return $row ?? throw new ApiError(404, 'not_found');
    }

    /** Deletes the documents of a coupon, except $keep. */
    private function keepDocuments(string $vaultId, string $itemId, ?string $keep = null): void
    {
        $this->db->run('DELETE FROM documents WHERE vault_id = ? AND item_id = ? AND document_id <> ?', [$vaultId, $itemId, $keep ?? '']);
    }

    private function getImage(): array
    {
        $row = $this->db->row(
            "SELECT g.data FROM images g JOIN items i ON i.id = g.item_id
                JOIN members m ON m.vault_id = i.vault_id AND m.user_id = ? AND m.status = 'active'
                WHERE g.item_id = ? AND g.image_id = ?",
            [$this->user['id'], $this->id('id'), $this->id('imageId')]);
        return $row ?? throw new ApiError(404, 'not_found');
    }

    // ---- groups ---------------------------------------------------------------------------

    private function createGroup(): array
    {
        $id = $this->id('id');
        $name = $this->b64('nameBlob', 1000);
        $key = $this->b64('wrappedKey', self::MAX_KEY);
        try {
            $this->db->tx(fn() => $this->insertVault($id, 'group', (int)$this->user['id'], $name, $key));
        } catch (PDOException $e) {
            throw $this->db->isDuplicate($e) ? new ApiError(409, 'exists') : $e;
        }
        return [];
    }

    private function renameGroup(): array
    {
        $id = $this->id('id');
        $this->requireOwner($id);
        $this->db->run('UPDATE vaults SET name_blob = ? WHERE id = ?', [$this->b64('nameBlob', 1000), $id]);
        return [];
    }

    private function deleteGroup(): array
    {
        $id = $this->id('id');
        return $this->db->tx(function () use ($id) {
            $this->requireOwner($id);
            $this->nextSeq($id); // lock out concurrent additions while we check
            if ($this->db->row('SELECT id FROM items WHERE vault_id = ? AND deleted = 0 LIMIT 1' . $this->db->lock(), [$id])) {
                throw new ApiError(409, 'group_not_empty');
            }
            $this->db->run('DELETE FROM vaults WHERE id = ?', [$id]);
            return [];
        });
    }

    private function lookupUser(): array
    {
        $u = $this->findUser($this->username()) ?? throw new ApiError(404, 'no_such_user');
        return ['userId' => (int)$u['id'], 'username' => $u['username'], 'publicKey' => $u['public_key']];
    }

    private function invite(): array
    {
        $vaultId = $this->id('vaultId');
        $userId = $this->int('userId');
        $sealed = $this->b64('sealedKey', self::MAX_KEY);
        return $this->db->tx(function () use ($vaultId, $userId, $sealed) {
            $this->requireOwner($vaultId);
            $this->db->row('SELECT id FROM users WHERE id = ?', [$userId]) ?? throw new ApiError(404, 'no_such_user');
            $existing = $this->db->row('SELECT status FROM members WHERE vault_id = ? AND user_id = ?' . $this->db->lock(), [$vaultId, $userId]);
            if ($existing && $existing['status'] === 'active') {
                throw new ApiError(409, 'already_member');
            }
            $this->db->run('DELETE FROM members WHERE vault_id = ? AND user_id = ?', [$vaultId, $userId]);
            $this->db->run("INSERT INTO members (vault_id, user_id, status, sealed_key, invited_by) VALUES (?,?,'invited',?,?)",
                [$vaultId, $userId, $sealed, $this->user['id']]);
            return [];
        });
    }

    private function acceptInvite(): array
    {
        $changed = $this->db->run(
            "UPDATE members SET status = 'active', wrapped_key = ?, sealed_key = NULL
                WHERE vault_id = ? AND user_id = ? AND status = 'invited'",
            [$this->b64('wrappedKey', self::MAX_KEY), $this->id('vaultId'), $this->user['id']]);
        if ($changed->rowCount() === 0) {
            throw new ApiError(404, 'not_found');
        }
        return [];
    }

    /** The owner removes someone, or a member leaves / declines an invitation. */
    private function removeMember(): array
    {
        $vaultId = $this->id('vaultId');
        $userId = $this->int('userId');
        $vault = $this->db->row("SELECT owner_id FROM vaults WHERE id = ? AND kind = 'group'", [$vaultId])
            ?? throw new ApiError(404, 'not_found');
        $me = (int)$this->user['id'];
        if ((int)$vault['owner_id'] === $userId || ($userId !== $me && (int)$vault['owner_id'] !== $me)) {
            throw new ApiError(403, 'forbidden');
        }
        $this->db->run('DELETE FROM members WHERE vault_id = ? AND user_id = ?', [$vaultId, $userId]);
        return [];
    }

    // ---- helpers --------------------------------------------------------------------------

    private function authenticate(string $token): void
    {
        $this->tokenHash = hash('sha256', $token);
        $now = time();
        $row = $token === '' ? null : $this->db->row(
            'SELECT u.*, s.last_used FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?', [$this->tokenHash]);
        if (!$row || (int)$row['last_used'] < $now - self::SESSION_IDLE_SECONDS) {
            throw new ApiError(403, 'signed_out'); // not 401: Java's HTTP client then insists on a login challenge
        }
        if ((int)$row['last_used'] < $now - 3600) {
            $this->db->run('UPDATE sessions SET last_used = ? WHERE token_hash = ?', [$now, $this->tokenHash]);
        }
        $this->user = $row;
    }

    private function newSession(int $userId): string
    {
        $token = bin2hex(random_bytes(32));
        $now = time();
        $this->db->run('DELETE FROM sessions WHERE last_used < ?', [$now - self::SESSION_IDLE_SECONDS]);
        $this->db->run('INSERT INTO sessions (token_hash, user_id, created_at, last_used) VALUES (?,?,?,?)',
            [hash('sha256', $token), $userId, $now, $now]);
        return $token;
    }

    /** Checks a password-derived or recovery-derived secret for $in['username'], with brute-force throttling. */
    private function verifySecret(string $column, string $field): array
    {
        $username = $this->username();
        $secret = $this->b64($field, 64);
        $perPair = 'pair:' . $username . '|' . $this->ip;
        $this->throttle([$perPair => 10, 'ip:' . $this->ip => 60, 'user:' . $username => 100]);
        $user = $this->findUser($username);
        if (!$user) {
            password_hash($secret, PASSWORD_DEFAULT); // same work as a real check, so timing does not reveal who exists
        }
        if (!$user || !password_verify($secret, $user[$column])) {
            throw new ApiError(403, 'wrong_credentials');
        }
        $this->db->run('DELETE FROM throttle WHERE k = ?', [hash('sha256', $perPair)]);
        return $user;
    }

    /** Counts an attempt under each key and refuses once a limit is passed. Counting happens before checking. */
    private function throttle(array $limits): void
    {
        $now = time();
        $blocked = $this->db->tx(function () use ($limits, $now) {
            $this->db->run('DELETE FROM throttle WHERE since < ?', [$now - self::THROTTLE_WINDOW]);
            $blocked = false;
            foreach ($limits as $key => $max) {
                $k = hash('sha256', $key);
                $row = $this->db->row('SELECT attempts FROM throttle WHERE k = ?' . $this->db->lock(), [$k]);
                if (!$row) {
                    $this->db->run('INSERT INTO throttle (k, attempts, since) VALUES (?,1,?)', [$k, $now]);
                } elseif ((int)$row['attempts'] >= $max) {
                    $blocked = true;
                } else {
                    $this->db->run('UPDATE throttle SET attempts = attempts + 1 WHERE k = ?', [$k]);
                }
            }
            return $blocked;
        });
        if ($blocked) {
            throw new ApiError(429, 'too_many_attempts');
        }
    }

    private function insertVault(string $id, string $kind, int $userId, ?string $name, string $wrappedKey): void
    {
        $this->db->run('INSERT INTO vaults (id, kind, owner_id, name_blob, seq) VALUES (?,?,?,?,0)', [$id, $kind, $userId, $name]);
        $this->db->run("INSERT INTO members (vault_id, user_id, status, wrapped_key) VALUES (?,?,'active',?)", [$id, $userId, $wrappedKey]);
    }

    private function nextSeq(string $vaultId): int
    {
        $this->db->run('UPDATE vaults SET seq = seq + 1 WHERE id = ?', [$vaultId]);
        $vault = $this->db->row('SELECT seq FROM vaults WHERE id = ?', [$vaultId]) ?? throw new ApiError(403, 'forbidden');
        return (int)$vault['seq'];
    }

    private function requireMember(string $vaultId): void
    {
        $this->db->row("SELECT user_id FROM members WHERE vault_id = ? AND user_id = ? AND status = 'active'", [$vaultId, $this->user['id']])
            ?? throw new ApiError(403, 'forbidden');
    }

    private function requireOwner(string $vaultId): void
    {
        $this->db->row("SELECT id FROM vaults WHERE id = ? AND owner_id = ? AND kind = 'group'", [$vaultId, $this->user['id']])
            ?? throw new ApiError(403, 'forbidden');
    }

    private function itemOut(array $row): array
    {
        return [
            'id' => $row['id'], 'vaultId' => $row['vault_id'], 'rev' => (int)$row['rev'],
            'deleted' => (bool)$row['deleted'], 'blob' => $row['item_blob'], 'imageId' => $row['image_id'],
            'updatedBy' => $row['updated_by'] === '' ? null : $row['updated_by'],
        ];
    }

    private function credentialFields(): array
    {
        $kdf = $this->in['kdf'] ?? null;
        if (!is_string($kdf) || !preg_match('/^argon2id:\d{1,8}:\d{1,3}:\d{1,2}$/D', $kdf)) {
            throw new ApiError(400, 'bad_kdf');
        }
        return [
            'salt' => $this->b64('salt', 64), 'kdf' => $kdf,
            'auth_hash' => password_hash($this->b64('authKey', 64), PASSWORD_DEFAULT),
            'account_key_pw' => $this->b64('accountKeyPw', self::MAX_KEY),
        ];
    }

    /** By user name or confirmed e-mail address. No address can be the user name of somebody else, see requireFree(). */
    private function findUser(string $name): ?array
    {
        return $this->db->row('SELECT * FROM users WHERE username = ? OR id = (SELECT user_id FROM emails WHERE email = ?)
            ORDER BY username <> ? LIMIT 1', [$name, $name, $name]);
    }

    private function accountKey(): string
    {
        $key = base64_decode($this->b64('accountKey', 64));
        return strlen($key) === 32 ? $key : throw new ApiError(400, 'bad_accountKey');
    }

    /** Deliberately strict, as the address becomes part of a mail and may serve as a user name. */
    private function email(): string
    {
        $email = $this->in['email'] ?? null;
        if (!is_string($email) || strlen($email) > 64 || !preg_match('/^[a-z0-9_+][a-z0-9._+-]*@[a-z0-9-]+(\.[a-z0-9-]+)+$/D', $email)) {
            throw new ApiError(400, 'bad_email');
        }
        return $email;
    }

    private function username(): string
    {
        $name = $this->in['username'] ?? null;
        if (!is_string($name) || !preg_match('/^[a-z0-9._@+-]{3,64}$/D', $name)) {
            throw new ApiError(400, 'bad_username');
        }
        return $name;
    }

    private function id(string $field): string
    {
        $value = $this->in[$field] ?? null;
        if (!is_string($value) || !preg_match('/^[a-f0-9]{32}$/D', $value)) {
            throw new ApiError(400, "bad_$field");
        }
        return $value;
    }

    private function int(string $field): int
    {
        $value = $this->in[$field] ?? null;
        return is_int($value) && $value > 0 ? $value : throw new ApiError(400, "bad_$field");
    }

    private function b64(string $field, int $max): string
    {
        $value = $this->in[$field] ?? null;
        if (!is_string($value) || $value === '' || base64_decode($value, true) === false) {
            throw new ApiError(400, "bad_$field");
        }
        return strlen($value) <= $max ? $value : throw new ApiError(413, 'too_large');
    }
}

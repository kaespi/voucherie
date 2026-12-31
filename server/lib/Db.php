<?php
declare(strict_types=1);
defined('VOUCHERIE') or exit;

/** Thin PDO wrapper that hides the few differences between MySQL/MariaDB and SQLite. */
final class Db
{
    /**
     * To be increased with every change of the tables, together with a step in ensureSchema().
     * Steps only add things or translate data. They never drop tables or columns with data, and can be repeated.
     */
    private const SCHEMA_VERSION = 3;

    private function __construct(private PDO $pdo, private bool $sqlite)
    {
    }

    public static function connect(array $config): self
    {
        $dsn = (string)$config['db_dsn'];
        $sqlite = str_starts_with($dsn, 'sqlite:');
        $pdo = new PDO($dsn, $config['db_user'] ?? null, $config['db_password'] ?? null, [
            PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
            PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
            PDO::ATTR_EMULATE_PREPARES => false,
        ]);
        $pdo->exec($sqlite ? 'PRAGMA busy_timeout = 10000' : 'SET NAMES utf8mb4');
        if ($sqlite) {
            $pdo->exec('PRAGMA foreign_keys = ON');
        }
        $db = new self($pdo, $sqlite);
        $db->ensureSchema();
        return $db;
    }

    public function run(string $sql, array $args = []): PDOStatement
    {
        $st = $this->pdo->prepare($sql);
        $st->execute($args);
        return $st;
    }

    public function row(string $sql, array $args = []): ?array
    {
        return $this->run($sql, $args)->fetch() ?: null;
    }

    public function all(string $sql, array $args = []): array
    {
        return $this->run($sql, $args)->fetchAll();
    }

    /** Runs $fn in a transaction; anything thrown rolls it back. */
    public function tx(callable $fn): mixed
    {
        // IMMEDIATE: SQLite must take the write lock up front, or two writers can fail half-way.
        $this->pdo->exec($this->sqlite ? 'BEGIN IMMEDIATE' : 'START TRANSACTION');
        try {
            $result = $fn();
            $this->pdo->exec('COMMIT');
            return $result;
        } catch (Throwable $e) {
            $this->pdo->exec('ROLLBACK');
            throw $e;
        }
    }

    /** " FOR UPDATE" where the database has row locks. */
    public function lock(): string
    {
        return $this->sqlite ? '' : ' FOR UPDATE';
    }

    public function isDuplicate(PDOException $e): bool
    {
        return $e->getCode() === '23000';
    }

    private function ensureSchema(): void
    {
        try {
            $version = $this->row('SELECT v FROM meta WHERE k = ?', ['schema'])['v'] ?? null;
        } catch (PDOException) {
            $version = null; // first request on an empty database: create the tables below
        }
        if ($version !== null && (int)$version === self::SCHEMA_VERSION) {
            return;
        }
        if ($version !== null && (int)$version > self::SCHEMA_VERSION) {
            // Older files were uploaded over newer ones. Going on could damage what they do not know about.
            throw new ApiError(503, 'database_newer');
        }
        $id = $this->sqlite ? 'TEXT' : 'VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin';
        $blob = $this->sqlite ? 'TEXT' : 'MEDIUMTEXT CHARACTER SET ascii COLLATE ascii_bin';
        $str = $this->sqlite ? 'TEXT' : 'VARCHAR(500) CHARACTER SET ascii COLLATE ascii_bin';
        $int = $this->sqlite ? 'INTEGER' : 'BIGINT';
        $auto = $this->sqlite ? 'INTEGER PRIMARY KEY AUTOINCREMENT' : 'BIGINT PRIMARY KEY AUTO_INCREMENT';
        $end = $this->sqlite ? ')' : ') ENGINE=InnoDB DEFAULT CHARSET=utf8mb4';
        $documents = "documents (vault_id $id NOT NULL, item_id $id NOT NULL, document_id $id NOT NULL, data $blob NOT NULL,
                PRIMARY KEY (vault_id, item_id, document_id), FOREIGN KEY (vault_id) REFERENCES vaults(id) ON DELETE CASCADE";
        // The confirmed address and the one waiting for confirmation, each with a spare account key (see Reset.php).
        $emails = "emails (user_id $int PRIMARY KEY, email $id UNIQUE, spare_key $str, new_email $id, new_spare_key $str,
                FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE";
        $links = "links (token_hash $id PRIMARY KEY, user_id $int NOT NULL, kind $id NOT NULL, email $id NOT NULL,
                created_at $int NOT NULL, FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE";
        if ($version !== null) {
            // Several first requests may arrive at once, so every step can be repeated.
            if ($version === '1') {
                $this->addDocuments("CREATE TABLE IF NOT EXISTS $documents$end", "ALTER TABLE items ADD COLUMN document_id $id");
            }
            $this->pdo->exec("CREATE TABLE IF NOT EXISTS $emails$end");
            $this->pdo->exec("CREATE TABLE IF NOT EXISTS $links$end");
            $this->run('UPDATE meta SET v = ? WHERE k = ?', [(string)self::SCHEMA_VERSION, 'schema']);
            return;
        }
        $tables = [
            "users (id $auto, username $id NOT NULL UNIQUE, salt $str NOT NULL, kdf $str NOT NULL,
                auth_hash $str NOT NULL, recovery_hash $str NOT NULL, public_key $str NOT NULL,
                wrapped_private_key $str NOT NULL, account_key_pw $str NOT NULL, account_key_rec $str NOT NULL,
                created_at $int NOT NULL",
            "sessions (token_hash $id PRIMARY KEY, user_id $int NOT NULL, created_at $int NOT NULL,
                last_used $int NOT NULL, FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE",
            "vaults (id $id PRIMARY KEY, kind $id NOT NULL, owner_id $int NOT NULL, name_blob $blob,
                seq $int NOT NULL, FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE",
            "members (vault_id $id NOT NULL, user_id $int NOT NULL, status $id NOT NULL, wrapped_key $str,
                sealed_key $str, invited_by $int, PRIMARY KEY (vault_id, user_id),
                FOREIGN KEY (vault_id) REFERENCES vaults(id) ON DELETE CASCADE,
                FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE",
            "items (id $id PRIMARY KEY, vault_id $id NOT NULL, rev $int NOT NULL, seq $int NOT NULL,
                deleted $int NOT NULL, item_blob $blob, image_id $id, updated_by $id NOT NULL, document_id $id,
                FOREIGN KEY (vault_id) REFERENCES vaults(id) ON DELETE CASCADE",
            "images (item_id $id PRIMARY KEY, image_id $id NOT NULL, data $blob NOT NULL,
                FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE",
            $documents,
            $emails,
            $links,
            "throttle (k $id PRIMARY KEY, attempts $int NOT NULL, since $int NOT NULL",
            "meta (k $id PRIMARY KEY, v $str NOT NULL",
        ];
        foreach ($tables as $definition) {
            $this->pdo->exec("CREATE TABLE IF NOT EXISTS $definition$end");
        }
        try {
            $this->run('INSERT INTO meta (k, v) VALUES (?, ?)', ['secret', bin2hex(random_bytes(32))]);
            $this->run('INSERT INTO meta (k, v) VALUES (?, ?)', ['schema', (string)self::SCHEMA_VERSION]);
        } catch (PDOException $e) {
            if (!$this->isDuplicate($e)) { // duplicate: another first request got here before us
                throw $e;
            }
        }
    }

    /** Schema 1 to 2. */
    private function addDocuments(string $createTable, string $addColumn): void
    {
        $this->pdo->exec($createTable);
        try {
            $this->pdo->exec($addColumn);
        } catch (PDOException) {
            $this->row('SELECT document_id FROM items LIMIT 1'); // fails unless the column is there already
        }
    }
}

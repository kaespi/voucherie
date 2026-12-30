CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL UNIQUE, salt TEXT NOT NULL, kdf TEXT NOT NULL,
                auth_hash TEXT NOT NULL, recovery_hash TEXT NOT NULL, public_key TEXT NOT NULL,
                wrapped_private_key TEXT NOT NULL, account_key_pw TEXT NOT NULL, account_key_rec TEXT NOT NULL,
                created_at INTEGER NOT NULL);
CREATE TABLE sessions (token_hash TEXT PRIMARY KEY, user_id INTEGER NOT NULL, created_at INTEGER NOT NULL,
                last_used INTEGER NOT NULL, FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE vaults (id TEXT PRIMARY KEY, kind TEXT NOT NULL, owner_id INTEGER NOT NULL, name_blob TEXT,
                seq INTEGER NOT NULL, FOREIGN KEY (owner_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE members (vault_id TEXT NOT NULL, user_id INTEGER NOT NULL, status TEXT NOT NULL, wrapped_key TEXT,
                sealed_key TEXT, invited_by INTEGER, PRIMARY KEY (vault_id, user_id),
                FOREIGN KEY (vault_id) REFERENCES vaults(id) ON DELETE CASCADE,
                FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE items (id TEXT PRIMARY KEY, vault_id TEXT NOT NULL, rev INTEGER NOT NULL, seq INTEGER NOT NULL,
                deleted INTEGER NOT NULL, item_blob TEXT, image_id TEXT, updated_by TEXT NOT NULL, document_id TEXT,
                FOREIGN KEY (vault_id) REFERENCES vaults(id) ON DELETE CASCADE);
CREATE TABLE images (item_id TEXT PRIMARY KEY, image_id TEXT NOT NULL, data TEXT NOT NULL,
                FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE);
CREATE TABLE documents (vault_id TEXT NOT NULL, item_id TEXT NOT NULL, document_id TEXT NOT NULL, data TEXT NOT NULL,
                PRIMARY KEY (vault_id, item_id, document_id), FOREIGN KEY (vault_id) REFERENCES vaults(id) ON DELETE CASCADE);
CREATE TABLE emails (user_id INTEGER PRIMARY KEY, email TEXT UNIQUE, spare_key TEXT, new_email TEXT, new_spare_key TEXT,
                FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE links (token_hash TEXT PRIMARY KEY, user_id INTEGER NOT NULL, kind TEXT NOT NULL, email TEXT NOT NULL,
                created_at INTEGER NOT NULL, FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE);
CREATE TABLE throttle (k TEXT PRIMARY KEY, attempts INTEGER NOT NULL, since INTEGER NOT NULL);
CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL);

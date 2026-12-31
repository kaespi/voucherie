CREATE TABLE `users` (
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `username` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `salt` varchar(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `kdf` varchar(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `auth_hash` varchar(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `recovery_hash` varchar(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `public_key` varchar(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `wrapped_private_key` varchar(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `account_key_pw` varchar(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `account_key_rec` varchar(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_at` bigint(20) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `sessions` (
  `token_hash` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `user_id` bigint(20) NOT NULL,
  `created_at` bigint(20) NOT NULL,
  `last_used` bigint(20) NOT NULL,
  PRIMARY KEY (`token_hash`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `sessions_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `vaults` (
  `id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `kind` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `owner_id` bigint(20) NOT NULL,
  `name_blob` mediumtext CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `seq` bigint(20) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `owner_id` (`owner_id`),
  CONSTRAINT `vaults_ibfk_1` FOREIGN KEY (`owner_id`) REFERENCES `users` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `members` (
  `vault_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `user_id` bigint(20) NOT NULL,
  `status` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `wrapped_key` varchar(500) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `sealed_key` varchar(500) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `invited_by` bigint(20) DEFAULT NULL,
  PRIMARY KEY (`vault_id`,`user_id`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `members_ibfk_1` FOREIGN KEY (`vault_id`) REFERENCES `vaults` (`id`) ON DELETE CASCADE,
  CONSTRAINT `members_ibfk_2` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `items` (
  `id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `vault_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `rev` bigint(20) NOT NULL,
  `seq` bigint(20) NOT NULL,
  `deleted` bigint(20) NOT NULL,
  `item_blob` mediumtext CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `image_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `updated_by` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `document_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `vault_id` (`vault_id`),
  CONSTRAINT `items_ibfk_1` FOREIGN KEY (`vault_id`) REFERENCES `vaults` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `images` (
  `item_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `image_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `data` mediumtext CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (`item_id`),
  CONSTRAINT `images_ibfk_1` FOREIGN KEY (`item_id`) REFERENCES `items` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `documents` (
  `vault_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `item_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `document_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `data` mediumtext CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (`vault_id`,`item_id`,`document_id`),
  CONSTRAINT `documents_ibfk_1` FOREIGN KEY (`vault_id`) REFERENCES `vaults` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `emails` (
  `user_id` bigint(20) NOT NULL,
  `email` varchar(64) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `spare_key` varchar(500) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `new_email` varchar(64) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  `new_spare_key` varchar(500) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  PRIMARY KEY (`user_id`),
  UNIQUE KEY `email` (`email`),
  CONSTRAINT `emails_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `links` (
  `token_hash` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `user_id` bigint(20) NOT NULL,
  `kind` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `email` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_at` bigint(20) NOT NULL,
  PRIMARY KEY (`token_hash`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `links_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `throttle` (
  `k` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `attempts` bigint(20) NOT NULL,
  `since` bigint(20) NOT NULL,
  PRIMARY KEY (`k`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;
CREATE TABLE `meta` (
  `k` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `v` varchar(500) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (`k`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci;

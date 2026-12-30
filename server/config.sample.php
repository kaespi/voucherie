<?php
// Copy this file to config.php and fill in your values.
defined('VOUCHERIE') or exit;

return [
    // MySQL / MariaDB (recommended). The tables are created automatically on the first request.
    'db_dsn' => 'mysql:host=localhost;dbname=voucherie;charset=utf8mb4',
    'db_user' => 'voucherie',
    'db_password' => 'CHANGE-ME',

    // No MySQL? A single SQLite file works too. Put it OUTSIDE the web folder:
    // 'db_dsn' => 'sqlite:/home/you/voucherie-data/voucherie.sqlite',

    // Needed to create an account, so that strangers cannot use your server. Pick something long and
    // give it to the people who may join. Set it to '' to close registration once everyone is in.
    'registration_code' => '',

    // For resetting forgotten passwords by e-mail. All three are needed before accounts can be created.
    // The address of this folder, as entered in the app, for example 'https://example.com/voucherie':
    'url' => '',
    // The sender, for example 'voucherie@example.com'. Use an address of your own domain, or the mails may end up in the
    // spam folder:
    'mail_from' => '',
    // A long random text (32 characters or more). It protects the spare keys of all accounts: do not show it to anybody,
    // do not change it, and keep a copy apart from the backups of the database. Opening the server's address in a
    // browser suggests one as long as this is empty.
    'reset_key' => '',

    // Only set this to true if a reverse proxy in front of PHP does HTTPS and *always* sets X-Forwarded-Proto.
    'behind_https_proxy' => false,

    // For local development only. Never enable this on the internet.
    'allow_insecure_http' => false,
];

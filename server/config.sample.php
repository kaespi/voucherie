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

    // Only set this to true if a reverse proxy in front of PHP does HTTPS and *always* sets X-Forwarded-Proto.
    'behind_https_proxy' => false,

    // For local development only. Never enable this on the internet.
    'allow_insecure_http' => false,
];

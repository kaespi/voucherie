<?php
/**
 * Voucherie server: single entry point.
 *
 * Every call is a POST with a JSON body to index.php?a=<action>. This deliberately needs no URL
 * rewriting and no PUT/DELETE, so it runs on ordinary shared hosting.
 *
 * Coupon contents, images, documents, folder and group names are encrypted on the phones, and the
 * server never decrypts them. It keeps a spare key per account for resetting passwords, see Reset.php.
 */
declare(strict_types=1);

const VOUCHERIE = 1;

ini_set('display_errors', '0');
ini_set('log_errors', '1');

require __DIR__ . '/lib/Db.php';
require __DIR__ . '/lib/Reset.php';
require __DIR__ . '/lib/Api.php';

header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store');
header('X-Content-Type-Options: nosniff');
header("Content-Security-Policy: default-src 'none'; frame-ancestors 'none'");
header('Referrer-Policy: no-referrer');

function respond(int $status, array $body, ?Closure $later = null): never
{
    http_response_code($status);
    $text = json_encode($body === [] ? new stdClass() : $body, JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR);
    if ($later === null) {
        echo $text;
        exit;
    }
    // Close the connection first, so that the time taken by $later is not noticeable.
    ignore_user_abort(true);
    if (!ini_get('zlib.output_compression')) {
        header('Content-Length: ' . strlen($text));
        header('Connection: close');
    }
    echo $text;
    while (ob_get_level() > 0) {
        ob_end_flush();
    }
    flush();
    if (function_exists('fastcgi_finish_request')) {
        fastcgi_finish_request();
    } elseif (function_exists('litespeed_finish_request')) {
        litespeed_finish_request();
    }
    try {
        $later();
    } catch (Throwable $e) {
        error_log('voucherie: ' . get_class($e) . ': ' . $e->getMessage());
    }
    exit;
}

try {
    // VOUCHERIE_CONFIG lets you keep the configuration outside the web folder (and is used by the tests).
    $configFile = getenv('VOUCHERIE_CONFIG') ?: __DIR__ . '/config.php';
    if (!is_file($configFile)) {
        respond(503, ['error' => 'not_configured', 'message' => 'Copy config.sample.php to config.php and fill it in.']);
    }
    $config = require $configFile;

    $https = (!empty($_SERVER['HTTPS']) && strtolower((string)$_SERVER['HTTPS']) !== 'off')
        || (string)($_SERVER['SERVER_PORT'] ?? '') === '443'
        || (!empty($config['behind_https_proxy'])
            && strtolower($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '') === 'https');
    if ($https) {
        header('Strict-Transport-Security: max-age=31536000');
    } elseif (empty($config['allow_insecure_http'])) {
        respond(403, ['error' => 'https_required', 'message' => 'This server only answers over HTTPS.']);
    }

    $page = $_GET['page'] ?? null;
    if (in_array($page, ['reset', 'confirm', 'delete'], true)) {
        require __DIR__ . '/lib/page.php';
        showPage($page);
    }

    // Before anything else, so that opening the address in a browser also tells whether the database works.
    $db = Db::connect($config);

    $reset = new Reset($config);
    if (($_SERVER['REQUEST_METHOD'] ?? '') !== 'POST') {
        $problem = $reset->problem();
        respond(405, ['error' => 'post_only', 'message' => 'The Voucherie server is running. ' . ($problem === null
            ? 'Enter its address in the app.' : "New accounts are not possible yet, because passwords could not be reset. $problem")]);
    }

    $raw = (string)file_get_contents('php://input', false, null, 0, 7_200_001);
    if (strlen($raw) > 7_200_000) {
        throw new ApiError(413, 'too_large');
    }
    $input = json_decode($raw === '' ? '{}' : $raw, true, 16);
    if (!is_array($input)) {
        throw new ApiError(400, 'bad_json');
    }

    $api = new Api($db, $config, $_SERVER['REMOTE_ADDR'] ?? '', $reset);
    $answer = $api->handle((string)($_GET['a'] ?? ''), $input, $_SERVER['HTTP_X_AUTH_TOKEN'] ?? '');
    respond(200, $answer, $api->later);
} catch (ApiError $e) {
    respond($e->status, ['error' => $e->getMessage()] + $e->extra);
} catch (Throwable $e) {
    // Details belong in the server's log, never in the answer.
    error_log('voucherie: ' . get_class($e) . ': ' . $e->getMessage() . ' at ' . $e->getFile() . ':' . $e->getLine());
    respond(500, ['error' => 'server_error']);
}

<?php
/** Public read-only iCalendar feed with a dedicated credential. */
header('Cache-Control: private, no-store');
header('Referrer-Policy: no-referrer');
header('X-Content-Type-Options: nosniff');

if ($_SERVER['REQUEST_METHOD'] !== 'GET') {
    http_response_code(405);
    exit;
}
$token = $_GET['token'] ?? null;
if (!is_string($token) || !preg_match('/^[a-f0-9]{64}$/D', $token)) {
    http_response_code(404);
    exit;
}

try {
    $settings = @parse_ini_file('/run/secrets/wallos-ledger.env', false, INI_SCANNER_RAW);
    $owner = (int)($settings['FINANCE_WALLOS_OWNER_ID'] ?? 1);
    $db = new SQLite3(__DIR__ . '/db/wallos.db', SQLITE3_OPEN_READONLY);
    $db->enableExceptions(true);
    if (!$db->querySingle("SELECT 1 FROM sqlite_master WHERE name = 'open_margin_calendar_feeds'")) {
        http_response_code(404);
        exit;
    }
    $statement = $db->prepare('SELECT 1 FROM open_margin_calendar_feeds f
        JOIN user u ON u.id = f.owner_id WHERE f.owner_id = :owner AND f.token_hash = :hash');
    $statement->bindValue(':owner', $owner, SQLITE3_INTEGER);
    $statement->bindValue(':hash', hash('sha256', $token), SQLITE3_TEXT);
    $result = $statement->execute();
    $row = $result->fetchArray(SQLITE3_ASSOC);
    $result->finalize();
    $statement->close();
    $db->close();
    if (!$row) {
        http_response_code(404);
        exit;
    }

    // Reuse Wallos's existing ICS renderer with its native relative includes.
    $omCalendarOwner = $owner;
    $_REQUEST = [];
    chdir(__DIR__ . '/api/subscriptions');
    require __DIR__ . '/api/subscriptions/get_ical_feed.php';
} catch (Throwable $error) {
    error_log('[Open Margin] Calendar feed failed: ' . get_class($error));
    http_response_code(503);
}

<?php
/** Issue or revoke one read-only calendar feed for the configured owner. */
ob_start();
require_once 'includes/header.php';
require_once 'ledger-common.php';
ledger_require_owner();
ob_end_clean();
header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: private, no-store');
header('Referrer-Policy: no-referrer');

if ($_SERVER['REQUEST_METHOD'] !== 'POST') {
    http_response_code(405);
    exit('{"ok":false}');
}

try {
    $raw = file_get_contents('php://input', false, null, 0, 2049);
    if ($raw === false || strlen($raw) > 2048) {
        http_response_code(413);
        exit('{"ok":false}');
    }
    $request = json_decode($raw, true, 8, JSON_THROW_ON_ERROR);
    $provided = $request['csrf'] ?? null;
    $expected = $_SESSION['finance_csrf'] ?? null;
    if (!is_string($provided) || !is_string($expected) || strlen($expected) < 32 ||
        !hash_equals($expected, $provided)) {
        http_response_code(403);
        exit('{"ok":false}');
    }
    $action = $request['action'] ?? null;
    if (!in_array($action, ['create', 'revoke'], true)) {
        http_response_code(422);
        exit('{"ok":false}');
    }
    $db->enableExceptions(true);
    $db->exec('CREATE TABLE IF NOT EXISTS open_margin_calendar_feeds (
        owner_id INTEGER PRIMARY KEY, token_hash TEXT NOT NULL UNIQUE
    )');
    if ($action === 'revoke') {
        $statement = $db->prepare('DELETE FROM open_margin_calendar_feeds WHERE owner_id = :owner');
        $statement->bindValue(':owner', (int)$_SESSION['userId'], SQLITE3_INTEGER);
        $statement->execute();
        echo '{"ok":true}';
    } else {
        $token = bin2hex(random_bytes(32));
        $statement = $db->prepare('INSERT INTO open_margin_calendar_feeds(owner_id, token_hash)
            VALUES (:owner, :hash) ON CONFLICT(owner_id) DO UPDATE SET token_hash = excluded.token_hash');
        $statement->bindValue(':owner', (int)$_SESSION['userId'], SQLITE3_INTEGER);
        $statement->bindValue(':hash', hash('sha256', $token), SQLITE3_TEXT);
        $statement->execute();
        echo json_encode(['ok' => true, 'token' => $token], JSON_THROW_ON_ERROR);
    }
} catch (Throwable $error) {
    error_log('[Open Margin] Calendar credential action failed: ' . get_class($error));
    http_response_code(503);
    echo '{"ok":false}';
}

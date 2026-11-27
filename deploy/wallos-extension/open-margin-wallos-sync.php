<?php
/** Schema and authorization for idempotent mobile writes to native Wallos. */
function om_sync_bridge_authorized(): bool {
    $config = @parse_ini_file('/run/secrets/wallos-ledger.env', false, INI_SCANNER_RAW);
    $expected = $config['FINANCE_WALLOS_LEDGER_TOKEN'] ?? '';
    $provided = $_SERVER['HTTP_X_OPEN_MARGIN_BRIDGE'] ?? '';
    return is_string($expected) && strlen($expected) >= 30 && hash_equals($expected, $provided);
}

function om_sync_initialize(SQLite3 $db): void {
    if ($db->querySingle("SELECT 1 FROM sqlite_master WHERE name='open_margin_identity_subscription'")) return;
    if (!$db->exec('BEGIN IMMEDIATE')) throw new RuntimeException('Wallos subscription schema is locked');
    try {
        if (!$db->querySingle("SELECT 1 FROM sqlite_master WHERE name='open_margin_subscription_creations'")) {
            $db->enableExceptions(true);
            $db->exec("ALTER TABLE subscriptions ADD COLUMN open_margin_sync_uuid TEXT");
            $db->exec("ALTER TABLE subscriptions ADD COLUMN open_margin_creation_key TEXT");
            $db->exec("ALTER TABLE subscriptions ADD COLUMN open_margin_version INTEGER NOT NULL DEFAULT 0");
            $db->exec("CREATE TABLE open_margin_subscription_creations (
                user_id INTEGER NOT NULL, creation_key TEXT NOT NULL, subscription_id INTEGER NOT NULL,
                PRIMARY KEY(user_id, creation_key)
            )");
            $db->exec("CREATE TRIGGER open_margin_remember_subscription AFTER INSERT ON subscriptions
                WHEN NEW.open_margin_creation_key IS NOT NULL BEGIN
                INSERT INTO open_margin_subscription_creations VALUES(NEW.user_id, NEW.open_margin_creation_key, NEW.id);
                END");
            $db->exec("CREATE TRIGGER open_margin_version_subscription AFTER UPDATE ON subscriptions
                WHEN OLD.open_margin_version=NEW.open_margin_version BEGIN
                UPDATE subscriptions SET open_margin_version=OLD.open_margin_version+1 WHERE id=NEW.id;
                END");
        }
        // Vendor row IDs can be reused after deleting the highest numbered record.
        $db->exec("CREATE TRIGGER IF NOT EXISTS open_margin_identity_subscription AFTER INSERT ON subscriptions
            WHEN NEW.open_margin_sync_uuid IS NULL BEGIN
            UPDATE subscriptions SET open_margin_sync_uuid='wallos:' || lower(hex(randomblob(16)))
            WHERE id=NEW.id;
            END");
        if (!$db->exec('COMMIT')) throw new RuntimeException('Could not finalize Wallos subscription schema');
    } catch (Throwable $error) {
        $db->exec('ROLLBACK');
        throw $error;
    }
}

function om_sync_failure(int $status, string $message): void {
    http_response_code($status);
    echo json_encode(['success' => false, 'message' => $message]);
    exit;
}

function om_sync_begin(SQLite3 $db, int $userId, string $action): array {
    om_sync_initialize($db);
    $uuid = $_POST['open_margin_sync_uuid'] ?? null;
    $creation = $_POST['open_margin_creation_key'] ?? null;
    $expected = $_POST['open_margin_expected_version'] ?? null;
    $identity = $_POST['open_margin_expected_identity'] ?? null;
    if ($uuid === null && $creation === null && $expected === null && $identity === null) return [null, null, false];
    if (!om_sync_bridge_authorized()) om_sync_failure(403, 'Subscription bridge authorization required');
    if ($action === 'add') {
        if (!is_string($uuid) || !preg_match('/^[A-Za-z0-9_.:-]{8,128}$/D', $uuid) ||
            !is_string($creation) || !preg_match('/^[0-9a-f]{64}$/D', $creation) ||
            $expected !== null || $identity !== null) {
            om_sync_failure(400, 'Invalid subscription identity');
        }
    } elseif ($uuid !== null || $creation !== null || !is_string($expected) ||
              !preg_match('/^[0-9]{1,16}$/D', $expected) ||
              ($identity !== null && (!is_string($identity) ||
                ($identity !== '' && !preg_match('/^[A-Za-z0-9_.:-]{8,128}$/D', $identity))))) {
        om_sync_failure(400, 'Invalid expected subscription version');
    }
    if (!$db->exec('BEGIN IMMEDIATE')) om_sync_failure(503, 'Subscription store busy');
    if ($action === 'add') {
        $query = $db->prepare('SELECT c.subscription_id, s.id AS live_id
            FROM open_margin_subscription_creations c LEFT JOIN subscriptions s
            ON s.id=c.subscription_id AND s.open_margin_creation_key=c.creation_key AND s.user_id=c.user_id
            WHERE c.user_id=:owner AND c.creation_key=:key');
        $query->bindValue(':owner', $userId, SQLITE3_INTEGER);
        $query->bindValue(':key', $creation, SQLITE3_TEXT);
        $existing = $query->execute()->fetchArray(SQLITE3_ASSOC);
        if ($existing) {
            $db->exec('ROLLBACK');
            if ($existing['live_id'] === null) om_sync_failure(409, 'Original subscription no longer exists');
            echo json_encode(['success' => true, 'subscriptionId' => $existing['subscription_id']]);
            exit;
        }
    } else {
        $id = $_POST['id'] ?? $_POST['subscription_id'] ?? null;
        $query = $db->prepare('SELECT open_margin_version, open_margin_sync_uuid FROM subscriptions
            WHERE id=:id AND user_id=:owner');
        $query->bindValue(':id', (int)$id, SQLITE3_INTEGER);
        $query->bindValue(':owner', $userId, SQLITE3_INTEGER);
        $existing = $query->execute()->fetchArray(SQLITE3_ASSOC);
        if (!$existing || (int)$existing['open_margin_version'] !== (int)$expected ||
            ($identity !== null && ($existing['open_margin_sync_uuid'] ?? '') !== $identity)) {
            $db->exec('ROLLBACK');
            om_sync_failure(409, 'Subscription changed');
        }
    }
    return [$uuid, $creation, true];
}

function om_sync_commit(SQLite3 $db, bool $reserved): void {
    if ($reserved && !$db->exec('COMMIT')) om_sync_failure(503, 'Subscription transaction could not be committed');
}

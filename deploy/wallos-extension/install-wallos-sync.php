<?php
/** Apply small native API hooks to the pinned image. Fail the build on upstream drift. */
function replace_once(string $needle, string $replacement, string $source): string {
    if (substr_count($source, $needle) !== 1) {
        throw new RuntimeException('Wallos bridge hook no longer matches the pinned API: ' . $needle);
    }
    return str_replace($needle, $replacement, $source);
}

$dir = '/var/www/html/api/subscriptions';
$writePath = $dir . '/set_subscriptions.php';
$write = str_replace("\r\n", "\n", file_get_contents($writePath));
$write = replace_once('switch ($action) {', <<<'PHP'
require_once '/var/www/html/open-margin-wallos-sync.php';
[$omUuid, $omCreation, $omReserved] = om_sync_begin($db, (int)$userId, $action);
switch ($action) {
PHP, $write);
$write = replace_once('auto_renew, start_date, logo_text_color, logo_variant',
    'auto_renew, start_date, logo_text_color, logo_variant, open_margin_sync_uuid, open_margin_creation_key', $write);
$write = replace_once(':autoRenew, :startDate, :logoTextColor, :logoVariant',
    ':autoRenew, :startDate, :logoTextColor, :logoVariant, :omUuid, :omCreation', $write);
$write = replace_once('$stmtInsert = $db->prepare($sqlInsert);', <<<'PHP'
$stmtInsert = $db->prepare($sqlInsert);
        $stmtInsert->bindValue(':omUuid', $omUuid, $omUuid === null ? SQLITE3_NULL : SQLITE3_TEXT);
        $stmtInsert->bindValue(':omCreation', $omCreation, $omCreation === null ? SQLITE3_NULL : SQLITE3_TEXT);
PHP, $write);
$write = replace_once('if ($stmtInsert->execute()) {', <<<'PHP'
if ($stmtInsert->execute()) {
            $omSubscriptionId = $db->lastInsertRowID();
            om_sync_commit($db, $omReserved);
PHP, $write);
$write = replace_once("'subscriptionId' => ".'$db->lastInsertRowID()', "'subscriptionId' => ".'$omSubscriptionId', $write);
$write = replace_once('if ($stmtUpdate->execute()) {', <<<'PHP'
if ($stmtUpdate->execute()) {
            om_sync_commit($db, $omReserved);
PHP, $write);
$write = replace_once('$stmtCascade->execute();', <<<'PHP'
$stmtCascade->execute();
            om_sync_commit($db, $omReserved);
PHP, $write);
file_put_contents($writePath, $write);

$readPath = $dir . '/get_subscriptions.php';
$read = str_replace("\r\n", "\n", file_get_contents($readPath));
$read = replace_once('$userId = $user[\'id\'];', <<<'PHP'
$userId = $user['id'];
    require_once '/var/www/html/open-margin-wallos-sync.php';
    om_sync_initialize($db);
    $omBridge = om_sync_bridge_authorized();
PHP, $read);
$read = replace_once('$subscriptionToReturn = $subscription;', <<<'PHP'
$subscriptionToReturn = $subscription;
        unset($subscriptionToReturn['open_margin_creation_key']);
        if (!$omBridge) unset($subscriptionToReturn['open_margin_sync_uuid'], $subscriptionToReturn['open_margin_version']);
PHP, $read);
$read = replace_once(<<<'PHP'
$result = $stmt->execute();
    if ($result) {
        $subscriptions = array();
        while ($row = $result->fetchArray(SQLITE3_ASSOC)) {
            $subscriptions[] = $row;
        }
    }
PHP, <<<'PHP'
try {
        $db->enableExceptions(true);
        $result = $stmt->execute();
        $subscriptions = [];
        while ($row = $result->fetchArray(SQLITE3_ASSOC)) {
            $subscriptions[] = $row;
        }
    } catch (Throwable $error) {
        om_sync_failure(503, 'Subscription read unavailable');
    }
PHP, $read);
file_put_contents($readPath, $read);

$feedPath = $dir . '/get_ical_feed.php';
$feed = str_replace("\r\n", "\n", file_get_contents($feedPath));
$feed = replace_once('if (!$apiKey) {', 'if (!$apiKey && !isset($omCalendarOwner)) {', $feed);
$feed = replace_once(<<<'PHP'
$sql = "SELECT * FROM user WHERE api_key = :apiKey";
    $stmt = $db->prepare($sql);
    $stmt->bindValue(':apiKey', $apiKey);
PHP, <<<'PHP'
$stmt = isset($omCalendarOwner)
        ? $db->prepare("SELECT * FROM user WHERE id = :owner")
        : $db->prepare("SELECT * FROM user WHERE api_key = :apiKey");
    if (isset($omCalendarOwner)) {
        $stmt->bindValue(':owner', $omCalendarOwner, SQLITE3_INTEGER);
    } else {
        $stmt->bindValue(':apiKey', $apiKey, SQLITE3_TEXT);
    }
PHP, $feed);
file_put_contents($feedPath, $feed);

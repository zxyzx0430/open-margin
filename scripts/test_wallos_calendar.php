<?php
require ($argv[1] ?? '/var/www/html') . '/finance-unified-common.php';

$db = new SQLite3(':memory:');
$db->enableExceptions(true);
$db->exec('CREATE TABLE currencies(id, code, rate);
    CREATE TABLE subscriptions(id, name, price, next_payment, cycle, frequency, start_date, currency_id, user_id, inactive);
    CREATE TABLE last_exchange_update(date, user_id);
    INSERT INTO currencies VALUES (1, "CNY", 1);
    INSERT INTO subscriptions VALUES (1, "Monthly", 12.34, "2027-01-31", 3, 1, "2027-01-31", 1, 1, 0);');

function expect_due(SQLite3 $db, string $month, string $date): void {
    $forecast = finance_plan_month($db, 1, $month);
    if (array_column($forecast['events'], 'date') !== [$date] || $forecast['due_cny_cents'] !== 1234) {
        throw new RuntimeException('Unexpected forecast for ' . $month . ' ' . json_encode($forecast['events']));
    }
}

expect_due($db, '2027-02', '2027-02-28');
expect_due($db, '2027-03', '2027-03-31');
// Wallos may have already advanced to the next month's shorter due date.
$db->exec('UPDATE subscriptions SET next_payment="2027-04-30"');
expect_due($db, '2027-03', '2027-03-31');

$db->exec('UPDATE subscriptions SET frequency=3, next_payment="2027-01-31"');
expect_due($db, '2027-04', '2027-04-30');
expect_due($db, '2027-07', '2027-07-31');

$db->exec('UPDATE subscriptions SET cycle=4, frequency=1, start_date="2024-02-29", next_payment="2027-02-28"');
expect_due($db, '2028-02', '2028-02-29');
echo "Wallos month-end, quarter and leap-year projections passed\n";

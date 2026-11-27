<?php
require_once 'includes/header.php';
require_once 'includes/currency_rates.php';

if (empty($_SESSION['finance_csrf'])) {
  $_SESSION['finance_csrf'] = bin2hex(random_bytes(32));
}

function getPriceConverted($price, $currency, $database, $userId)
{
  return wallos_convert_price($price, $currency, $database, $userId);
}

// Get budget from user table
$query = "SELECT budget FROM user WHERE id = :userId";
$stmt = $db->prepare($query);
$stmt->bindValue(':userId', $userId, SQLITE3_INTEGER);
$result = $stmt->execute();
$row = $result->fetchArray(SQLITE3_ASSOC);
$budget = $row['budget'] ?? 0;

$currentMonth = date('m');
$currentYear = date('Y');
$sameAsCurrent = false;

if ($_SERVER['REQUEST_METHOD'] === 'GET' && isset($_GET['month']) && isset($_GET['year'])) {
  // Financial history must support previous months, unlike renewal-only Wallos.
  $selectedMonth = (string)($_GET['month']??'');
  $selectedYear = (string)($_GET['year']??'');
  if (preg_match('/^(0?[1-9]|1[0-2])$/D',$selectedMonth) &&
      preg_match('/^20[0-9]{2}$/D',$selectedYear)) {
      $calendarMonth=str_pad($selectedMonth,2,'0',STR_PAD_LEFT);
      $calendarYear=$selectedYear;
  } else {
      $calendarMonth=$currentMonth;
      $calendarYear=$currentYear;
  }
  if ($calendarMonth == $currentMonth && $calendarYear == $currentYear) {
    $sameAsCurrent = true;
  }
} else {
  $calendarMonth = $currentMonth;
  $calendarYear = $currentYear;
  $sameAsCurrent = true;
}

$currenciesInUse = [];
$numberOfSubscriptionsToPayThisMonth = 0;
$totalCostThisMonth = 0;
$amountDueThisMonth = 0;

$query = "SELECT * FROM subscriptions WHERE user_id = :user_id AND inactive = 0";
$stmt = $db->prepare($query);
$stmt->bindValue(':user_id', $userId, SQLITE3_INTEGER);
$result = $stmt->execute();
$subscriptions = [];
while ($row = $result->fetchArray(SQLITE3_ASSOC)) {
  $subscriptions[] = $row;
  $currenciesInUse[] = $row['currency_id'];
}

$currenciesInUse = array_unique($currenciesInUse);
$usesMultipleCurrencies = count($currenciesInUse) > 1;

$showCantConverErrorMessage = false;
if ($usesMultipleCurrencies) {
  $query = "SELECT api_key FROM fixer WHERE user_id = :userId";
  $stmt = $db->prepare($query);
  $stmt->bindValue(':userId', $userId, SQLITE3_INTEGER);
  $result = $stmt->execute();
  if ($result->fetchArray(SQLITE3_ASSOC) === false) {
    $showCantConverErrorMessage = true;
  }
}

// Get code of main currency to display on statistics
$query = "SELECT c.code
          FROM currencies c
          INNER JOIN user u ON c.id = u.main_currency
          WHERE u.id = :userId";
$stmt = $db->prepare($query);
$stmt->bindValue(':userId', $userId, SQLITE3_INTEGER);
$result = $stmt->execute();
$row = $result->fetchArray(SQLITE3_ASSOC);
$code = $row['code'];

$yearsToLoad = max(1,abs((int)$calendarYear-(int)$currentYear)+1);
require_once 'finance-unified-common.php';
$financeMonthKey=sprintf('%04d-%02d',(int)$calendarYear,(int)$calendarMonth);
try {
    $financeModel=finance_unified_model($db,(int)$userId,$financeMonthKey);
} catch(Throwable $e) {
    error_log('[Finance unified] calendar read unavailable '.get_class($e));
    $financeModel=null;
}
$financeCalendarDays=[];
if($financeModel!==null) {
    foreach($financeModel['days'] as $financeDay)$financeCalendarDays[(int)substr($financeDay['date'],8,2)]=$financeDay;
}
$weekStartsSunday = !empty($settings['week_starts_sunday']);
$weekDays = [
  ['key' => 'mon', 'offset' => 0],
  ['key' => 'tue', 'offset' => 1],
  ['key' => 'wed', 'offset' => 2],
  ['key' => 'thu', 'offset' => 3],
  ['key' => 'fri', 'offset' => 4],
  ['key' => 'sat', 'offset' => 5],
  ['key' => 'sun', 'offset' => 6],
];

if ($weekStartsSunday) {
  $weekDays = [
    ['key' => 'sun', 'offset' => 6],
    ['key' => 'mon', 'offset' => 0],
    ['key' => 'tue', 'offset' => 1],
    ['key' => 'wed', 'offset' => 2],
    ['key' => 'thu', 'offset' => 3],
    ['key' => 'fri', 'offset' => 4],
    ['key' => 'sat', 'offset' => 5],
  ];
}
?>

<section class="contain om-calendar-page">
<?php
if($financeModel!==null)finance_render_panel('calendar',$financeModel);
else echo '<section class="finance-unavailable">Finance 交易暂不可用，原有订阅日历继续显示。</section>';
?>
  <?php
  if ($showCantConverErrorMessage) {
    ?>
    <div class="error-box">
      <div class="error-message">
        <i class="fa-solid fa-exclamation-circle"></i>
        <?= translate('cant_convert_currency', $i18n) ?>
      </div>
    </div>
    <?php
  }
  ?>
  <div class="split-header">
    <div class="calendar-title">
      <h2><?= translate('month-' . $calendarMonth, $i18n) ?> <?= $calendarYear ?></h2>
      <div class="calendar-nav">
        <button class="button secondary-button" id="prev"
          onclick="prevMonth(<?= $calendarMonth ?>, <?= $calendarYear ?>)" <?= $sameAsCurrent ? 'disabled' : '' ?>>
          <i class="fa-solid fa-chevron-left"></i>
        </button>
        <button class="button secondary-button" id="next"
          onclick="nextMonth(<?= $calendarMonth ?>, <?= $calendarYear ?>)">
          <i class="fa-solid fa-chevron-right"></i>
        </button>
        <?php
        if (!$sameAsCurrent) {
          ?>
          <button class="button secondary-button" onClick="currentMoth()" title="<?= translate('reset', $i18n) ?>">
            <i class="fa-solid fa-calendar-day"></i>
          </button>
          <?php
        }
        ?>
      </div>
    </div>
    <button class="button secondary-button export-ical" onClick="openCalendarFeed()"
      title="<?= translate('export_icalendar', $i18n) ?>" aria-label="<?= translate('export_icalendar', $i18n) ?>">
      <?php require_once 'images/siteicons/svg/export_ical.php'; ?>
    </button>
    <div id="subscriptions_calendar" class="subscription-modal"
         data-feed-csrf="<?= ledger_escape($_SESSION['finance_csrf']) ?>">
        <div class="modal-header">
            <h3><?= translate('export_icalendar', $i18n) ?></h3>
            <span class="fa-solid fa-xmark close-modal" onclick="closePopup()"></span>
        </div>
        <div class="form-group-inline">
            <input id="iCalendarUrl" type="text" value="" readonly>
            <button type="button" data-feed-create class="button tiny">生成或更换只读链接</button>
            <button type="button" data-feed-copy class="button tiny" disabled><?= translate('copy_to_clipboard', $i18n) ?></button>
            <button type="button" data-feed-revoke class="button tiny">撤销链接</button>
            <p role="status" data-feed-status></p>
        </div>
    </div>
  </div>
  <div class="om-calendar-main">
    <?php
    $daysInMonth = cal_days_in_month(CAL_GREGORIAN, $calendarMonth, $calendarYear);
    $firstDay = mktime(0, 0, 0, $calendarMonth, 1, $calendarYear);
    $firstDayOfWeek = date('N', $firstDay) - 1;
    if ($weekStartsSunday) {
      $firstDayOfWeek = ($firstDayOfWeek + 1) % 7;
    }
    $today = strtotime(date('Y-m-d'));
    $todayDay = (int) date('j');
    $todayMonth = date('m');
    $todayYear = date('Y');

    // Project every payment occurrence into this month once, before rendering.
    $monthKey = $calendarYear . '-' . str_pad($calendarMonth, 2, '0', STR_PAD_LEFT);
    $startOfMonth = strtotime($monthKey . '-01');
    $paymentsByDay = [];

    $registerPayment = function ($date, $subscription) use (&$paymentsByDay, &$totalCostThisMonth, &$numberOfSubscriptionsToPayThisMonth, &$amountDueThisMonth, $today, $db, $userId) {
      $paymentsByDay[(int) date('j', $date)][] = $subscription;
      $convertedPrice = getPriceConverted($subscription['price'], $subscription['currency_id'], $db, $userId);
      $totalCostThisMonth += $convertedPrice;
      $numberOfSubscriptionsToPayThisMonth++;
      if ($date >= $today) {
        $amountDueThisMonth += $convertedPrice;
      }
    };

    foreach ($subscriptions as $subscription) {
      $nextPaymentDate = strtotime($subscription['next_payment']);
      $subscriptionStartDate = !empty($subscription['start_date'])
        ? strtotime($subscription['start_date'])
        : $nextPaymentDate;
      $cycle = $subscription['cycle'];
      $frequency = $subscription['frequency'];

      if ($cycle == 5) {
        // One-time purchase: only shown on its exact payment date
        if (date('Y-m', $nextPaymentDate) == $monthKey) {
          $registerPayment($nextPaymentDate, $subscription);
        }
        continue;
      }

      switch ($cycle) {
        case 1: // Days
          $incrementString = "+{$frequency} days";
          break;
        case 2: // Weeks
          $incrementString = "+{$frequency} weeks";
          break;
        case 3: // Months
          $incrementString = "+{$frequency} months";
          break;
        case 4: // Years
          $incrementString = "+{$frequency} years";
          break;
        default:
          $incrementString = "+{$frequency} months";
      }

      $endDate = strtotime("+" . $yearsToLoad . " years", $nextPaymentDate);

      // Find the first payment date of the month by moving backwards
      $startDate = $nextPaymentDate;
      while ($startDate > $startOfMonth) {
        $startDate = strtotime("-" . $incrementString, $startDate);
      }

      for ($date = $startDate; $date <= $endDate; $date = strtotime($incrementString, $date)) {
        if ($date < $subscriptionStartDate) {
          continue;
        }
        if (date('Y-m', $date) == $monthKey) {
          $registerPayment($date, $subscription);
        }
      }
    }
    ?>

    <div class="calendar">
      <div class="calendar-header">
        <?php foreach ($weekDays as $weekDay) { ?>
          <div class="calendar-cell"><?= translate($weekDay['key'], $i18n) ?></div>
        <?php } ?>
      </div>
      <div class="calendar-body">
        <div class="week calendar-row">
          <?php
          $dayOfWeek = 0;
          for ($i = 0; $i < $firstDayOfWeek; $i++) {
            echo '<div class="calendar-cell empty"></div>';
            $dayOfWeek++;
          }
          for ($day = 1; $day <= $daysInMonth; $day++) {
            if ($dayOfWeek > 0 && $dayOfWeek % 7 == 0) {
              echo '</div><div class="week calendar-row">';
            }
            $isToday = $day == $todayDay && $calendarMonth == $todayMonth && $calendarYear == $todayYear;
            ?>
            <div class="calendar-cell finance-calendar-day<?= $isToday ? ' today' : '' ?>" data-finance-day="<?= sprintf('%s-%02d',$financeMonthKey,$day) ?>" tabindex="0" role="button" aria-label="<?= $day ?> 日，查看实际消费与订阅">
              <span class="day"><?= $day ?></span>
              <?php if($financeModel!==null): ?>
                <span class="finance-calendar-amount"><?= ledger_escape(finance_money($financeCalendarDays[$day]['expense_cents']??0)) ?></span>
              <?php endif; ?>
              <?php if (!empty($paymentsByDay[$day])) { ?>
                <div class="calendar-cell-content">
                  <?php foreach ($paymentsByDay[$day] as $payment) { ?>
                    <div class="calendar-event" role="button" tabindex="0"
                      onClick="showSubscriptionDetails(event, <?= $payment['id'] ?>)"
                      onKeyDown="if(event.key==='Enter'||event.key===' '){event.preventDefault();showSubscriptionDetails(event, <?= $payment['id'] ?>)}"
                      aria-label="查看订阅 <?= htmlspecialchars($payment['name'],ENT_QUOTES,'UTF-8') ?>"
                      title="<?= htmlspecialchars($payment['name'],ENT_QUOTES,'UTF-8') ?>">
                      <?= htmlspecialchars($payment['name']) ?>
                    </div>
                  <?php } ?>
                </div>
              <?php } ?>
            </div>
            <?php
            $dayOfWeek++;
          }
          while ($dayOfWeek % 7 != 0) {
            echo '<div class="calendar-cell empty"></div>';
            $dayOfWeek++;
          }
          ?>
        </div>
      </div>
    </div>

    <?php
      if ($budget > 0 && $totalCostThisMonth > $budget) {
        $overBudgetAmount = $totalCostThisMonth - $budget;
        $overBudgetAmount = CurrencyFormatter::format($overBudgetAmount, $code);
        ?>
          <div class="over-budget">
            <i class="fa-solid fa-triangle-exclamation"></i>
            <span><?= translate('over_budget_warning', $i18n) ?> <strong>(<?= $overBudgetAmount ?>)</strong></span>
          </div>
        <?php
      }
    ?>

    <div class="calendar-monthly-stats">
      <div class="calendar-monthly-stats-header">
        <h3>Wallos 订阅日历统计</h3>
      </div>
      <div class="statistics">
        <div class="statistic">
          <span>
            <?= $numberOfSubscriptionsToPayThisMonth ?></span>
          <div class="title"><?= translate("active_subscriptions", $i18n) ?></div>
        </div>
        <div class="statistic">
          <span><?= CurrencyFormatter::format($totalCostThisMonth, $code) ?></span>
          <div class="title"><?= translate("total_cost", $i18n) ?></div>
        </div>
        <div class="statistic">
          <span><?= CurrencyFormatter::format($amountDueThisMonth, $code) ?></span>
          <div class="title"><?= translate("amount_due", $i18n) ?></div>
        </div>
      </div>
    </div>

</section>

<?php require_once 'includes/subscription_details_popup.php'; ?>
<script src="scripts/calendar.js?<?= $version ?>"></script>
<script src="calendar-feed.js?v=<?=filemtime(__DIR__."/calendar-feed.js")?>"></script>
<script src="scripts/libs/apexcharts.min.js"></script>
<script src="finance-unified.js?v=<?=filemtime(__DIR__."/finance-unified.js")?>"></script>
<?php
require_once 'includes/footer.php';
?>

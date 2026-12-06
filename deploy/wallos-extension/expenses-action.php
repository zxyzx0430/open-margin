<?php
/** Protected POST handler: verifies Wallos PHP login and a per-session CSRF token. */
ob_start();
require_once 'includes/header.php';
ob_end_clean();
require_once 'ledger-common.php';
ledger_require_owner();

if ($_SERVER['REQUEST_METHOD'] !== 'POST') {
    http_response_code(405);
    exit('Method not allowed');
}
$csrf=$_POST['csrf'] ?? '';
if (!is_string($csrf) || !isset($_SESSION['finance_csrf']) ||
    !hash_equals($_SESSION['finance_csrf'],$csrf)) {
    http_response_code(403);
    exit('Security check failed');
}
$month=$_POST['month'] ?? date('Y-m');
if (!is_string($month) || !preg_match('/^\d{4}-(0[1-9]|1[0-2])$/',$month)) {
    $month=date('Y-m');
}
$action=$_POST['action'] ?? '';
try {
    if ($action==='add') {
        $raw=(string)($_POST['amount'] ?? '');
        if (!preg_match('/^[0-9]{1,9}(?:\.[0-9]{1,2})?$/D',$raw)) {
            throw new InvalidArgumentException('Invalid amount');
        }
        [$major,$fraction]=array_pad(explode('.',$raw,2),2,'');
        $amount=intval($major)*100+intval(str_pad($fraction,2,'0'));
        if ($amount<1 || $amount>100000000000) {
            throw new InvalidArgumentException('Amount out of bounds');
        }
        $date=(string)($_POST['spent_at'] ?? '');
        $parsed=DateTimeImmutable::createFromFormat('!Y-m-d\TH:i',$date,ledger_timezone());
        if (!$parsed || $parsed->format('Y-m-d\TH:i')!==$date) {
            throw new InvalidArgumentException('Invalid transaction time');
        }
        $uuid=(string)($_POST['request_id'] ?? '');
        $merchant=trim((string)($_POST['merchant'] ?? ''));
        $payload=[
            'idempotency_key'=>$uuid,
            'timestamp_ms'=>intval($parsed->format('U'))*1000,
            'amount_cents'=>$amount,
            'currency'=>(string)($_POST['currency'] ?? 'CNY'),
            'direction'=>(string)($_POST['direction'] ?? 'EXPENSE'),
            'category'=>(string)($_POST['category'] ?? 'OTHER'),
            'merchant'=>mb_substr($merchant,0,140,'UTF-8'),
        ];
        ledger_request('POST','manual',$payload);
        // Show the saved record in its actual calendar month, not the month being browsed.
        $month=substr($date,0,7);
        $notice='added';
    } elseif ($action==='budget') {
        $amountText=trim((string)($_POST['budget_amount']??''));
        if ($amountText==='' || $amountText==='0') {
            $cents=0;
        } else {
            if (!preg_match('/^[0-9]{1,9}(?:\.[0-9]{1,2})?$/D',$amountText)) {
                throw new InvalidArgumentException('Invalid monthly budget');
            }
            [$whole,$frac]=array_pad(explode('.',$amountText,2),2,'');
            $cents=intval($whole)*100+intval(str_pad($frac,2,'0'));
        }
        ledger_request('PUT','budget/'.$month,['amount_cents'=>$cents]);
        $notice='budget';
    } elseif ($action==='edit') {
        $tx=filter_var($_POST['entry_id']??'',FILTER_VALIDATE_INT,['options'=>['min_range'=>1]]);
        $raw=trim((string)($_POST['amount']??''));
        if(!$tx||!preg_match('/^[0-9]{1,9}(?:\.[0-9]{1,2})?$/D',$raw))throw new InvalidArgumentException('Invalid amount');
        [$whole,$fraction]=array_pad(explode('.',$raw,2),2,'');
        $amount=intval($whole)*100+intval(str_pad($fraction,2,'0'));
        if($amount<1)throw new InvalidArgumentException('Invalid amount');
        $editPayload=[
            'amount_cents'=>$amount,'merchant'=>mb_substr((string)($_POST['merchant']??''),0,140),
            'category'=>(string)($_POST['category']??'OTHER')];
        if (is_string($_POST['event_id'] ?? null) && $_POST['event_id'] !== '') {
            $editPayload['event_id'] = $_POST['event_id'];
        }
        if (isset($_POST['spent_at']) || isset($_POST['original_spent_at'])) {
            $spentAt=$_POST['spent_at']??null;
            $originalSpentAt=$_POST['original_spent_at']??null;
            if (!is_string($spentAt) || !is_string($originalSpentAt)) {
                throw new InvalidArgumentException('Invalid transaction time');
            }
            if ($spentAt!==$originalSpentAt) {
                $parsed=DateTimeImmutable::createFromFormat('!Y-m-d\\TH:i',$spentAt,ledger_timezone());
                if (!$parsed || $parsed->format('Y-m-d\\TH:i')!==$spentAt) {
                    throw new InvalidArgumentException('Invalid transaction time');
                }
                $editPayload['timestamp_ms']=intval($parsed->format('U'))*1000;
            }
        }
        ledger_request('PATCH','integration/transaction/'.$tx,$editPayload);
        $notice='saved';
    } elseif ($action==='duplicate') {
        $tx=filter_var($_POST['entry_id']??'',FILTER_VALIDATE_INT,['options'=>['min_range'=>1]]);
        if(!$tx)throw new InvalidArgumentException('Invalid entry');
        $eventId = $_POST['event_id'] ?? null;
        ledger_request('POST','integration/duplicate/'.$tx,
            is_string($eventId) && $eventId !== '' ? ['event_id'=>$eventId] : null);
        $notice='saved';
    } elseif ($action==='review') {
        $entry=(string)($_POST['entry_id'] ?? '');
        $status=(string)($_POST['status'] ?? '');
        if (!ctype_digit($entry) || !in_array($status,
          ['confirmed','unverified','excluded','transfer','refund','possible_duplicate','duplicate'],true)) {
            throw new InvalidArgumentException('Invalid review details');
        }
        $payload = ['status'=>$status];
        if (is_string($_POST['event_id'] ?? null) && $_POST['event_id'] !== '') {
            $payload['event_id'] = $_POST['event_id'];
        }
        ledger_request('PATCH','review/'.intval($entry),$payload);
        $notice='reviewed';
    } else {
        throw new InvalidArgumentException('Unknown operation');
    }
} catch (Throwable $e) {
    error_log('[Wallos daily-ledger] Failed expense action '.get_class($e));
    $notice=$e->getCode()===409?'conflict':'failed';
}
$query=['month'=>$month,'notice'=>$notice];
if ($action!=='add') {
    // Restore the original list context after editing, reviewing or budgeting.
    // All return values are independent of the edited category/merchant fields.
    $returnFields=['day','category','direction','q'];
    foreach($returnFields as $key) {
        $value=$_POST['return_'.$key]??'';
        if (!is_string($value) || $value==='') continue;
        if($key==='day' && (!preg_match('/^\\d{4}-\\d{2}-\\d{2}$/D',$value) || substr($value,0,7)!==$month))continue;
        if($key==='category' && !preg_match('/^[A-Z_]{1,30}$/D',$value))continue;
        if($key==='direction' && !in_array($value,['EXPENSE','INCOME'],true))continue;
        if($key==='q')$value=mb_substr($value,0,80,'UTF-8');
        $query[$key]=$value;
    }
    $offset=filter_var($_POST['return_offset']??0,FILTER_VALIDATE_INT,['options'=>['min_range'=>0,'max_range'=>1000000]]);
    if($offset!==false && $offset>0)$query['offset']=$offset;
}
$anchor='';
if (in_array($action,['edit','duplicate','review'],true)) {
    $entryId=filter_var($_POST['entry_id']??null,FILTER_VALIDATE_INT,['options'=>['min_range'=>1]]);
    if($entryId!==false && $entryId!==null)$anchor='#transaction-'.$entryId;
}
header('Location: expenses.php?'.http_build_query($query,'','&',PHP_QUERY_RFC3986).$anchor,true,303);
exit;

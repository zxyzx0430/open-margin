# Open Margin evaluation

App 1.48.1 at commit `9ecb847022348a7348e0843256ca498afa6cc7fb`.
Evaluation checkout `cd7c523f85f04cd2060febc4a8b525d880f1949d`.
Public dataset SHA-256 `442d9083631c3d814395c48399f6696d5ebf6afcec86878db5996fbf4d155177`.
Hard gate **PASS**.

Private assets **Pending (0/48 assets)**.

| Split | Cases | Pass | Fail | Error | Unexecuted |
|---|---:|---:|---:|---:|---:|
| dev | 395 | 275 | 120 | 0 | 0 |
| holdout | 169 | 112 | 57 | 0 | 0 |
| overall | 564 | 387 | 177 | 0 | 0 |

## Subset exact match

| Subset | Dev | Holdout | Overall |
|---|---:|---:|---:|
| 01 | 53/65 (81.54%) | 21/28 (75.00%) | 74/93 (79.57%) |
| 02 | 43/81 (53.09%) | 21/35 (60.00%) | 64/116 (55.17%) |
| 03 | 32/48 (66.67%) | 8/20 (40.00%) | 40/68 (58.82%) |
| 04 | 47/69 (68.12%) | 16/29 (55.17%) | 63/98 (64.29%) |
| 05 | 38/59 (64.41%) | 18/25 (72.00%) | 56/84 (66.67%) |
| 06 | 28/39 (71.79%) | 13/17 (76.47%) | 41/56 (73.21%) |
| 07 | 34/34 (100.00%) | 15/15 (100.00%) | 49/49 (100.00%) |

## Dev metrics

| Metric | Value | Numerator / denominator | Unmeasured cases |
|---|---:|---:|---:|
| recognition_recall | 82.50% | 132/160 | 0 |
| recognition_fpr | 16.67% | 15/90 | 0 |
| capture_recall | 71.13% | 69/97 | 0 |
| capture_fpr | 17.86% | 15/84 | 0 |
| route_accuracy | 47.06% | 32/68 | 0 |
| privacy_fpr | 0.00% | 0/8 | 0 |
| self_page_fpr | 0.00% | 0/9 | 0 |
| sync_duplicate_rate | 0.00% | 0/12 | 0 |
| unauthorized_rate | 0.00% | 0/13 | 0 |
| privacy_false_capture | 0 | 0/8 | 0 |
| self_false_capture | 0 | 0/9 | 0 |
| amount_accuracy | 84.12% | 143/170 | 0 |
| four_element_exact | 50.00% | 28/56 | 0 |
| voice_exact | 68.12% | 47/69 | 0 |
| cold_classification | 50.00% | 16/32 | 0 |
| corrected_classification | 100.00% | 10/10 | 0 |
| legitimate_bill_fidelity | 58.33% | 14/24 | 0 |
| duplicate_f1 | 85.71% | 12/14 | 0 |
| sync_zero_loss | 100.00% | 12/12 | 0 |
| sync_loss | 0 | 0/12 | 0 |
| sync_duplicate_creation | 0 | 0/12 | 0 |
| unauthorized_access | 0 | 0/13 | 0 |
| backup_fidelity | 100.00% | 6/6 | 0 |
| backup_amount_deviation_cents | 0 | 0/6 | 0 |

### Screenshot routes

| Expected ↓ / observed → | AUTO_BOOK | ASK_USER | WAIT_FOR_EVIDENCE | LINK_EXISTING | IGNORE | Unknown | Unexecuted/error |
|---|---:|---:|---:|---:|---:|---:|---:|
| AUTO_BOOK | 2 | 0 | 0 | 0 | 6 | 0 | 0 |
| ASK_USER | 6 | 12 | 2 | 0 | 5 | 0 | 0 |
| WAIT_FOR_EVIDENCE | 0 | 8 | 2 | 0 | 0 | 0 | 0 |
| LINK_EXISTING | 0 | 0 | 0 | 5 | 0 | 0 | 0 |
| IGNORE | 2 | 4 | 3 | 0 | 11 | 0 | 0 |

## Holdout metrics

| Metric | Value | Numerator / denominator | Unmeasured cases |
|---|---:|---:|---:|
| recognition_recall | 72.86% | 51/70 | 0 |
| recognition_fpr | 22.22% | 8/36 | 0 |
| capture_recall | 58.14% | 25/43 | 0 |
| capture_fpr | 23.53% | 8/34 | 0 |
| route_accuracy | 51.72% | 15/29 | 0 |
| privacy_fpr | 0.00% | 0/4 | 0 |
| self_page_fpr | 0.00% | 0/4 | 0 |
| sync_duplicate_rate | 0.00% | 0/7 | 0 |
| unauthorized_rate | 0.00% | 0/5 | 0 |
| privacy_false_capture | 0 | 0/4 | 0 |
| self_false_capture | 0 | 0/4 | 0 |
| amount_accuracy | 72.22% | 52/72 | 0 |
| four_element_exact | 54.17% | 13/24 | 0 |
| voice_exact | 55.17% | 16/29 | 0 |
| cold_classification | 61.54% | 8/13 | 0 |
| corrected_classification | 100.00% | 5/5 | 0 |
| legitimate_bill_fidelity | 70.00% | 7/10 | 0 |
| duplicate_f1 | 80.00% | 4/5 | 0 |
| sync_zero_loss | 100.00% | 7/7 | 0 |
| sync_loss | 0 | 0/7 | 0 |
| sync_duplicate_creation | 0 | 0/7 | 0 |
| unauthorized_access | 0 | 0/5 | 0 |
| backup_fidelity | 100.00% | 3/3 | 0 |
| backup_amount_deviation_cents | 0 | 0/3 | 0 |

### Screenshot routes

| Expected ↓ / observed → | AUTO_BOOK | ASK_USER | WAIT_FOR_EVIDENCE | LINK_EXISTING | IGNORE | Unknown | Unexecuted/error |
|---|---:|---:|---:|---:|---:|---:|---:|
| AUTO_BOOK | 2 | 0 | 0 | 0 | 3 | 0 | 0 |
| ASK_USER | 1 | 4 | 2 | 0 | 2 | 0 | 0 |
| WAIT_FOR_EVIDENCE | 0 | 2 | 2 | 0 | 0 | 0 | 0 |
| LINK_EXISTING | 1 | 0 | 0 | 2 | 0 | 0 | 0 |
| IGNORE | 1 | 1 | 1 | 0 | 5 | 0 | 0 |

## Overall metrics

| Metric | Value | Numerator / denominator | Unmeasured cases |
|---|---:|---:|---:|
| recognition_recall | 79.57% | 183/230 | 0 |
| recognition_fpr | 18.25% | 23/126 | 0 |
| capture_recall | 67.14% | 94/140 | 0 |
| capture_fpr | 19.49% | 23/118 | 0 |
| route_accuracy | 48.45% | 47/97 | 0 |
| privacy_fpr | 0.00% | 0/12 | 0 |
| self_page_fpr | 0.00% | 0/13 | 0 |
| sync_duplicate_rate | 0.00% | 0/19 | 0 |
| unauthorized_rate | 0.00% | 0/18 | 0 |
| privacy_false_capture | 0 | 0/12 | 0 |
| self_false_capture | 0 | 0/13 | 0 |
| amount_accuracy | 80.58% | 195/242 | 0 |
| four_element_exact | 51.25% | 41/80 | 0 |
| voice_exact | 64.29% | 63/98 | 0 |
| cold_classification | 53.33% | 24/45 | 0 |
| corrected_classification | 100.00% | 15/15 | 0 |
| legitimate_bill_fidelity | 61.76% | 21/34 | 0 |
| duplicate_f1 | 84.21% | 16/19 | 0 |
| sync_zero_loss | 100.00% | 19/19 | 0 |
| sync_loss | 0 | 0/19 | 0 |
| sync_duplicate_creation | 0 | 0/19 | 0 |
| unauthorized_access | 0 | 0/18 | 0 |
| backup_fidelity | 100.00% | 9/9 | 0 |
| backup_amount_deviation_cents | 0 | 0/9 | 0 |

### Screenshot routes

| Expected ↓ / observed → | AUTO_BOOK | ASK_USER | WAIT_FOR_EVIDENCE | LINK_EXISTING | IGNORE | Unknown | Unexecuted/error |
|---|---:|---:|---:|---:|---:|---:|---:|
| AUTO_BOOK | 4 | 0 | 0 | 0 | 9 | 0 | 0 |
| ASK_USER | 7 | 16 | 4 | 0 | 7 | 0 | 0 |
| WAIT_FOR_EVIDENCE | 0 | 10 | 4 | 0 | 0 | 0 | 0 |
| LINK_EXISTING | 1 | 0 | 0 | 7 | 0 | 0 | 0 |
| IGNORE | 3 | 5 | 4 | 0 | 16 | 0 | 0 |

## Hard gate findings

- All hard gates passed

## Soft warnings

- recognition_recall: floor 0.9; observed 0.7956521739130434
- amount_accuracy: floor 0.98; observed 0.8057851239669421
- four_element_exact: floor 0.85; observed 0.5125
- voice_exact: floor 0.85; observed 0.6428571428571429
- cold_classification: floor 0.8; observed 0.5333333333333333
- legitimate_bill_fidelity: floor 0.95; observed 0.6176470588235294
- duplicate_f1: floor 0.95; observed 0.8421052631578947
- route_accuracy: floor 0.85; observed 0.4845360824742268
- capture_recall: floor 0.9; observed 0.6714285714285714
- recognition_fpr: ceiling 0.02; observed 0.18253968253968253
- capture_fpr: ceiling 0.02; observed 0.19491525423728814

## Top 10 failures and unavailable results

- `s02_057` fail · screenshot: routing or state recognition
- `s02_058` fail · screenshot: routing or state recognition
- `s02_059` fail · screenshot: routing or state recognition
- `s02_060` fail · screenshot: routing or state recognition
- `s02_061` fail · screenshot: routing or state recognition
- `s02_062` fail · screenshot: routing or state recognition
- `s02_063` fail · screenshot: routing or state recognition
- `s02_064` fail · screenshot: routing or state recognition
- `s02_065` fail · screenshot: routing or state recognition
- `s02_066` fail · screenshot: routing or state recognition

## Failure groups

- 50 · screenshot: routing or state recognition
- 21 · classify: category
- 18 · voice: category
- 17 · sms: transaction recognition
- 12 · bill_import: import_source
- 11 · notification: transaction recognition
- 7 · a11y: routing or state recognition
- 7 · merchant: merchant
- 6 · taobao: routing or state recognition
- 6 · voice: amount_cents
- 4 · voice: direction, category
- 4 · voice: direction
- 2 · a11y: direction
- 2 · a11y: kind
- 2 · taobao: initial_detected
- 2 · screenshot: direction
- 2 · capture_merge: duplicate
- 1 · voice: transaction recognition
- 1 · voice: note
- 1 · voice: account
- 1 · duplicate: duplicate

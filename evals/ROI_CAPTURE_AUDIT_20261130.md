# ROI-focused capture audit (Dev-only, 2026-11-30)

Scope: no ADB, no private assets, no inspection of Holdout or previous blind individual inputs. Prior candidate 339f6e2, Dev 330/395. Freeze original 564 public cases and comparison baseline. The following audit is based on the 65 Dev failures only.

| Failure family | Count | Root cause / disposition |
|---|---:|---|
| Screenshot terminal cancelled/failed | 5 | Product intentionally retains a non-bookable WAIT state to correlate subsequent evidence; frozen labels demand IGNORE. Do not remove existing waiting/correlation functionality to score points. |
| Screenshot historical lists | 11 | Generic historical lists are intentionally not passively booked; preserve approved behavior. |
| Screenshot cross-source | 2 | Fixture time conflicts with production correlation window; do not widen the window or mutate frozen labels. |
| Notification | 5 | Service-title acceptance and completed income/expense phrase gap. Repair actual source semantics. |
| Bill import | 9 | Generic order column misidentifies third-party exports as Alipay, even when source is declared. Repair header/preamble detection, preserve row amounts and distinct order IDs. |
| DuplicateResolver | 1 | Same-source replay heuristic disregards two distinct explicit transaction IDs. Repair. |
| CaptureMergePolicy | 1 | Identical strings in different provider namespaces do not prove payment identity. Do not silently merge across providers. |
| Voice / A11y / Taobao / Classification / Merchant | 31 | Outside this focused capture/import/duplicate repair; retained for independent subsequent audit. |

Screenshot independently motivated generalization: support OCR combining a completed status with its amount in a single exact row. Reject malformed decimal prefixes; never truncate a longer numeric token. The prior policy gate remains in place. Production duplicate-review and screenshot cross-channel/same-image matching now respect different explicit order IDs inside the same platform. Do not change temporal windows, automatic eligibility rules, or refund/transfer confirmation policy.

Local Dev-only verification: 345/395 (87.34%), +15; 5 notifications + 9 imports + 1 DuplicateResolver. No previously passing Dev case regressed, no frozen correct recognition loss, 0 negative screenshot auto-bookings in Dev. Relevant Windows JVM tests: 674 executed, 665 passed, 9 prior Windows-only persistence failures; Linux CI is the authoritative full-suite check. New ROI regression tests cover novel amount values, import source preservation and same-merchant distinct orders; invalid amount tokens and non-payment notices remain rejected.

The actual ledger strong cross-platform merge is deliberately not broadened. No report from a blind suite is used to choose repairs. New blind data is sealed against the final candidate and reported only in aggregate. P4 real OCR/ASR remains deferred.

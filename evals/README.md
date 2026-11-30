# Open Margin evaluation suite

The frozen v1.48.1 corpus contains 564 public cases and a separate 48-slot private manifest. Public rows represent synthetic scenarios with independently specified expected outcomes. Application regressions, harness errors and unexecuted cases remain visible in the report.

| Subset | Public cases | Dev | Holdout | Primary entry point |
|---|---:|---:|---:|---|
| 01 Active capture and accessibility | 93 | 65 | 28 | Capture privacy, activity guard, payment pages and payment-card policy |
| 02 Screenshot import and routing | 116 | 81 | 35 | Screenshot page interpreter, import pipeline, correlation and batch policy |
| 03 Notification and SMS | 68 | 48 | 20 | NotificationParser, SmsParser and review candidate factory |
| 04 Voice NLU | 98 | 69 | 29 | VoiceTransactionParser, including its English lane |
| 05 Category learning | 84 | 59 | 25 | Classifier, learning store, catalog, merchant resolver and cleanup |
| 06 Import, dedup and reconciliation | 56 | 39 | 17 | Android statement parser and duplicate policies, backend CSV and reconciliation |
| 07 Sync, security and backup | 49 | 34 | 15 | Sync v2, integration, MCP/OAuth, SQLite snapshots and Android ZIP |
| **Total** | **564** | **395** | **169** | **505 Android and 59 backend** |

Each row has a fixed ID, split, owner, origin, negative flag, tags, input and expected observation. The split is stratified across scenario families. Related platform/card-state variants in 01 and 02 stay within the same split within each subset. Shared finance vocabulary, parser types and protocol actions occur in both splits. Keep holdout rows and IDs fixed across runs. The public fingerprint is SHA-256 over the seven UTF-8 JSONL files in filename order with LF line endings. The report records the checked-out commit and actual engine versions. Public dataset cases can fail on the baseline and still be valid specifications.

The 56 detail screenshots are four variants per platform and card kind, selected from the five routing outcomes. The corpus exercises all five outcomes. Order links and terminal states appear where their evidence is appropriate. The 201-item sync case exercises rejection of an oversized request and replay of valid chunks. Android server identity policy cases check the actual decision to block or accept a cursor. Loss and duplicate counts come from cases that observe persistence or paging.

## Run the public suite

Install the dependencies used by the existing backend and Android workflows. Android needs JDK 21, SDK Platform 35, build tools 35.0.0 and the pinned ASR dependency. The evaluation is opt-in, so ordinary JVM tests filter out the evaluation runner. Exact mismatch counts come from aggregating both raw reports.

```sh
python -m pip install -r backend/requirements-dev.txt
python -m unittest discover -s backend -p 'test_*.py' -v
python -m unittest discover -s evals/runner -p 'test_*.py' -v
python evals/runner/run_backend_eval.py --out evals/reports/local/backend.json
(
  cd android
  bash app/download-asr-model.sh
  bash app/download-asr-model.sh --check
  ./gradlew :app:testDebugUnitTest
  ./gradlew :app:testDebugUnitTest -PevalReportOut=../evals/reports/local/android.json
)
python evals/runner/run_multimodal_eval.py --out evals/reports/local/multimodal.json
python evals/runner/score_report.py --backend evals/reports/local/backend.json \
  --android evals/reports/local/android.json --multimodal evals/reports/local/multimodal.json \
  --compare evals/reports/baseline_v1.48.1.json --out evals/reports/local/score
```

Use gradlew.bat on Windows. The backend runner uses in-process ASGI, a new temporary SQLite directory per case, synthetic OAuth data and an isolated Wallos stand-in. The standalone reports include expected and actual structured outputs, engine, duration and errors. Android ZIP uses a temporary storage and preferences adapter around FullBackupManager and the real category store. Tombstone restore uses explicit overwriteExistingConfigs=true to measure exact restore; merge preserves destination configuration and is measured separately. The Kotlin capture harness exercises accessibility snapshots without requesting screen pixels. The platform AccessibilityNodeInfo fallback extractor classes and live Android capture services require an instrumented environment. The text/OCR layout cases do not measure engine recognition quality.

GitHub Actions runs backend and Android independently on pull requests, main pushes and workflow dispatch. The aggregate job emits score JSON and Markdown before exit and posts the Markdown to the job summary. The explicit dispatch baseline path is confined to evals/reports. The CI artifact list contains public observations and aggregate reports.

## Scoring

Each public case has one verdict. Pass requires exact equality on its annotated fields. Fail means real code produced an incompatible observation. Error means an adapter or engine raised an exception. Unexecuted means an observation is unavailable or fails report validation. The declared population stays fixed in all splits. The report gives measured and unmeasured counts for every metric.

- Recognition recall is observed true positives divided by labeled bill positives. FPR is observed false positives divided by labeled bill negatives. Missing measurement contributes to the unmeasured count and blocks the gate. Recall therefore includes missing positives in its denominator. FPR is a lower bound when negatives lack observations.
- Amount accuracy is exact integer cents among all rows with an amount annotation. Four-element exact match uses rows with all of is_bill, expected_action, amount_cents and direction annotated. It requires all four to match.
- Voice exact match covers every voice row and all its applicable annotations. Cold-start and corrected classification use the labeled cold and corrected cases separately.
- Legitimate bill fidelity is exact case match among imports and intentionally distinct near-duplicate pairs.
- Duplicate F1 uses 2TP ÷ (2TP + FP + FN) on the 20 annotated pairs. POSSIBLE is counted as a decision to retain a row. Unmeasured positives count in FN and unmeasured negatives widen uncertainty in FP.
- Screenshot matrix rows are expected actions and columns are observed actions. Every labeled screenshot route appears in the matrix, unknown-route column or unexecuted/error column. Intake and correlation checks use their own expected fields.
- Sync zero-loss is the fraction of loss-annotated cases with measured zero loss. Sync event totals count changed/missing intended records and unexpected/resurrected records or repeated pulled identities. MCP unauthorized access counts failed opposite-grant denial, observed mutation after a denied call or leakage in a write-only response. The redaction check compares permitted responses with a read+write control.
- Backup fidelity checks record identities, exact signed direction and amount, and the scenario-specific catalog or server fields. Amount deviation sums absolute per-record changes in integer cents, treating missing or extra records as zero on their absent side. Backup and sync also check row counts and state, so a missing zero-cent record remains visible.
- Hard limits in thresholds.json require zero privacy/self false captures, unauthorized access, backup amount deviation, sync loss and sync duplicates. Missing evidence and failed critical invariants block the gate. Soft thresholds emit recognition, classification, voice and fidelity warnings. Exit 1 means hard failure, including missing public execution. Compare reports metric deltas for fully measured metrics on the same dataset hash.

## Private device evaluation

The manifest reserves 32 PNG and 16 WAV files with independent labels and splits. With no external assets the runner reports Pending (0/48 assets). Place files outside the worktree using OPEN_MARGIN_PRIVATE_EVAL_DIR and the listed relative paths. WAV input is 16 kHz mono PCM16 at up to 30 seconds. An optional same-stem JSON sidecar supplies an independent reference transcript for ASR or an array of labeled text and integer bounds for OCR. It can annotate additional expected fields without overriding manifest labels.

Use a disposable ARM64 device or emulator with the debug target and its Android test APK installed from this checkout. Build them with :app:assembleDebug and :app:assembleDebugAndroidTest after staging the pinned model. Pass the exact local ADB serial to run_multimodal_eval.py. The opt-in instrumented test runs the app's Paddle OCR or Sherpa ONNX engine and routes the result through the same app parser used for the corresponding reference. The host handles file staging and cleanup through the debug app cache. It records flags and engine timings without raw transcripts, recognized text, paths to personal samples or binaries. Without an engine or selected device, supplied assets are blocked or error. Paired exact-rate differences only include cases that completed both real media and independently annotated text paths.

## Backfill real samples in three steps

1. Collect a consented sample outside Git and verify the actual settled state against the ledger or receipt. Redact names, identifiers, credentials, balances and unrelated content. Keep images and audio external.
2. Pick an existing public slot with the same operation, shape and recognition stratum. Write one JSONL record per seed containing only id, input and expected. Supply the full replacement input and expected object. Keep one subset per file so replacement is atomic. Remove near-duplicates against both splits.
3. Run python evals/runner/backfill_seeds.py seeds.jsonl --datasets COPY_OF_DATASETS first. Check the returned origin proportions and verify that IDs, splits and counts are unchanged. Review the changed content before applying to the corpus. Refresh backend and Android results together and retain the new dataset hash. The tool rejects private IDs, binary markers, schema changes, malformed input and duplicate IDs or inputs.

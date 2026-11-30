# Generalization and automatic capture non-regression protocol

## Product invariants

- Do not improve false-positive scores by blanket conversion of AUTO_BOOK to ASK_USER or IGNORE.
- Screenshot refunds/transfers require confirmation; passive historical generic bill lists belong to the import flow. These pre-approved decisions are not new exclusions.
- Valid payments keep automated booking; incomplete or contradictory evidence cannot create a transaction. Independently attributable completed cards remain separate.
- Missing merchant alone is not a veto: bound completed status + explicit transaction time + structured payment account can prove a receipt. Price components are not additional transactions if their labelled gross/discount/net arithmetic reconciles within one receipt.
- Do not widen cross-channel duplicate windows or change frozen public case labels. P4 (real OCR/ASR/private media) is explicitly deferred until an authorized ADB device is connected.

## P0 regression gate

`reports/automation_guard_v1.json` freezes the last evaluated candidate (merge c205552fb19a648569ee13dd00835e6471d46ef1, dataset unchanged). Case tokens support machine-only transition checks. A new pass cannot cancel a prior correct case's downgrade, amount mismatch, or loss of planned bookings. Screenshots measure observed AUTO_BOOK and booking count; other channels measure correct positive recognition/money fields, not real ledger writes. The product-aligned screenshot denominator separately identifies historical-list policy disagreements without editing the original frozen labels. The public synthetic set has limited positive auto-book coverage; property tests and external blind evaluation supplement it.

## P3: properties, not memorized fixture values

`TransactionEvidenceMetamorphicTest` exercises arbitrary merchants, amounts, currency symbols, position translation and OCR list order; multiple independent receipts; preview mode; arithmetic roles; merchant-independent receipt evidence; opposing amount conflicts; bank settlement mixed with marketing. Fixed seed is for reproducibility, not an acceptance target.

## P5: external sealed blind evaluation

Use an independent QA author with only business invariants, not repository contents, Dev/Holdout cases, parser implementation or results. Obtain 40 separate scenario families, ten per channel (screenshot, notification, SMS, voice), each with an explicit expected semantic oracle; expand each to three distinct seeded variants. This is a 120-case synthetic blind suite across 40 families, not 120 independent real-world transactions. Author output and manifest must stay outside the repo. Do not inspect individual blind cases or failures to tune the candidate. Do not repurpose the old Holdout as a repeated feedback loop.

1. Finish candidate commits and verify clean working tree. The independent author must not receive the candidate implementation.
2. Seal with `python evals/runner/blind_manifest.py --author <external-author-json> --out <external-manifest-json>`. This checks balance, uniqueness, schema and freezes the candidate SHA plus author SHA and a new random seed. It prints metadata only.
3. Run from android: `./gradlew :app:testDebugUnitTest -PblindEvalManifest=<absolute-manifest> -PblindEvalOut=<absolute-report>`. A blind run is mutually exclusive with the public evaluator.
4. The blind report contains aggregate per-source metrics only, including positive/negative counts, planned screenshot auto bookings, correct auto bookings, fatal negative auto and forbidden auto. The test fails for incomplete execution, fatal negative auto, or unapproved auto. Report exact-match and recall; do not claim population accuracy from synthetic variants.
5. Run full Linux unit tests and the unchanged 564 public cases once per frozen candidate, using the existing 24 metrics, hard safety gate and new non-regression guard. Treat Holdout as aggregate-only. If any hard gate fails, do not release or merge; a future optimization cycle needs a fresh independent blind suite and an independently motivated change.

No private screenshot or audio is accessed by the blind or public synthetic evaluator.

#!/usr/bin/env bash
# One ephemeral API 35 emulator, one shared fixture; app data reset before each check.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
pkg=com.qingheng.app.journey.sync3
out=priority-receipts
mkdir -p "$out"
adb shell svc wifi disable
adb shell svc data disable
adb shell cmd uimode night no
# A long unattended journey must not hit Android's screen timeout.
adb shell svc power stayon true
adb shell settings put system screen_off_timeout 1800000
adb shell input keyevent KEYCODE_WAKEUP
{ adb shell getprop ro.build.version.sdk; adb shell wm size; adb shell wm density; adb shell settings get system font_scale; } > "$out/device.txt"
failed=0
for side in before after; do
  dir="$out/$side"
  mkdir -p "$dir"
  git -C "$side" rev-parse HEAD > "$dir/revision"
  adb install -r -t "$side/android/app/build/outputs/apk/debug/app-debug.apk"
  adb install -r -t "$side/android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
  adb shell pm list instrumentation | grep -F "instrumentation:$pkg.test/androidx.test.runner.AndroidJUnitRunner (target=$pkg)"
  run_test() {
    local class="$1" method="$2" file
    shift 2
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell pm clear "$pkg" | grep -F Success
    echo "::group::$side / $class#$method"
    timeout 150 adb shell am instrument -r -w -e disposableJourney true -e evidenceSide "$side" \
      -e syncScreenshotPhase "$side" -e class "com.qingheng.app.$class#$method" \
      "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$dir/$method.txt" || failed=1
    if ! grep -Fq "INSTRUMENTATION_STATUS: test=$method" "$dir/$method.txt" ||
       ! grep -Eq '^INSTRUMENTATION_STATUS_CODE: 0[[:space:]]*$' "$dir/$method.txt" ||
       ! grep -Eq '^OK \(1 test\)' "$dir/$method.txt" ||
       grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|^I$|AssumptionViolatedException' "$dir/$method.txt"; then
      echo "::error::$side $class#$method did not pass"
      failed=1
      adb shell dumpsys window | grep -E "mCurrentFocus|mFocusedApp" > "$dir/$method-focus.txt" || true
      adb shell dumpsys power | grep -E "mWakefulness=|Display Power" >> "$dir/$method-focus.txt" || true
      for file in failure.png semantics.txt "stats-$side-failure.png" "stats-$side-semantics.txt"; do
        if adb shell run-as "$pkg" ls "files/$file" >/dev/null 2>&1; then
          adb exec-out run-as "$pkg" cat "files/$file" > "$dir/$method-$file" || true
        fi
      done
    fi
    for file in "$@"; do
      if ! adb exec-out run-as "$pkg" cat "files/$file" > "$RUNNER_TEMP/$file" ||
         [[ "$(od -An -tx1 -N8 "$RUNNER_TEMP/$file" | tr -d ' ')" != 89504e470d0a1a0a ]]; then
        echo "::error::Missing $file"
        failed=1
      else
        mv "$RUNNER_TEMP/$file" "$dir/$file"
      fi
    done
    echo "::endgroup::"
  }
  review=("review-$side-duplicate.png" "review-$side-ignored.png")
  stats=("stats-$side-01-summary.png" "stats-$side-02-comparison.png" "stats-$side-03-trend.png")
  if [[ "$side" == after ]]; then
    review+=(review-after-merge-confirm.png review-after-delete-confirm.png)
    stats+=(stats-after-04-selected-zero.png stats-after-05-day-ledger.png stats-after-06-return.png)
  fi
  run_test ReviewDecisionUiTest reviewScreenshots "${review[@]}"
  run_test sync.SyncConflictCardDeviceTest reviewOnlyAndDeferDoNotWrite "$side-sync-review.png"
  run_test StatsJourneyEvidenceTest compareMonthAndTrend "${stats[@]}"
  csv=("ledger-$side-05-transfer.png" "ledger-$side-06-export.png")
  if [[ "$side" == after ]]; then csv+=(ledger-after-07-warning.png ledger-after-08-backup.png); fi
  run_test LedgerPriorityProofTest exportSafety "${csv[@]}"
  run_test LedgerPriorityProofTest firstEmptyLedger "ledger-$side-00-empty.png"
  run_test LedgerPriorityProofTest manualAmount "ledger-$side-01-manual.png"
  run_test LedgerPriorityProofTest budgetAndSearch "ledger-$side-02-overview.png" "ledger-$side-03-filter.png" "ledger-$side-04-zero.png"
  if [[ "$side" == after ]]; then
    run_test ReviewDecisionUiTest cancellationNeverWritesAndTwoPaymentsRemainSeparate
    run_test ReviewDecisionUiTest consentDoesNotFollowAReplacementRow
    run_test ReviewDecisionUiTest ignoredRecordRequiresExplicitDeletionAndRestoreIsSeparate
    run_test sync.SyncConflictCardDeviceTest cancelServerDeletionDoesNotApproveIt
    run_test JourneyAcceptanceTest firstBillWithoutPermissions
    run_test JourneyAcceptanceTest categoryChildrenEditAndReturn
  fi
done
(cd "$out" && sha256sum */*.png > checksums.txt)
exit "$failed"

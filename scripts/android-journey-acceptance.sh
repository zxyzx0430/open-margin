#!/usr/bin/env bash
# Only ever operate on the temporary Actions emulator and the isolated QA application.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
pkg=com.qingheng.app.journey.sync3
out=journey-receipts
mkdir -p "$out"
git rev-parse HEAD > "$out/revision"
adb shell svc wifi disable
adb shell svc data disable
adb install -t android/app/build/outputs/apk/debug/app-debug.apk
adb install -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm list instrumentation | grep -F "instrumentation:$pkg.test/androidx.test.runner.AndroidJUnitRunner (target=$pkg)"
failed=0
for method in firstBillWithoutPermissions categoryChildrenEditAndReturn; do
  adb shell pm clear "$pkg" | grep -F Success
  adb logcat -c
  adb shell am instrument -r -w -e disposableJourney true \
    -e class "com.qingheng.app.JourneyAcceptanceTest#$method" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/$method.txt" || failed=1
  adb logcat -b crash -d > "$out/$method-crashes.txt"
  for file in failure.png semantics.txt; do
    if adb shell run-as "$pkg" ls "files/$file" >/dev/null 2>&1; then
      adb exec-out run-as "$pkg" cat "files/$file" > "$out/$method-$file"
    fi
  done
  # am instrument can exit zero for a missing, skipped or failed test.
  grep -Fq "INSTRUMENTATION_STATUS: test=$method" "$out/$method.txt" || failed=1
  grep -Eq '^INSTRUMENTATION_STATUS_CODE: 0[[:space:]]*$' "$out/$method.txt" || failed=1
  grep -Eq '^OK \(1 test\)' "$out/$method.txt" || failed=1
  if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|^I$|AssumptionViolatedException' "$out/$method.txt"; then
    failed=1
  fi
done
exit "$failed"

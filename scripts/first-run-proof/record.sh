#!/usr/bin/env bash
# One ephemeral API 35 emulator, one shared fixture; app data reset before each check.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "$(adb get-serialno)" == emulator-* ]]
[[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
pkg=com.qingheng.app.journey.sync3
out=first-run-receipts
mkdir -p "$out"
adb shell svc wifi disable
adb shell svc data disable
adb shell cmd uimode night no
{ adb shell getprop ro.build.version.sdk; adb shell wm size; adb shell wm density; adb shell settings get system font_scale; } > "$out/device.txt"
failed=0
for side in before after; do
  dir="$out/$side"
  mkdir -p "$dir"
  git -C "$side" rev-parse HEAD > "$dir/revision"
  adb install -r -t "$side/android/app/build/outputs/apk/debug/app-debug.apk"
  adb install -r -t "$side/android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
  adb shell pm list instrumentation | grep -F "instrumentation:$pkg.test/androidx.test.runner.AndroidJUnitRunner (target=$pkg)"
  tests=(firstRunAndSetup)
  if [[ "$side" == after ]]; then tests+=(denyReminderThenContinue firstBillWithoutPermissions categoryChildrenEditAndReturn); fi
  for method in "${tests[@]}"; do
    class=FirstRunEvidenceTest
    case "$method" in
      firstBillWithoutPermissions|categoryChildrenEditAndReturn) class=JourneyAcceptanceTest ;;
    esac
    adb shell pm clear "$pkg" | grep -F Success
    adb shell am instrument -r -w -e disposableJourney true -e evidenceSide "$side" \
      -e class "com.qingheng.app.$class#$method" \
      "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$dir/$method.txt" || failed=1
    for file in 01-welcome.png 02-setup.png 03-deferred.png 04-denied.png 05-continued.png; do
      if adb shell run-as "$pkg" ls "files/$file" >/dev/null 2>&1; then
        adb exec-out run-as "$pkg" cat "files/$file" > "$dir/$file"
      fi
    done
    grep -Fq "INSTRUMENTATION_STATUS: test=$method" "$dir/$method.txt" || failed=1
    grep -Eq '^INSTRUMENTATION_STATUS_CODE: 0[[:space:]]*$' "$dir/$method.txt" || failed=1
    grep -Eq '^OK \(1 test\)' "$dir/$method.txt" || failed=1
    if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|^I$|AssumptionViolatedException' "$dir/$method.txt"; then failed=1; fi
  done
done
for file in 01-welcome.png 02-setup.png; do
  test -s "$out/before/$file" && test -s "$out/after/$file" || failed=1
done
for file in 03-deferred.png 04-denied.png 05-continued.png; do
  test -s "$out/after/$file" || failed=1
done
(cd "$out" && sha256sum */*.png > checksums.txt)
exit "$failed"

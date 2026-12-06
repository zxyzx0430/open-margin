#!/usr/bin/env python3
"""Daily check that the scheduled jobs the app promises are still succeeding.

Two promises depend on timers nobody watches:

* ``om-feedback-cleanup.timer`` — "诊断日志最多保留 7 天". If it stops working,
  reports pile up and the promise is silently broken.
* ``finance-healthcheck.timer`` — the health audit itself.

This script reads systemd's own record of the last run and alerts through
``alert_failure.py`` when:

* the cleanup's last run failed, or the last successful run is older than
  48 hours (a single failure can be transient, so a time window is used rather
  than a failure count — the timer has RandomizedDelaySec and Persistent=true,
  and counting would misfire on the catch-up run);
* the healthcheck's last run failed.

Exit code is always 0: this checker reporting a problem must not itself look
like a failed unit and start an alert loop.
"""

from __future__ import annotations

import subprocess
import sys
import time

ALERT = "/opt/open-margin-ops/alert_failure.py"
CLEANUP = "om-feedback-cleanup.service"
HEALTHCHECK = "finance-healthcheck.service"
STALE_AFTER_SECONDS = 48 * 3600


def show(unit: str) -> dict:
    out = subprocess.run(
        [
            "systemctl",
            "show",
            unit,
            "--timestamp=unix",
            "--property=Result,ExecMainStatus,InactiveEnterTimestamp,ActiveState",
        ],
        capture_output=True,
        text=True,
        check=False,
    ).stdout
    state = {}
    for line in out.splitlines():
        key, _, value = line.partition("=")
        state[key] = value
    return state


def alert(unit: str, reason: str) -> None:
    print(f"ALERT {unit}: {reason}")
    subprocess.run(["/usr/bin/python3", ALERT, unit, reason], check=False)


def main() -> int:
    now = int(time.time())
    problems = 0

    cleanup = show(CLEANUP)
    status = cleanup.get("ExecMainStatus", "")
    # --timestamp=unix prints "@1796498643"; systemd keeps the marker.
    stamp = cleanup.get("InactiveEnterTimestamp", "").lstrip("@").strip()
    if status not in ("", "0"):
        alert(CLEANUP, f"last run exited {status} (result {cleanup.get('Result', '?')})")
        problems += 1
    if stamp.isdigit() and int(stamp) > 0:
        age = now - int(stamp)
        if age > STALE_AFTER_SECONDS:
            hours = age // 3600
            alert(CLEANUP, f"last run was {hours}h ago, expected within 24h (threshold 48h)")
            problems += 1
    else:
        alert(CLEANUP, "no recorded run")
        problems += 1

    health = show(HEALTHCHECK)
    health_status = health.get("ExecMainStatus", "")
    if health_status not in ("", "0"):
        alert(HEALTHCHECK, f"last run exited {health_status} (result {health.get('Result', '?')})")
        problems += 1

    print(f"checked: cleanup={status or '?'}, healthcheck={health_status or '?'}, problems={problems}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

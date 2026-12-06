#!/usr/bin/env python3
"""Post one ops alert about a failed or stale scheduled job to the Orca webhook.

Used by two things on the VPS:

* ``finance-ops-alert@.service``, pulled in by ``OnFailure=`` on the units that
  matter (``systemctl`` names them via ``%i``);
* ``/opt/open-margin-ops/check_job_health.py``, which calls it directly when a
  job has not succeeded for two days.

The webhook URL is read from ``/etc/open-margin-ops/webhook.url``. Missing or
unusable configuration exits 0 quietly: a broken alert channel must never make
the unit it watches look failed.

Only metadata leaves the machine: unit name, result, exit code and the age of
the last success. No paths of user data, no contents of any log.
"""

from __future__ import annotations

import json
import os
import socket
import subprocess
import sys
import urllib.request

URL_FILE = "/etc/open-margin-ops/webhook.url"


def unit_state(unit: str) -> dict:
    """Result, exit code and last-exit time of one unit, as systemd sees them."""
    out = subprocess.run(
        [
            "systemctl",
            "show",
            unit,
            "--timestamp=unix",
            "--property=Result,ExecMainStatus,InactiveEnterTimestamp",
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


def post(url: str, payload: dict) -> int:
    request = urllib.request.Request(
        url,
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=5) as response:
        return response.status


def main(argv: list) -> int:
    unit = argv[1] if len(argv) > 1 else "unknown"
    reason = argv[2] if len(argv) > 2 else "unit failed"

    try:
        with open(URL_FILE, encoding="utf-8") as handle:
            url = handle.read().strip()
    except OSError:
        print(f"no webhook configured at {URL_FILE}; alert not sent", file=sys.stderr)
        return 0
    if not url.startswith(("https://", "http://")):
        print("webhook url is not http(s); alert not sent", file=sys.stderr)
        return 0

    state = unit_state(unit)
    payload = {
        "source": "open-margin-ops",
        "host": socket.gethostname(),
        "unit": unit,
        "reason": reason,
        "result": state.get("Result", ""),
        "exit_code": state.get("ExecMainStatus", ""),
        "last_exit_at": state.get("InactiveEnterTimestamp", ""),
    }
    try:
        status = post(url, payload)
    except Exception as error:  # noqa: BLE001 - the alert path must not raise
        print(f"alert failed: {error}", file=sys.stderr)
        return 1
    print(f"alert sent for {unit}: HTTP {status}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

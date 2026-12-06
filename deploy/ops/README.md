# Ops alerts for the scheduled jobs the app promises

Two user-facing promises are kept by timers nobody watches:

| promise | kept by | was it watched? |
|---|---|---|
| 「诊断日志最多保留 7 天」 | `om-feedback-cleanup.timer` (daily 03:20) | no |
| self-hosted health audit | `finance-healthcheck.timer` (hourly) | no |

If either stops succeeding, nothing tells anyone: `finance-healthcheck.service`
has an empty `OnFailure=`, and a hung `Type=oneshot` job never fails at all.

## Files

| file | role |
|---|---|
| `alert_failure.py` | posts one alert to the Orca webhook: unit, result, exit code, age of the last success. Reads the URL from `/etc/open-margin-ops/webhook.url`; without it, exits 0 quietly |
| `check_job_health.py` | daily: alerts when the cleanup's last run failed or its last success is older than 48 hours, and when the healthcheck's last run failed |
| `systemd/finance-ops-alert@.service` | `OnFailure=` target, one instance per watched unit |
| `systemd/open-margin-ops-check.{service,timer}` | daily 09:20, `Persistent=true` |
| `systemd/finance-healthcheck.service` | the deployed unit with `OnFailure=` and `TimeoutStartSec=600` |
| `systemd/om-feedback-cleanup.service` | the deployed unit with `OnFailure=` |

## Why a 48-hour window instead of "alert on the first failure"

`om-feedback-cleanup.timer` has `RandomizedDelaySec=600` and `Persistent=true`.
Counting failures would misfire on a catch-up run after downtime; a time window
does not. A single failed run is also often transient.

## Setup on the VPS

```bash
install -d /opt/open-margin-ops /etc/open-margin-ops
install -m 755 deploy/ops/*.py /opt/open-margin-ops/
install -m 644 deploy/ops/systemd/*.service deploy/ops/systemd/*.timer /etc/systemd/system/
# one-time: the Orca automation webhook URL (Copy URL on the automation's card)
printf '%s\n' '<webhook url>' > /etc/open-margin-ops/webhook.url
chmod 600 /etc/open-margin-ops/webhook.url
systemctl daemon-reload
systemctl enable --now open-margin-ops-check.timer
```

The files under `deploy/ops/systemd/` are copies of units that live in
`/etc/systemd/system` on the VPS, kept here so the change is reviewable and
does not exist only on one machine. `finance-healthcheck.service` uses
`@APP_DIR@` where the deployed unit has the server's install path: that path is
deliberately not published, so this copy is byte-identical apart from that one
substitution.

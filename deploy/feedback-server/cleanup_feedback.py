#!/usr/bin/env python3
"""Delete Open Margin feedback reports older than the retention window.

Scope is deliberately narrow:
  * only reports directly inside DATA_DIR - one directory per report
    (1.49.2+) or the legacy flat ``<prefix>.txt`` + ``<prefix>.meta.json``
  * a report is deleted whole, never half of one
  * no symlinks, never leaves DATA_DIR
  * processing-status.json entries for deleted reports are dropped too

Default is a dry run; systemd passes --apply.
Logs report names and sizes only, never contents.
"""
from __future__ import annotations

import argparse
import os
import sys
import time
from datetime import datetime

import feedback_store

EXPECTED_DIR = feedback_store.EXPECTED_DIR
DATA_DIR = os.environ.get("FEEDBACK_DATA_DIR", EXPECTED_DIR)
RETENTION_DAYS = int(os.environ.get("FEEDBACK_RETENTION_DAYS", "7"))


def log(msg: str) -> None:
    print(msg, flush=True)


def fmt_time(ts: float) -> str:
    return datetime.fromtimestamp(ts).strftime("%Y-%m-%d %H:%M")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true", help="actually delete (default: dry run)")
    parser.add_argument("--dry-run", action="store_true", help="report only; same as the default")
    parser.add_argument("--retention-days", type=int, default=RETENTION_DAYS)
    parser.add_argument("--data-dir", default=DATA_DIR)
    parser.add_argument(
        "--allow-foreign-dir",
        action="store_true",
        help="test hook: skip the EXPECTED_DIR guard",
    )
    args = parser.parse_args()
    if args.apply and args.dry_run:
        parser.error("--apply and --dry-run are mutually exclusive")

    data_dir = os.path.realpath(args.data_dir)
    if not args.allow_foreign_dir and data_dir != EXPECTED_DIR:
        log("refusing: resolved DATA_DIR is %s, expected %s" % (data_dir, EXPECTED_DIR))
        return 2
    if not os.path.isdir(data_dir):
        log("refusing: %s is not a directory" % data_dir)
        return 2

    cutoff = time.time() - args.retention_days * 86400
    log("mode=%s dir=%s retention=%dd cutoff=%s"
        % ("apply" if args.apply else "dry-run", data_dir, args.retention_days, fmt_time(cutoff)))

    reports = feedback_store.list_reports(data_dir)
    expired = [report for report in reports if report.created_ts < cutoff]
    freed = 0
    report_ids = set()
    for report in expired:
        report_ids.add(report.prefix.rsplit("_", 1)[-1])
        log("delete %-72s layout=%-6s created=%s bytes=%d"
            % (report.prefix, report.kind, fmt_time(report.created_ts), report.bytes))
        if args.apply:
            freed += feedback_store.delete_report(report)
        else:
            freed += report.bytes

    dropped = feedback_store.prune_status(report_ids, data_dir, apply=args.apply, log=log)

    remaining = len(reports) - len(expired)
    log("summary: matched_reports=%d bytes=%d status_entries=%d remaining_reports=%d"
        % (len(expired), freed, dropped, remaining))
    return 0


if __name__ == "__main__":
    sys.exit(main())

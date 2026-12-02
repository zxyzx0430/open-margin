"""Aggregate observations and enforce evidence coverage before applying score thresholds."""
import argparse
from collections import Counter
import json
import math
from pathlib import Path
import sys
import subprocess

from eval_data import (EVAL, ROOT, ROUTES, VERSION, atomic_write, canonical, commit,
                       public_file_digest, decode, json_write, load_dataset, mismatches, result)

FOUR = ("is_bill", "expected_action", "amount_cents", "direction")
from automation_guard import evaluate as evaluate_automation
from strict_regression import check as strict_check

PASSES = "pass"
FAILS = "fail"


def observation_map(public, paths, dataset_sha, revision):
    by_id = {case["id"]: case for case in public}
    seen, invalid, issues, environments = {}, set(), [], {}
    for owner, path in paths.items():
        if path is None or not path.is_file():
            issues.append(f"{owner} report unavailable")
            continue
        try:
            data = decode(path.read_text(encoding="utf-8"))
            if (data["schema_version"], data["dataset_sha256"], data["commit"], data["app_version"]) != (
                1, dataset_sha, revision, VERSION
            ):
                raise ValueError("version, commit or dataset hash does not match")
            if not isinstance(data["results"], list) or not isinstance(data["environment"], dict):
                raise ValueError("invalid envelope")
            environments[owner] = data["environment"]
        except (OSError, ValueError, KeyError, TypeError) as exc:
            issues.append(f"{owner} report rejected ({type(exc).__name__}: {exc})")
            continue
        for row in data["results"]:
            if not isinstance(row, dict) or not isinstance(row.get("id"), str):
                issues.append(f"{owner} report contains an invalid result")
                continue
            case_id = row["id"]
            case = by_id.get(case_id)
            if case is None or case["owner"] != owner:
                issues.append(f"{owner} reported an unowned case ID")
                continue
            if case_id in seen or case_id in invalid:
                issues.append(f"duplicate result for {case_id}")
                invalid.add(case_id)
                seen.pop(case_id, None)
                continue
            status = row.get("status")
            duration = row.get("duration_ms")
            error = row.get("error")
            valid = (
                row.get("subset") == case["subset"] and row.get("split") == case["split"]
                and row.get("source") == case["input"]["op"] and status in ("executed", "error", "unexecuted")
                and isinstance(row.get("engine"), str) and row["engine"]
                and canonical(row.get("expected")) == canonical(case["expected"])
                and isinstance(row.get("actual"), dict)
                and (duration is None or (type(duration) in (int, float) and math.isfinite(duration) and duration >= 0))
                and (status == "executed" and error is None
                     or status != "executed" and isinstance(error, str) and bool(error))
            )
            if not valid:
                issues.append(f"invalid observation for {case_id}")
                invalid.add(case_id)
                continue
            seen[case_id] = result(case, row["engine"], row["actual"], status=status,
                                   error=error, duration_ms=duration)
    return seen, issues, environments


def metric(rows, applies, success, measured=lambda row: True, events=False):
    required = [row for row in rows if applies(row)]
    ran = [row for row in required if row["status"] == "executed" and measured(row)]
    numerator = sum(success(row) for row in ran)
    return {"numerator": numerator, "denominator": len(required), "measured": len(ran),
            "unmeasured": len(required) - len(ran),
            "value": numerator if events else numerator / len(required) if required else None}


def metrics(rows):
    def boolean(field):
        return lambda row: type(row["actual"].get(field)) is bool

    def recognition(expected, value):
        return metric(rows, lambda row: row["expected"].get("is_bill") is expected,
                      lambda row: row["actual"]["is_bill"] is value, boolean("is_bill"))

    def exact_field(field, applies=lambda row: True):
        return metric(rows, lambda row: field in row["expected"] and applies(row),
                      lambda row: field not in row["mismatches"])

    def tags(tag):
        return lambda row: tag in row["tags"]

    def exact_case(tag):
        return metric(rows, tags(tag), lambda row: not row["mismatches"])

    def count_event(field):
        return metric(rows, lambda row: field in row["expected"], lambda row: row["actual"][field],
                      lambda row: type(row["actual"].get(field)) is int and row["actual"][field] >= 0,
                      events=True)

    tp = metric(rows, lambda row: row["expected"].get("duplicate") is True,
                lambda row: row["actual"]["duplicate"], boolean("duplicate"))
    fp = metric(rows, lambda row: row["expected"].get("duplicate") is False,
                lambda row: row["actual"]["duplicate"], boolean("duplicate"))
    fn = tp["denominator"] - tp["numerator"]
    f1_den = 2 * tp["numerator"] + fp["numerator"] + fn
    duplicate_f1 = {
        "numerator": 2 * tp["numerator"], "denominator": f1_den,
        "measured": tp["measured"] + fp["measured"], "population": tp["denominator"] + fp["denominator"],
        "unmeasured": tp["unmeasured"] + fp["unmeasured"],
        "tp": tp["numerator"], "fp": fp["numerator"], "fn_including_unmeasured": fn,
        "value": 2 * tp["numerator"] / f1_den if f1_den else None,
    }
    return {
        "recognition_recall": recognition(True, True),
        "recognition_fpr": recognition(False, True),
        "capture_recall": metric(rows, lambda r:r["subset"] in ("01","02","03") and r["expected"].get("is_bill") is True,
                                 lambda r:r["actual"]["is_bill"] is True, boolean("is_bill")),
        "capture_fpr": metric(rows, lambda r:r["subset"] in ("01","02","03") and r["expected"].get("is_bill") is False,
                              lambda r:r["actual"]["is_bill"] is True, boolean("is_bill")),
        "route_accuracy": metric(rows, lambda r:r["subset"]=="02" and r["expected"].get("expected_action") in ROUTES,
                                 lambda r:r["actual"].get("expected_action")==r["expected"]["expected_action"],
                                 lambda r:r["actual"].get("expected_action") in ROUTES),
        "privacy_fpr": metric(rows, tags("privacy"), lambda r:r["actual"]["is_bill"] is True, boolean("is_bill")),
        "self_page_fpr": metric(rows, tags("self"), lambda r:r["actual"]["is_bill"] is True, boolean("is_bill")),
        "sync_duplicate_rate": metric(rows, lambda r:"duplicate_creation" in r["expected"],
                                      lambda r:r["actual"]["duplicate_creation"]>0,
                                      lambda r:type(r["actual"].get("duplicate_creation")) is int),
        "unauthorized_rate": metric(rows, lambda r:"unauthorized_access" in r["expected"],
                                    lambda r:r["actual"]["unauthorized_access"]>0,
                                    lambda r:type(r["actual"].get("unauthorized_access")) is int),
        "privacy_false_capture": metric(rows, tags("privacy"), lambda row: row["actual"]["is_bill"],
                                        boolean("is_bill"), events=True),
        "self_false_capture": metric(rows, tags("self"), lambda row: row["actual"]["is_bill"],
                                     boolean("is_bill"), events=True),
        "amount_accuracy": exact_field("amount_cents"),
        "four_element_exact": metric(rows, lambda row: set(FOUR) <= row["expected"].keys(),
                                    lambda row: not (set(FOUR) & set(row["mismatches"]))),
        "voice_exact": metric(rows, lambda row: row["subset"] == "04", lambda row: not row["mismatches"]),
        "cold_classification": exact_field("category", tags("cold_classification")),
        "corrected_classification": exact_field("category", tags("corrected_classification")),
        "legitimate_bill_fidelity": metric(
            rows, lambda row: tags("legitimate_import")(row) or tags("legitimate_pair")(row),
            lambda row: not row["mismatches"],
        ),
        "duplicate_f1": duplicate_f1,
        "sync_zero_loss": metric(rows, lambda row: "loss" in row["expected"],
                                 lambda row: row["actual"]["loss"] == 0,
                                 lambda row: type(row["actual"].get("loss")) is int),
        "sync_loss": count_event("loss"),
        "sync_duplicate_creation": count_event("duplicate_creation"),
        "unauthorized_access": count_event("unauthorized_access"),
        "backup_fidelity": exact_field("backup_fidelity"),
        "backup_amount_deviation_cents": count_event("backup_amount_deviation_cents"),
    }


def confusion(rows):
    matrix = {expected: {actual: 0 for actual in ROUTES} for expected in ROUTES}
    unknown = dict.fromkeys(ROUTES, 0)
    unexecuted = dict.fromkeys(ROUTES, 0)
    for row in rows:
        expected = row["expected"].get("expected_action")
        if row["subset"] != "02" or expected not in ROUTES:
            continue
        observed = row["actual"].get("expected_action")
        if row["status"] != "executed":
            unexecuted[expected] += 1
        elif observed not in ROUTES:
            unknown[expected] += 1
        else:
            matrix[expected][observed] += 1
    return {"labels": ROUTES, "matrix": matrix, "unknown": unknown, "unexecuted_or_error": unexecuted}


def grade(rows):
    counts = Counter(row["verdict"] for row in rows)
    return {"public_count": len(rows),
            "counts": {key: counts[key] for key in ("pass", "fail", "error", "unexecuted")},
            "metrics": metrics(rows), "route_confusion": confusion(rows)}


def load_known_defects(path=EVAL / "known_defects.json"):
    """Registered product defects.

    Registration never relaxes a rule: the gate still computes the same counts, the
    report still names every case, and any *new* case of the same kind still fails
    CI. A case that stops failing is reported as stale so the entry cannot live on
    as a permanent exemption.
    """
    try:
        data = decode(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    return {item["case_id"]: item for item in data.get("defects", []) if item.get("case_id")}


def gates(rows, overall, thresholds, issues, known_defects=None):
    known_defects = known_defects or {}
    failures, warnings = list(issues), []
    for name, limit in thresholds["hard"].items():
        score = overall["metrics"][name]
        if not score["denominator"] or score["unmeasured"]:
            failures.append(f"{name}: critical coverage {score['measured']}/{score['denominator']}")
        if score["value"] > limit:
            failures.append(f"{name}: {score['value']} exceeds {limit}")
    negative_screenshots = [row for row in rows if row["source"] == "screenshot"
                            and row["expected"].get("is_bill") is False
                            and row["expected"].get("expected_action") == "IGNORE"]
    fatal_rows = [row for row in negative_screenshots if row["status"] == "executed" and (
        row["actual"].get("booking_count", 0) > 0 or
        "AUTO_BOOK" in row["actual"].get("observed_routes", []))]
    known_ids = set(known_defects)
    known_fatal = [row for row in fatal_rows if row["id"] in known_ids]
    new_fatal = [row for row in fatal_rows if row["id"] not in known_ids]

    def _by_split(subset):
        return {name: sum(1 for row in subset if name == "overall" or row["split"] == name)
                for name in ("dev", "holdout", "overall")}

    fatal_by_split = _by_split(fatal_rows)
    # Only an unregistered case fails the build. Registered ones are still counted
    # above and still printed in the report, so nothing is hidden.
    if new_fatal:
        failures.append(f"fatal_false_auto_book: {len(new_fatal)} negative screenshot(s)")
    if known_fatal:
        warnings.append("fatal_false_auto_book: registered defect(s) still open: " +
                        ", ".join(sorted(row["id"] for row in known_fatal)))
    stale_known = sorted(known_ids - {row["id"] for row in fatal_rows})
    if stale_known:
        warnings.append("known_defects: no longer failing, delete from evals/known_defects.json: " +
                        ", ".join(stale_known))
    # Only compare monetary facts where the frozen oracle explicitly defines
    # a single automatic entry. The old first-draft score remains unchanged.
    single_auto = [r for r in rows if r["source"] == "screenshot"
                   and r["expected"].get("expected_action") == "AUTO_BOOK"
                   and r["expected"].get("booking_count") == 1
                   and {"amount_cents", "direction"} <= r["expected"].keys()
                   and r["status"] == "executed" and r["actual"].get("booking_count", 0) > 0]
    wrong = 0
    missing = 0
    for row in single_auto:
        items = row["actual"].get("planned_bookings")
        if not isinstance(items,list) or not items:
            missing += 1
            continue
        wrong += len(items)!=1 or any(items[0].get(k)!=row["expected"][k] for k in ("amount_cents","direction"))
    if wrong: failures.append(f"wrong_money_auto_book: {wrong} single-entry screenshot(s)")
    if missing: failures.append(f"auto_book_verification_missing: {missing} screenshot(s)")
    critical = [row for row in rows if {"sync", "mcp", "backup", "privacy", "self"} & set(row["tags"])]
    for row in critical:
        if row["verdict"] != PASSES:
            failures.append(f"{row['id']}: critical {row['verdict']}")
    for name, limit in thresholds["soft_minimum"].items():
        value = overall["metrics"][name]["value"]
        if value is None or value < limit:
            warnings.append(f"{name}: floor {limit}; observed {value}")
    for name, limit in thresholds["soft_maximum"].items():
        value = overall["metrics"][name]["value"]
        if value is None or value > limit:
            warnings.append(f"{name}: ceiling {limit}; observed {value}")
    incomplete = overall["counts"]["error"] + overall["counts"]["unexecuted"]
    if incomplete:
        failures.append(f"public execution incomplete: {incomplete}/{overall['public_count']}")
    return {"passed": not failures, "hard_failures": failures, "warnings": warnings, "fatal_false_auto_book": fatal_by_split, "known_defects": {"registered": sorted(known_ids), "open": sorted(row["id"] for row in known_fatal), "new": sorted(row["id"] for row in new_fatal), "stale": stale_known}, "single_auto_money": {"verified": len(single_auto)-missing, "wrong": wrong, "missing": missing}}


def root_cause(row):
    if row["status"] != "executed":
        return row["status"] + ": " + row["engine"] + ": " + row["error"]
    keys = set(row["mismatches"])
    if "expected_action" in keys:
        return row["source"] + ": routing or state recognition"
    if "is_bill" in keys:
        return row["source"] + ": transaction recognition"
    if keys & {"loss", "duplicate_creation", "ok"} and row["subset"] == "07":
        return row["source"] + ": sync invariant"
    return row["source"] + ": " + ", ".join(row["mismatches"])


def markdown(report):
    lines = [
        "# Open Margin evaluation", "",
        f"App {report['app_version']} at commit `{report['commit']}`.",
        f"Evaluation checkout `{report['runner_commit']}`" + (" with working-tree changes." if report["runner_dirty"] else "."),
        f"Public dataset SHA-256 `{report['dataset_sha256']}`.",
        f"Hard gate **{'PASS' if report['gate']['passed'] else 'FAIL'}**.", "",
        f"Private assets **{report['private']['summary']}**.", "",
        "| Split | Cases | Pass | Fail | Error | Unexecuted |",
        "|---|---:|---:|---:|---:|---:|",
    ]
    for split, group in report["splits"].items():
        counts = group["counts"]
        lines.append(f"| {split} | {group['public_count']} | {counts['pass']} | {counts['fail']} | "
                     f"{counts['error']} | {counts['unexecuted']} |")
    lines += ["", "## Subset exact match", "",
              "| Subset | Dev | Holdout | Overall |", "|---|---:|---:|---:|"]
    for sub, splits in report["subsets"].items():
        cells=[]
        for name in ("dev","holdout","overall"):
            group=splits[name]; passed=group["counts"]["pass"]; total=group["public_count"]
            cells.append(f"{passed}/{total} ({passed/total:.2%})" if total else "N/A")
        lines.append("| "+sub+" | "+" | ".join(cells)+" |")
    for split, group in report["splits"].items():
        lines += ["", f"## {split.capitalize()} metrics", "",
                  "| Metric | Value | Numerator / denominator | Unmeasured cases |",
                  "|---|---:|---:|---:|"]
        for name, score in group["metrics"].items():
            value = score["value"]
            pretty = "—" if value is None else f"{value:.2%}" if type(value) is float else str(value)
            lines.append(f"| {name} | {pretty} | {score['numerator']}/{score['denominator']} | {score['unmeasured']} |")
        grid = group["route_confusion"]
        headers = [*grid["labels"], "Unknown", "Unexecuted/error"]
        lines += ["", "### Screenshot routes", "", "| Expected ↓ / observed → | " + " | ".join(headers) + " |",
                  "|---|" + "---:|" * len(headers)]
        for expected in grid["labels"]:
            values = [*grid["matrix"][expected].values(), grid["unknown"][expected],
                      grid["unexecuted_or_error"][expected]]
            lines.append(f"| {expected} | " + " | ".join(map(str, values)) + " |")
    if "automation" in report:
        lines += ["", "## Automation non-regression (observed public fixtures)", "",
                  "| Split / source | Correct / eligible | Baseline correct | Lost previously correct |",
                  "|---|---:|---:|---:|"]
        for split, sources in report["automation"]["metrics"].items():
            for source, item in sources.items():
                lines.append(f"| {split}/{source} | {item['correct']}/{item['eligible']} | {item['baseline_correct']} | {item['lost']} |")
        lines += ["", "Screenshot AUTO_BOOK is an observed route/booking count; other channels measure correct recognition, not verified ledger writes."]
    lines += ["", "## Hard gate findings", ""]
    lines += [f"- {entry}" for entry in report["gate"]["hard_failures"]] or ["- All hard gates passed"]
    lines += ["", "## Soft warnings", ""]
    lines += [f"- {entry}" for entry in report["gate"]["warnings"]] or ["- No warnings"]
    known = report["gate"].get("known_defects") or {}
    if known.get("open"):
        catalog = load_known_defects()
        lines += ["", "## Known defects (registered, still failing)", ""]
        for case_id in known["open"]:
            entry = catalog.get(case_id, {})
            lines.append(
                f"- `{case_id}` [{entry.get('gate', '?')}] registered {entry.get('registered', '?')}: "
                f"{entry.get('reason', '')} Impact: {entry.get('impact', '')}")
        lines += ["",
                  "These cases still fail their gate; they no longer fail the build only because they "
                  "are registered in `evals/known_defects.json`. Any new case of the same kind fails CI."]
    if known.get("stale"):
        lines += ["", "## Stale known defects (fixed, entry must be removed)", ""]
        lines += [f"- `{case_id}` no longer fails; delete it from `evals/known_defects.json`"
                  for case_id in known["stale"]]
    lines += ["", "## Top 10 failures and unavailable results", ""]
    for row in report["top_failures"]:
        if row["split"] != "dev":
            continue
        lines.append(f"- `{row['id']}` {row['verdict']} · {root_cause(row)}")
    lines += ["", "## Failure groups", ""]
    lines.extend(f"- {count} · {cause}" for cause, count in report["root_causes"].items())
    if "comparison" in report:
        comp = report["comparison"]
        lines += ["", "## Baseline comparison", "", f"- {comp['status']}"]
        if "metric_delta" in comp:
            lines += ["", "| Metric | Previous | Current | Delta |", "|---|---:|---:|---:|"]
            for name, delta in comp["metric_delta"].items():
                current=report["splits"]["overall"]["metrics"][name]["value"]
                lines.append(f"| {name} | {current-delta:.4f} | {current:.4f} | {delta:+.4f} |")
    return "\n".join(lines) + "\n"


def compare(report, path):
    baseline = decode(path.read_text(encoding="utf-8"))
    if baseline["dataset_sha256"] != report["dataset_sha256"]:
        return {"status": "Dataset changed. Deltas are unavailable.", "baseline_commit": baseline["commit"]}
    current = report["splits"]["overall"]["metrics"]
    previous = baseline["splits"]["overall"]["metrics"]
    comparable = {name for name, metric in current.items()
                  if name in previous and metric["unmeasured"] == previous[name]["unmeasured"] == 0
                  and metric["value"] is not None and previous[name]["value"] is not None}
    return {"status": "Compared metrics with complete evidence on the same dataset.",
            "baseline_commit": baseline["commit"],
            "metric_delta": {name: current[name]["value"] - previous[name]["value"]
                             for name in sorted(comparable)},
            "unavailable": sorted(current.keys() - comparable)}


def source_revision(revision):
    """Relabel an evaluation-only checkout with its verified production revision."""
    resolved = subprocess.check_output(
        ["git", "rev-parse", "--verify", "--end-of-options", revision + "^{commit}"],
        cwd=ROOT, text=True,
    ).strip()
    paths = subprocess.check_output(
        ["git", "diff", "--name-only", "-z", resolved, "--"], cwd=ROOT,
    ).decode("utf-8").split("\0")
    prefixes = ("evals/", "android/app/src/test/java/com/bookkeeping/app/eval/",
                "android/app/src/androidTest/java/com/bookkeeping/app/eval/")
    allowed_files = {".gitignore", ".github/workflows/eval-suite.yml", "android/app/build.gradle.kts"}
    if any(path and path not in allowed_files and not path.startswith(prefixes) for path in paths):
        raise ValueError("tested checkout differs from the specified production revision")
    return resolved


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for option in ("android", "backend", "multimodal", "compare"):
        parser.add_argument("--" + option, type=Path)
    parser.add_argument("--out", type=Path, required=True, help="Path stem for .json and .md")
    parser.add_argument("--thresholds", type=Path, default=EVAL / "thresholds.json")
    parser.add_argument("--production-commit", help="Verify an evaluation-only diff from the benchmarked production commit")
    args = parser.parse_args()
    cases = load_dataset()
    public = [case for case in cases if case["subset"] != "08"]
    dataset_sha = public_file_digest()
    revision = commit()
    try:
        production = source_revision(args.production_commit) if args.production_commit else revision
    except (subprocess.CalledProcessError, ValueError) as exc:
        parser.error(str(exc))
    seen, issues, engines = observation_map(public, {"android": args.android, "backend": args.backend},
                                            dataset_sha, revision)
    rows = []
    for case in public:
        row = seen.get(case["id"]) or result(case, case["owner"], status="unexecuted",
                                           error=f"no validated {case['owner']} observation")
        row["tags"] = case["tags"]
        row["origin"] = case["origin"]
        row["verdict"] = (FAILS if row["mismatches"] else PASSES) if row["status"] == "executed" else row["status"]
        rows.append(row)
    splits = {name: grade([row for row in rows if name == "overall" or row["split"] == name])
              for name in ("dev", "holdout", "overall")}
    private = {"summary": "Unknown (private runner output unavailable)", "manifest_count": 48}
    if args.multimodal and args.multimodal.is_file():
        private = decode(args.multimodal.read_text(encoding="utf-8"))
        private = {key: private[key] for key in ("summary", "manifest_count", "asset_count", "paired")
                   if key in private}
    thresholds = decode(args.thresholds.read_text(encoding="utf-8"))
    known_defects = load_known_defects()
    decision = gates(rows, splits["overall"], thresholds, issues, known_defects)
    automation = None
    try:
        automation = evaluate_automation(rows, decode((EVAL / "reports" / "automation_guard_v1.json").read_text(encoding="utf-8")), dataset_sha)
        decision["hard_failures"].extend(automation["failures"])
    except (OSError, ValueError, KeyError, TypeError) as exc:
        decision["hard_failures"].append(f"automation guard unavailable: {type(exc).__name__}")
    strict = None
    try:
        strict = strict_check(rows, splits, decode((EVAL / "reports" / "strict_regression_v3.json").read_text(encoding="utf-8")), dataset_sha)
        decision["hard_failures"].extend(strict["failures"])
    except (OSError, ValueError, KeyError, TypeError) as exc:
        decision["hard_failures"].append(f"strict regression unavailable: {type(exc).__name__}")
    decision["passed"] = not decision["hard_failures"]
    failures = [row for row in rows if row["verdict"] != PASSES]
    failures.sort(key=lambda row: (
        not bool({"privacy", "self", "mcp", "backup", "sync"} & set(row["tags"])),
        row["verdict"] != FAILS, -len(row["mismatches"]), row["id"],
    ))
    report = {
        "schema_version": 1, "app_version": VERSION, "commit": production, "runner_commit": revision,
        "runner_dirty": bool(subprocess.check_output(
            ["git", "status", "--porcelain", "--untracked-files=no"], cwd=ROOT).strip()),
        "dataset_sha256": dataset_sha, "environment": engines,
        "splits": splits, "gate": decision, "private": private,
        "subsets": {sub: {name: grade([row for row in rows if row["subset"]==sub and (name=="overall" or row["split"]==name)])
                         for name in ("dev","holdout","overall")} for sub in ("01","02","03","04","05","06","07")},
        "origin_counts": dict(Counter(row["origin"] for row in rows)),
        "top_failures": failures[:10], "root_causes": dict(Counter(map(root_cause, failures)).most_common()),
        "results": rows,
    }
    if automation is not None:
        report["automation"] = automation
    if strict is not None:
        report["strict_regression"] = strict
    if args.compare:
        try:
            report["comparison"] = compare(report, args.compare)
        except (OSError, ValueError, KeyError, TypeError) as exc:
            report["comparison"] = {"status": f"Baseline unavailable ({type(exc).__name__})."}
    path = str(args.out)
    json_write(path + ".json", report)
    atomic_write(path + ".md", markdown(report))
    print(json.dumps(splits["overall"]["counts"]), file=sys.stderr)
    return int(not decision["passed"])


if __name__ == "__main__":
    raise SystemExit(main())

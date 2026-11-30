from collections import Counter
from hashlib import sha256
import json
from pathlib import Path

# This guard measures observed capability, not real-world ledger write rates.
SOURCES = {"screenshot", "a11y", "notification", "sms", "taobao", "voice"}
SPLITS = ("dev", "holdout", "overall")
CORE = {"is_bill", "amount_cents", "direction", "merchant", "occurred_date"}

def eligible(row):
    e = row["expected"]
    if row["source"] not in SOURCES or e.get("is_bill") is not True:
        return False
    return row["source"] != "screenshot" or e.get("expected_action") == "AUTO_BOOK"

def correct(row):
    if not eligible(row) or row["status"] != "executed":
        return False
    a, e = row["actual"], row["expected"]
    if any(a.get(k) != e[k] for k in CORE & e.keys()):
        return False
    if row["source"] == "screenshot":
        return a.get("expected_action") == "AUTO_BOOK" and type(a.get("booking_count")) is int and a["booking_count"] > 0
    return True

def token(row):
    return sha256(("automation-v1:" + row["id"]).encode()).hexdigest()

def snapshot(rows, dataset_sha, revision):
    return {"schema_version": 1, "dataset_sha256": dataset_sha, "commit": revision,
            "splits": {s: {source: {token(r): (r["actual"]["booking_count"] if source == "screenshot" else 1)
                                  for r in rows if (s == "overall" or r["split"] == s)
                                  and r["source"] == source and correct(r)}
                          for source in sorted(SOURCES)} for s in SPLITS}}

def evaluate(rows, baseline, dataset_sha):
    if baseline.get("schema_version") != 1 or baseline.get("dataset_sha256") != dataset_sha:
        raise ValueError("automation guard baseline schema or dataset mismatch")
    metrics, failures = {}, []
    for s in SPLITS:
        group = [r for r in rows if s == "overall" or r["split"] == s]
        metrics[s] = {}
        for source in sorted(SOURCES):
            candidates = [r for r in group if r["source"] == source and eligible(r)]
            passed = [r for r in candidates if correct(r)]
            prev = baseline["splits"][s][source]
            now = {token(r): (r["actual"]["booking_count"] if source == "screenshot" else 1) for r in passed}
            lost = sum(now.get(k, 0) < n for k, n in prev.items())
            # Count transitions, not just net wins: new successes cannot hide regressions.
            if lost:
                failures.append(f"automation regression: {s}/{source}: {lost} previously correct case(s)")
            m = {"eligible": len(candidates), "correct": len(passed),
                 "recall": len(passed)/len(candidates) if candidates else None,
                 "baseline_correct": len(prev), "lost": lost}
            if source == "screenshot":
                auto = [r for r in group if r["source"] == source and r["status"] == "executed"
                        and (r["actual"].get("expected_action") == "AUTO_BOOK" or
                             r["actual"].get("booking_count", 0) > 0)]
                # Preserve the frozen labels, but distinguish approved policy
                # (passive historical lists are not eligible to book).
                product = [r for r in candidates if "list_payment" not in r.get("tags", [])]
                product_correct = sum(correct(r) for r in product)
                m.update(product_eligible=len(product), product_correct=product_correct,
                         product_recall=product_correct/len(product) if product else None,
                         correct_bookings=sum(now.values()), baseline_correct_bookings=sum(prev.values()),
                         auto_cases=len(auto), correct_auto_case_rate=len(passed)/len(auto) if auto else None,
                         unnecessary_confirmation=sum(r["status"] == "executed" and
                            r["actual"].get("expected_action") == "ASK_USER" for r in candidates),
                         unnecessary_confirmation_rate=(sum(r["status"] == "executed" and
                            r["actual"].get("expected_action") == "ASK_USER" for r in candidates)
                            / len(candidates) if candidates else None))
            metrics[s][source] = m
    return {"baseline_commit": baseline["commit"], "metrics": metrics, "failures": failures}

if __name__ == "__main__":
    import argparse
    p = argparse.ArgumentParser()
    p.add_argument("report", type=Path)
    p.add_argument("out", type=Path)
    args = p.parse_args()
    report = json.loads(args.report.read_text(encoding="utf-8"))
    if report["splits"]["overall"]["public_count"] != 564 or any(
        report["splits"]["overall"]["counts"][k] for k in ("error", "unexecuted")
    ):
        raise SystemExit("incomplete baseline")
    frozen = snapshot(report["results"], report["dataset_sha256"], report["commit"])
    args.out.write_text(json.dumps(frozen, indent=2, sort_keys=True)+"\n", encoding="utf-8")
    print(json.dumps(evaluate(report["results"], frozen, report["dataset_sha256"]), ensure_ascii=False))

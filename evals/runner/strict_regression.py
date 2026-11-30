"""Frozen previous candidate; never disclose Holdout identities."""
import hashlib
from automation_guard import snapshot, evaluate

def token(row):
    return hashlib.sha256(("strict-regression-v1:"+row["id"]).encode()).hexdigest()

def freeze(report):
    return {"dataset_sha256":report["dataset_sha256"],"commit":report["commit"],
            "pass_tokens":{s:sorted(token(r) for r in report["results"] if r["split"]==s and r["verdict"]=="pass") for s in ("dev","holdout")},
            "metrics":{s:{k:v["value"] for k,v in report["splits"][s]["metrics"].items()} for s in ("dev","holdout","overall")},
            "automation":snapshot(report["results"],report["dataset_sha256"],report["commit"])}

def check(rows,splits,baseline,sha):
    if baseline["dataset_sha256"]!=sha:raise ValueError("strict regression dataset changed")
    failures=[]
    lost={}
    for s,old in baseline["pass_tokens"].items():
        now={token(r) for r in rows if r["split"]==s and r["verdict"]=="pass"}
        lost[s]=len(set(old)-now)
        if lost[s]:failures.append(f"strict regression: {s} lost {lost[s]} previously passing cases")
    for s,metrics in baseline["metrics"].items():
        for k,old in metrics.items():
            v=splits[s]["metrics"][k]["value"]
            lower=("fpr" in k or k in {"sync_duplicate_rate","unauthorized_rate","privacy_false_capture","self_false_capture","sync_loss","sync_duplicate_creation","unauthorized_access","backup_amount_deviation_cents"})
            if old is not None and (v is None or (v>old+1e-12 if lower else v<old-1e-12)):
                failures.append(f"metric regression: {s}/{k}")
    guard=evaluate(rows,baseline["automation"],sha)
    failures.extend(guard["failures"])
    return {"baseline_commit":baseline["commit"],"lost":lost,"failures":failures}

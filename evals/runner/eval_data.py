"""Shared dataset and observation contracts."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

EVAL = Path(__file__).resolve().parents[1]
ROOT = EVAL.parent
NAMES = (
    "01_active_capture_a11y", "02_screenshot_import_routing", "03_notification_sms",
    "04_voice_nlu", "05_category_learning", "06_import_dedup_reconcile",
    "07_sync_security_backup", "08_multimodal_manifest",
)
TOTALS = (93, 116, 68, 98, 84, 56, 49, 48)
DEV = (65, 81, 48, 69, 59, 39, 34)
ROUTES = ("AUTO_BOOK", "ASK_USER", "WAIT_FOR_EVIDENCE", "LINK_EXISTING", "IGNORE")
def app_version():
    build = (ROOT / "android/app/build.gradle.kts").read_text(encoding="utf-8")
    match = re.search(r'versionName\s*=\s*"([^"]+)"', build)
    if not match:
        raise ValueError("Cannot resolve versionName from Android Gradle configuration")
    return match.group(1)

VERSION = app_version()


def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)


def atomic_write(path, content):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    staged = None
    try:
        with tempfile.NamedTemporaryFile("w", encoding="utf-8", newline="\n",
                                         dir=path.parent, delete=False) as stream:
            staged = Path(stream.name)
            stream.write(content)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(staged, path)
    finally:
        if staged:
            staged.unlink(missing_ok=True)


def json_write(path, value):
    atomic_write(path, json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + "\n")


def unique_object(items):
    result = {}
    for key, value in items:
        if key in result:
            raise ValueError(f"duplicate JSON key {key}")
        result[key] = value
    return result


def decode(line):
    value = json.loads(line, object_pairs_hook=unique_object)
    canonical(value)
    return value


def read_jsonl(path):
    with Path(path).open(encoding="utf-8") as stream:
        for line_number, line in enumerate(stream, 1):
            try:
                row = decode(line)
                if not isinstance(row, dict):
                    raise ValueError("expected JSON object")
                yield row
            except ValueError as exc:
                raise ValueError(f"{Path(path).name}:{line_number}: {exc}") from exc


def binary_marker(value):
    if isinstance(value, dict):
        return any(binary_marker(k) or binary_marker(v) for k, v in value.items())
    if isinstance(value, list):
        return any(map(binary_marker, value))
    if isinstance(value, str):
        return ("\x00" in value or "data:image/" in value.lower() or "data:audio/" in value.lower()
                or value.startswith(("iVBORw0KGgo", "UklGR", "/9j/4AAQ"))
                or re.search(r"\b[A-Za-z0-9+/]{512,}={0,2}\b", value) is not None)
    return False


def safe_asset_path(value):
    if not isinstance(value, str) or not re.fullmatch(
        r"[a-zA-Z0-9_-]+(?:/[a-zA-Z0-9_-]+)*\.(?:png|wav)", value
    ):
        raise ValueError("invalid private asset path")
    return Path(value)


def validate_case(row, subset):
    base = {"id", "subset", "split", "origin", "is_negative", "tags", "input", "expected", "owner"}
    extra = {"status", "asset_relpath", "annotations"} if subset == "08" else set()
    if set(row) != base | extra or row["subset"] != subset:
        raise ValueError("incorrect case fields or subset")
    if not isinstance(row["id"], str) or not re.fullmatch(rf"s{subset}_[0-9]{{3}}", row["id"]):
        raise ValueError("invalid case ID")
    if row["split"] not in ("dev", "holdout") or row["origin"] not in ("synthetic_baseline", "real_seed"):
        raise ValueError("invalid split or origin")
    tags = row["tags"]
    if type(row["is_negative"]) is not bool or not isinstance(tags, list) or not tags:
        raise ValueError("invalid negative indicator or tags")
    if any(not isinstance(t, str) or not t for t in tags) or len(set(tags)) != len(tags):
        raise ValueError("invalid or duplicate tag")
    if row["owner"] not in ("android", "backend", "multimodal") or (row["owner"] == "multimodal") != (subset == "08"):
        raise ValueError("invalid case owner")
    inputs, expected = row["input"], row["expected"]
    if not isinstance(inputs, dict) or not isinstance(expected, dict) or not expected:
        raise ValueError("input and expected must be nonempty objects")
    if not isinstance(inputs.get("op"), str) or not inputs["op"]:
        raise ValueError("input op is required")
    for field, kind in {"is_bill": bool, "amount_cents": int, "expected_action": str,
                        "direction": str, "category": str, "merchant": str,
                        "occurred_date": str, "account": str}.items():
        if field in expected and type(expected[field]) is not kind:
            raise ValueError(f"invalid {field}")
    if expected.get("amount_cents", 0) < 0 or expected.get("direction", "UNKNOWN") not in (
        "EXPENSE", "INCOME", "TRANSFER", "REFUND", "UNKNOWN"
    ):
        raise ValueError("invalid amount or direction")
    if binary_marker(inputs) or binary_marker(expected):
        raise ValueError("binary payload marker")
    if subset == "08":
        safe_asset_path(row["asset_relpath"])
        if row["status"] != "pending_asset" or not isinstance(row["annotations"], dict) or not row["annotations"]:
            raise ValueError("invalid private manifest metadata")


def load_dataset(directory=EVAL / "datasets"):
    cases, inputs, assets = [], set(), set()
    for index, (name, count) in enumerate(zip(NAMES, TOTALS)):
        subset = name[:2]
        rows = list(read_jsonl(Path(directory) / f"{name}.jsonl"))
        expected_ids = {f"s{subset}_{number:03}" for number in range(1, count + 1)}
        if any(not isinstance(row.get("id"), str) for row in rows):
            raise ValueError(f"{name}: invalid ID type")
        if {row["id"] for row in rows} != expected_ids or len(rows) != count:
            raise ValueError(f"{name}: expected {count} sequential IDs")
        if index < len(DEV) and sum(row.get("split") == "dev" for row in rows) != DEV[index]:
            raise ValueError(f"{name}: wrong split counts")
        for row in rows:
            validate_case(row, subset)
            signature = (subset, canonical(row["input"]))
            if signature in inputs:
                raise ValueError(f"{row['id']}: duplicate input")
            inputs.add(signature)
            if subset == "08":
                path = row["asset_relpath"].casefold()
                if path in assets:
                    raise ValueError(f"{row['id']}: duplicate asset")
                assets.add(path)
        cases.extend(rows)
    return cases


def digest(cases):
    body = "\n".join(canonical(row) for row in sorted(cases, key=lambda r: r["id"]))
    return hashlib.sha256(body.encode()).hexdigest()


def public_file_digest(directory=EVAL / "datasets"):
    """Match JVM digest: SHA-256 of UTF-8 public JSONL bytes in filename order."""
    sha = hashlib.sha256()
    for name in NAMES[:7]:
        raw = (Path(directory) / f"{name}.jsonl").read_bytes().replace(b"\r\n", b"\n")
        sha.update(raw)
    return sha.hexdigest()


def dataset_file_digest(directory=EVAL / "datasets"):
    return public_file_digest(directory)

def commit():
    return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()


def mismatches(expected, actual):
    return [key for key, value in expected.items()
            if key not in actual or canonical(value) != canonical(actual[key])]


def result(case, engine, actual=None, *, status="executed", error=None, duration_ms=None):
    actual = actual if actual is not None else {}
    return {
        "id": case["id"], "subset": case["subset"], "split": case["split"],
        "source": case["input"]["op"], "engine": engine, "status": status,
        "expected": case["expected"], "actual": actual,
        "mismatches": mismatches(case["expected"], actual) if status == "executed" else [],
        "error": error, "duration_ms": duration_ms,
    }


def envelope(cases, results, **environment):
    return {
        "schema_version": 1, "app_version": VERSION, "commit": commit(),
        "dataset_sha256": public_file_digest(), "canonical_dataset_sha256": digest(cases), "environment": environment, "results": results,
    }

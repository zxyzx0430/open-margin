"""Run private PNG/WAV cases through an explicitly selected local Android device."""
import argparse
from collections import Counter
import io
import os
from pathlib import Path
import shlex
import subprocess
from time import perf_counter
import wave

from eval_data import EVAL, ROOT, VERSION, canonical, commit, decode, json_write, load_dataset, safe_asset_path

APP = "com.qingheng.app.sync3"
RUNNER = "androidx.test.runner.AndroidJUnitRunner"
CLASS = "com.qingheng.app.eval.PrivateMediaEvalTest"
STAGE = "cache/open-margin-private-eval"
MAX_BYTES = 12 * 1024 * 1024


def confined(root, path):
    resolved = (root / path).resolve()
    if not resolved.is_relative_to(root):
        raise ValueError("private path escapes external root")
    return resolved


def run_adb(adb, serial, args, data=None, timeout=150):
    process = subprocess.run([adb, "-s", serial, *args], input=data, capture_output=True, timeout=timeout)
    if process.returncode:
        raise RuntimeError(f"ADB exited {process.returncode}")
    return process.stdout


def prepare_file(path, mode):
    if path.stat().st_size > MAX_BYTES:
        raise ValueError("asset exceeds allowed byte count")
    data = path.read_bytes()
    if mode == "ocr":
        if not data.startswith(b"\x89PNG\r\n\x1a\n"):
            raise ValueError("PNG signature missing")
        return data
    with wave.open(io.BytesIO(data), "rb") as audio:
        if (audio.getnchannels(), audio.getsampwidth(), audio.getframerate()) != (1, 2, 16000):
            raise ValueError("audio requires mono PCM16 WAV at 16000 Hz")
        if not 0 < audio.getnframes() <= 30 * 16000:
            raise ValueError("audio requires at most 30 seconds")
        raw = audio.readframes(audio.getnframes())
        if len(raw) != audio.getnframes() * 2:
            raise ValueError("incomplete audio frame data")
        return raw


def installed(adb, serial, app_id):
    output = run_adb(adb, serial, ["shell", "pm", "list", "packages", app_id], timeout=30)
    return f"package:{app_id}" in output.decode("utf-8", "replace").split()


def evaluate(adb, serial, asset, case, private_root, app_id):
    mode = case["input"]["op"]
    data = prepare_file(asset, mode)
    sidecar = confined(private_root, safe_asset_path(case["asset_relpath"]).with_suffix(".json"))
    supplied = decode(sidecar.read_text(encoding="utf-8")) if sidecar.is_file() else {}
    if not isinstance(supplied, dict) or supplied.keys() - {"reference", "expected", "language"}:
        raise ValueError("invalid private annotation")
    reference = supplied.get("reference")
    if reference is not None:
        if mode == "asr" and not isinstance(reference, str):
            raise ValueError("voice reference requires a transcript")
        if mode == "ocr" and (not isinstance(reference, list) or any(
            not isinstance(line, dict) or not isinstance(line.get("text"), str)
            or not isinstance(line.get("bounds"), list) or len(line["bounds"]) != 4
            or any(type(v) is not int for v in line["bounds"]) for line in reference
        )):
            raise ValueError("OCR reference requires labeled layout")
    expected = supplied.get("expected", {})
    if not isinstance(expected, dict) or any(
        key not in ("is_bill", "amount_cents", "direction", "expected_action", "occurred_date", "merchant", "account")
        or type(value) is not {"is_bill": bool, "amount_cents": int}.get(key, str)
        for key, value in expected.items()
    ):
        raise ValueError("invalid private expected fields")
    if any(key in expected and expected[key] != value for key, value in case["expected"].items()):
        raise ValueError("private annotation conflicts with manifest")
    language = supplied.get("language", "zh")
    if language not in ("zh", "en"):
        raise ValueError("unsupported language lane")
    spec = {"mode": mode, "expected": {**case["expected"], **expected}, "reference": reference, "language": language}
    run = lambda args, data=None: run_adb(adb, serial, args, data)
    cmd = lambda action: ["shell", "-T", f"run-as {app_id} sh -c {shlex.quote(action)}"]
    run(cmd(f"mkdir {STAGE}"))
    try:
        run(cmd(f"cat > {STAGE}/source.bin"), data)
        run(cmd(f"cat > {STAGE}/case.json"), canonical(spec).encode("utf-8"))
        run(["shell", "am", "instrument", "-w", "-e", "class", CLASS,
             "-e", "openMarginPrivateEval", "true", f"{app_id}.test/{RUNNER}"])
        reply = decode(run(["exec-out", "run-as", app_id, "cat", f"{STAGE}/observation.json"]).decode("utf-8"))
        if reply.get("version") != VERSION:
            raise ValueError("installed evaluation app version differs")
        if reply.get("status") == "error":
            code = reply.get("error")
            return {"status": "error", "error": code if isinstance(code, str) and code.isidentifier() else "EngineError"}
        if (reply.get("status") != "executed" or reply.get("engine") not in ("paddle", "sherpa-onnx")
                or type(reply.get("media_exact")) is not bool
                or reply.get("text_exact") not in (True, False, None)):
            raise ValueError("invalid device observation")
        return {key: reply.get(key) for key in ("engine", "status", "media_exact", "text_exact")}
    finally:
        run(cmd(f"rm -f {STAGE}/source.bin {STAGE}/case.json {STAGE}/observation.json && rmdir {STAGE}"))


def collect(cases, root, adb, serial, app_id):
    results = []
    for case in cases:
        row = {"id": case["id"], "split": case["split"], "source": case["input"]["op"]}
        tick = perf_counter()
        try:
            path = confined(root, safe_asset_path(case["asset_relpath"])) if root else None
            row["asset_present"] = path is not None and path.is_file()
            if not row["asset_present"]:
                row.update(status="pending_asset", error="Private asset unavailable")
            elif not serial:
                row.update(status="blocked", error="No dedicated Android evaluation device selected")
            else:
                row.update(evaluate(adb, serial, path, case, root, app_id))
        except (OSError, RuntimeError, ValueError, TypeError, KeyError, wave.Error, EOFError, subprocess.TimeoutExpired) as exc:
            row.update(status="error", error=type(exc).__name__)
        row["duration_ms"] = round((perf_counter() - tick) * 1000, 3)
        results.append(row)
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=EVAL / "reports/local/multimodal.json")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", help="Explicit serial of a disposable, prepared Android eval device")
    parser.add_argument("--app-id", default=APP, help=f"Installed debug application id (default: {APP})")
    args = parser.parse_args()
    source = os.getenv("OPEN_MARGIN_PRIVATE_EVAL_DIR")
    root = Path(source).resolve() if source else None
    if root and (not root.is_dir() or root.is_relative_to(ROOT.resolve())):
        parser.error("OPEN_MARGIN_PRIVATE_EVAL_DIR must be an existing directory outside the worktree")
    if root and args.out.resolve().is_relative_to(ROOT.resolve()) and not args.out.resolve().is_relative_to(
        (EVAL / "reports/local").resolve()
    ):
        parser.error("private observation reports must be external or under the ignored reports/local directory")
    cases = [row for row in load_dataset() if row["subset"] == "08"]
    has_assets = root is not None and any(
        confined(root, safe_asset_path(case["asset_relpath"])).is_file() for case in cases
    )
    if args.serial and has_assets:
        try:
            present = installed(args.adb, args.serial, args.app_id)
        except (OSError, RuntimeError, subprocess.TimeoutExpired) as exc:
            parser.error(f"cannot query packages on {args.serial}: {exc}")
        if not present:
            parser.error(f"{args.app_id} is not installed on {args.serial}; "
                         "install the matching debug build or pass --app-id")
    rows = collect(cases, root, args.adb, args.serial, args.app_id)
    counts = Counter(row["status"] for row in rows)
    assets = sum(row.get("asset_present", False) for row in rows)
    pairs = [row for row in rows if row["status"] == "executed" and type(row.get("text_exact")) is bool]
    total = len(pairs)
    text_exact, media_exact = sum(row["text_exact"] for row in pairs), sum(row["media_exact"] for row in pairs)
    pair_summary = {"count": total, "text_exact": text_exact, "media_exact": media_exact,
                    "text_minus_media_exact_rate": (text_exact - media_exact) / total if total else None}
    summary = (f"Pending (0/{len(cases)} assets)" if not assets else
               f"{assets}/{len(cases)} assets, {counts['executed']} executed, "
               f"{counts['blocked']} blocked, {counts['error']} errors")
    json_write(args.out, {"summary": summary, "manifest_count": len(cases), "asset_count": assets,
                         "app_version": VERSION, "commit": commit(), "counts": dict(counts),
                         "paired": pair_summary, "results": rows})
    print(summary)
    return 2 if counts["blocked"] or counts["error"] else 0


if __name__ == "__main__":
    raise SystemExit(main())

"""Replace public synthetic cases by ID using reviewed, redacted JSONL annotations."""
import argparse
from collections import Counter
from pathlib import Path

from eval_data import EVAL, NAMES, atomic_write, canonical, load_dataset, read_jsonl, validate_case


def preserve_shape(new, old):
    if type(new) is not type(old):
        return False
    if isinstance(old, dict):
        return new.keys() == old.keys() and all(preserve_shape(new[k], v) for k, v in old.items())
    if isinstance(old, list) and old:
        return all(any(preserve_shape(item, shape) for shape in old) for item in new)
    return True


def backfill(directory, source):
    directory, source = Path(directory), Path(source)
    if source.suffix.lower() != ".jsonl":
        raise ValueError("only JSONL annotation files are accepted")
    originals = load_dataset(directory)
    by_id = {row["id"]: row for row in originals}
    replacements = {}
    for patch in read_jsonl(source):
        if set(patch) != {"id", "input", "expected"} or not isinstance(patch["id"], str):
            raise ValueError("each seed must contain id, input and expected")
        case_id = patch["id"]
        old = by_id.get(case_id)
        if old is None or case_id in replacements or old["subset"] == "08":
            raise ValueError(f"unknown, duplicate or private seed ID: {case_id}")
        if old["origin"] != "synthetic_baseline":
            raise ValueError(f"{case_id} has already been backfilled")
        if not all(preserve_shape(patch[key], old[key]) for key in ("input", "expected")):
            raise ValueError(f"{case_id}: preserve input and expected schema")
        if patch["input"]["op"] != old["input"]["op"]:
            raise ValueError(f"{case_id}: preserve operation")
        if patch["expected"].get("is_bill") != old["expected"].get("is_bill"):
            raise ValueError(f"{case_id}: preserve recognition stratum")
        row = {**old, **patch, "origin": "real_seed"}
        validate_case(row, old["subset"])
        replacements[case_id] = row
    if not replacements:
        raise ValueError("seed file is empty")
    touched = {row["subset"] for row in replacements.values()}
    if len(touched) != 1:
        raise ValueError("supply one subset per invocation for atomic replacement")
    subset = next(iter(touched))
    rows = [replacements.get(row["id"], row) for row in originals if row["subset"] == subset]
    if len({canonical(row["input"]) for row in rows}) != len(rows):
        raise ValueError("replacement would duplicate an input")
    atomic_write(directory / f"{NAMES[int(subset)-1]}.jsonl",
                 "".join(canonical(row) + "\n" for row in rows))
    after = [replacements.get(row["id"], row) for row in originals if row["subset"] != "08"]
    counts = Counter(row["origin"] for row in after)
    return {origin: {"count": counts[origin], "proportion": counts[origin] / len(after)}
            for origin in ("synthetic_baseline", "real_seed")}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("seeds", type=Path)
    parser.add_argument("--datasets", type=Path, default=EVAL / "datasets")
    args = parser.parse_args()
    try:
        print(canonical(backfill(args.datasets, args.seeds)))
    except (KeyError, TypeError, ValueError, OSError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    main()

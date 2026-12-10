"""Structural regression tests for the evaluation harness."""
from collections import Counter
import copy
from pathlib import Path
import re
import shutil
import tempfile
import unittest

from backfill_seeds import backfill
from eval_data import EVAL, NAMES, canonical, decode, load_dataset, safe_asset_path
from run_multimodal_eval import APP, CLASS, confined


class Contract(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.datasets = self.root / "datasets"
        shutil.copytree(EVAL / "datasets", self.datasets)
        self.before = load_dataset(self.datasets)
        self.seeds = self.root / "sample.jsonl"
        self.voice = self.datasets / f"{NAMES[3]}.jsonl"

    def write(self, rows):
        self.seeds.write_text("".join(canonical(row) + "\n" for row in rows), encoding="utf-8")

    def seeds_for_voice(self):
        records = [row for row in self.before if row["subset"] == "04"][:2]
        replacements = ["华明门口带了四个蒸饺，花了十块五", "回家路上吃炖汤，用了二十九块七"]
        return [{"id": row["id"], "input": {**row["input"], "text": text}, "expected": row["expected"]}
                for row, text in zip(records, replacements)]

    def test_frozen_population(self):
        public = [case for case in self.before if case["subset"] != "08"]
        private = [case for case in self.before if case["subset"] == "08"]
        self.assertEqual(Counter(case["split"] for case in public), {"dev": 395, "holdout": 169})
        self.assertEqual(Counter(case["owner"] for case in public), {"android": 505, "backend": 59})
        self.assertEqual(Counter(Path(case["asset_relpath"]).suffix for case in private),
                         {".png": 32, ".wav": 16})

    def test_two_synthetic_seed_replacements_on_copy(self):
        patches = self.seeds_for_voice()
        self.write(patches)
        proportions = backfill(self.datasets, self.seeds)
        after = load_dataset(self.datasets)
        self.assertEqual(612, len(after))
        for before, row in zip(self.before, after):
            for key in ("id", "subset", "split", "tags", "is_negative", "owner"):
                self.assertEqual(before[key], row[key])
        self.assertEqual(proportions["real_seed"], {"count": 2, "proportion": 2/564})
        self.assertEqual(proportions["synthetic_baseline"], {"count": 562, "proportion": 562/564})
        self.assertEqual([row["id"] for row in after if row["origin"] == "real_seed"], [p["id"] for p in patches])

    def test_rejects_malformed_and_duplicate_seeds_without_writes(self):
        before = self.voice.read_bytes()
        first, second = self.seeds_for_voice()
        duplicate_input = copy.deepcopy(second)
        duplicate_input["input"] = first["input"]
        malformed = (
            [first, first],
            [first, duplicate_input],
            [{**first, "split": "holdout"}],
            [{**first, "input": {"op": "voice", "text": ["not a string"]}}],
            [{**first, "expected": {**first["expected"], "amount_cents": True}}],
            [{**first, "input": {**first["input"], "text": "data:image/png;base64,AAAA"}}],
            [{**first, "id": "s08_001"}],
        )
        for patches in malformed:
            with self.subTest(ids=[p["id"] for p in patches]):
                self.write(patches)
                with self.assertRaises(ValueError):
                    backfill(self.datasets, self.seeds)
                self.assertEqual(before, self.voice.read_bytes())
        with self.assertRaises(ValueError):
            backfill(self.datasets, self.root / "image.png")

    def test_duplicate_json_keys_and_path_traversal(self):
        with self.assertRaises(ValueError):
            decode('{"id":"a","id":"b"}')
        with self.assertRaises(ValueError):
            decode('{"invalid": NaN}')
        for path in ("../escape.png", "C:/bad.png", "ocr/../bad.png", "ocr\\escape.png", "ocr/abc.txt"):
            with self.subTest(path=path), self.assertRaises(ValueError):
                safe_asset_path(path)
        with self.assertRaises(ValueError):
            confined(self.root, Path("../external.png"))

    def test_default_app_id_matches_android_build(self):
        build = (EVAL.parent / "android/app/build.gradle.kts").read_text(encoding="utf-8")
        namespace = re.search(r'^\s*namespace\s*=\s*"([^"]+)"', build, re.MULTILINE)
        application_id = re.search(r'^\s*applicationId\s*=\s*"([^"]+)"', build, re.MULTILINE)
        debug_suffix = re.search(
            r'applicationIdSuffix\s*=\s*if\s*\([^)]*\)\s*"[^"]*"\s*else\s*"([^"]+)"', build
        )
        self.assertIsNotNone(namespace, "namespace missing from build.gradle.kts")
        self.assertIsNotNone(application_id, "applicationId missing from build.gradle.kts")
        self.assertIsNotNone(debug_suffix, "conditional debug applicationIdSuffix missing")
        self.assertEqual(namespace.group(1) + debug_suffix.group(1), APP)
        self.assertEqual(application_id.group(1) + debug_suffix.group(1), APP)
        self.assertTrue(CLASS.startswith(namespace.group(1) + "."), CLASS)

    def test_rejects_duplicate_dataset_id(self):
        lines = self.voice.read_text(encoding="utf-8").splitlines()
        lines[1] = lines[0]
        self.voice.write_text("\n".join(lines) + "\n", encoding="utf-8")
        with self.assertRaises(ValueError):
            load_dataset(self.datasets)


if __name__ == "__main__":
    unittest.main()

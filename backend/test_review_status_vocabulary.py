"""审核状态词表在 Android / 后端 / 各写入口之间必须完全一致。"""
import re
import unittest
from pathlib import Path
from typing import get_args

from pydantic import ValidationError

from review_status import ALL, ReviewStatusValue
from sync_v2 import Record
from wallos_ledger import ReviewEntry

ANDROID_REVIEW_STATUS = (
    Path(__file__).resolve().parents[1]
    / "android/app/src/main/java/com/qingheng/app/data/local/entity/ReviewStatus.kt"
)


def record(status):
    return {
        "timestamp_ms": 1791791400000,
        "amount_cents": 1230,
        "currency": "CNY",
        "direction": "EXPENSE",
        "source": "WECHAT",
        "category": "FOOD",
        "merchant": "Demo cafe",
        "review_status": status,
    }


class ReviewStatusVocabularyTest(unittest.TestCase):
    def test_all_is_derived_from_the_literal(self):
        self.assertEqual(frozenset(get_args(ReviewStatusValue)), ALL)

    def test_android_and_backend_vocabularies_match(self):
        source = ANDROID_REVIEW_STATUS.read_text(encoding="utf-8")
        android = set(re.findall(r'const val [A-Z_]+ = "([^"]+)"', source))
        self.assertEqual(android, set(ALL))

    def test_every_status_is_accepted_by_every_write_gate(self):
        for status in ALL:
            self.assertEqual(Record(**record(status)).review_status, status)
            self.assertEqual(ReviewEntry(status=status).status, status)

    def test_unknown_status_is_rejected_instead_of_mapped(self):
        with self.assertRaises(ValidationError):
            Record(**record("future_status"))
        with self.assertRaises(ValidationError):
            ReviewEntry(status="future_status")

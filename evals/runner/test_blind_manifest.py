import copy
import unittest
from blind_manifest import build

def examples():
    rows=[]
    for op in ("screenshot","notification","sms","voice"):
        for i in range(10):
            positive=i<5
            r={"family":f"{op}{i}","op":op,"lines":[],
                "text":f"synthetic {i} @AMOUNT@","title":"notice","pkg":"com.tencent.mm",
                "sender":"95588","preview":False,"is_bill":positive,
                "expected_action":"NONE","direction":"EXPENSE" if positive else "NONE",
                "amount_mode":"AMOUNT" if positive else "NONE","booking_count":-1}
            if op=="screenshot":
                r.update(lines=["支付宝",f"synthetic {i} @AMOUNT@"],text="",
                    expected_action="AUTO_BOOK" if positive else "IGNORE",booking_count=int(positive))
            rows.append(r)
    return rows

class BlindManifestTest(unittest.TestCase):
    def test_120_distinct_inputs_and_reproducible_seed(self):
        source=examples()
        result=build(source,98765)
        self.assertEqual(len(result),120)
        self.assertEqual(result,build(source,98765))
        self.assertNotEqual(result,build(source,76543))

    def test_reject_unbalanced_or_duplicate_families(self):
        source=examples()
        source[0]["family"]=source[1]["family"]
        with self.assertRaises(ValueError):build(source,1)

    def test_reject_preview_auto_book(self):
        source=examples()
        source[0]["preview"]=True
        with self.assertRaises(ValueError):build(source,1)

    def test_reject_missing_monetary_oracle(self):
        source=examples()
        source[0]["lines"]=["支付宝","@SHOP@"]
        with self.assertRaises(ValueError):build(source,1)

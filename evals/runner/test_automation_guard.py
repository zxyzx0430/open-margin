import unittest
from automation_guard import snapshot, evaluate

def row(key, action="AUTO_BOOK", split="dev", amount=1234, count=1):
    return {"id":key,"split":split,"source":"screenshot","status":"executed",
            "expected":{"is_bill":True,"amount_cents":1234,"direction":"EXPENSE","expected_action":"AUTO_BOOK"},
            "actual":{"is_bill":True,"amount_cents":amount,"direction":"EXPENSE","expected_action":action,
                      "booking_count":count},"tags":[]}

class AutomationGuardTest(unittest.TestCase):
    def test_new_success_cannot_mask_loss(self):
        baseline=snapshot([row("a"),row("b","ASK_USER",count=0)],"hash","old")
        result=evaluate([row("a","ASK_USER",count=0),row("b")],baseline,"hash")
        self.assertEqual(result["metrics"]["dev"]["screenshot"]["correct"],1)
        self.assertEqual(result["metrics"]["dev"]["screenshot"]["lost"],1)
        self.assertTrue(result["failures"])

    def test_money_and_booking_count_regression(self):
        baseline=snapshot([row("a",count=2)],"hash","old")
        self.assertTrue(evaluate([row("a",count=1)],baseline,"hash")["failures"])
        self.assertTrue(evaluate([row("a",amount=1000,count=2)],baseline,"hash")["failures"])

    def test_holdout_output_is_aggregate(self):
        baseline=snapshot([row("secret",split="holdout")],"hash","old")
        result=evaluate([row("secret","ASK_USER","holdout",count=0)],baseline,"hash")
        self.assertNotIn("secret",str(result))
        self.assertEqual(result["metrics"]["holdout"]["screenshot"]["lost"],1)

    def test_dataset_mismatch_rejected(self):
        baseline=snapshot([row("a")],"hash","old")
        with self.assertRaises(ValueError):
            evaluate([row("a")],baseline,"changed")

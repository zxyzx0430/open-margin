import unittest
from strict_regression import freeze,check
from automation_guard import SOURCES
class StrictRegressionTest(unittest.TestCase):
    def test_new_pass_cannot_mask_old_loss(self):
        def row(i, verdict):
            return {"id":i,"source":"classify","split":"dev","verdict":verdict,"expected":{}}
        rows=[row("a","pass"),row("b","fail")]
        splits={s:{"metrics":{"amount_accuracy":{"value":0.5}}} for s in ("dev","holdout","overall")}
        b=freeze({"results":rows,"dataset_sha256":"hash","commit":"old","splits":splits})
        self.assertFalse(check(rows,splits,b,"hash")["failures"])
        r=check([row("a","fail"),row("b","pass")],splits,b,"hash")
        self.assertEqual(r["lost"]["dev"],1)
        self.assertTrue(r["failures"])
    def test_metric_loss_even_if_cases_unchanged(self):
        splits={s:{"metrics":{"amount_accuracy":{"value":0.9}}} for s in ("dev","holdout","overall")}
        b=freeze({"results":[],"dataset_sha256":"hash","commit":"old","splits":splits})
        splits["dev"]["metrics"]["amount_accuracy"]["value"]=0.8
        self.assertTrue(check([],splits,b,"hash")["failures"])

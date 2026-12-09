"""Isolated Wallos extension tests: authentication and manual ledger integration."""
import os
import sqlite3
import tempfile
import time
import uuid
import unittest
from contextlib import closing, contextmanager
from pathlib import Path
from unittest.mock import patch

import app as core
from fastapi.testclient import TestClient

class WallosLedgerTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.previous=(core.DB,os.environ.get("FINANCE_WALLOS_LEDGER_TOKEN"))
        core.DB=Path(self.temp.name)/"test.sqlite3"
        os.environ["FINANCE_WALLOS_LEDGER_TOKEN"]="test-Wallos-only-token-with-length"
        self.client=TestClient(core.app)
        self.url="/api/v1/wallos-ledger/"
        self.headers={"X-Wallos-Ledger-Token":os.environ["FINANCE_WALLOS_LEDGER_TOKEN"]}
        self.timestamp=int(time.time()*1000)
    def tearDown(self):
        self.client.close()
        core.DB,token=self.previous
        if token is None:os.environ.pop("FINANCE_WALLOS_LEDGER_TOKEN",None)
        else:os.environ["FINANCE_WALLOS_LEDGER_TOKEN"]=token
        self.temp.cleanup()
    def payload(self):
        return {"idempotency_key":str(uuid.uuid4()),"timestamp_ms":self.timestamp,
                "amount_cents":100,"currency":"CNY","direction":"EXPENSE",
                "category":"FOOD","merchant":"手工测试"}
    def test_manual_permissions_idempotency_and_month_summary(self):
        record=self.payload()
        self.assertEqual(self.client.post(self.url+"manual",json=record).status_code,401)
        first=self.client.post(self.url+"manual",headers=self.headers,json=record)
        self.assertEqual(first.status_code,200,first.text)
        self.assertTrue(first.json()["created"])
        same=self.client.post(self.url+"manual",headers=self.headers,json=record)
        self.assertEqual(same.status_code,200)
        self.assertFalse(same.json()["created"])
        from datetime import datetime
        from zoneinfo import ZoneInfo
        month=datetime.fromtimestamp(self.timestamp/1000,ZoneInfo("Asia/Shanghai")).strftime("%Y-%m")
        r=self.client.get(self.url+"month",params={"month":month},headers=self.headers)
        self.assertEqual(r.status_code,200,r.text)
        self.assertEqual(r.json()["count_in_page"],1)
        self.assertEqual(r.json()["totals"][0]["total_cents"],100)
        review=self.client.patch(self.url+"review/"+str(first.json()["id"]),json={"status":"excluded"},headers=self.headers)
        self.assertEqual(review.status_code,200)
        updated=self.client.get(self.url+"month",params={"month":month},headers=self.headers).json()
        self.assertEqual(updated["totals"],[])
        self.assertEqual(updated["daily_totals"],[])
        self.assertEqual(sum(x["total_cents"] for x in updated["daily_excluded_totals"]
                             if x["currency"]=="CNY" and x["direction"]=="EXPENSE"),100)
        self.assertEqual(updated["items"][0]["review_status"],"excluded")
        self.assertEqual(self.client.get("/api/v1/transactions",headers=self.headers).status_code,401)
    def test_daily_spending_reconciles_included_and_excluded_rows(self):
        from datetime import datetime
        from zoneinfo import ZoneInfo
        month=datetime.fromtimestamp(self.timestamp/1000,ZoneInfo("Asia/Shanghai")).strftime("%Y-%m")
        for cents,category in ((5800,"FOOD"),(2000,"SHOPPING"),(1400,"SHOPPING")):
            event=self.payload()
            event.update(amount_cents=cents,category=category,merchant="Synthetic")
            result=self.client.post(self.url+"manual",headers=self.headers,json=event)
            self.assertEqual(result.status_code,200,result.text)
            if cents==1400:
                tx_id=result.json()["id"]
                self.assertEqual(self.client.patch(
                    self.url+f"review/{tx_id}",headers=self.headers,
                    json={"status":"excluded"}).status_code,200)
        day=datetime.fromtimestamp(self.timestamp/1000,ZoneInfo("Asia/Shanghai")).strftime("%Y-%m-%d")
        output=self.client.get(self.url+"month",headers=self.headers,
                               params={"month":month,"day":day}).json()
        actual=sum(r["total_cents"] for r in output["daily_totals"]
                   if r["currency"]=="CNY" and r["direction"]=="EXPENSE" and r["day"]==day)
        excluded=sum(r["total_cents"] for r in output["daily_excluded_totals"]
                     if r["currency"]=="CNY" and r["direction"]=="EXPENSE" and r["day"]==day)
        self.assertEqual(actual,7800)
        self.assertEqual(excluded,1400)
        self.assertEqual(actual+excluded,9200)
        self.assertEqual(sum(x["total_cents"] for x in output["totals"]),7800)
        self.assertEqual(len(output["items"]),3)

    def test_pending_duplicate_stays_visible_without_adding_to_actual_spending(self):
        from datetime import datetime
        from mcp_service import spending_summary
        from test_support import unwrap
        from wallos_ledger import LOCAL

        month = datetime.fromtimestamp(self.timestamp / 1000, LOCAL).strftime("%Y-%m")
        self.client.post(self.url+"manual",headers=self.headers,json=self.payload()).raise_for_status()
        candidate = self.client.post(self.url+"manual",headers=self.headers,
                                     json={**self.payload(), "amount_cents": 200}).json()["id"]
        self.client.patch(self.url+f"review/{candidate}",headers=self.headers,
                          json={"status": "possible_duplicate"}).raise_for_status()

        snapshot = self.client.get(self.url+"month",params={"month": month},headers=self.headers).json()
        self.assertEqual(snapshot["count_in_page"], 2)
        self.assertEqual(snapshot["pending_duplicate_count"], 1)
        self.assertEqual(snapshot["totals"][0]["total_cents"], 100)
        self.assertEqual(unwrap(spending_summary(self.timestamp, self.timestamp + 1))["groups"][0]["amount_cents"], 100)

        self.client.patch(self.url+f"review/{candidate}",headers=self.headers,
                          json={"status": "confirmed"}).raise_for_status()
        confirmed = self.client.get(self.url+"month",params={"month": month},headers=self.headers).json()
        self.assertEqual(confirmed["pending_duplicate_count"], 0)
        self.assertEqual(confirmed["totals"][0]["total_cents"], 300)

    def test_month_reads_a_consistent_snapshot_during_sync(self):
        from datetime import datetime
        from wallos_ledger import LOCAL

        month = datetime.fromtimestamp(self.timestamp / 1000, LOCAL).strftime("%Y-%m")
        self.client.post(self.url+"manual",headers=self.headers,json=self.payload()).raise_for_status()
        db_connection = core.db_connection
        wrote_during_read = False

        @contextmanager
        def interleaved_connection():
            with db_connection() as db:
                def write_after_page_read(query):
                    nonlocal wrote_during_read
                    if not wrote_during_read and query.lstrip().startswith("SELECT currency,direction,category,COUNT"):
                        with closing(sqlite3.connect(core.DB)) as writer, writer:
                            writer.execute("""INSERT INTO transactions
                                (event_id,timestamp_ms,amount_cents,currency,direction,source,category,merchant)
                                VALUES ('test-concurrent-entry',?,200,'CNY','EXPENSE','MANUAL','FOOD','Test')""",
                                (self.timestamp,))
                        wrote_during_read = True

                db.set_trace_callback(write_after_page_read)
                yield db

        with patch.object(core, "db_connection", interleaved_connection):
            response = self.client.get(self.url+"month",params={"month": month},headers=self.headers).json()
        self.assertTrue(wrote_during_read)
        self.assertEqual((response["count_in_page"], response["month_count"], response["totals"][0]["total_cents"]), (1, 1, 100))
        fresh = self.client.get(self.url+"month",params={"month": month},headers=self.headers).json()
        self.assertEqual((fresh["count_in_page"], fresh["month_count"], fresh["totals"][0]["total_cents"]), (2, 2, 300))

    def test_incoming_transfer_counts_as_inflow_but_outgoing_transfer_does_not_count(self):
        from datetime import datetime
        from zoneinfo import ZoneInfo
        month=datetime.fromtimestamp(self.timestamp/1000,ZoneInfo("Asia/Shanghai")).strftime("%Y-%m")
        for category,direction,amount in [
            ("TRANSFER","INCOME",1200), ("TRANSFER","EXPENSE",2500),
            ("FOOD","EXPENSE",700)
        ]:
            payload=self.payload()
            payload.update(category=category,direction=direction,
                           amount_cents=amount,merchant="Synthetic")
            response=self.client.post(self.url+"manual",headers=self.headers,json=payload)
            self.assertEqual(response.status_code,200,response.text)
        result=self.client.get(self.url+"month",params={"month":month},
                               headers=self.headers).json()
        self.assertEqual(result["month_count"],3)
        self.assertEqual(len(result["items"]),3)
        self.assertEqual([(x["direction"],x["category"],x["total_cents"]) for x in result["totals"]],
                         [("EXPENSE","FOOD",700),("INCOME","TRANSFER",1200)])
        self.assertEqual(sum(x["total_cents"] for x in result["daily_totals"]
                             if x["direction"]=="EXPENSE"),700)
        self.assertEqual(sum(x["total_cents"] for x in result["daily_totals"]
                             if x["direction"]=="INCOME"),1200)
        transfer_only=self.client.get(self.url+"month",
            params={"month":month,"category":"TRANSFER"},headers=self.headers).json()
        self.assertEqual(len(transfer_only["items"]),2)
        self.assertEqual(transfer_only["totals"],result["totals"])

    def test_transfer_status_income_counts_but_transfer_status_expense_does_not(self):
        from datetime import datetime
        from zoneinfo import ZoneInfo
        month=datetime.fromtimestamp(self.timestamp/1000,ZoneInfo("Asia/Shanghai")).strftime("%Y-%m")
        ids={}
        for direction,category,cents in (
            ("INCOME","TRANSFER",1200), ("EXPENSE","TRANSFER",2500),
        ):
            payload=self.payload()
            payload.update(direction=direction,category=category,
                           amount_cents=cents,merchant="Synthetic")
            created=self.client.post(self.url+"manual",headers=self.headers,json=payload)
            self.assertEqual(created.status_code,200,created.text)
            ids[direction]=created.json()["id"]
            reviewed=self.client.patch(
                self.url+f"review/{ids[direction]}",headers=self.headers,
                json={"status":"transfer"})
            self.assertEqual(reviewed.status_code,200,reviewed.text)
        result=self.client.get(self.url+"month",params={"month":month},
                               headers=self.headers).json()
        self.assertEqual([(x["direction"],x["total_cents"]) for x in result["totals"]],
                         [("INCOME",1200)])
        self.assertEqual(sum(x["total_cents"] for x in result["daily_excluded_totals"]
                             if x["direction"]=="EXPENSE"),2500)


        from datetime import datetime,timedelta
        from zoneinfo import ZoneInfo
        tz=ZoneInfo("Asia/Shanghai")
        today=datetime.now(tz)
        first=datetime(today.year,today.month,1,tzinfo=tz)
        prev_end=first
        prev_last=prev_end-timedelta(days=1)
        prev_first=prev_last.replace(day=1)
        earlier=prev_first+timedelta(days=1,hours=12)
        later=prev_first+timedelta(days=24,hours=12)
        for timestamp,cents in [(earlier,900),(later,1500)]:
            p=self.payload()
            p.update(timestamp_ms=int(timestamp.timestamp()*1000),amount_cents=cents)
            response=self.client.post(self.url+"manual",headers=self.headers,json=p)
            self.assertEqual(response.status_code,200,response.text)
        month=today.strftime("%Y-%m")
        stats=self.client.get(self.url+"month",params={"month":month},headers=self.headers).json()
        complete=sum(x["total_cents"] for x in stats["previous_month_totals"])
        same=sum(x["total_cents"] for x in stats["previous_same_period_totals"])
        self.assertEqual(complete,2400)
        expected=2400 if today.day>=25 else (900 if today.day>=2 else 0)
        self.assertEqual(same,expected)

    def test_daily_monthly_filters_and_literal_search(self):
        from datetime import datetime,timedelta
        from zoneinfo import ZoneInfo
        tz=ZoneInfo("Asia/Shanghai")
        today=datetime.now(tz).replace(hour=12,minute=0,second=0,microsecond=0)
        # A second distinct day INSIDE the same calendar month as today. Plain
        # "yesterday" breaks on the 1st: it lands in the previous month, so the
        # month view would only see 2 rows. On the 1st the neighbour is the 2nd.
        other_day=today-timedelta(days=1) if today.day>1 else today+timedelta(days=1)
        month=today.strftime("%Y-%m")
        for i, (date,amount,category,merchant,currency) in enumerate([
             (today,350,"FOOD","食堂 100% 满意","CNY"),
             (other_day,700,"SHOPPING","购物","CNY"),
             (today,1999,"OTHER","software","USD"),
        ]):
            p=self.payload()
            p.update(timestamp_ms=int(date.timestamp()*1000),
                amount_cents=amount,category=category,merchant=merchant,currency=currency)
            self.assertEqual(self.client.post(self.url+"manual",headers=self.headers,json=p).status_code,200)
        base={"month":month}
        response=self.client.get(self.url+"month",params=base,headers=self.headers)
        self.assertEqual(response.status_code,200,response.text)
        j=response.json()
        self.assertEqual(j["month_count"],3)
        self.assertIn("previous_month_totals",j)
        self.assertEqual(len(j["items"]),3)
        self.assertEqual(sum(x["total_cents"] for x in j["totals"] if x["currency"]=="CNY"),1050)
        self.assertEqual(sum(x["total_cents"] for x in j["today_totals"] if x["currency"]=="CNY"),350)
        # last7_totals is a trailing window ENDING TOMORROW, anchored to the real
        # today rather than to the month, so a future-dated row cannot count.
        # Only the 1st-of-month branch above places other_day in the future.
        self.assertEqual(sum(x["total_cents"] for x in j["last7_totals"] if x["currency"]=="CNY"),
                         1050 if other_day<=today else 350,
                         "last7 is [today-6d, tomorrow): a future row must not count")
        daily={x["day"]:x["total_cents"] for x in j["daily_totals"] if x["currency"]=="CNY"}
        self.assertEqual(daily[today.strftime("%Y-%m-%d")],350)
        self.assertEqual(daily[other_day.strftime("%Y-%m-%d")],700)
        filtered=self.client.get(self.url+"month",params={**base,"day":today.strftime("%Y-%m-%d"),"category":"FOOD","q":"100%"},headers=self.headers)
        self.assertEqual(filtered.status_code,200,filtered.text)
        self.assertEqual(len(filtered.json()["items"]),1)
        self.assertEqual(filtered.json()["totals"],j["totals"],"search cannot alter monthly budget totals")
        notwild=self.client.get(self.url+"month",params={**base,"q":"%_not a wildcard"},headers=self.headers)
        self.assertEqual(notwild.status_code,200,notwild.text)
        self.assertEqual(notwild.json()["items"],[])
        self.assertEqual(self.client.get(self.url+"month",params={**base,"day":"1999-01-01"},headers=self.headers).status_code,422)
        self.assertEqual(self.client.get(self.url+"month",params={**base,"offset":-1},headers=self.headers).status_code,422)
        export=self.client.get(self.url+"export",params={"month":month},headers=self.headers)
        self.assertEqual(export.status_code,200)
        self.assertIn("text/csv",export.headers["content-type"])
        self.assertEqual(export.content.decode("utf-8-sig").count("食堂 100% 满意"),1)
        self.assertEqual(self.client.get(self.url+"export",params={"month":month}).status_code,401)
        self.assertIsNone(self.client.get(self.url+"month",params=base,headers=self.headers).json()["budget_cny_cents"])
        self.assertEqual(self.client.put(self.url+"budget/"+month,json={"amount_cents":150000}).status_code,401)
        set_budget=self.client.put(self.url+"budget/"+month,json={"amount_cents":150000},headers=self.headers)
        self.assertEqual(set_budget.status_code,200,set_budget.text)
        self.assertEqual(self.client.get(self.url+"month",params=base,headers=self.headers).json()["budget_cny_cents"],150000)
        self.assertEqual(self.client.put(self.url+"budget/"+month,json={"amount_cents":0},headers=self.headers).status_code,200)
        self.assertIsNone(self.client.get(self.url+"month",params=base,headers=self.headers).json()["budget_cny_cents"])
        self.assertEqual(self.client.put(self.url+"budget/2026-99",json={"amount_cents":100},headers=self.headers).status_code,422)



    def test_manual_entry_accepts_prestart_date(self):
        # 账本起始日只影响订阅预测；手工补录早于它的历史账单必须入库，不能 422。
        from datetime import datetime
        from zoneinfo import ZoneInfo
        cutoff=int(datetime(2026,10,10,tzinfo=ZoneInfo("Asia/Shanghai")).timestamp()*1000)
        with core.db_connection() as db:
            db.execute("INSERT INTO ledger_settings(key,value) VALUES('start_timestamp_ms',?)",(str(cutoff),))
        item=self.payload()
        item["timestamp_ms"]=cutoff-86_400_000
        response=self.client.post(self.url+"manual",headers=self.headers,json=item)
        self.assertEqual(response.status_code,200,response.text)
        self.assertTrue(response.json()["created"])
        with core.db_connection() as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM transactions").fetchone()[0],1)
            stored=db.execute("SELECT timestamp_ms,source FROM transactions").fetchone()
            self.assertEqual(stored["timestamp_ms"],cutoff-86_400_000)
            self.assertEqual(stored["source"],"MANUAL")

    def test_month_filters_custom_parent_and_child_categories(self):
        """AC-20261206-C4-07: custom categories and parent expansion."""
        from datetime import datetime
        from zoneinfo import ZoneInfo
        import ledger_catalog
        month=datetime.fromtimestamp(self.timestamp/1000,ZoneInfo("Asia/Shanghai")).strftime("%Y-%m")
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.create_category(db,"饮品")
            ledger_catalog.create_category(db,"咖啡",parent_id="饮品")
        for category,cents in (("饮品",500),("咖啡",300),("FOOD",100)):
            event=self.payload()
            event.update(category=category,amount_cents=cents)
            created=self.client.post(self.url+"manual",headers=self.headers,json=event)
            self.assertEqual(created.status_code,200,created.text)
        base=self.client.get(self.url+"month",params={"month":month},headers=self.headers).json()
        parent=self.client.get(self.url+"month",params={"month":month,"category":"饮品"},
                               headers=self.headers)
        self.assertEqual(parent.status_code,200,parent.text)
        self.assertEqual({item["category"] for item in parent.json()["items"]},
                         {"饮品","咖啡"})
        # A child filter matches only that child, and monthly totals are untouched.
        child=self.client.get(self.url+"month",params={"month":month,"category":"咖啡"},
                              headers=self.headers)
        self.assertEqual([item["category"] for item in child.json()["items"]],["咖啡"])
        self.assertEqual(parent.json()["totals"],base["totals"])
        self.assertEqual(parent.json()["month_count"],3)
        # Display names resolve through the same catalog lookup.
        with core.db_connection() as db:
            db.execute("BEGIN IMMEDIATE")
            ledger_catalog.rename_category(db,"饮品","饮品酒水")
        renamed=self.client.get(self.url+"month",params={"month":month,"category":"饮品酒水"},
                                headers=self.headers)
        self.assertEqual(renamed.status_code,200,renamed.text)
        self.assertEqual({item["category"] for item in renamed.json()["items"]},
                         {"饮品","咖啡"})
        # Each totals row keeps its stored-category group and gains parent_id.
        totals={row["category"]:row for row in base["totals"]}
        self.assertEqual(totals["饮品"]["total_cents"],500)
        self.assertEqual(totals["咖啡"]["total_cents"],300)
        self.assertIsNone(totals["饮品"]["parent_id"])
        self.assertEqual(totals["咖啡"]["parent_id"],"饮品")
        self.assertIsNone(totals["FOOD"]["parent_id"])
        # Unknown or deleted categories stay a validation error.
        self.assertEqual(self.client.get(
            self.url+"month",params={"month":month,"category":"不存在"},
            headers=self.headers).status_code,422)

    def test_validation(self):
        data=self.payload()
        data["amount_cents"]=-1
        self.assertEqual(self.client.post(self.url+"manual",headers=self.headers,json=data).status_code,422)
        data=self.payload()
        data["category"]="INJECT_SQL"
        self.assertEqual(self.client.post(self.url+"manual",headers=self.headers,json=data).status_code,422)
        self.assertEqual(self.client.get(self.url+"month",params={"month":"2026-17"},headers=self.headers).status_code,422)

if __name__=="__main__":unittest.main()

#!/usr/bin/env python3
"""Align the last three fixtures with what the code actually does.

Probe run 46371932877 reported:

  imp-B-header-only      rows=1 kind=ERROR "没有可导入的数据行"
  sms-E-fullwidth        entity=null   (money is genuinely lost)
  notif-C-english-paid   entity=null   (title gate was only half the bug)

Conclusions:
  - header-only CSV: NOT a defect. The single row is an ERROR with an explicit
    "no importable data" message, which is the right thing to show. Rewritten as
    a positive assertion so a future change that silently books an empty row
    fails here.
  - fullwidth SMS: real miss. `２５.００` never becomes an amount, so the
    transaction is dropped. Kept as a tracked defect.
  - english notification: the title gate was NOT the whole bug. English notices
    label the amount ("Debit amount 3.00", "paid 8.80") instead of prefixing ￥,
    and extractAmountCents only knew ￥/元. Both are now fixed; the fixture is
    rewritten to the shape that actually occurs and the defect marker drops.
"""
import json
import os

ROOT = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "android", "app", "src", "test", "resources", "golden",
)


def load(rel):
    p = os.path.join(ROOT, rel + ".json")
    with open(p, encoding="utf-8") as fh:
        return p, json.load(fh)


def save(p, fx):
    with open(p, "w", encoding="utf-8") as fh:
        json.dump(fx, fh, ensure_ascii=False, indent=2)
        fh.write("\n")


def main():
    # ── 1. header-only CSV: the ERROR row is correct behaviour ──────────
    p, fx = load("import/imp-B-header-only")
    fx["id"] = "imp-A-header-only-reports-no-data"
    fx["dimension"] = "B"
    fx["title"] = "只有表头的 CSV：不产生可导入行，明确提示无数据"
    fx["note"] = (
        "探针实测：rows=1，kind=ERROR，message=\"没有可导入的数据行\"。"
        "这一行是错误提示，不是可记账的空行 —— 原标签「预览出现空数据行」说错了。"
        "改成正面断言，防止将来真的把空行当数据。"
    )
    fx["expect"] = {
        "totalRows": 1,
        "valid": 0,
        "error": 1,
    }
    save(p, fx)
    print("1. header-only CSV -> asserts 1 ERROR row, 0 valid")

    # ── 2. fullwidth SMS keeps its defect (money really is lost) ────────
    p, fx = load("sms/sms-E-fullwidth")
    fx["expect"]["knownDefect"] = (
        "全角数字短信漏账。探针实测 entity=null：`２５.００` 全角数字不会变成金额，"
        "整条交易被丢弃。银行短信偶有全角排版，属真实漏记，修法是解析前做全角转半角。"
    )
    save(p, fx)
    print("2. fullwidth SMS -> defect confirmed by probe (entity=null)")

    # ── 3. english notification: rewrite to the real shape, drop marker ─
    p, fx = load("notification/notif-C-english-paid")
    fx["title"] = "英文支付宝通知（真实格式：无 ￥ 前缀，靠英文标签定位金额）"
    fx["notificationTitle"] = "Payment successful"
    fx["text"] = "Debit amount 8.80; Trading partner Tastien"
    fx["note"] = (
        "修复前两处缺口：isPaymentTitle() 白名单只有中文标题；"
        "extractAmountCents 只认 ￥ 和 元，而英文通知用标签定位金额"
        "（Debit amount / Total debit / paid）。两处都补上后本条通过。"
    )
    fx["expect"] = {"isNull": False, "amountCents": 880}
    save(p, fx)
    print("3. english notification -> real shape, marker removed (fixed)")

    # ── 4. new: real Alipay English card, two lines, 3.00 ───────────────
    extra = {
        "id": "notif-A-english-alipay-3-00",
        "chain": "notification",
        "dimension": "A",
        "title": "英文支付宝通知：Total debit 3.00",
        "capturedAtMs": 1795064400000,
        "timezone": "Asia/Shanghai",
        "packageName": "com.eg.android.AlipayGphone",
        "notificationTitle": "Payment successful",
        "text": "Payment method Huabei; Total debit 3.00; Trading partner Tastien",
        "timestampMs": 1795064400000,
        "expect": {"isNull": False, "amountCents": 300},
    }
    out = os.path.join(ROOT, "notification", "notif-A-english-alipay-3-00.json")
    with open(out, "w", encoding="utf-8") as fh:
        json.dump(extra, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    print("4. added notif-A-english-alipay-3-00 (Total debit 3.00 -> 300)")


if __name__ == "__main__":
    main()

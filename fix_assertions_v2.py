#!/usr/bin/env python3
"""Second pass over the golden fixtures.

Two separate problems from run 2:

1. My assertions were still over-specified.
   - `transactionLike` is false ONLY for checkout pages (the interpreter sets
     `transactionLike = pageType != PAGE_CHECKOUT`). Cancelled / failed /
     expired / future-debit pages legitimately keep transactionLike=true and are
     stopped later by NON_FINAL_STATUSES. Asserting transactionLike=false there
     measured the wrong thing.
   - For "must not book" the real safety property is "not AUTO_BOOK". Both
     IGNORE and WAIT_FOR_EVIDENCE satisfy it; demanding one specific path
     over-constrains the policy.

2. Six findings are genuine defects, not assertion mistakes. They stay in the
   suite as `knownDefect` fixtures: the runner reports them separately and fails
   if one silently starts passing (so a fix forces the marker's removal).
"""
import json
import os

BASE = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "android", "app", "src", "test", "resources", "golden", "screenshot",
)
IMP = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "android", "app", "src", "test", "resources", "golden", "import",
)
NOTIF = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "android", "app", "src", "test", "resources", "golden", "notification",
)
SMSD = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "android", "app", "src", "test", "resources", "golden", "sms",
)

# ── 1. assertions that measured the wrong layer ────────────────────────
# Any B fixture except checkout: drop `transactionLike`, switch from a single
# expected action to the real safety property.
DROP_TRANSACTION_LIKE = [
    "shot-B-cancelled", "shot-B-created-pending-pay", "shot-B-expired",
    "shot-B-failed", "shot-B-future-debit", "shot-B-red-packet-unclaimed",
    "shot-B-transfer-pending", "shot-B-coupon-banner",
]
NEVER_AUTO_BOOK = [
    "shot-B-cancelled", "shot-B-created-pending-pay", "shot-B-expired",
    "shot-B-failed", "shot-B-future-debit", "shot-B-red-packet-unclaimed",
    "shot-B-transfer-pending", "shot-B-coupon-banner",
    "shot-B-checkout-alipay", "shot-B-checkout-amount-input",
    "shot-B-own-app-report", "shot-B-own-app-diagnostics", "shot-B-login-notice",
]

# ── 2. genuine defects, kept as failing-but-tracked ────────────────────
KNOWN_DEFECTS = {
    "screenshot/shot-A-wechat-transfer-received": (
        "转账「已被接收 + 转账给某某人」被判成 INCOME，钱明明是我付出去的。"
        "方向反了会让支出变收入，账本净额直接错两倍。"
    ),
    "screenshot/shot-A-alipay-partial-refund": (
        "部分退款页同时产出 2 个草稿（退款 15.00 + 订单 50.00），"
        "一页可能记成两笔。"
    ),
    "screenshot/shot-E-letter-o-amount": (
        "金额里的字母 O 被当成数字 0：`¥8.4O` 解析成 840 分而不是失败。"
        "OCR 常见混淆，会把金额放大 100 倍。"
    ),
    "screenshot/shot-E-only-weekday": (
        "页面只有「周一 20:35」没有日历日期时，解析层编出了一个具体时间戳"
        "（1794832500000），而不是保留采集时间并标 provenance。"
    ),
    "import/imp-B-header-only": (
        "只有表头的 CSV 被算成 1 行，导入预览会显示一条空数据。"
    ),
    "sms/sms-E-fullwidth": (
        "全角数字 `２５.００` 的银行短信解析不出金额，会漏账。"
    ),
}


def patch(folder, fid, mutate):
    path = os.path.join(folder, fid + ".json")
    if not os.path.exists(path):
        print(f"  MISSING {fid}")
        return
    fx = json.load(open(path, encoding="utf-8"))
    mutate(fx, fx["expect"])
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(fx, fh, ensure_ascii=False, indent=2)
        fh.write("\n")


def main():
    for fid in DROP_TRANSACTION_LIKE:
        def m(fx, exp):
            exp.pop("transactionLike", None)
        patch(BASE, fid, m)

    for fid in NEVER_AUTO_BOOK:
        def m(fx, exp):
            exp.pop("action", None)
            exp["neverAutoBook"] = True
        patch(BASE, fid, m)

    for rel, reason in KNOWN_DEFECTS.items():
        chain, fid = rel.split("/")
        folder = {"screenshot": BASE, "import": IMP,
                  "notification": NOTIF, "sms": SMSD}[chain]

        def m(fx, exp, why=reason):
            exp["knownDefect"] = why
        patch(folder, fid, m)

    print("patched fixtures for layer correctness + known-defect tracking")


if __name__ == "__main__":
    main()

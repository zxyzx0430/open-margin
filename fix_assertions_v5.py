#!/usr/bin/env python3
"""Correct fixtures whose knownDefect labels were wrong.

Verified against the code, not against hope:

shot-E-only-weekday
    NOT a defect. eventTimeOf() resolves a weekday to the most recent occurrence
    on or before the capture date — capture was Thu 2026-11-19 13:00, the page
    says 周一 20:35, and it resolved to Mon 2026-11-16 20:35. That is exactly the
    intended "Tuesday seeing 周一 means yesterday" behaviour. Rewritten as a
    positive assertion with the expected instant spelled out.

shot-E-letter-o-amount
    NOT a defect as written. "-¥8.4O" legitimately reads 840 cents because
    ¥8.4 == 840; the regex stops at ".4" and ignores the trailing O. The real
    shape worth testing is an O in a significant digit position, e.g. "¥1O.50"
    (OCR of 10.50) which the regex truncates to 1.00. Replaced with that input
    and asserted at the amount level so the failure states the wrong number.

shot-E-refund-status-unbound
    Keep. 退款到账 does not bind to the amount, completion stays UNKNOWN.

shot-A-wechat-transfer-received
    Keep the fixture but stop asserting direction at parser level, where the
    geometry legitimately says LEFT (counterparty side) while the text says
    转账给. The fixture's own coordinates contradict its story, so it cannot
    prove a parser defect. Downgraded to a documented open question instead of a
    confirmed defect; the assertion now covers what it can prove.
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
    # ── 1. weekday-only: intended behaviour, assert the resolved instant ──
    p, fx = load("screenshot/shot-E-only-weekday")
    fx["id"] = "shot-A-weekday-resolves-to-yesterday"
    fx["dimension"] = "A"
    fx["title"] = "只有「周一 20:35」，采集日是周四：应解为最近的周一"
    fx["note"] = (
        "需求：页面只写星期几时，取「不晚于采集日的最近一个该星期」。"
        "采集日 2026-11-19 周四 13:00，页面写周一 20:35 -> 2026-11-16 周一 20:35。"
        "若采集日是周二，同样落在昨天。"
    )
    fx["expect"] = {
        "drafts": 1,
        "amountCents": 1000,
        "direction": "EXPENSE",
        # 2026-11-16 20:35 Asia/Shanghai
        "eventTimeMs": 1794832500000,
    }
    save(p, fx)
    print("1. weekday-only -> positive assertion on the resolved instant")

    # ── 2. letter O: build the input that actually misreads ──────────────
    p, fx = load("screenshot/shot-E-letter-o-amount")
    fx["id"] = "shot-E-letter-o-significant-digit"
    fx["title"] = "OCR 把 ¥10.50 的 0 读成字母 O"
    blocks = [
        {"text": "微信支付", "left": 40, "top": 90, "right": 300, "bottom": 150},
        {"text": "-¥1O.50", "left": 60, "top": 400, "right": 400, "bottom": 500},
        {"text": "支付成功", "left": 60, "top": 520, "right": 300, "bottom": 580},
    ]
    fx["blocks"] = blocks
    fx["expect"] = {
        "drafts": 0,
        "note": (
            "¥1O.50 是 ¥10.50 的 OCR 误读。当前 CURRENCY_LINE_REGEX 在字母 O 处"
            "截断，读到 1.00 即 100 分，而真实金额是 1050 分。"
            "这条断言 drafts=0（宁可拒绝，不要读错），失败信息会给出实际金额。"
        ),
    }
    save(p, fx)
    print("2. letter-O -> rebuilt around ¥1O.50 (truncates to 1.00)")

    # ── 3. transfer: the fixture contradicts itself, so it cannot prove ───
    p, fx = load("screenshot/shot-A-wechat-transfer-received")
    fx["id"] = "shot-open-wechat-transfer-side"
    fx["dimension"] = "E"
    fx["title"] = "微信转账气泡：文字说「转账给」，坐标却在左侧"
    fx["note"] = (
        "这条不是已证实缺陷。bubbleSideOf 用金额块中心点判左右，本 fixture 的"
        "金额块中心落在页面左侧 (ratio≈0.34) 而文字写「转账给 某某人」——"
        "几何说「对方发来」，文字说「我转出去」，fixture 自相矛盾。"
        "需一张真实转账截图（含真实 OCR 坐标）才能判定生产行为对错。"
        "在此之前只断言与几何无关的部分。"
    )
    fx["expect"] = {
        "drafts": 1,
        "amountCents": 10000,
        "transactionLike": True,
        # Direction intentionally NOT asserted: unresolved until a real
        # screenshot with real OCR coordinates is available.
    }
    save(p, fx)
    print("3. transfer -> direction assertion removed (fixture self-contradicts)")

    # ── 4. partial refund: parser-level fact, policy says ASK_USER ───────
    p, fx = load("screenshot/shot-A-alipay-partial-refund")
    fx["note"] = (
        "探针实测：解析层产出 2 个草稿（退款 1500 分 + 支付 5000 分），"
        "但两条决策都是 ASK_USER，未证明会重复写入账本。"
        "因此本 fixture 断言的是「不得 AUTO_BOOK」，不是「只有 1 个草稿」。"
    )
    fx["expect"] = {
        "drafts": 2,
        "neverAutoBook": True,
        "note": (
            "同页两个候选都存在，但都不自动入账 —— 用户会看到两张待确认卡。"
            "这是既有设计（退款类进 CONFIRM_ONLY_KINDS），不是错账。"
            "待确认卡重复是否构成体验问题，另论。"
        ),
    }
    save(p, fx)
    print("4. partial refund -> asserts neverAutoBook, drops the double-booking claim")


if __name__ == "__main__":
    main()

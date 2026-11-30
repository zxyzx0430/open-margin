#!/usr/bin/env python3
"""Fourth pass: refunds.

Two separate facts, only one of them a defect.

FACT 1 (correct, worth asserting): refunds are in CONFIRM_ONLY_KINDS, so
ScreenshotCapturePolicy always returns ASK_USER for them. That is deliberate — a
reversal auto-booked as ordinary income would be wrong. So the refund fixture
asserts "never auto-book", which passes and guards the rule.

FACT 2 (defect): completionStatus reads UNKNOWN even though the page says
退款到账. The status block is not bound to the refund amount in this layout, and
refund pages then take the ambiguous-completion path that deliberately downgrades
COMPLETED to UNKNOWN. Isolated into its own fixture marked knownDefect so the
amount/direction checks above stay live as regression guards.
"""
import json
import os

BASE = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "android", "app", "src", "test", "resources", "golden", "screenshot",
)


def load(fid):
    path = os.path.join(BASE, fid + ".json")
    with open(path, encoding="utf-8") as fh:
        return path, json.load(fh)


def save(path, fx):
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(fx, fh, ensure_ascii=False, indent=2)
        fh.write("\n")


def main():
    path, fx = load("shot-A-wechat-refund-arrived")
    # What the parser gets right, plus the safety property that always holds.
    fx["expect"] = {
        "drafts": 1,
        "amountCents": 3500,
        "direction": "INCOME",
        "neverAutoBook": True,
    }
    save(path, fx)
    print("refund-arrived -> asserts amount/direction + never auto-book (passes)")

    # Same page, isolating the one thing that is wrong.
    path, fx = load("shot-A-wechat-refund-arrived")
    fx["id"] = "shot-E-refund-status-unbound"
    fx["dimension"] = "E"
    fx["note"] = (
        "Same layout as shot-A-wechat-refund-arrived; isolates the completion "
        "status so the amount/direction checks above stay live."
    )
    fx["expect"] = {
        "completionStatus": "COMPLETED",
        "knownDefect": (
            "退款页「退款到账」这个状态词没有绑定到退款金额上，completionStatus 读成 "
            "UNKNOWN。退款页随后走 ambiguous-completion 分支，把本可确认的 COMPLETED "
            "主动降级成 UNKNOWN。影响：复核卡显示状态不明，用户看不出这笔退款是"
            "已到账还是处理中（退款本身仍需确认，所以不会错记账）。"
        ),
    }
    save(os.path.join(BASE, "shot-E-refund-status-unbound.json"), fx)
    print("shot-E-refund-status-unbound -> new fixture, completionStatus tracked as defect")


if __name__ == "__main__":
    main()

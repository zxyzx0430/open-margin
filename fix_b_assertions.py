#!/usr/bin/env python3
"""Patch the B-group fixtures to assert at the decision layer.

Parsing produces drafts for most "must not book" pages; the decision layer is
what refuses them. Asserting drafts==0 there was the wrong layer and produced
15 phantom failures.
"""
import json
import os

BASE = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "android", "app", "src", "test", "resources", "golden", "screenshot",
)

# fixture id -> action the decision layer must produce, plus optional extra evidence
DECISION = {
    # checkout pages: not a transaction at all -> IGNORE
    "shot-B-checkout-alipay":        {"action": "IGNORE", "transactionLike": False},
    "shot-B-checkout-amount-input":  {"action": "IGNORE", "transactionLike": False},
    # unfinished / cancelled / failed -> WAIT_FOR_EVIDENCE
    "shot-B-created-pending-pay":    {"action": "WAIT_FOR_EVIDENCE"},
    "shot-B-cancelled":              {"action": "WAIT_FOR_EVIDENCE"},
    "shot-B-expired":                {"action": "WAIT_FOR_EVIDENCE"},
    "shot-B-failed":                 {"action": "WAIT_FOR_EVIDENCE"},
    "shot-B-transfer-pending":       {"action": "WAIT_FOR_EVIDENCE"},
    # future debit pages describe money that has not moved
    "shot-B-future-debit":           {"action": "WAIT_FOR_EVIDENCE"},
    # red packet / coupon: not a payment
    "shot-B-red-packet-unclaimed":   {"action": "IGNORE"},
    "shot-B-coupon-banner":          {"action": "IGNORE"},
    # own app pages and security notices: not transactions
    "shot-B-own-app-report":         {"action": "IGNORE"},
    "shot-B-own-app-diagnostics":    {"action": "IGNORE"},
    "shot-B-login-notice":           {"action": "IGNORE"},
    # status word only in help text -> completion unknown -> ask, never auto-book
    "shot-B-status-in-help":         {"action": "ASK_USER"},
}

# A-group: pages that must reach AUTO_BOOK with auto allowed
AUTO = {
    "shot-A-wechat-detail-basic":        {"action": "AUTO_BOOK"},
    "shot-A-alipay-detail-basic":        {"action": "AUTO_BOOK"},
    "shot-A-alipay-income":              {"action": "AUTO_BOOK"},
    "shot-A-wechat-autopay":             {"action": "AUTO_BOOK"},
    "shot-A-alipay-english-success":     {"action": "AUTO_BOOK"},
    "shot-A-wechat-thousand-sep":        {"action": "AUTO_BOOK"},
}


def main():
    changed = []
    for fid, decision in {**DECISION, **AUTO}.items():
        path = os.path.join(BASE, fid + ".json")
        if not os.path.exists(path):
            print(f"MISSING {fid}")
            continue
        fx = json.load(open(path, encoding="utf-8"))
        exp = fx["expect"]
        # drafts==0 is a parsing claim; drop it when the fixture is really
        # asserting a booking decision.
        if decision["action"] != "AUTO_BOOK":
            exp.pop("drafts", None)
        for k, v in decision.items():
            exp[k] = v
        json.dump(fx, open(path, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
        open(path, "a", encoding="utf-8").write("\n")
        changed.append(fid)

    print(f"patched {len(changed)} fixtures to decision-layer assertions")
    for c in changed:
        print("  " + c)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Generate 100 golden fixtures for Open Margin.

Chains covered here are the ones testable WITHOUT a device:
screenshot / notification / sms / voice / accessibility / import.

Coordinates are 1080x2400 phone-screen scale. Status words sit in the SAME
card as the amount, because ScreenshotPageInterpreter keys completion off
proximity (MIN_STATUS_HORIZONTAL_GAP).
"""
import json
import os

OUT = os.path.abspath(
    os.path.join(os.path.dirname(__file__), "android", "app", "src", "test", "resources", "golden")
)
CAPTURED = 1795064400000  # 2026-11-19T09:00:00Z
TZ = "Asia/Shanghai"


def blk(text, left, top, right, bottom):
    return {"text": text, "left": left, "top": top, "right": right, "bottom": bottom}


def fx(fid, chain, dim, title, expect, **payload):
    d = {"id": fid, "chain": chain, "dimension": dim, "title": title,
         "capturedAtMs": CAPTURED, "timezone": TZ}
    d.update(payload)
    d["expect"] = expect
    return d


def shot(fid, dim, title, blocks, expect):
    return fx(fid, "screenshot", dim, title, expect, blocks=blocks)


def notif(fid, dim, title, pkg, ntitle, text, expect):
    return fx(fid, "notification", dim, title, expect,
              packageName=pkg, notificationTitle=ntitle, text=text, timestampMs=CAPTURED)


def sms(fid, dim, title, sender, body, expect):
    return fx(fid, "sms", dim, title, expect,
              sender=sender, body=body, timestampMs=CAPTURED)


def voice(fid, dim, title, text, expect):
    return fx(fid, "voice", dim, title, expect, text=text, nowMs=CAPTURED)


def a11y(fid, dim, title, pkg, root, expect):
    return fx(fid, "accessibility", dim, title, expect,
              packageName=pkg, root=root)


def imp(fid, dim, title, filename, text, expect):
    return fx(fid, "import", dim, title, expect, fileName=filename, content=text)


def node(text, top, left=40, right=1040, height=60, children=None, **kw):
    n = {"text": text, "contentDesc": "", "windowId": 1,
         "bounds": {"left": left, "top": top, "right": right, "bottom": top + height}}
    if children:
        n["children"] = children
    n.update(kw)
    return n


FIXTURES = []

# ═══════════════════════════════════════════════════════════
# SCREENSHOT — A 该记的 (14)
# ═══════════════════════════════════════════════════════════
FIXTURES += [
    shot("shot-A-wechat-detail-basic", "A", "微信账单详情单笔支出",
         [blk("微信支付", 40, 90, 300, 150), blk("账单详情", 400, 90, 680, 150),
          blk("-¥20.00", 60, 400, 400, 500), blk("支付成功", 60, 520, 300, 580),
          blk("付款给 某某便利店", 60, 640, 700, 700),
          blk("支付方式 零钱", 60, 900, 600, 960),
          blk("账单详情 >", 60, 1100, 400, 1160)],
         {"pageType": "SUCCESS_PAGE", "transactionLike": True, "drafts": 1,
          "amountCents": 2000, "direction": "EXPENSE"}),

    shot("shot-A-alipay-detail-basic", "A", "支付宝账单详情带订单号",
         [blk("支付宝", 40, 90, 240, 150), blk("账单详情", 400, 90, 680, 150),
          blk("交易成功", 40, 300, 300, 360), blk("-¥128.50", 60, 420, 420, 520),
          blk("某某超市", 60, 660, 500, 720),
          blk("付款方式", 60, 900, 300, 960), blk("花呗", 700, 900, 900, 960),
          blk("订单号", 60, 1020, 260, 1080),
          blk("2026111922001234567890", 400, 1020, 1000, 1080)],
         {"pageType": "SUCCESS_PAGE", "transactionLike": True, "drafts": 1,
          "amountCents": 12850, "direction": "EXPENSE"}),

    shot("shot-A-alipay-income", "A", "支付宝收款成功收入方向",
         [blk("支付宝", 40, 90, 240, 150), blk("收款成功", 40, 300, 300, 360),
          blk("+¥66.00", 60, 420, 420, 520), blk("来自 某某商户", 60, 660, 600, 720)],
         {"pageType": "SUCCESS_PAGE", "transactionLike": True, "drafts": 1,
          "amountCents": 6600, "direction": "INCOME"}),

    shot("shot-A-wechat-transfer-received", "A", "微信转账已被接收支出",
         [blk("微信支付", 40, 90, 300, 150), blk("-¥100.00", 60, 400, 400, 500),
          blk("已被接收", 60, 520, 300, 580), blk("转账给 某某人", 60, 640, 600, 700)],
         {"pageType": "SUCCESS_PAGE", "transactionLike": True, "drafts": 1,
          "amountCents": 10000, "direction": "EXPENSE"}),

    shot("shot-A-wechat-refund-arrived", "A", "微信退款到账收入",
         [blk("微信支付", 40, 90, 300, 150), blk("退款到账", 40, 300, 300, 360),
          blk("+¥35.00", 60, 420, 400, 520), blk("退款金额", 60, 640, 300, 700),
          blk("¥35.00", 700, 640, 900, 700)],
         {"pageType": "SUCCESS_PAGE", "transactionLike": True, "drafts": 1,
          "amountCents": 3500, "direction": "INCOME"}),

    shot("shot-A-wechat-autopay", "A", "自动扣款成功订阅续费",
         [blk("微信支付", 40, 90, 300, 150), blk("-¥25.00", 60, 400, 400, 500),
          blk("自动扣款成功", 60, 520, 400, 580), blk("某某会员", 60, 640, 500, 700)],
         {"pageType": "SUCCESS_PAGE", "transactionLike": True, "drafts": 1,
          "amountCents": 2500, "direction": "EXPENSE"}),

    shot("shot-A-wechat-wallet-out", "A", "零钱明细带符号金额行",
         [blk("微信支付", 40, 90, 300, 150), blk("零钱明细", 400, 90, 700, 150),
          blk("-18.00", 60, 400, 300, 460), blk("某某奶茶店", 400, 400, 900, 460),
          blk("11-19 14:32", 400, 480, 900, 530)],
         {"transactionLike": True, "drafts": 1, "amountCents": 1800}),

    shot("shot-A-wechat-message-stream", "A", "微信支付消息流两张卡独立金额",
         [blk("微信支付", 40, 90, 300, 150),
          blk("我的账单", 60, 2260, 260, 2320), blk("支付服务", 420, 2260, 620, 2320),
          blk("-¥12.00", 60, 400, 340, 470), blk("某某面包店", 60, 490, 500, 550),
          blk("账单详情 >", 60, 570, 400, 630),
          blk("-¥45.80", 60, 800, 340, 870), blk("某某快餐", 60, 890, 500, 950),
          blk("账单详情 >", 60, 970, 400, 1030)],
         {"transactionLike": True, "drafts": 2, "amounts": [1200, 4580]}),

    shot("shot-A-alipay-bill-row", "A", "账单列表单行带详情页脚",
         [blk("支付宝", 40, 90, 240, 150), blk("-¥9.90", 60, 400, 340, 470),
          blk("某某早餐店", 60, 500, 600, 560),
          blk("账单详情 >", 60, 600, 400, 660)],
         {"transactionLike": True, "drafts": 1, "amountCents": 990}),

    shot("shot-A-wechat-thousand-sep", "A", "金额带千分位逗号",
         [blk("微信支付", 40, 90, 300, 150), blk("-¥1,234.56", 60, 400, 460, 500),
          blk("支付成功", 60, 520, 300, 580), blk("某某电器", 60, 640, 500, 700)],
         {"transactionLike": True, "drafts": 1, "amountCents": 123456}),

    shot("shot-A-alipay-partial-refund", "A", "部分退款到账只记退款金额",
         [blk("支付宝", 40, 90, 240, 150), blk("退款到账", 40, 300, 300, 360),
          blk("+¥15.00", 60, 420, 400, 520), blk("退款金额", 60, 640, 300, 700),
          blk("¥15.00", 700, 640, 900, 700), blk("订单金额", 60, 760, 300, 820),
          blk("¥50.00", 700, 760, 900, 820)],
         {"transactionLike": True, "drafts": 1, "amountCents": 1500,
          "direction": "INCOME"}),

    shot("shot-A-wechat-counterparty-received", "A", "对方已收款付款方是支出",
         [blk("微信支付", 40, 90, 300, 150), blk("-¥200.00", 60, 400, 420, 500),
          blk("对方已收款", 60, 520, 340, 580), blk("转账给 某某人", 60, 640, 600, 700)],
         {"transactionLike": True, "drafts": 1, "amountCents": 20000,
          "direction": "EXPENSE"}),

    shot("shot-A-alipay-english-success", "A", "英文支付成功页",
         [blk("Alipay", 40, 90, 240, 150),
          blk("Payment successful", 40, 300, 500, 360),
          blk("-¥88.00", 60, 420, 400, 520),
          blk("Payment method", 60, 900, 340, 960),
          blk("Balance", 700, 900, 900, 960)],
         {"pageType": "SUCCESS_PAGE", "transactionLike": True, "drafts": 1,
          "amountCents": 8800}),

    shot("shot-A-wechat-one-cent", "A", "金额 0.01 分毫不差",
         [blk("微信支付", 40, 90, 300, 150), blk("-¥0.01", 60, 400, 340, 500),
          blk("支付成功", 60, 520, 300, 580), blk("某某测试店", 60, 640, 500, 700)],
         {"transactionLike": True, "drafts": 1, "amountCents": 1}),
]

# ═══════════════════════════════════════════════════════════
# SCREENSHOT — B 不该记的 (14)
# ═══════════════════════════════════════════════════════════
FIXTURES += [
    shot("shot-B-checkout-alipay", "B", "收银台确认付款页钱还没付",
         [blk("支付宝", 40, 90, 240, 150), blk("¥128.00", 60, 500, 420, 620),
          blk("某某商店", 60, 660, 500, 720),
          blk("确认付款", 340, 2200, 740, 2280)],
         {"pageType": "CHECKOUT_PAGE", "transactionLike": False, "drafts": 0}),

    shot("shot-B-checkout-amount-input", "B", "微信输入金额页转账前",
         [blk("微信支付", 40, 90, 300, 150),
          blk("请输入金额", 60, 400, 400, 460),
          blk("¥0.00", 60, 520, 400, 640)],
         {"pageType": "CHECKOUT_PAGE", "transactionLike": False, "drafts": 0}),

    shot("shot-B-created-pending-pay", "B", "待支付订单已创建未扣款",
         [blk("支付宝", 40, 90, 240, 150), blk("¥58.00", 60, 500, 420, 620),
          blk("待付款", 60, 660, 300, 720), blk("某某商店", 60, 780, 500, 840)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-cancelled", "B", "交易已关闭",
         [blk("支付宝", 40, 90, 240, 150), blk("¥58.00", 60, 500, 420, 620),
          blk("已关闭", 60, 660, 300, 720), blk("某某商店", 60, 780, 500, 840)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-failed", "B", "支付失败",
         [blk("微信支付", 40, 90, 300, 150), blk("-¥58.00", 60, 400, 400, 500),
          blk("支付失败", 60, 520, 300, 580), blk("某某商店", 60, 640, 500, 700)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-expired", "B", "订单已过期",
         [blk("支付宝", 40, 90, 240, 150), blk("¥38.00", 60, 500, 420, 620),
          blk("已过期", 60, 660, 300, 720)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-red-packet-unclaimed", "B", "红包未领取有金额但不是扣款",
         [blk("微信支付", 40, 90, 300, 150), blk("¥14.00", 60, 500, 380, 620),
          blk("待领取", 60, 660, 300, 720), blk("点击领取", 60, 780, 340, 840)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-coupon-banner", "B", "优惠券面额不是交易",
         [blk("微信支付", 40, 90, 300, 150), blk("¥20.00", 60, 500, 380, 620),
          blk("满减券", 60, 660, 300, 720), blk("今晚失效", 60, 780, 340, 840)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-own-app-report", "B", "清衡自己的记账日报界面",
         [blk("账单", 60, 100, 200, 160), blk("统计", 300, 100, 440, 160),
          blk("预算", 540, 100, 680, 160),
          blk("本月支出", 60, 400, 400, 470), blk("¥1,234.00", 60, 500, 500, 620),
          blk("本月收入", 60, 700, 400, 770)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-own-app-diagnostics", "B", "清衡诊断日志界面",
         [blk("账单诊断日志", 60, 100, 500, 170), blk("数据与同步", 60, 300, 400, 360),
          blk("原图留证", 60, 400, 400, 460), blk("¥12.00", 60, 600, 340, 680)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-login-notice", "B", "异地登录安全提醒",
         [blk("微信团队", 40, 90, 300, 150), blk("异地登录", 40, 300, 300, 360),
          blk("您的账号于新设备登录", 60, 420, 900, 480)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-future-debit", "B", "先用后付订单已生成未扣款",
         [blk("微信支付", 40, 90, 300, 150), blk("先用后付", 40, 300, 300, 360),
          blk("订单已生成", 60, 420, 340, 480), blk("预计扣费", 60, 540, 300, 600),
          blk("¥36.00", 60, 660, 340, 760)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-transfer-pending", "B", "转账待对方接收钱可能退回",
         [blk("微信支付", 40, 90, 300, 150), blk("-¥100.00", 60, 400, 400, 500),
          blk("等待对方确认", 60, 520, 380, 580),
          blk("转账给 某某人", 60, 640, 600, 700)],
         {"transactionLike": False, "drafts": 0}),

    shot("shot-B-status-in-help", "B", "状态词只在帮助文案里不算完成",
         [blk("支付宝", 40, 90, 240, 150), blk("-¥20.00", 60, 420, 400, 520),
          blk("付款给 某某商店", 60, 660, 700, 720),
          blk("支付成功但对方未收到？", 60, 1900, 800, 1960)],
         {"drafts": 1, "completionStatus": "UNKNOWN"}),
]

# ═══════════════════════════════════════════════════════════
# SCREENSHOT — C 多笔 (6)
# ═══════════════════════════════════════════════════════════
FIXTURES += [
    shot("shot-C-three-cards", "C", "三张卡片三个独立金额",
         [blk("微信支付", 40, 90, 300, 150),
          blk("我的账单", 60, 2260, 260, 2320), blk("支付服务", 420, 2260, 620, 2320),
          blk("-¥10.00", 60, 400, 340, 470), blk("A 店", 60, 490, 400, 550),
          blk("账单详情 >", 60, 570, 400, 630),
          blk("-¥22.00", 60, 800, 340, 870), blk("B 店", 60, 890, 400, 950),
          blk("账单详情 >", 60, 970, 400, 1030),
          blk("-¥33.00", 60, 1200, 340, 1270), blk("C 店", 60, 1290, 400, 1350),
          blk("账单详情 >", 60, 1370, 400, 1430)],
         {"transactionLike": True, "drafts": 3, "amounts": [1000, 2200, 3300]}),

    shot("shot-C-same-amount-twice", "C", "同页两笔同额不能串成一笔",
         [blk("微信支付", 40, 90, 300, 150),
          blk("我的账单", 60, 2260, 260, 2320), blk("支付服务", 420, 2260, 620, 2320),
          blk("-¥20.00", 60, 400, 340, 470), blk("A 店", 60, 490, 400, 550),
          blk("账单详情 >", 60, 570, 400, 630),
          blk("-¥20.00", 60, 800, 340, 870), blk("B 店", 60, 890, 400, 950),
          blk("账单详情 >", 60, 970, 400, 1030)],
         {"transactionLike": True, "drafts": 2, "amounts": [2000, 2000]}),

    shot("shot-C-time-divider", "C", "卡片之间有时间分隔条",
         [blk("微信支付", 40, 90, 300, 150),
          blk("我的账单", 60, 2260, 260, 2320), blk("支付服务", 420, 2260, 620, 2320),
          blk("今天", 60, 300, 200, 350),
          blk("-¥12.00", 60, 400, 340, 470), blk("A 店", 60, 490, 400, 550),
          blk("账单详情 >", 60, 570, 400, 630),
          blk("昨天 20:15", 60, 700, 300, 750),
          blk("-¥45.80", 60, 800, 340, 870), blk("B 店", 60, 890, 400, 950),
          blk("账单详情 >", 60, 970, 400, 1030)],
         {"transactionLike": True, "drafts": 2, "amounts": [1200, 4580]}),

    shot("shot-C-clipped-card", "C", "第一张卡被裁掉上半",
         [blk("微信支付", 40, 90, 300, 150),
          blk("我的账单", 60, 2260, 260, 2320), blk("支付服务", 420, 2260, 620, 2320),
          blk("账单详情 >", 60, 200, 400, 260),
          blk("-¥66.00", 60, 400, 340, 470), blk("某某商店", 60, 490, 500, 550),
          blk("账单详情 >", 60, 570, 400, 630)],
         {"transactionLike": True, "drafts": 1, "amounts": [6600]}),

    shot("shot-C-refund-plus-payment", "C", "同页一笔退款加一笔支付",
         [blk("微信支付", 40, 90, 300, 150),
          blk("我的账单", 60, 2260, 260, 2320), blk("支付服务", 420, 2260, 620, 2320),
          blk("-¥50.00", 60, 400, 340, 470), blk("支付成功", 60, 490, 300, 550),
          blk("A 店", 60, 570, 400, 630),
          blk("+¥50.00", 60, 800, 340, 870), blk("退款到账", 60, 890, 300, 950),
          blk("A 店", 60, 970, 400, 1030)],
         {"transactionLike": True, "drafts": 2,
          "directions": ["EXPENSE", "INCOME"]}),

    shot("shot-C-list-page", "C", "账单列表页归导入流不直接入账",
         [blk("支付宝", 40, 90, 240, 150), blk("全部账单", 400, 90, 700, 150),
          blk("-¥9.90", 60, 400, 340, 470), blk("某某早餐", 60, 490, 500, 550),
          blk("-¥18.00", 60, 620, 340, 690), blk("某某奶茶", 60, 710, 500, 770)],
         {"pageType": "BILL_LIST", "transactionLike": False, "drafts": 0}),
]

# ═══════════════════════════════════════════════════════════
# SCREENSHOT — E 边界 (4)
# ═══════════════════════════════════════════════════════════
FIXTURES += [
    shot("shot-E-fullwidth-yen", "E", "全角￥与半角¥混用",
         [blk("支付宝", 40, 90, 240, 150), blk("交易成功", 40, 300, 300, 360),
          blk("￥66.60", 60, 420, 400, 520), blk("付款方式 花呗", 60, 900, 500, 960),
          blk("7.50", 760, 900, 900, 960)],
         {"transactionLike": True, "drafts": 1, "amountCents": 6660}),

    shot("shot-E-no-minus-sign", "E", "无符号裸金额列表行风格",
         [blk("支付宝", 40, 90, 240, 150), blk("20.00", 60, 400, 340, 470),
          blk("某某商店", 60, 490, 500, 550),
          blk("账单详情 >", 60, 570, 400, 630)],
         {"transactionLike": True, "drafts": 1, "amountCents": 2000}),

    shot("shot-E-letter-o-amount", "E", "磨损小字 ¥8.4O 不应记成 8.40",
         [blk("微信支付", 40, 90, 300, 150), blk("-¥8.4O", 60, 400, 340, 500),
          blk("支付成功", 60, 520, 300, 580)],
         {"drafts": 0}),

    shot("shot-E-only-weekday", "E", "只有周一时间没有日历日期",
         [blk("微信支付", 40, 90, 300, 150), blk("-¥10.00", 60, 400, 340, 470),
          blk("某某店", 60, 490, 400, 550), blk("周一 20:35", 60, 570, 400, 630),
          blk("账单详情 >", 60, 650, 400, 710)],
         {"transactionLike": True, "drafts": 1, "amountCents": 1000,
          "timeSourceNotFabricated": True}),
]

# ═══════════════════════════════════════════════════════════
# NOTIFICATION (16)
# ═══════════════════════════════════════════════════════════
FIXTURES += [
    notif("notif-A-alipay-receive", "A", "支付宝个人收款",
          "com.eg.android.AlipayGphone", "支付宝支付",
          "成功收款 1.00 元。享免费提现等更多专属服务",
          {"isNull": False, "amountCents": 100, "direction": "INCOME"}),

    notif("notif-A-alipay-paid", "A", "支付宝付款成功带商户",
          "com.eg.android.AlipayGphone", "付款成功",
          "付款成功￥3.00 (AB)某某便利店",
          {"isNull": False, "amountCents": 300, "direction": "EXPENSE"}),

    notif("notif-A-wechat-paid", "A", "微信主动付款",
          "com.tencent.mm", "微信支付", "向 某某麦当劳 付款 12.30 元",
          {"isNull": False, "amountCents": 1230, "direction": "EXPENSE"}),

    notif("notif-A-wechat-pay-you", "A", "微信收到他人付款",
          "com.tencent.mm", "微信支付", "向你付款 100.00 元",
          {"isNull": False, "amountCents": 10000, "direction": "INCOME"}),

    notif("notif-A-wechat-received", "A", "微信收到转账",
          "com.tencent.mm", "微信支付", "收到 某某人 的转账 100.00 元",
          {"isNull": False, "amountCents": 10000, "direction": "INCOME"}),

    notif("notif-A-alipay-refund", "A", "支付宝退款到账",
          "com.eg.android.AlipayGphone", "支付宝", "收到退款 15.00 元",
          {"isNull": False, "amountCents": 1500, "direction": "INCOME"}),

    notif("notif-A-autopay", "A", "自动扣款成功",
          "com.tencent.mm", "扣款通知", "自动扣款成功 25.00 元",
          {"isNull": False, "amountCents": 2500, "direction": "EXPENSE"}),

    notif("notif-B-red-packet", "B", "红包文案带金额不是扣款",
          "com.tencent.mm", "微信支付", "14元红包今晚失效，点击领取",
          {"isNull": True}),

    notif("notif-B-coupon", "B", "优惠券通知",
          "com.eg.android.AlipayGphone", "支付宝", "您有一张 20 元优惠券待领取",
          {"isNull": True}),

    notif("notif-B-verify-code", "B", "验证码不是交易",
          "com.tencent.mm", "微信支付", "验证码 123456，请勿泄露",
          {"isNull": True}),

    notif("notif-B-wrong-package", "B", "非白名单包名必须零处理",
          "com.example.other", "付款成功", "付款成功￥9.90",
          {"isNull": True}),

    notif("notif-B-chat-message", "B", "聊天消息不是支付通知",
          "com.tencent.mm", "某某人", "支付成功 ¥12.30",
          {"isNull": True}),

    notif("notif-C-group-summary", "C", "群组摘要不能当一笔",
          "com.tencent.mm", "微信支付", "[3条] 付款成功 ¥12.30",
          {"isNull": True}),

    notif("notif-C-english-paid", "E", "英文已付款通知",
          "com.eg.android.AlipayGphone", "Payment successful", "paid 8.80 CNY",
          {"isNull": False, "amountCents": 880}),

    notif("notif-E-thousand-sep", "E", "千分位金额",
          "com.tencent.mm", "微信支付", "向 某某电器 付款 1,234.56 元",
          {"isNull": False, "amountCents": 123456}),

    notif("notif-E-long-text", "E", "超长正文仍能解析金额",
          "com.eg.android.AlipayGphone", "付款成功",
          "付款成功￥66.00 " + "备注" * 60,
          {"isNull": False, "amountCents": 6600}),
]

# ═══════════════════════════════════════════════════════════
# SMS (14)
# ═══════════════════════════════════════════════════════════
FIXTURES += [
    sms("sms-A-icbc-consume", "A", "工行信用卡消费", "95588",
        "【工商银行】您尾号1234的工银信用卡，于06月15日18:30消费人民币25.00元，余额1234.56元",
        {"isNull": False, "amountCents": 2500, "direction": "EXPENSE"}),

    sms("sms-A-cmb-consume", "A", "招行一卡通消费", "95555",
        "【招商银行】您尾号1234招行一卡通06月15日15:20消费人民币25.00元",
        {"isNull": False, "amountCents": 2500, "direction": "EXPENSE"}),

    sms("sms-A-ccb-salary", "A", "建行工资到账", "95533",
        "【建设银行】您尾号5678账户12月25日 工资到账人民币 8000.00元",
        {"isNull": False, "amountCents": 800000, "direction": "INCOME"}),

    sms("sms-A-boc-transfer", "A", "中行转入", "95566",
        "【中国银行】您尾号9876账户 06月15日 转入人民币 500.00元",
        {"isNull": False, "amountCents": 50000, "direction": "INCOME"}),

    sms("sms-A-abc-consume", "A", "农行消费", "95599",
        "【农业银行】您尾号1111账户06月15日09:12消费人民币38.50元",
        {"isNull": False, "amountCents": 3850, "direction": "EXPENSE"}),

    sms("sms-A-bocom-consume", "A", "交行消费", "95559",
        "【交通银行】您尾号2222账户06月15日10:00消费人民币12.00元",
        {"isNull": False, "amountCents": 1200, "direction": "EXPENSE"}),

    sms("sms-A-psbc-consume", "A", "邮储消费", "95580",
        "【邮政储蓄银行】您尾号3333账户06月15日11:30消费人民币9.90元",
        {"isNull": False, "amountCents": 990, "direction": "EXPENSE"}),

    sms("sms-B-verify-code", "B", "验证码短信不是交易", "95588",
        "【工商银行】您的验证码是 123456，请勿泄露",
        {"isNull": True}),

    sms("sms-B-marketing", "B", "营销短信带金额", "95555",
        "【招商银行】最高可借 50000 元，点击申请",
        {"isNull": True}),

    sms("sms-B-not-a-bank", "B", "非银行发送方", "10690000",
        "您的订单已发货，金额 99.00 元",
        {"isNull": True}),

    sms("sms-E-thousand-sep", "E", "千分位金额", "95588",
        "【工商银行】您尾号1234账户06月15日消费人民币1,234.56元",
        {"isNull": False, "amountCents": 123456}),

    sms("sms-E-short-name", "E", "银行简称工行", "95588",
        "【工行】您尾号1234账户06月15日消费人民币25.00元",
        {"isNull": False, "amountCents": 2500}),

    sms("sms-E-no-year", "E", "无年份日期", "95533",
        "【建设银行】您尾号5678账户 06月15日 消费人民币 66.00元",
        {"isNull": False, "amountCents": 6600}),

    sms("sms-E-fullwidth", "E", "全角数字金额", "95588",
        "【工商银行】您尾号1234账户06月15日消费人民币２５.００元",
        {"isNull": False, "amountCents": 2500}),
]

# ═══════════════════════════════════════════════════════════
# VOICE (16)
# ═══════════════════════════════════════════════════════════
FIXTURES += [
    voice("voice-A-cn-basic", "A", "十八块五", "十八块五",
          {"amountCents": 1850, "type": "EXPENSE"}),
    voice("voice-A-cn-decimals", "A", "三十六块零五", "三十六块零五",
          {"amountCents": 3605, "type": "EXPENSE"}),
    voice("voice-A-cn-short", "A", "一百二等于120元", "一百二",
          {"amountCents": 12000, "type": "EXPENSE"}),
    voice("voice-A-cn-large", "A", "一万二等于12000元", "一万二",
          {"amountCents": 1200000, "type": "EXPENSE"}),
    voice("voice-A-arabic", "A", "阿拉伯写法36.5", "36.5",
          {"amountCents": 3650, "type": "EXPENSE"}),
    voice("voice-A-with-merchant", "A", "带商户名", "在麦当劳花了36块5",
          {"amountCents": 3650, "type": "EXPENSE"}),
    voice("voice-A-income", "A", "工资收入", "工资8000",
          {"amountCents": 800000, "type": "INCOME"}),
    voice("voice-A-yuan-jiao", "A", "18元5角", "18元5角",
          {"amountCents": 1850, "type": "EXPENSE"}),

    voice("voice-B-quantity-baozi", "B", "两个包子数量词不是金额", "两个包子",
          {"amountCents": None}),
    voice("voice-B-quantity-coffee", "B", "三杯咖啡数量词不是金额", "三杯咖啡",
          {"amountCents": None}),
    voice("voice-B-no-amount", "B", "没有金额", "今天去超市买东西了",
          {"amountCents": None}),
    voice("voice-B-discount", "B", "打了八折不是金额", "打了八折",
          {"amountCents": None}),
    voice("voice-B-people", "B", "四个人不是金额", "四个人去吃饭",
          {"amountCents": None}),

    voice("voice-C-multi-amount", "C", "一句话两个金额取第一个",
          "买了两个包子花了10块又买了杯咖啡25块",
          {"amountCents": 1000, "warningsContain": ["MULTI_AMOUNT"]}),

    voice("voice-E-approx", "E", "三十多是近似金额", "三十多块",
          {"amountCentsNot": None, "warningsContain": ["AMOUNT_APPROXIMATE"]}),

    voice("voice-E-tod-label", "E", "只有时段没有钟点", "昨天晚上吃饭花了50",
          {"amountCents": 5000, "preciseTime": False}),
]

# ═══════════════════════════════════════════════════════════
# ACCESSIBILITY (8)
# ═══════════════════════════════════════════════════════════
FIXTURES += [
    a11y("a11y-A-wechat-transfer", "A", "微信转账页节点树",
         "com.tencent.mm",
         node("", 0, children=[
             node("微信支付", 90), node("转账", 300),
             node("-¥100.00", 400), node("已被接收", 520),
             node("转账给 某某人", 640)]),
         {"isNotEmpty": True}),

    a11y("a11y-B-list-page", "B", "微信流水列表页不应被当成单笔",
         "com.tencent.mm",
         node("", 0, children=[
             node("微信支付", 90), node("全部账单", 90, left=400),
             node("-¥9.90", 400), node("某某早餐", 490),
             node("-¥18.00", 620), node("某某奶茶", 710)]),
         {"isEmpty": True}),

    a11y("a11y-B-chat-page", "B", "聊天记录页不是交易页",
         "com.tencent.mm",
         node("", 0, children=[
             node("某某人", 90), node("在吗", 300),
             node("我上次给你转了 100", 400)]),
         {"isEmpty": True}),

    a11y("a11y-B-wrong-package", "B", "非微信包名必须返回空",
         "com.example.other",
         node("", 0, children=[node("转账", 100), node("-¥50.00", 200)]),
         {"isEmpty": True}),

    a11y("a11y-B-promo-page", "B", "优惠活动页不是交易",
         "com.eg.android.AlipayGphone",
         node("", 0, children=[
             node("支付宝", 90), node("满减活动", 300),
             node("¥20.00", 400), node("立即领取", 500)]),
         {"isEmpty": True}),

    a11y("a11y-C-multi-card", "C", "一页多张卡片各自独立",
         "com.tencent.mm",
         node("", 0, children=[
             node("转账", 100), node("-¥20.00", 200), node("已被接收", 300),
             node("转账", 600), node("-¥30.00", 700), node("已被接收", 800)]),
         {"isNotEmpty": True}),

    a11y("a11y-E-no-content-desc", "E", "contentDesc 代替 text",
         "com.tencent.mm",
         node("", 0, children=[
             {"text": "", "contentDesc": "转账", "windowId": 1,
              "bounds": {"left": 0, "top": 100, "right": 1080, "bottom": 160}},
             {"text": "", "contentDesc": "-¥88.00", "windowId": 1,
              "bounds": {"left": 0, "top": 200, "right": 1080, "bottom": 280}}]),
         {"isNotEmpty": True}),

    a11y("a11y-E-no-bounds", "E", "节点无 bounds 时不应崩溃",
         "com.tencent.mm",
         node("", 0, children=[
             {"text": "转账", "contentDesc": "", "windowId": 1},
             {"text": "-¥12.00", "contentDesc": "", "windowId": 1}]),
         {"mustNotCrash": True}),
]

# ═══════════════════════════════════════════════════════════
# IMPORT (8)
# ═══════════════════════════════════════════════════════════
OPM_CSV = (
    "时间,类型,金额（元）,分类,商户,账户,来源,备注\n"
    "2026-11-19 14:32,支出,18.50,餐饮,某某奶茶,微信,微信,\n"
    "2026-11-19 09:10,收入,8000.00,工资,某某公司,银行卡,手动,月薪\n"
)

WECHAT_CSV = (
    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号\n"
    "2026-11-19 14:32:10,商户消费,某某奶茶,奶茶,支出,¥18.50,零钱,支付成功,4200001234202611191234567890\n"
    "2026-11-19 09:10:00,转账,某某人,,收入,¥100.00,零钱,已存入零钱,1000050001202611191234567890\n"
)

ALIPAY_CSV = (
    "交易号,商家订单号,交易创建时间,付款时间,最近修改时间,交易来源地,类型,交易对方,商品名称,金额（元）,收/支,交易状态\n"
    "2026111922001234567890,T200P123,2026-11-19 14:32:10,2026-11-19 14:32:15,,其他,即时到账交易,某某超市,日用品,128.50,支出,交易成功\n"
)

FIXTURES += [
    imp("imp-A-open-margin-roundtrip", "A", "清衡自己导出的 CSV 往返",
        "open-margin-20261119.csv", OPM_CSV,
        {"totalRows": 2, "valid": 2, "duplicate": 0, "error": 0}),

    imp("imp-A-wechat-export", "A", "微信导出 CSV",
        "wechat-20261119.csv", WECHAT_CSV,
        {"totalRows": 2, "valid": 2, "duplicate": 0, "error": 0}),

    imp("imp-A-alipay-export", "A", "支付宝导出 CSV",
        "alipay-20261119.csv", ALIPAY_CSV,
        {"totalRows": 1, "valid": 1, "duplicate": 0, "error": 0}),

    imp("imp-B-header-only", "B", "只有表头没有数据",
        "empty.csv",
        "时间,类型,金额（元）,分类,商户,账户,来源,备注\n",
        {"totalRows": 0, "valid": 0}),

    imp("imp-C-duplicate-rows", "C", "同文件内重复行标 DUPLICATE",
        "dup.csv",
        "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号\n"
        "2026-11-19 14:32:10,商户消费,某某奶茶,奶茶,支出,¥18.50,零钱,支付成功,4200001111111111\n"
        "2026-11-19 14:32:10,商户消费,某某奶茶,奶茶,支出,¥18.50,零钱,支付成功,4200001111111111\n",
        {"totalRows": 2, "valid": 1, "duplicate": 1}),

    imp("imp-E-quoted-comma", "E", "字段内含逗号的 RFC4180 转义",
        "quoted.csv",
        "时间,类型,金额（元）,分类,商户,账户,来源,备注\n"
        '2026-11-19 14:32,支出,18.50,餐饮,"某某店,分店",微信,微信,"含逗号,的备注"\n',
        {"totalRows": 1, "valid": 1}),

    imp("imp-E-missing-columns", "E", "缺列的文件应报错不崩",
        "broken.csv",
        "时间,类型\n2026-11-19 14:32,支出\n",
        {"mustNotCrash": True}),

    imp("imp-E-gbk-bytes", "E", "GBK 编码文件不应静默乱码",
        "gbk.csv",
        "时间,类型,金额（元）,分类,商户,账户,来源,备注\n"
        "2026-11-19 14:32,支出,18.50,餐饮,某某店,微信,微信,\n",
        {"mustNotCrash": True}),
]

# ═══════════════════════════════════════════════════════════

def main():
    os.makedirs(OUT, exist_ok=True)
    by_chain = {}
    for f in FIXTURES:
        by_chain.setdefault(f["chain"], []).append(f)

    total = 0
    ids = set()
    for chain, items in sorted(by_chain.items()):
        chain_dir = os.path.join(OUT, chain)
        os.makedirs(chain_dir, exist_ok=True)
        for f in items:
            assert f["id"] not in ids, f"duplicate id: {f['id']}"
            ids.add(f["id"])
            path = os.path.join(chain_dir, f["id"] + ".json")
            with open(path, "w", encoding="utf-8") as fh:
                json.dump(f, fh, ensure_ascii=False, indent=2)
                fh.write("\n")
            total += 1

    print(f"wrote {total} fixtures to {OUT}")
    for chain, items in sorted(by_chain.items()):
        dims = {}
        for f in items:
            dims[f["dimension"]] = dims.get(f["dimension"], 0) + 1
        dims_str = " ".join(f"{d}:{n}" for d, n in sorted(dims.items()))
        print(f"  {chain:14s} {len(items):3d}  ({dims_str})")
    assert total == 100, f"expected 100 fixtures, got {total}"


if __name__ == "__main__":
    main()

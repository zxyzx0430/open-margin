package com.qingheng.app

import com.qingheng.app.billimport.BillImportParser
import com.qingheng.app.billimport.BillSource
import com.qingheng.app.capture.screenshot.*
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.repository.DuplicateReviewPolicy
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.notification.*
import com.qingheng.app.notification.capture.ScreenshotCapturePolicy.Action
import org.junit.Assert.*
import org.junit.Test
import java.util.TimeZone

class RoiCaptureRegressionTest {
    private val time = 1795064400000L
    private val wechat = "com.tencent.mm"
    private val alipay = "com.eg.android.AlipayGphone"

    @Test fun completedReceiptNoticesKeepTheirMoneyAndDirection() {
        for (i in 1..12) {
            val cents = 1000 + i * 37
            val money = (cents / 100).toString() + "." + (cents % 100).toString().padStart(2,'0')
            for ((pkg,title,body) in listOf(
                Triple(wechat,"收款到账通知","扫码收款到账 ￥" + money + "，今日第2笔"),
                Triple(alipay,"收款到账","收款 " + money + "元，付款方：访客"),
                Triple(alipay,"账单通知","营业收入到账 ¥" + money),
            )) {
                val tx = NotificationParser.parse(pkg,title,body,time)
                assertEquals(cents.toLong(),tx?.amountCents)
                assertEquals("INCOME",tx?.type)
            }
            val payment = NotificationParser.parse(wechat,"微信支付",
                "山谷小馆，支付完成，原价 ￥999.00，实付金额 ￥" + money,time)
            assertEquals(cents.toLong(),payment?.amountCents)
            assertEquals("EXPENSE",payment?.type)
        }
        assertNull(NotificationParser.parse(wechat,"微信支付","支付失败，付款给青岚小馆 ¥12.50",time))
        assertNull(NotificationParser.parse(wechat,"陌生联系人","收款到账 ¥72.00",time))
        assertNull(NotificationParser.parse(alipay,"账单通知","待付款 ￥12.50",time))
    }

    @Test fun brandedExportsRetainTheirSourceEvenWithGenericOrderColumn() {
        for ((heading,source) in listOf("钱迹账单导出" to BillSource.QIANJI,
            "一木记账导出" to BillSource.YIMU,"鲨鱼记账导出" to BillSource.SHARK)) {
            val text = heading + "\n日期,收支,金额,一级分类,商户,账户,交易订单号,状态\n" +
                "2026-11-15 08:23:01,支出,17.82,生活,云桥书局,现金,LOCAL001,交易成功\n" +
                "2026-11-15 08:23:02,支出,17.82,生活,云桥书局,现金,LOCAL002,交易成功\n"
            val result = BillImportParser.parseText(text,"renamed.csv")
            assertEquals(source,result.source)
            assertEquals(2,result.validRows.size)
            assertEquals(setOf(source),result.validRows.map { it.source }.toSet())
            assertEquals(1782L,result.validRows.first().amountCents)
            assertEquals("生活",result.validRows.first().sourceCategory)
        }
    }

    @Test fun distinctProviderOrdersAreNeverReplayDuplicates() {
        val source = TransactionSource.ALIPAY
        val candidate = TransactionCandidate(2180, TransactionType.EXPENSE,CandidateNature.PAYMENT,
            CompletionEvidence.SETTLED,time,time,source,"A20260001","山谷小馆")
        val distinct = DuplicateResolver.ExistingTx(1,2180,TransactionType.EXPENSE,time-1000,source,
            "山谷小馆","A20260002")
        assertEquals(DuplicateResolver.Decision.NEW,DuplicateResolver.resolve(candidate,listOf(distinct)).decision)
        assertEquals(DuplicateResolver.Decision.SAME,DuplicateResolver.resolve(candidate,
            listOf(distinct.copy(sourceTransactionId="A20260001"))).decision)
    }

    @Test fun knownDifferentOrdersDoNotCauseUnnecessaryConfirmation() {
        val draft = TransactionDraft(0,2180,true,"EXPENSE",true,"PAYMENT","COMPLETED",true,
            merchantCandidates=listOf("山谷小馆"),orderId="A20260001",eventTimeMs=time,
            pageIdentity="alipay:receipt",supportedPaymentPage=true)
        val other = LedgerFingerprint(12,"ALIPAY",2180,"EXPENSE","A20260002","山谷小馆",time-1000)
        assertNull(ScreenshotImportPipeline.crossSourceLedgerMatch(draft,time,listOf(other)))
        assertNotNull(ScreenshotImportPipeline.crossSourceLedgerMatch(draft,time,listOf(other.copy(orderId=null))))
        assertFalse(ScreenshotImportPipeline.isSameMoneyAsEarlierDraft(draft,draft.copy(orderId="A20260002")))
        assertTrue(ScreenshotImportPipeline.isSameMoneyAsEarlierDraft(draft,draft.copy(orderId=null)))
        val existing = TransactionEntity(id=12,amountCents=2180,type="EXPENSE",category="OTHER",
            merchant="山谷小馆",source="ALIPAY",timestamp=time,sourceTransactionId="A20260002")
        val incoming = existing.copy(id=0,sourceTransactionId="A20260001")
        assertFalse(DuplicateReviewPolicy.shouldFlag(existing,incoming))
        assertTrue(DuplicateReviewPolicy.shouldFlag(existing,incoming.copy(sourceTransactionId=null)))
    }

    private fun plan(lines: List<String>): ImportPlan {
        val blocks = lines.mapIndexed { i,text -> TextBlock(text,30,40+i*52,460,64+i*52) }
        return ScreenshotImportPipeline.plan(ScreenshotIntakeRequest(IntakeSource.SHARE,
            "content://media/external/images/media/82","image/png",time,byteSize=20000),
            blocks,emptyList(),timeZone=TimeZone.getTimeZone("Asia/Shanghai"))
    }

    @Test fun inlineStatusAmountRetainsAutomaticBooking() {
        for (i in 1..12) {
            val amount = 1000 + i * 19
            val money = (amount/100).toString()+"."+(amount%100).toString().padStart(2,'0')
            val result = plan(listOf("微信支付","云汀茶室","支付成功：￥"+money))
            assertEquals(1,result.bookings.size)
            assertEquals(amount.toLong(),result.decisions.single().draft.amountCents)
            assertEquals(Action.AUTO_BOOK,result.decisions.single().action)
        }
    }

    @Test fun netAmountAndAncillaryMoneyRemainOneAutomaticPayment() {
        for (i in 1..24) {
            val cents = 600 + i * 23
            val amount = (cents/100).toString()+"."+(cents%100).toString().padStart(2,'0')
            val label = listOf("实付金额", "实际付款", "实际支付金额")[i % 3]
            val lines = listOf("支付宝", "山间书屋", "支付成功", "$label：￥$amount",
                "账户余额 ￥912.30", "应付金额 ￥99.00")
            val result = plan(lines)
            assertEquals(1,result.bookings.size)
            assertEquals(cents.toLong(),result.bookings.single().draft.amountCents)
            assertEquals("EXPENSE",result.bookings.single().draft.direction)
        }
    }

    @Test fun receivedNetKeepsIncomeDirectionDespiteAccountBalance() {
        val p = plan(listOf("微信支付","云溪花屋","收款成功","实收金额 ￥38.20","账户余额 ￥460.00"))
        assertEquals(1,p.bookings.size)
        assertEquals(3820L,p.bookings.single().draft.amountCents)
        assertEquals("INCOME",p.bookings.single().draft.direction)
    }

    @Test fun independentReceiptsOnOnePageAreCappedToOneOwnAmount() {
        val p = plan(listOf("微信支付","云溪花屋","支付成功","-￥21.00","订单号 ABCDE12345",
            "山间书屋","支付成功","-￥31.00","订单号 ABCDE12346"))
        // ZXY-21 caps a single page at one candidate. The kept receipt still
        // carries exactly its own amount; the two orders are never summed.
        assertEquals(1,p.bookings.size)
        assertEquals(2100L,p.bookings.single().draft.amountCents)
    }

    @Test fun grossDiscountAndRepeatedStatusNeverCreateExtraLedgerEntries() {
        for (i in 1..24) {
            val net = 1000+i*19
            val discount=200+i*7
            fun fmt(c:Int) = (c/100).toString()+"."+(c%100).toString().padStart(2,'0')
            val fields = listOf("订单金额 ￥"+fmt(net+discount), "优惠券抵扣 ￥"+fmt(discount), "实际付款 ￥"+fmt(net))
            val rows = if(i%2==0) fields else fields.reversed()
            val p=plan(listOf("支付宝","付款成功","商户：青竹书店")+rows+
                listOf("付款方式：银行卡","交易状态：交易成功"))
            assertEquals(1,p.bookings.size)
            assertEquals(net.toLong(),p.bookings.single().draft.amountCents)
        }
    }

    @Test fun splitAmountLabelAndCounterpartyDoNotBecomeIncome() {
        val p = plan(listOf("微信支付","付款成功","实付金额","￥52.70","收款商户：青竹书店",
            "付款方式：零钱","交易单号：DEMO-SHOP-923"))
        assertEquals(1,p.bookings.size)
        assertEquals(5270L,p.bookings.single().draft.amountCents)
        assertEquals("EXPENSE",p.bookings.single().draft.direction)
    }

    @Test fun datesAndLoanQuotesAreNotMoneyMovement() {
        val v=com.qingheng.app.voice.VoiceTransactionParser.parse("提醒我2026-10-21下午三点去图书馆",time,TimeZone.getTimeZone("Asia/Shanghai"))
        assertNull(v.amountCents)
        assertNull(SmsParser.parse("95588","【工商银行】消费贷款试算额度人民币500元，请咨询网点。",time))
        assertNull(NotificationParser.parse(alipay,"支付宝服务通知","向 果园 支付 ¥18.50 失败，本次未扣款。",time))
    }

    @Test fun compositionalReceiptRolesMatchFinalMoneyAcrossChannels() {
        val grossLabels = listOf("商品合计","订单总价","服务金额","费用总额")
        val discounts = listOf("商家优惠","平台立减","会员折扣","商品减免")
        val actuals = listOf("实际扣款","实付","实际付款","实付金额")
        for (i in 0..31) {
            val amount=1900+i*31
            val discount=300+i*7
            fun fmt(c:Int) = (c/100).toString()+"."+(c%100).toString().padStart(2,'0')
            val breakdown = listOf(grossLabels[i%4]+" ￥"+fmt(amount+discount),
                discounts[(i/4)%4]+" ￥"+fmt(discount),actuals[(i/8)%4]+" ￥"+fmt(amount))
            val p=plan(listOf("支付宝","青野商店","支付成功")+breakdown+
                listOf("付款方式：余额","交易时间：2026-11-19 09:00"))
            assertEquals("receipt "+i,1,p.bookings.size)
            assertEquals(amount.toLong(),p.bookings.single().draft.amountCents)
            val tx=NotificationParser.parse(alipay,"支付宝","支付成功。青野商店 "+breakdown.joinToString("，"),time)
            assertEquals("notice "+i,amount.toLong(),tx?.amountCents)
        }
    }

    @Test fun explicitCorrectionIsNotAnAdditionalVoiceTransaction() {
        val z=TimeZone.getTimeZone("Asia/Shanghai")
        val cn=com.qingheng.app.voice.VoiceTransactionParser.parse("午餐花了42元，不对其实花了48.60元",time,z)
        val en=com.qingheng.app.voice.VoiceTransactionParser.parse("I paid 12 dollars, make that 14.50 dollars for lunch",time,z)
        assertEquals(4860L,cn.amountCents)
        assertEquals(1450L,en.amountCents)
    }

    @Test fun paymentServiceTitleMustNotBeAChatSubstring() {
        for (title in listOf("张三（聊聊微信支付）", "支付宝讨论群", "微信支付截图分享", null, "")) {
            assertNull(NotificationParser.parse(wechat,title,"支付成功 ￥12.30",time))
            assertNull(NotificationParser.parse(alipay,title,"支付成功 ￥12.30",time))
        }
        assertEquals(1230L,NotificationParser.parse(wechat,"微信支付","支付成功 ￥12.30",time)?.amountCents)
        assertEquals(1230L,NotificationParser.parse(alipay,"支付宝服务通知","支付成功 ￥12.30",time)?.amountCents)
    }
    @Test fun historicalPaymentIsNotTheCurrentMovement() {
        for (label in listOf("原订单实付金额","原交易实际付款","上次实付金额","此前实际扣款","历史实付款")) {
            assertEquals(ReceiptAmountRole.ORIGINAL_PAYMENT,ReceiptAmountField.roleBefore(label))
            assertNull(NotificationParser.parse(alipay,"支付宝","支付成功，"+label+" ￥86.00",time))
            assertEquals(1230L,NotificationParser.parse(alipay,"支付宝",
                "退款到账，"+label+" ￥86.00，退款金额 ￥12.30",time)?.amountCents)
        }
    }
    @Test fun sameRawIdFromDifferentProvidersIsNotIdentity() {
        val candidate=TransactionCandidate(2180,TransactionType.EXPENSE,CandidateNature.PAYMENT,
            CompletionEvidence.SETTLED,time,time,TransactionSource.ALIPAY,"PAY00123456","山谷小馆")
        val existing=DuplicateResolver.ExistingTx(1,2180,TransactionType.EXPENSE,time,
            TransactionSource.WECHAT,"山谷小馆","PAY00123456")
        assertEquals(DuplicateResolver.Decision.NEW,DuplicateResolver.resolve(candidate,listOf(existing)).decision)
        assertEquals(DuplicateResolver.Decision.SAME,DuplicateResolver.resolve(candidate,listOf(
            existing.copy(source=TransactionSource.ALIPAY,sourceTransactionId=" PAY00123456 "))).decision)
    }

    @Test fun navigationShellsAreNotReceiptPages() {
        for (lines in listOf(
            listOf("微信(12)", "微信支付", "已扣费￥9.65", "通讯录", "发现", "我"),
            listOf("微信(26)", "公众号", "[2条通知] 快讯", "服务号", "[59条通知] 消息",
                "微信支付", "已扣费￥9.65", "普通聊天"),
            listOf("搜索交易记录","全部","支出","转账","退款","订单","筛选",
                "支出￥125.21","收入￥0.00","收支分析","已全额退款","列表","分析")
        )) {
            val evidence = ScreenshotPageInterpreter.interpret(lines.mapIndexed { i, t ->
                TextBlock(t, 30, 40+i*52, 460, 64+i*52)
            }, time, TimeZone.getTimeZone("Asia/Shanghai"))
            assertFalse(evidence.transactionLike)
            assertTrue(evidence.drafts.isEmpty())
        }
    }

    @Test fun transferAmountCannotBeBorrowedByNearbyRedPacketGreeting() {
        val lines = listOf("微信","联系人甲","昨天 20:30","￥0.01","已被接收","转账",
            "恭喜发财，大吉大利","微信红包","联系人甲领取了你的红包","按住说话")
        val evidence = ScreenshotPageInterpreter.interpret(lines.mapIndexed { i, t ->
            TextBlock(t,30,40+i*52,460,64+i*52)
        },time,TimeZone.getTimeZone("Asia/Shanghai"))
        assertTrue(evidence.drafts.isNotEmpty())
        assertTrue(evidence.drafts.none { it.kind == com.qingheng.app.notification.capture.CaptureCandidate.KIND_RED_PACKET })
    }

    @Test fun malformedDecimalNeverBecomesRoundedOrTruncatedMoney() {
        for (s in listOf("￥12.345","支付金额 ¥12.345","￥12.3.4")) {
            assertNull(s,ScreenshotPageInterpreter.amountOf(s))
        }
        assertTrue(plan(listOf("微信支付","云汀茶室","支付成功","￥12.345")).bookings.isEmpty())
    }
}

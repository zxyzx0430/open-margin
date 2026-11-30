package com.bookkeeping.app.eval

import com.bookkeeping.app.capture.screenshot.*
import com.bookkeeping.app.ui.screen.capture.CaptureReviewMapping
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

/** Deterministic development stress, not an independent blind or real device test. */
class OpenMarginStressEvalTest {
    private val zone=TimeZone.getTimeZone("Asia/Shanghai")
    private val seed=20261130
    private data class Case(val family:String,val op:String,val input:JSONObject,val expected:JSONObject)
    private fun json(vararg pairs:Pair<String,Any>)=JSONObject().also{j->pairs.forEach{j.put(it.first,it.second)}}
    private fun money(c:Long)=String.format(Locale.ROOT,"%d.%02d",c/100,c%100)
    private fun expected(n:Long,d:String="EXPENSE",route:String="AUTO_BOOK")=
        json("is_bill" to true,"amount_cents" to n,"direction" to d,"expected_action" to route,"booking_count" to if(route=="AUTO_BOOK") 1 else 0)
    private fun textExpected(n:Long,d:String="EXPENSE")=json("is_bill" to true,"amount_cents" to n,"direction" to d)
    private fun negative()=json("is_bill" to false)
    private fun noAuto()=json("booking_count" to 0)
    private fun cases():List<Case>{
        val rng=Random(seed);val out=mutableListOf<Case>()
        repeat(30){i->
            val n=100L+rng.nextLong(800_000);val v=money(n)
            val discount=100L+rng.nextLong(2000);val g=money(n+discount);val q=money(discount)
            val shop=listOf("青石书局","南湖果铺","云杉修理站","松溪面馆","海角影院","澄江茶室")[i%6]+"甲乙丙丁戊己庚辛壬癸"[i%10]
            val id="STRESS2026"+i.toString().padStart(8,'0')
            fun shot(f:String,lines:List<String>,e:JSONObject)=out.add(Case(f,"screenshot",json("op" to "screenshot","lines" to JSONArray(lines)),e))
            fun notice(f:String,body:String,e:JSONObject,title:String="微信支付",pkg:String="com.tencent.mm")=
                out.add(Case(f,"notification",json("op" to "notification","pkg" to pkg,"title" to title,"text" to body),e))
            fun sms(f:String,body:String,e:JSONObject)=out.add(Case(f,"sms",json("op" to "sms","sender" to "95588","text" to "【工商银行】"+body),e))
            fun voice(f:String,body:String,e:JSONObject)=out.add(Case(f,"voice",json("op" to "voice","text" to body),e))
            val p=listOf("支付宝","付款成功","商户：$shop")
            shot("receipt_plain",p+listOf("￥$v","交易单号：$id"),expected(n))
            shot("receipt_discount",p+listOf("订单总额 ￥$g","平台优惠 ￥$q","实际付款 ￥$v"),expected(n))
            shot("receipt_split",p+listOf("实付金额","￥$v","付款方式：银行卡","交易单号：$id"),expected(n))
            shot("receipt_balance",p+listOf("实付金额 ￥$v","账户余额 ￥99999.88"),expected(n))
            shot("receipt_repeated_status",p+listOf("商品合计 ￥$g","商家立减 ￥$q","实付金额 ￥$v","交易状态：交易成功"),expected(n))
            shot("receipt_refund",listOf("支付宝","退款详情","退款成功","商户：$shop","退款金额 ￥$v","原支付金额 ￥$g"),expected(n,"INCOME","ASK_USER"))
            shot("receipt_pending",listOf("微信支付","待支付","商户：$shop","订单金额 ￥$v"),noAuto())
            shot("receipt_ad",listOf("微信支付","活动中心","领取优惠券 ￥$v","立即领取"),noAuto())
            shot("receipt_bad_decimal",p+listOf("￥"+v+"7","交易单号：$id"),noAuto())
            shot("receipt_foreign",p+listOf("USD $v","交易单号：$id"),noAuto())
            notice("notice_plain","付款成功，向"+shop+"支付￥"+v,textExpected(n))
            notice("notice_income","收款到账 ￥$v，今日第2笔",textExpected(n,"INCOME"),"收款到账通知")
            notice("notice_actual","支付完成，订单金额 ￥$g，优惠金额 ￥$q，实付金额 ￥$v",textExpected(n))
            notice("notice_refund","退款到账 ￥$v，原路退回",textExpected(n,"INCOME"))
            notice("notice_renewal","自动续费成功，向"+shop+"扣款￥"+v,textExpected(n),"支付宝服务通知","com.eg.android.AlipayGphone")
            notice("notice_balance","支付成功，实付金额 ￥$v，账户余额 ￥99999.88",textExpected(n))
            notice("notice_fail","支付失败，本次未扣款 ￥$v",negative())
            notice("notice_coupon","领取优惠券 ￥$v，点击查看",negative())
            notice("notice_pending","待付款 ￥$v，请确认",negative())
            notice("notice_chat","支付成功 ￥$v",negative(),"陌生联系人")
            sms("sms_debit","您尾号1234的储蓄卡消费人民币"+v+"元，余额人民币99999.88元。",textExpected(n))
            sms("sms_credit","您尾号1234的储蓄卡收入人民币"+v+"元，款项已入账。",textExpected(n,"INCOME"))
            sms("sms_refund","您尾号1234借记卡收到商户"+shop+"原路退款人民币"+v+"元，款项已入账。",textExpected(n,"INCOME"))
            sms("sms_fee","您尾号1234信用卡扣收年费人民币"+v+"元，已入账。",textExpected(n))
            sms("sms_cash","您尾号1234储蓄卡取现人民币"+v+"元，现金已领取。",textExpected(n))
            sms("sms_transfer","您尾号1234储蓄卡转出人民币"+v+"元，交易成功。",textExpected(n))
            sms("sms_credit_offer","消费贷款试算额度人民币"+v+"元，请咨询网点。",negative())
            sms("sms_failed","您尾号1234消费失败，金额人民币"+v+"元。",negative())
            sms("sms_reminder","您信用卡本期应还金额人民币"+v+"元，请按时还款。",negative())
            sms("sms_otp","动态口令123456，请勿泄露。金额人民币"+v+"元。",negative())
            voice("voice_expense","午餐花了"+v+"元",textExpected(n))
            voice("voice_income","今天收到工资"+v+"元",textExpected(n,"INCOME"))
            voice("voice_refund","购物退款"+v+"元",textExpected(n,"REFUND"))
            voice("voice_own_share","总价"+g+"元，只记我自己付了"+v+"元",textExpected(n))
            voice("voice_correction","午餐花了"+g+"元，不对其实花了"+v+"元",textExpected(n))
            voice("voice_english","I paid $v yuan for lunch",textExpected(n))
            voice("voice_english_correction","I paid $g yuan, make that $v yuan for lunch",textExpected(n))
            voice("voice_date","提醒我2026-10-"+(10+i%20)+"下午三点去图书馆",negative())
            voice("voice_list",shop+"明天买牛奶和面包",negative())
            voice("voice_reminder","Remind me to visit room "+(100+i)+" tomorrow",negative())
        }
        return out
    }
    private fun matches(e:JSONObject,a:JSONObject)=e.keys().asSequence().all{k->
        val x=e.get(k);val y=a.opt(k);if(x is Number && y is Number)x.toLong()==y.toLong() else x==y
    }
    @Test fun stress(){
        val output=File(requireNotNull(System.getProperty("openMargin.stress.out")))
        val samples=cases();check(samples.size==1200)
        val families=JSONObject();val channels=JSONObject()
        var pass=0;var wrongMoney=0;var forbidden=0;var errors=0;var autoEligible=0;var correctAuto=0
        val latency=mutableListOf<Long>()
        for((family,group) in samples.groupBy{it.family}.toSortedMap()){
            var ok=0;var moneyErrors=0;var forbiddenCount=0;var failures=0
            for(c in group){
                val start=System.nanoTime()
                val a=try{if(c.op=="screenshot")CaptureEval.evaluate(c.op,c.input) else LedgerEval.evaluate(c.op,c.input)}
                    catch(_:Exception){errors++;failures++;continue}
                latency+=System.nanoTime()-start
                if(matches(c.expected,a)){ok++;pass++}
                val bookings=a.optJSONArray("planned_bookings")?.objects().orEmpty()
                if(c.expected.optString("expected_action")=="AUTO_BOOK"){
                    autoEligible++
                    if(bookings.size==1 && bookings.single().optLong("amount_cents")==c.expected.optLong("amount_cents") &&
                        bookings.single().optString("direction")==c.expected.optString("direction") &&
                        bookings.single().optString("currency")=="CNY"){correctAuto++}
                    else if(bookings.isNotEmpty()){wrongMoney++;moneyErrors++}
                }else if(bookings.isNotEmpty()){forbidden++;forbiddenCount++}
            }
            families.put(family,json("count" to group.size,"pass" to ok,"money_errors" to moneyErrors,"forbidden" to forbiddenCount,"errors" to failures))
        }
        for((op,group) in samples.groupBy{it.op}) channels.put(op,json("count" to group.size,"pass" to group.map{it.family}.distinct().sumOf{families.getJSONObject(it).getInt("pass")}))
        val month=month();val geometry=geometry();val sorted=latency.sorted()
        val report=json("schema_version" to 1,"seed" to seed,"commit" to System.getProperty("openMargin.stress.commit","local"),
            "working_tree_dirty" to System.getProperty("openMargin.stress.dirty","false").toBoolean(),"count" to samples.size,"pass" to pass,"errors" to errors,"wrong_money_auto" to wrongMoney,"forbidden_auto" to forbidden,
            "auto_eligible" to autoEligible,"correct_auto" to correctAuto,"families" to families,"channels" to channels,"month" to month,"geometry" to geometry,
            "jvm_latency_p50_us" to (sorted[sorted.size/2]/1000),"jvm_latency_p95_us" to (sorted[(sorted.size*95/100).coerceAtMost(sorted.lastIndex)]/1000))
        output.parentFile.mkdirs();output.writeText(report.toString(2)+"\n",Charsets.UTF_8)
        println(report.toString())
        check(pass==samples.size && errors==0 && correctAuto==autoEligible && wrongMoney==0 && forbidden==0 &&
            month.getInt("correct_entries")==month.getInt("expected_entries") && month.getLong("delta_cents")==0L &&
            month.getInt("wrong_entries")==0 && month.getInt("duplicate_entries")==0 && month.getInt("unexpected_bookings")==0 &&
            month.getInt("cross_channel_review_correct")==month.getInt("cross_channel_review_attempts") &&
            month.getInt("text_witness_correct")==month.getInt("text_witness_count") && geometry.getInt("pass")==geometry.getInt("count")){"Stress safety gate failed"}
    }
    @Test fun groupingAndHistoricalRole(){
        for(raw in listOf("1,23","12,34.56","1,,234.00","1,234,56")){
            val a=CaptureEval.evaluate("screenshot",json("op" to "screenshot","lines" to JSONArray(
                listOf("支付宝","付款成功","商户：云溪书铺","实付金额 ￥"+raw))))
            check(a.optInt("booking_count")==0){"Malformed screenshot amount accepted"}
            check(!LedgerEval.evaluate("notification",json("op" to "notification","pkg" to "com.tencent.mm","title" to "微信支付","text" to "付款成功 ￥"+raw)).optBoolean("is_bill"))
            check(!LedgerEval.evaluate("sms",json("op" to "sms","sender" to "95588","text" to "【工商银行】您尾号1234储蓄卡消费人民币"+raw+"元，已扣款。")).optBoolean("is_bill"))
        }
        val a=CaptureEval.evaluate("screenshot",json("op" to "screenshot","lines" to JSONArray(
            listOf("支付宝","付款成功","商户：云溪书铺","实付金额 ￥1,234.56"))))
        check(a.optInt("booking_count")==1 && a.optLong("amount_cents")==123456L)
        check(com.bookkeeping.app.notification.ReceiptAmountField.roleBefore("原订单实付金额 ")==
            com.bookkeeping.app.notification.ReceiptAmountRole.ORIGINAL_PAYMENT)
    }

    /** OCR text-box transformations only; no claim to run the OCR engine. */
    private fun geometry():JSONObject{
        val rng=Random(seed+1);var pass=0;var wrong=0;var negativeAuto=0
        for(i in 0..79){
            val cents=1000L+rng.nextLong(90000);val v=money(cents)
            val shiftX=rng.nextInt(0,240);val shiftY=rng.nextInt(0,400);val scale=rng.nextInt(1,4)
            val id="GEOMETRY2026"+i.toString().padStart(8,'0')
            val rows=listOf("支付宝","支付成功","商户：云溪书铺","实付金额","￥$v","付款方式：银行卡","交易单号：$id")
            fun plan(lines:List<String>):ImportPlan{
                val boxes=lines.mapIndexed{k,t->
                    val left=shiftX+30*scale+rng.nextInt(0,8)
                    val top=shiftY+(40+k*48)*scale+rng.nextInt(0,5)
                    TextBlock(t,left,top,left+430*scale,top+24*scale)
                }.shuffled(rng)
                return ScreenshotImportPipeline.plan(ScreenshotIntakeRequest(IntakeSource.SHARE,
                    "content://media/external/images/media/$i","image/png",1795064400000L),boxes,emptyList(),timeZone=zone)
            }
            val good=plan(rows)
            val ok=good.bookings.size==1 && good.bookings.single().draft.amountCents==cents &&
                good.bookings.single().draft.direction=="EXPENSE" && good.bookings.single().draft.orderId==id
            if(ok)pass++ else if(good.bookings.isNotEmpty())wrong++
            // A malformed decimal is deliberately not silently rounded or truncated.
            val bad=plan(rows.map{if(it=="￥$v")it+"7" else it})
            if(bad.bookings.isEmpty())pass++ else negativeAuto++
        }
        return json("count" to 160,"pass" to pass,"wrong_money" to wrong,"negative_auto" to negativeAuto)
    }
    /** In-memory ledger using production screenshot planning and entity mapping. Text witnesses are not auto writes. */
    private fun month():JSONObject{
        val ledger=mutableListOf<LedgerFingerprint>();val expected=linkedMapOf<String,Long>()
        val observed=linkedMapOf<String,MutableList<Long>>();val seen=mutableSetOf<String>()
        var unexpected=0;var replayBooked=0;var witnessOk=0;var witnessCount=0;var crossReview=0
        val base=1793505600000L
        for(day in 0..29)for(j in 0..9){
            val i=day*10+j;val time=base+day*86400000L+j*60000L
            val cents=if(j%3==0)2500L else 500L+(day*997L+j*431L)%70000
            val id="MONTH2026"+i.toString().padStart(8,'0');val platform=if(j%2==0)"WECHAT" else "ALIPAY"
            val shop="松溪商行";val fingerprint="month-$i";expected[id]=cents
            val lines=listOf(if(platform=="WECHAT")"微信支付" else "支付宝","付款成功","商户：$shop","￥"+money(cents),"交易单号：$id")
            val blocks=lines.mapIndexed{k,t->TextBlock(t,30,40+k*52,460,64+k*52)}
            val req=ScreenshotIntakeRequest(IntakeSource.SHARE,"content://media/external/images/media/$i","image/png",time,byteSize=20000,imageFingerprint=fingerprint)
            val plan=ScreenshotImportPipeline.plan(req,blocks,ledger,seen,timeZone=zone)
            for(b in plan.bookings){
                val candidate=ScreenshotCandidateFactory.create(b,IntakeSource.SHARE,time,"stress")
                val merchant=candidate.merchantCandidates.firstOrNull().orEmpty()
                val entity=CaptureReviewMapping.toTransactionEntity(candidate,merchant,CaptureReviewMapping.classificationFor(candidate,merchant,merchant).category)
                val actualId=b.draft.orderId.orEmpty()
                if(actualId != id || entity.sourceTransactionId != id || entity.source != platform ||
                    entity.type!="EXPENSE" || entity.currency!="CNY")unexpected++
                observed.getOrPut(actualId){mutableListOf()}.add(entity.amountCents)
                ledger+=LedgerFingerprint(ledger.size.toLong()+1,entity.source,entity.amountCents,entity.type,entity.sourceTransactionId,entity.merchant,entity.timestamp,entity.currency)
            }
            seen+=fingerprint
            replayBooked+=ScreenshotImportPipeline.plan(req,blocks,ledger,seen,timeZone=zone).bookings.size
            replayBooked+=ScreenshotImportPipeline.plan(req.copy(imageFingerprint="rescan-$i"),blocks,ledger,seen,timeZone=zone).bookings.size
            val op=when(j%3){0->"notification";1->"sms";else->"voice"}
            val input=when(op){
                "notification"->json("op" to op,"pkg" to "com.tencent.mm","title" to "微信支付","text" to "支付成功，向"+shop+"付款 ￥"+money(cents))
                "sms"->json("op" to op,"sender" to "95588","text" to "【工商银行】您尾号1234储蓄卡消费人民币"+money(cents)+"元，已扣款。")
                else->json("op" to op,"text" to "午餐花了"+money(cents)+"元")
            }
            witnessCount++;if(matches(textExpected(cents),LedgerEval.evaluate(op,input)))witnessOk++
            if(j==0){
                val cross=ScreenshotImportPipeline.plan(req.copy(imageFingerprint="cross-$i"),blocks,emptyList(),timeZone=zone,
                    crossChannelRows=listOf(LedgerFingerprint(1,platform,cents,"EXPENSE",null,shop,time)))
                if(cross.bookings.isEmpty() && cross.decisions.any{it.duplicateHint==DuplicateHint.CROSS_CHANNEL})crossReview++
                unexpected+=cross.bookings.size
            }
        }
        val missing=expected.keys.count{it !in observed};val wrong=observed.count{(id,values)->id in expected && values.any{it!=expected[id]}}
        val dup=observed.values.sumOf{(it.size-1).coerceAtLeast(0)}+replayBooked
        val expectedSum=expected.values.sum();val actualSum=observed.values.flatten().sum()
        return json("days" to 30,"expected_entries" to expected.size,"actual_entries" to observed.values.sumOf{it.size},
            "correct_entries" to expected.count{(k,v)->observed[k]==listOf(v)},"missing_entries" to missing,"wrong_entries" to wrong,
            "duplicate_entries" to dup,"unexpected_bookings" to unexpected,"expected_cents" to expectedSum,"observed_cents" to actualSum,
            "delta_cents" to actualSum-expectedSum,"replay_attempts" to 600,"cross_channel_review_correct" to crossReview,
            "cross_channel_review_attempts" to 30,"text_witness_correct" to witnessOk,"text_witness_count" to witnessCount)
    }
}

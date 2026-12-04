package com.qingheng.app.notification.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.qingheng.app.BuildConfig
import com.qingheng.app.rom.DeviceRomDetector
import com.qingheng.app.capture.success.PaymentPage
import com.qingheng.app.capture.success.PaymentPageDetector as SuccessPageDetector
import com.qingheng.app.capture.screenshot.ScreenshotReviewNotifier
import com.qingheng.app.capture.screenshot.CandidateStorageIntakeKind
import com.qingheng.app.data.diagnostics.DiagnosticRawText
import com.qingheng.app.data.diagnostics.ServiceHealthLog
import com.qingheng.app.data.diagnostics.ServiceSettingLabel
import com.qingheng.app.data.diagnostics.TransactionDiagnosticInput
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.repository.CrossSourceDuplicatePolicy
import com.qingheng.app.data.repository.DuplicateReason
import com.qingheng.app.data.repository.LedgerInsertResult
import com.qingheng.app.data.repository.TransactionRepository
import com.qingheng.app.notification.capture.CaptureBookGate
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.CaptureCandidateStore
import com.qingheng.app.notification.capture.CandidateSaveFailure
import com.qingheng.app.notification.capture.CandidateSaveResult
import com.qingheng.app.ocr.MlKitOcrEngine
import com.qingheng.app.ocr.OcrEngine
import com.qingheng.app.ocr.PaddleOcrEngine
import com.qingheng.app.ui.screen.capture.CaptureReviewMapping
import kotlinx.coroutines.withContext
import dagger.hilt.android.EntryPointAccessors
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Page recognition service.
 *
 * It only reads WeChat/Alipay pages, only captures after the page passes the
 * safety checks, and only writes local candidates. Completed cards go through
 * the normal deduplicating repository path; unfinished cards are never booked.
 * It never scrolls the source app.
 *
 * OCR is part of this single capture pipeline, not a separate opt-in feature.
 * The service runs whenever the user enables it in system accessibility.
 *
 * The user-visible entry is the compatibility subclass at
 * com.google.android.accessibility.selecttospeak.SelectToSpeakService.
 */
open class PageRecognitionService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val capturing = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    // These fields belong to the main thread. Never retain framework events or nodes.
    private var serviceConnected = false
    private var deferredPageEvent: DeferredPaymentPageEvent? = null
    private var lastInspectedPage: DeferredPaymentPageKey? = null
    private var lastVisitKey: String? = null
    private var visitId: String? = null
    private var lastVisitAtMs = 0L
    /**
     * Set while a screenshot request is in flight. `takeScreenshot*` can deliver
     * neither callback on some OEM ROMs, which used to leave `capturing` true
     * forever and swallow every later page event.
     */
    private var screenshotStartedAtMs = 0L
    private var screenshotFinished = true
    private var screenshotAttemptId: String? = null
    /**
     * Bumped on every screenshot request. A stray callback from an abandoned
     * attempt must not clear the gate for the attempt that replaced it, so the
     * watchdog only reacts when the token it captured is still current.
     */
    private var screenshotGeneration = 0L

    /**
     * Give the capture gate back if a screenshot callback never arrives.
     *
     * `AccessibilityService.takeScreenshot*` documents no timeout; on some OEM
     * ROMs neither `onSuccess` nor `onFailure` is delivered. Without this the
     * gate stays closed, every later page event is deferred, and the user sees
     * "自动记账什么都记不到" until the process dies.
     */
    private fun armScreenshotWatchdog(attemptId: String, startedAtMs: Long): Long {
        val generation = ++screenshotGeneration
        screenshotStartedAtMs = startedAtMs
        screenshotFinished = false
        screenshotAttemptId = attemptId
        mainHandler.postDelayed(
            {
                // A newer request took over: this tick belongs to an abandoned
                // attempt and must not release the gate for its successor.
                if (generation != screenshotGeneration) return@postDelayed
                if (ScreenshotTimeoutPolicy.shouldAbandon(
                        nowMs = SystemClock.elapsedRealtime(),
                        startedAtMs = screenshotStartedAtMs,
                        timeoutMs = ScreenshotTimeoutPolicy.DEFAULT_TIMEOUT_MS,
                        finished = screenshotFinished,
                    )
                ) {
                    screenshotFinished = true
                    ServiceHealthLog.record(
                        applicationContext,
                        ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                        "screenshot_timeout",
                        "screenshot callback never arrived",
                        "attempt=${screenshotAttemptId.orEmpty()}",
                    )
                    scope.launch {
                        repository.recordDiagnostic(
                            attemptId = attemptId,
                            stage = TransactionDiagnostics.STAGE_CAPTURE,
                            result = TransactionDiagnostics.RESULT_FAILURE,
                            details = "Screenshot callback timed out",
                        )
                    }
                    finishCapture()
                }
            },
            ScreenshotTimeoutPolicy.DEFAULT_TIMEOUT_MS,
        )
        return generation
    }

    /**
     * @param generation the token handed out by [armScreenshotWatchdog]; a
     *        callback carrying an older token belongs to an abandoned attempt
     *        and must not clear the state of the one that replaced it.
     */
    private fun markScreenshotFinished(generation: Long) {
        if (generation != screenshotGeneration) return
        screenshotFinished = true
    }

    private fun resetPageVisit() {
        lastVisitKey = null
        visitId = null
        lastVisitAtMs = 0L
    }

    private fun pageVisit(packageName: String, windowId: Int, activity: String, now: Long): String {
        val key = "$packageName|$windowId|$activity"
        if (key != lastVisitKey || now - lastVisitAtMs > 3_000L || visitId == null) {
            lastVisitKey = key
            visitId = java.util.UUID.randomUUID().toString()
        }
        lastVisitAtMs = now
        return requireNotNull(visitId)
    }

    private lateinit var store: CaptureCandidateStore
    private lateinit var repository: TransactionRepository
    private var ocrEngine: OcrEngine? = null

    private var lastPageIdentity: String? = null
    private var lastPageEventId: String? = null
    private var lastCaptureAtMs: Long = 0L
    private var lastScreenshotWindowId: Int = 0
    private var lastScreenshotPageIdentity: String? = null
    private var lastScreenshotAttemptAtMs: Long = 0L
    @Volatile
    private var lastTakeScreenshotCallMs: Long = 0L
    private var lastWindowActivity: String? = null
    private var lastWindowPackage: String? = null
    private val recentCaptureKeys = mutableMapOf<String, Long>()
    private val recentNoOrderIdKeys = mutableMapOf<String, Long>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                AccessibilityServiceEntryPoint::class.java,
            )
            store = CaptureCandidateStore(applicationContext)
            repository = entryPoint.transactionRepository()
            serviceConnected = true
            ServiceHealthLog.record(
                context = applicationContext,
                channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                event = ServiceHealthLog.EVENT_CONNECTED,
                summary = "页面识别服务已连接",
                detail = DeviceRomDetector.current().captureStrategy,
            )
            if (BuildConfig.DEBUG) Log.d(TAG, "PageRecognitionService connected")
        } catch (failure: Exception) {
            Log.e(TAG, "connect failed: ${failure.javaClass.simpleName}")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (BuildConfig.DEBUG) {
            Log.v(TAG, "EVT type=${event.eventType} pkg=${event.packageName} capturing=${capturing.get()}")
        }
        try {
            handleEvent(event)
        } catch (failure: Exception) {
            // A malformed event must never crash the accessibility service.
            Log.e(TAG, "event failed: ${failure.javaClass.simpleName}")
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        if (!serviceConnected) return
        val packageName = event.packageName?.toString() ?: return
        if (packageName != AccessibilityPaymentPageDetector.PKG_WECHAT &&
            packageName != AccessibilityPaymentPageDetector.PKG_ALIPAY
        ) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> Unit
            else -> return
        }
        val hint = DeferredPaymentPageEvent(
            packageName, event.windowId, event.className?.toString().orEmpty(),
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        )
        if (capturing.get()) {
            deferredPageEvent = DeferredPaymentPagePolicy.coalesce(deferredPageEvent, hint)
            return
        }
        inspectCurrentPage(hint, replay = false)
    }

    // Release on the main thread and inspect only the latest still-current page.
    private fun finishCapture() {
        mainHandler.post {
            if (!capturing.getAndSet(false)) return@post
            val hint = deferredPageEvent
            deferredPageEvent = null
            if (serviceConnected && hint != null) {
                try {
                    inspectCurrentPage(hint, replay = true)
                } catch (failure: Exception) {
                    Log.e(TAG, "deferred page inspection failed: ${failure.javaClass.simpleName}")
                }
            }
        }
    }

    private fun inspectCurrentPage(hint: DeferredPaymentPageEvent, replay: Boolean) {
        if (!serviceConnected || capturing.get()) return
        val packageName = hint.packageName
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != packageName) return
        if (replay && !DeferredPaymentPagePolicy.isCurrentWindow(hint.windowId, root.windowId)) return
        runCatching { root.refresh() }

        if (lastWindowPackage != packageName) {
            lastWindowPackage = packageName
            lastWindowActivity = null
            lastPageIdentity = null
            lastPageEventId = null
            lastCaptureAtMs = 0L
            lastScreenshotWindowId = 0
            lastScreenshotPageIdentity = null
            lastScreenshotAttemptAtMs = 0L
        }

        val now = System.currentTimeMillis()
        val snapshot = root.toSnapshot(packageName, now)
        val eventClass = hint.className
        // Window-state events also carry dialogs, popups and input methods.
        // Letting those replace the remembered activity would either block a
        // real payment page or strip the activity evidence from a chat page.
        if (hint.windowStateChanged &&
            PageActivityGuard.isActivityClassName(packageName, eventClass)
        ) {
            lastWindowActivity = eventClass
        }
        val activity = lastWindowActivity
            ?: eventClass.takeIf { PageActivityGuard.isActivityClassName(packageName, it) }
            ?: ""
        val pageText = snapshot.flattenText()
        val inspected = DeferredPaymentPageKey(packageName, root.windowId, activity, pageText.hashCode())
        if (replay && !DeferredPaymentPagePolicy.shouldReplay(lastInspectedPage, inspected)) return
        lastInspectedPage = inspected
        // WeChat's conversation list and Alipay home/chat pages contain chat
        // names, timestamps and unread badges. Never feed them to the payment
        // card parser: those pages can look like multiple small payments.
        if (PageActivityGuard.isChatOrHomePage(packageName, activity, pageText)) {
            resetPageVisit()
            return
        }
        if (PaymentCardDetector.isBillListPage(snapshot.root.subtreeTexts())) {
            resetPageVisit()
            ServiceHealthLog.record(
                context = applicationContext,
                channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                event = ServiceHealthLog.EVENT_SKIPPED,
                summary = "已跳过账单列表页（避免批量误抓）",
                detail = packageName,
            )
            return
        }
        val allowStrictAuto = strictSuccessAllowance(packageName, activity, snapshot)

        // Payment/bill cards: merchant payment, transfer, red packet, withdrawal,
        // refund, and pay-after-use. Only explicitly completed cards may be booked.
        val currentVisit = pageVisit(packageName, root.windowId, activity, now)
        val rawCards = PaymentCardDetector.fromSnapshot(
            packageName, snapshot, now, allowUnattributedAmounts = false,
        )
        val cards = PassivePaymentEvidencePolicy.actionable(rawCards)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            PassivePaymentEvidencePolicy.requiresOcr(rawCards, cards) &&
            windowStillCurrent(root, packageName, snapshot.root.windowId)
        ) {
            val identity = PaymentCardDetector.pageIdentity(packageName, pageText)
            if (isScreenshotBurstCooldown(snapshot.root.windowId, identity, now)) return
            if (!capturing.compareAndSet(false, true)) return
            recordScreenshotAttempt(snapshot.root.windowId, identity, now)
            ServiceHealthLog.record(applicationContext, ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                "page_decision", "PAGE_NODE -> PAGE_OCR verification",
                "raw=${rawCards.size}, actionable=${cards.size}")
            captureScreenshotForOcr(packageName, identity, now, allowStrictAuto,
                snapshot.root.windowId, nodeFallback = cards, pageVisitId = currentVisit)
            return
        }
        if (cards.isNotEmpty()) {
            ServiceHealthLog.record(applicationContext, ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                "page_decision", "PAGE_NODE",
                "raw=${rawCards.size}, selected=${cards.size}")
            val actionableCards = PaymentCardReviewQueue.actionableDetections(cards)
            val firstIdentity = cards.first().pageIdentity
            val firstOrderId = actionableCards.firstOrNull { !it.orderId.isNullOrBlank() }?.orderId
            if (PageIdentityThrottlePolicy.shouldSuppress(
                    previousIdentity = lastPageIdentity,
                    previousEventId = lastPageEventId,
                    previousCapturedAtMs = lastCaptureAtMs,
                    identity = firstIdentity,
                    eventId = firstOrderId,
                    nowMs = now,
                    windowMs = PAGE_CAPTURE_DEDUP_MS,
                )
            ) {
                ServiceHealthLog.record(
                    context = applicationContext,
                    channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                    event = ServiceHealthLog.EVENT_THROTTLED,
                    summary = "同页面重复触发已节流跳过",
                    detail = firstIdentity,
                )
                return
            }
            // Route on the same filtered cards as the queue. A completed card
            // beside an unfinished card must still enter the single-card path.
            val needsReviewQueue = PaymentCardReviewQueue.requiresReview(cards)
            if (needsReviewQueue) {
                // Reserve before dispatching IO so rapid window events cannot enqueue
                // the same batch while the first save is still running.
                if (!capturing.compareAndSet(false, true)) return
                scope.launch {
                    try {
                        val recentLedger = runCatching {
                            repository.screenshotDedupRows(limit = 100)
                        }.getOrDefault(emptyList())
                        val pageRoute = PaymentCardReviewQueue.route(
                            detections = cards,
                            capturedAtMs = now,
                            store = store,
                            existingLedgerRows = recentLedger,
                            geometryReason = PaymentCardReviewQueue.AMBIGUOUS_NODE_GEOMETRY_REASON,
                            pageVisitId = currentVisit,
                        )
                        if (pageRoute is PaymentCardReviewQueue.Route.HeldForReview) {
                            // The in-flight flag blocks reentry; only successful
                            // handling may advance the persistent page throttle.
                            if (pageRoute.saved.failed == 0) {
                                lastPageIdentity = firstIdentity
                                lastPageEventId = firstOrderId
                                lastCaptureAtMs = now
                            }
                            ServiceHealthLog.record(
                                context = applicationContext,
                                channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                                event = if (pageRoute.saved.saved.isEmpty() && pageRoute.saved.failed == 0)
                                    ServiceHealthLog.EVENT_SKIPPED else ServiceHealthLog.EVENT_HELD_FOR_REVIEW,
                                summary = if (pageRoute.saved.saved.isEmpty() && pageRoute.saved.failed == 0)
                                    "未新增待确认（重复或已入账）"
                                else "页面识别候选已处理",
                                detail = "saved=${pageRoute.saved.saved.size}, failed=${pageRoute.saved.failed}",
                            )
                            if (pageRoute.saved.saved.isNotEmpty()) {
                                ScreenshotReviewNotifier.notifyPending(applicationContext, store.pending())
                            }
                            repository.recordDiagnostic(
                                attemptId = TransactionDiagnostics.newAttemptId(),
                                stage = TransactionDiagnostics.STAGE_DEDUP,
                                result = if (pageRoute.saved.failed == 0) TransactionDiagnostics.RESULT_WARNING
                                else TransactionDiagnostics.RESULT_FAILURE,
                                details = if (pageRoute.saved.saved.isEmpty() && pageRoute.saved.failed == 0)
                                    "Duplicate pending capture ignored"
                                else "Multi-card page held for individual confirmation",
                                outputSummary = "待确认 ${pageRoute.saved.saved.size} 笔" +
                                    if (pageRoute.saved.failed > 0) " · 保存失败 ${pageRoute.saved.failed} 笔" else "",
                            )
                        }
                    } catch (failure: Exception) {
                        Log.e(TAG, "Review candidate processing failed: " + failure.javaClass.simpleName)
                    } finally {
                        finishCapture()
                    }
                }
                return
            }
            when (val pageRoute = PaymentCardReviewQueue.route(cards, now, store, pageVisitId = currentVisit)) {
                is PaymentCardReviewQueue.Route.HeldForReview -> return

                is PaymentCardReviewQueue.Route.SingleCandidate -> {
                    val candidates = listOf(pageRoute.candidate)
                    val pageIdentity = candidates.first().pageIdentity
                    if (PageIdentityThrottlePolicy.shouldSuppress(
                            previousIdentity = lastPageIdentity,
                            previousEventId = lastPageEventId,
                            previousCapturedAtMs = lastCaptureAtMs,
                            identity = pageIdentity,
                            eventId = candidates.first().orderId,
                            nowMs = now,
                            windowMs = PAGE_CAPTURE_DEDUP_MS,
                        )
                    ) {
                        ServiceHealthLog.record(
                            context = applicationContext,
                            channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                            event = ServiceHealthLog.EVENT_THROTTLED,
                            summary = "同页面重复触发已节流跳过",
                            detail = pageIdentity,
                        )
                        return
                    }
                    if (!windowStillCurrent(root, packageName, snapshot.root.windowId)) return
                    if (isScreenshotBurstCooldown(snapshot.root.windowId, pageIdentity, now)) {
                        ServiceHealthLog.record(
                            context = applicationContext,
                            channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                            event = ServiceHealthLog.EVENT_THROTTLED,
                            summary = "同窗口短时截屏冷却中已跳过",
                            detail = pageIdentity,
                        )
                        return
                    }
                    capturing.set(true)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        recordScreenshotAttempt(snapshot.root.windowId, pageIdentity, now)
                        captureScreenshotForCandidates(
                            candidates,
                            allowStrictAuto,
                            snapshot.root.windowId,
                            contextText = snapshot.flattenText(),
                        )
                    } else {
                        processCandidates(
                            candidates.map { it.copy(reason = "screenshot unsupported") },
                            null,
                            allowStrictAuto,
                            contextText = snapshot.flattenText(),
                        )
                    }
                    return
                }

                PaymentCardReviewQueue.Route.NoBookableCandidate -> {
                    if (BuildConfig.DEBUG) {
                        cards.forEach {
                            Log.v(
                                TAG,
                                "skip card kind=${it.kind} status=${it.status} " +
                                    "reason=${it.nonFinalReason ?: it.reason}",
                            )
                        }
                    }
                    // No completed card in the node tree; OCR may still see a completed
                    // card that accessibility exposed only as a non-final placeholder.
                }
            }
        }

        // If accessibility nodes are incomplete, OCR the visible payment page
        // and parse the same card layout from OCR lines. This is the fallback
        // for notification-less red packets, refunds, transfers, and withdrawals.
        if (PaymentCardDetector.looksLikePaymentPage(packageName, pageText)) {
            val pageIdentity = PaymentCardDetector.pageIdentity(packageName, pageText)
            if (PageIdentityThrottlePolicy.shouldSuppress(
                    previousIdentity = lastPageIdentity,
                    previousEventId = lastPageEventId,
                    previousCapturedAtMs = lastCaptureAtMs,
                    identity = pageIdentity,
                    eventId = null,
                    nowMs = now,
                    windowMs = PAGE_CAPTURE_DEDUP_MS,
                )
            ) {
                ServiceHealthLog.record(
                    context = applicationContext,
                    channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                    event = ServiceHealthLog.EVENT_THROTTLED,
                    summary = "同页面重复触发已节流跳过",
                    detail = pageIdentity,
                )
                return
            }
            if (!windowStillCurrent(root, packageName, snapshot.root.windowId)) return
            if (isScreenshotBurstCooldown(snapshot.root.windowId, pageIdentity, now)) {
                ServiceHealthLog.record(
                    context = applicationContext,
                    channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                    event = ServiceHealthLog.EVENT_THROTTLED,
                    summary = "同窗口短时截屏冷却中已跳过",
                    detail = pageIdentity,
                )
                return
            }
            // Screenshot attempt cooldown is independent of verified-save throttle.
            capturing.set(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                recordScreenshotAttempt(snapshot.root.windowId, pageIdentity, now)
                ServiceHealthLog.record(
                    context = applicationContext,
                    channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                    event = ServiceHealthLog.EVENT_OCR_FALLBACK,
                    summary = "无障碍节点不全，启动页面截图 OCR 兜底",
                    detail = pageIdentity,
                )
                captureScreenshotForOcr(
                    packageName,
                    pageIdentity,
                    now,
                    allowStrictAuto,
                    snapshot.root.windowId,
                    pageVisitId = currentVisit,
                )
            } else {
                finishCapture()
            }
            return
        }

        // Success-page fallback is part of the same pipeline. A page that already
        // produced a known non-final card must never be reinterpreted as success.
        if (rawCards.isNotEmpty()) return
        val detection = AccessibilityPaymentPageDetector.detect(packageName, snapshot, now)
        if (!detection.isSuccessPage) {
            if (BuildConfig.DEBUG) {
                Log.v(TAG, "skip reason=${detection.reason} identity=${detection.pageIdentity}")
            }
            return
        }
        if (PageIdentityThrottlePolicy.shouldSuppress(
                previousIdentity = lastPageIdentity,
                previousEventId = lastPageEventId,
                previousCapturedAtMs = lastCaptureAtMs,
                identity = detection.pageIdentity,
                eventId = detection.orderId,
                nowMs = now,
                windowMs = PAGE_CAPTURE_DEDUP_MS,
            )
        ) {
            ServiceHealthLog.record(
                context = applicationContext,
                channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                event = ServiceHealthLog.EVENT_THROTTLED,
                summary = "同页面重复触发已节流跳过",
                detail = detection.pageIdentity,
            )
            return
        }
        if (!windowStillCurrent(root, packageName, snapshot.root.windowId)) return
        if (isScreenshotBurstCooldown(snapshot.root.windowId, detection.pageIdentity, now)) {
            ServiceHealthLog.record(
                context = applicationContext,
                channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                event = ServiceHealthLog.EVENT_THROTTLED,
                summary = "同窗口短时截屏冷却中已跳过",
                detail = detection.pageIdentity,
            )
            return
        }
        val amount = detection.amountCents ?: return
        val candidate = CaptureCandidate(
            packageName = packageName,
            pageIdentity = detection.pageIdentity,
            amountCents = amount,
            merchantCandidates = detection.merchantCandidates,
            orderId = detection.orderId,
            capturedAtMs = now,
            screenshotPath = null,
            confidence = detection.confidence,
            reason = detection.reason,
            kind = CaptureCandidate.KIND_PAYMENT,
            eventTimeMs = now,
            eventTimeSource = CaptureCandidate.TIME_SOURCE_CAPTURE,
            eventTimeNeedsConfirmation = true,
            pageVisitId = currentVisit,
        )
        capturing.set(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            recordScreenshotAttempt(snapshot.root.windowId, detection.pageIdentity, now)
            captureScreenshotForCandidates(
                listOf(candidate),
                allowStrictAuto,
                snapshot.root.windowId,
                contextText = snapshot.flattenText(),
            )
        } else {
            processCandidates(
                listOf(candidate.copy(reason = "screenshot unsupported")),
                null,
                allowStrictAuto,
                contextText = snapshot.flattenText(),
            )
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private fun captureScreenshotForOcr(
        packageName: String,
        pageIdentity: String,
        now: Long,
        allowAuto: Boolean,
        windowId: Int,
        nodeFallback: List<PaymentCardDetection> = emptyList(),
        pageVisitId: String? = null,
    ) {
        val attemptId = TransactionDiagnostics.newAttemptId()
        val requestedAt = SystemClock.elapsedRealtime()
        scope.launch(Dispatchers.Main) {
            repository.recordDiagnostic(
                attemptId = attemptId,
                stage = TransactionDiagnostics.STAGE_CAPTURE,
                result = TransactionDiagnostics.RESULT_STARTED,
                details = "OCR payment-page capture started",
            )
            try {
                val sinceLastCall = SystemClock.elapsedRealtime() - lastTakeScreenshotCallMs
                if (sinceLastCall in 0 until MIN_TAKE_SCREENSHOT_INTERVAL_MS) {
                    kotlinx.coroutines.delay(MIN_TAKE_SCREENSHOT_INTERVAL_MS - sinceLastCall)
                }
                val active = rootInActiveWindow
                if (active == null || active.windowId != windowId || active.packageName?.toString() != packageName) {
                    retainNodeEvidence(nodeFallback, now, pageVisitId, "page changed before OCR")
                    finishCapture()
                    return@launch
                }
                val shotGeneration = armScreenshotWatchdog(attemptId, requestedAt)
                takeScreenshotCompat(
                    windowId,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            markScreenshotFinished(shotGeneration)
                            val receivedAt = SystemClock.elapsedRealtime()
                            val bitmap = runCatching { screenshotToBitmap(screenshot) }.getOrNull()
                            val convertedAt = SystemClock.elapsedRealtime()
                            if (bitmap == null) {
                                ServiceHealthLog.record(
                                    applicationContext, ServiceHealthLog.CHANNEL_ACCESSIBILITY, "ocr_timing",
                                    "OCR screenshot decode failed",
                                    "acquireMs=${receivedAt-requestedAt}, convertMs=${convertedAt-receivedAt}",
                                )
                                scope.launch {
                                    repository.recordDiagnostic(
                                        attemptId = attemptId,
                                        stage = TransactionDiagnostics.STAGE_CAPTURE,
                                        result = TransactionDiagnostics.RESULT_FAILURE,
                                        details = "Screenshot could not be decoded",
                                    )
                                    try { retainNodeEvidence(nodeFallback, now, pageVisitId, "OCR screenshot decode failed") }
                                    finally { finishCapture() }
                                }
                                return
                            }
                            val height = bitmap.height
                            scope.launch {
                                var recognizedText: String? = null
                                var bytes: ByteArray? = null
                                var compressed = false
                                var compressionMs = 0L
                                var engineAcquireMs = 0L
                                var recognitionMs = 0L
                                var parseMs = 0L
                                var routeMs = 0L
                                var backend = "unknown"
                                var initMs: Long? = null
                                var inferenceMs: Long? = null
                                var fallbackMs: Long? = null
                                var outcome = "exception"
                                var handedOff = false
                                fun prepareEvidence(): ByteArray? {
                                    if (!compressed) {
                                        compressed = true
                                        val start = SystemClock.elapsedRealtime()
                                        bytes = encodeScreenshot(bitmap)
                                        compressionMs = SystemClock.elapsedRealtime() - start
                                    }
                                    return bytes
                                }
                                try {
                                    val acquireStarted = SystemClock.elapsedRealtime()
                                    val engine = ocrEngine ?: PaddleOcrEngine(
                                        applicationContext,
                                        fallback = MlKitOcrEngine(),
                                    ).also { ocrEngine = it }
                                    engineAcquireMs = SystemClock.elapsedRealtime() - acquireStarted
                                    val recognizeStarted = SystemClock.elapsedRealtime()
                                    val result = withContext(Dispatchers.Default) {
                                        engine.recognize(bitmap)
                                    }
                                    recognitionMs = SystemClock.elapsedRealtime() - recognizeStarted
                                    backend = result.timing?.backend ?: "unknown"
                                    initMs = result.timing?.initializationMs
                                    inferenceMs = result.timing?.inferenceMs
                                    fallbackMs = result.timing?.fallbackMs
                                    val parseStarted = SystemClock.elapsedRealtime()
                                    recognizedText = result.rawText.ifBlank {
                                        result.lines.joinToString("\n") { it.text }
                                    }
                                    val lines = result.lines.mapNotNull { line ->
                                        line.text.takeIf(String::isNotBlank)?.let { text ->
                                            line.bounds?.let {
                                                BillTextLine(
                                                    text = text,
                                                    top = it.top,
                                                    bottom = it.bottom,
                                                    left = it.left,
                                                    right = it.right,
                                                )
                                            } ?: BillTextLine(text = text)
                                        }
                                    }
                                    val (ocrCards, ocrTrace) = PaymentCardDetector.fromLinesTraced(
                                        packageName = packageName,
                                        lines = lines,
                                        capturedAtMs = now,
                                        screenHeightPx = height,
                                        pageIdentity = pageIdentity,
                                        allowUnattributedAmounts = false,
                                    )
                                    val history = PaymentCardDetector.isBillListPage(lines.map { it.text })
                                    val cards = PassivePaymentEvidencePolicy.selectAfterOcr(nodeFallback, ocrCards, history)
                                    ServiceHealthLog.record(applicationContext, ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                                        "page_decision", if (nodeFallback.isEmpty()) "PAGE_OCR" else "PAGE_FUSED",
                                        "history=$history, node=${nodeFallback.size}, ocr=${ocrCards.size}, selected=${cards.size}")
                                    parseMs = SystemClock.elapsedRealtime() - parseStarted
                                    val routeStarted = SystemClock.elapsedRealtime()
                                    val recentLedger = runCatching {
                                        repository.screenshotDedupRows(limit = 100)
                                    }.getOrDefault(emptyList())
                                    val pageRoute = PaymentCardReviewQueue.route(
                                        detections = cards,
                                        capturedAtMs = now,
                                        store = store,
                                        existingLedgerRows = recentLedger,
                                        screenshotProvider = ::prepareEvidence,
                                        pageVisitId = pageVisitId,
                                    )
                                    routeMs = (SystemClock.elapsedRealtime() - routeStarted - compressionMs).coerceAtLeast(0L)
                                    when (pageRoute) {
                                        is PaymentCardReviewQueue.Route.HeldForReview -> {
                                            outcome = "review_saved=${pageRoute.saved.saved.size},failed=${pageRoute.saved.failed}"
                                            ServiceHealthLog.record(
                                                context = applicationContext,
                                                channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                                                event = if (pageRoute.saved.saved.isEmpty() && pageRoute.saved.failed == 0)
                                                    ServiceHealthLog.EVENT_SKIPPED else ServiceHealthLog.EVENT_HELD_FOR_REVIEW,
                                                summary = if (pageRoute.saved.saved.isEmpty() && pageRoute.saved.failed == 0)
                                                    "OCR 未新增待确认（重复或已入账）" else "OCR 待确认候选已处理",
                                                detail = "saved=${pageRoute.saved.saved.size}, failed=${pageRoute.saved.failed}",
                                            )
                                            if (bytes == null) {
                                                pageRoute.saved.saved.forEach { saved ->
                                                    store.mark(
                                                        saved.copy(
                                                            screenshotUnavailableReason = CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_INVALID,
                                                        ),
                                                        CaptureCandidate.STATUS_PENDING,
                                                    )
                                                }
                                            }
                                            if (pageRoute.saved.saved.isNotEmpty()) {
                                                ScreenshotReviewNotifier.notifyPending(
                                                    applicationContext,
                                                    store.pending(),
                                                )
                                            }
                                            if (pageRoute.saved.indexFull > 0) {
                                                ScreenshotReviewNotifier.notifyCandidateStorageFull(
                                                    applicationContext,
                                                    CandidateStorageIntakeKind.SCREENSHOT_PAGE,
                                                )
                                            }
                                            val missingImages = if (bytes == null) {
                                                pageRoute.saved.saved.size
                                            } else {
                                                pageRoute.saved.saved.count {
                                                    it.screenshotUnavailableReason != null ||
                                                        it.reason.startsWith(CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_PREFIX)
                                                }
                                            }
                                            val intendedCandidateCount = cards.count {
                                                PaymentCardReviewQueue.candidate(it, now) != null
                                            }
                                            advancePageThrottleForBatch(
                                                intendedCandidateCount = intendedCandidateCount,
                                                saved = pageRoute.saved.saved,
                                                failed = pageRoute.saved.failed,
                                            )
                                            repository.recordDiagnostic(
                                                attemptId = attemptId,
                                                stage = TransactionDiagnostics.STAGE_SAVE,
                                                result = if (pageRoute.saved.failed > 0) TransactionDiagnostics.RESULT_FAILURE
                                                else if (missingImages > 0) TransactionDiagnostics.RESULT_WARNING
                                                else TransactionDiagnostics.RESULT_SUCCESS,
                                                details = when {
                                                    pageRoute.saved.indexFull > 0 ->
                                                        "Candidate index budget full; OCR candidate was not saved"
                                                    missingImages > 0 ->
                                                        "OCR candidates saved for review; screenshot evidence unavailable"
                                                    pageRoute.saved.saved.isEmpty() && pageRoute.saved.failed == 0 ->
                                                        "Duplicate pending capture ignored"
                                                    else -> "OCR payment candidates held for individual review"
                                                },
                                                outputSummary = "待确认 ${pageRoute.saved.saved.size} 笔" +
                                                    (if (pageRoute.saved.indexFull > 0) " · 存储已满，未保存 ${pageRoute.saved.indexFull} 笔"
                                                    else if (pageRoute.saved.failed > 0) " · 保存失败 ${pageRoute.saved.failed} 笔" else "") +
                                                    (if (missingImages > 0) " · 截图不可用 $missingImages 笔" else ""),
                                            )
                                        }

                                        is PaymentCardReviewQueue.Route.SingleCandidate -> {
                                            outcome = "single_candidate"
                                            prepareEvidence()
                                            processCandidates(
                                                listOf(
                                                    if (bytes == null) {
                                                        pageRoute.candidate.copy(reason = "screenshot decode failed")
                                                    } else {
                                                        pageRoute.candidate
                                                    },
                                                ),
                                                bytes,
                                                allowAuto = allowAuto && bytes != null,
                                                contextText = recognizedText,
                                                diagnosticAttemptId = attemptId,
                                                recordOcrStoreTiming = true,
                                            )
                                            handedOff = true
                                        }

                                        PaymentCardReviewQueue.Route.NoBookableCandidate -> {
                                            // Distinguish engine failure, empty OCR and insufficient
                                            // evidence without relaxing any transaction parsing rules.
                                            outcome = if (history) "history_page" else OcrPageOutcomePolicy.noCandidate(result.error != null, result.isEmpty, cards.size)
                                            // Failure-only geometry evidence: a zero-card page is
                                            // exactly what the 500-char summary cannot explain, and
                                            // the dump quotes OCR line text, so a successful
                                            // capture never stores one.
                                            val geometryDump = if (cards.isEmpty() && lines.isNotEmpty()) {
                                                ocrTrace.geometryDumpOrNull()
                                            } else {
                                                null
                                            }
                                            // Same failure-only rule for the picture: a page that
                                            // produced no card is the one a developer cannot
                                            // reconstruct, and the bitmap is still live here. A
                                            // history list is a correct skip, so it stores none.
                                            val shotSaved = if (cards.isEmpty() && !history) {
                                                DiagnosticFailureShots.store(
                                                    context = applicationContext,
                                                    attemptId = attemptId,
                                                    bitmap = bitmap,
                                                )
                                            } else {
                                                false
                                            }
                                            repository.recordDiagnostic(
                                                attemptId = attemptId,
                                                stage = TransactionDiagnostics.STAGE_PARSE,
                                                result = if (result.error != null) TransactionDiagnostics.RESULT_FAILURE
                                                    else TransactionDiagnostics.RESULT_WARNING,
                                                // The rule-level trace is appended, never substituted:
                                                // the summary and detail fields above stay as they were.
                                                details = (when (outcome) {
                                                    "history_page" -> "Historical bill list skipped"
                                                    "engine_error" -> "OCR engine failed"
                                                    "empty_text" -> "OCR returned no text"
                                                    "no_transaction_cards" -> "OCR did not identify transaction fields"
                                                    else -> "OCR did not identify one completed bill"
                                                }) + " | " + ocrTrace.summarize() +
                                                    // Only appended when a picture really exists, so the
                                                    // export's manifest and the archive cannot disagree.
                                                    (if (shotSaved) " | shot=1" else ""),
                                                outputSummary = "lines=${result.lines.size}, cards=${cards.size}",
                                                // The page text the parser was given, one line per OCR
                                                // line in engine order, so "did not identify transaction
                                                // fields" can be told apart from "the wrong page was
                                                // OCR'd". Nothing recognised yields null — never an
                                                // invented payload — and DiagnosticRawText keeps the
                                                // existing 4000-char bound.
                                                rawText = DiagnosticRawText.ocrText(result.lines.map { it.text }),
                                                geometryDump = geometryDump,
                                            )
                                        }
                                    }
                                } catch (failure: Exception) {
                                    repository.recordDiagnostic(
                                        attemptId = attemptId,
                                        stage = TransactionDiagnostics.STAGE_PARSE,
                                        result = TransactionDiagnostics.RESULT_FAILURE,
                                        details = "Payment page processing failed",
                                    )
                                    Log.e(TAG, "OCR capture failed: ${failure.javaClass.simpleName}")
                                    if (!handedOff) retainNodeEvidence(nodeFallback, now, pageVisitId, "OCR exception")
                                } finally {
                                    ServiceHealthLog.record(
                                        context = applicationContext,
                                        channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                                        event = "ocr_timing",
                                        summary = "OCR capture phase timings",
                                        detail = "id=${attemptId.take(8)}, outcome=$outcome, backend=$backend, acquireMs=${receivedAt-requestedAt}, " +
                                            "convertMs=${convertedAt-receivedAt}, setupMs=$engineAcquireMs, " +
                                            "initMs=$initMs, inferMs=$inferenceMs, fallbackMs=$fallbackMs, " +
                                            "ocrMs=$recognitionMs, parseMs=$parseMs, jpegMs=$compressionMs, routeMs=$routeMs",
                                    )
                                    bitmap.recycle()
                                    if (!handedOff) finishCapture()
                                }
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            markScreenshotFinished(shotGeneration)
                            ServiceHealthLog.record(
                                applicationContext, ServiceHealthLog.CHANNEL_ACCESSIBILITY, "ocr_timing",
                                "OCR screenshot capture failed",
                                "error=$errorCode, acquireMs=${SystemClock.elapsedRealtime() - requestedAt}",
                            )
                            recordScreenshotFallback(errorCode)
                            val isThrottled =
                                errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
                            scope.launch {
                                repository.recordDiagnostic(
                                    attemptId = attemptId,
                                    stage = TransactionDiagnostics.STAGE_CAPTURE,
                                    result = if (isThrottled) TransactionDiagnostics.RESULT_WARNING
                                    else TransactionDiagnostics.RESULT_FAILURE,
                                    details = if (isThrottled) {
                                        "Screenshot throttled by system interval (error=3)"
                                    } else {
                                        "Screenshot capture failed"
                                    },
                                )
                                try { retainNodeEvidence(nodeFallback, now, pageVisitId, "OCR screenshot failed") }
                                finally { finishCapture() }
                            }
                            Log.e(TAG, "OCR screenshot failed: $errorCode")
                        }
                    },
                )
            } catch (failure: RuntimeException) {
                repository.recordDiagnostic(
                    attemptId = attemptId,
                    stage = TransactionDiagnostics.STAGE_CAPTURE,
                    result = TransactionDiagnostics.RESULT_FAILURE,
                    details = "Payment page processing failed",
                )
                Log.e(TAG, "OCR screenshot start failed: ${failure.javaClass.simpleName}")
                try { retainNodeEvidence(nodeFallback, now, pageVisitId, "OCR start failed") }
                finally { finishCapture() }
            }
        }
    }

    private suspend fun retainNodeEvidence(
        nodeCards: List<PaymentCardDetection>,
        now: Long,
        pageVisitId: String?,
        reason: String,
    ) {
        val recoverable = PassivePaymentEvidencePolicy.recoverable(nodeCards)
        if (recoverable.isEmpty()) return
        try {
            val recent = runCatching { repository.screenshotDedupRows(limit = 100) }.getOrDefault(emptyList())
            val route = PaymentCardReviewQueue.route(recoverable, now, store,
                existingLedgerRows = recent,
                geometryReason = PaymentCardReviewQueue.AMBIGUOUS_NODE_GEOMETRY_REASON,
                pageVisitId = pageVisitId)
            if (route is PaymentCardReviewQueue.Route.HeldForReview) {
                ServiceHealthLog.record(applicationContext, ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                    "page_decision", "PAGE_NODE recoverable after OCR failure",
                    "$reason, saved=${route.saved.saved.size}, failed=${route.saved.failed}")
                if (route.saved.saved.isNotEmpty()) ScreenshotReviewNotifier.notifyPending(applicationContext, store.pending())
            }
        } catch (failure: Exception) {
            Log.e(TAG, "Retaining node evidence failed: ${failure.javaClass.simpleName}")
        }
    }

    private fun PaymentCardDetection.toCaptureCandidate(now: Long): CaptureCandidate? {
        if (!isFinal || direction == PaymentDirection.UNKNOWN || reviewRequired) return null
        return PaymentCardReviewQueue.candidate(this, now)
    }

    private fun encodeScreenshot(bitmap: Bitmap): ByteArray? = try {
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 75, out)
            out.toByteArray().takeIf { it.isNotEmpty() && it.size <= MAX_SCREENSHOT_BYTES }
        }
    } catch (_: Exception) {
        null
    }

    private fun windowStillCurrent(
        root: android.view.accessibility.AccessibilityNodeInfo,
        packageName: String,
        windowId: Int,
    ): Boolean {
        val active = rootInActiveWindow ?: return false
        return active.packageName?.toString() == packageName && active.windowId == windowId
    }

    private fun strictSuccessAllowance(
        packageName: String,
        activity: String,
        snapshot: ScreenSnapshot,
    ): Boolean {
        if (activity.isBlank() || !SuccessPageDetector.eligibleActivity(packageName, activity)) {
            return true
        }
        val page = PaymentPage(
            packageName = packageName,
            windowId = snapshot.root.windowId,
            activity = activity,
            texts = snapshot.root.subtreeTexts(),
            editable = snapshot.root.walk().any { it.editable },
        )
        return SuccessPageDetector.detect(page) != null
    }

    @android.annotation.SuppressLint("NewApi")
    private fun captureScreenshotForCandidates(
        candidates: List<CaptureCandidate>,
        allowAuto: Boolean,
        windowId: Int,
        contextText: String? = null,
    ) {
        val attemptId = TransactionDiagnostics.newAttemptId()
        scope.launch(Dispatchers.Main) {
            repository.recordDiagnostic(
                attemptId = attemptId,
                stage = TransactionDiagnostics.STAGE_CAPTURE,
                result = TransactionDiagnostics.RESULT_STARTED,
                details = "Payment-page candidate capture started",
            )
            try {
                val sinceLastCall = SystemClock.elapsedRealtime() - lastTakeScreenshotCallMs
                if (sinceLastCall in 0 until MIN_TAKE_SCREENSHOT_INTERVAL_MS) {
                    kotlinx.coroutines.delay(MIN_TAKE_SCREENSHOT_INTERVAL_MS - sinceLastCall)
                }
                val active = rootInActiveWindow
                val expectedPackage = candidates.firstOrNull()?.packageName
                if (active == null || active.windowId != windowId || active.packageName?.toString() != expectedPackage) {
                    processCandidates(candidates.map { it.copy(reason = "screenshot start failed") },
                        null, allowAuto, contextText, diagnosticAttemptId = attemptId)
                    return@launch
                }
                val shotGeneration = armScreenshotWatchdog(attemptId, SystemClock.elapsedRealtime())
                takeScreenshotCompat(
                    windowId,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            markScreenshotFinished(shotGeneration)
                            val bitmap = runCatching { screenshotToBitmap(screenshot) }.getOrNull()
                            val bytes = bitmap?.let(::compressScreenshot)
                            if (bitmap == null || bytes == null) {
                                scope.launch {
                                    repository.recordDiagnostic(
                                        attemptId = attemptId,
                                        stage = TransactionDiagnostics.STAGE_CAPTURE,
                                        result = TransactionDiagnostics.RESULT_WARNING,
                                        details = "Screenshot unavailable; parsed text will be used",
                                    )
                                    processCandidates(
                                        candidates.map { it.copy(reason = "screenshot decode failed") },
                                        null,
                                        allowAuto,
                                        contextText,
                                        diagnosticAttemptId = attemptId,
                                    )
                                }
                            } else {
                                processCandidates(
                                    candidates,
                                    bytes,
                                    allowAuto,
                                    contextText,
                                    diagnosticAttemptId = attemptId,
                                )
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            markScreenshotFinished(shotGeneration)
                            recordScreenshotFallback(errorCode)
                            scope.launch {
                                repository.recordDiagnostic(
                                    attemptId = attemptId,
                                    stage = TransactionDiagnostics.STAGE_CAPTURE,
                                    result = TransactionDiagnostics.RESULT_WARNING,
                                    details = "Screenshot capture failed",
                                )
                                processCandidates(
                                    candidates.map { it.copy(reason = "screenshot error $errorCode") },
                                    null,
                                    allowAuto,
                                    contextText,
                                    diagnosticAttemptId = attemptId,
                                )
                            }
                        }
                    },
                )
            } catch (failure: RuntimeException) {
                repository.recordDiagnostic(
                    attemptId = attemptId,
                    stage = TransactionDiagnostics.STAGE_CAPTURE,
                    result = TransactionDiagnostics.RESULT_WARNING,
                    details = "Payment page processing failed",
                )
                processCandidates(
                    candidates.map { it.copy(reason = "screenshot start failed") },
                    null,
                    allowAuto,
                    contextText,
                    diagnosticAttemptId = attemptId,
                )
            }
        }
    }

    private fun recordScreenshotFallback(errorCode: Int) {
        if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            ServiceHealthLog.record(
                context = applicationContext,
                channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                event = ServiceHealthLog.EVENT_THROTTLED,
                summary = "系统截屏间隔过短已节流 (error=3)",
                detail = "error=$errorCode, rom=" + DeviceRomDetector.current().family.name,
            )
            return
        }
        ServiceHealthLog.record(
            context = applicationContext,
            channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
            event = ServiceHealthLog.EVENT_OCR_FALLBACK,
            summary = "页面识别截屏受系统限制；建议同时开启新截图自动识别",
            detail = "error=$errorCode, rom=" + DeviceRomDetector.current().family.name,
        )
    }

    @android.annotation.SuppressLint("NewApi")
    private fun takeScreenshotCompat(
        windowId: Int,
        callback: AccessibilityService.TakeScreenshotCallback,
    ) {
        lastTakeScreenshotCallMs = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && windowId != 0) {
            takeScreenshotOfWindow(
                windowId,
                mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        callback.onSuccess(screenshot)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) {
                            // Some OEMs still expose a readable full-display
                            // composition for windows that reject a window-only
                            // capture. Try it once; OCR/auto-insert still requires
                            // a successfully decoded image.
                            Log.w(TAG, "window screenshot secure, retry display")
                            try {
                                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, callback)
                            } catch (_: RuntimeException) {
                                callback.onFailure(errorCode)
                            }
                        } else {
                            callback.onFailure(errorCode)
                        }
                    }
                },
            )
        } else {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, callback)
        }
    }

    private fun processCandidates(
        candidates: List<CaptureCandidate>,
        screenshot: ByteArray?,
        allowAuto: Boolean = true,
        contextText: String? = null,
        diagnosticAttemptId: String? = null,
        recordOcrStoreTiming: Boolean = false,
    ) {
        scope.launch {
            val processingStarted = SystemClock.elapsedRealtime()
            try {
                var firstStored: CaptureCandidate? = null
                candidates.forEachIndexed { index, candidate ->
                    val input = TransactionDiagnosticInput(
                        attemptId = if (index == 0 && diagnosticAttemptId != null) diagnosticAttemptId
                        else TransactionDiagnostics.newAttemptId(),
                    )
                    var transaction: TransactionEntity? = null
                    try {
                        if (index > 0 || diagnosticAttemptId == null) {
                            repository.recordDiagnostic(
                                attemptId = input.attemptId,
                                stage = TransactionDiagnostics.STAGE_CAPTURE,
                                result = TransactionDiagnostics.RESULT_STARTED,
                                details = "Payment page capture started",
                            )
                        }
                        val merchant = candidate.merchantCandidates.firstOrNull().orEmpty()
                        val mappedTransaction = CaptureReviewMapping.toTransactionEntity(
                            candidate = candidate,
                            merchant = merchant,
                            category = CaptureReviewMapping.classificationFor(
                                candidate = candidate,
                                merchant = merchant,
                                contextText = contextText.orEmpty(),
                            ).category,
                        )
                        transaction = mappedTransaction
                        repository.recordDiagnostic(
                            attemptId = input.attemptId,
                            stage = TransactionDiagnostics.STAGE_PARSE,
                            result = TransactionDiagnostics.RESULT_SUCCESS,
                            details = "Payment page parsed",
                        )
                        if (screenshot == null &&
                            PaymentCardReviewQueue.isDuplicatePending(candidate, store.pending())
                        ) {
                            repository.recordDiagnostic(
                                attemptId = input.attemptId,
                                stage = TransactionDiagnostics.STAGE_DEDUP,
                                result = TransactionDiagnostics.RESULT_WARNING,
                                details = "Duplicate pending capture ignored",
                            )
                            return@forEachIndexed
                        }
                        val saveResult = store.saveWithResult(
                            candidate.copy(diagnosticAttemptId = input.attemptId),
                            screenshot,
                        )
                        val stored = when (saveResult) {
                            is CandidateSaveResult.Saved -> saveResult.candidate
                            is CandidateSaveResult.Failed -> {
                                val indexFull = saveResult.reason == CandidateSaveFailure.INDEX_FULL
                                repository.recordDiagnostic(
                                    attemptId = input.attemptId,
                                    stage = TransactionDiagnostics.STAGE_SAVE,
                                    result = TransactionDiagnostics.RESULT_FAILURE,
                                    details = if (indexFull) {
                                        "Candidate index budget full; OCR candidate was not saved"
                                    } else {
                                        "Capture candidate could not be stored"
                                    },
                                )
                                if (indexFull) {
                                    ScreenshotReviewNotifier.notifyCandidateStorageFull(
                                        applicationContext,
                                        CandidateStorageIntakeKind.SCREENSHOT_PAGE,
                                    )
                                }
                                return@forEachIndexed
                            }
                        }
                        if (firstStored == null) firstStored = stored
                        if (PageCaptureScreenshotPolicy.isUnavailable(stored, screenshot)) {
                            val alreadyPending = PaymentCardReviewQueue.isDuplicatePending(
                                stored,
                                store.pending().filter { it.candidateId != stored.candidateId },
                            )
                            if (alreadyPending) {
                                store.mark(stored, CaptureCandidate.STATUS_IGNORED)
                                repository.recordDiagnostic(
                                    attemptId = input.attemptId,
                                    stage = TransactionDiagnostics.STAGE_DEDUP,
                                    result = TransactionDiagnostics.RESULT_WARNING,
                                    details = "Duplicate pending capture ignored",
                                )
                            } else {
                                repository.recordDiagnostic(
                                    attemptId = input.attemptId,
                                    stage = TransactionDiagnostics.STAGE_SAVE,
                                    result = TransactionDiagnostics.RESULT_FAILURE,
                                    details = "Screenshot evidence unavailable; candidate kept for review",
                                )
                                store.mark(stored, CaptureCandidate.STATUS_PENDING)
                            }
                            return@forEachIndexed
                        }
                        val now = System.currentTimeMillis()
                        // Similar amount/merchant/time fields do not identify one
                        // event. Only a non-empty platform order ID may suppress
                        // another page callback before the repository check.
                        val dedupKey = stored.orderId?.trim()?.takeIf(String::isNotEmpty)
                            ?.let { stored.dedupKey() }
                        val recentlyCaptured = dedupKey?.let { key ->
                            synchronized(recentCaptureKeys) {
                                val firstSeen = recentCaptureKeys[key]
                                if (firstSeen != null && now - firstSeen < CAPTURE_KEY_TTL_MS) {
                                    true
                                } else {
                                    recentCaptureKeys[key] = now
                                    recentCaptureKeys.entries.removeAll {
                                        now - it.value > CAPTURE_KEY_TTL_MS
                                    }
                                    false
                                }
                            }
                        } ?: false
                        if (recentlyCaptured) {
                            store.mark(stored, CaptureCandidate.STATUS_IGNORED)
                            repository.recordDiagnostic(
                                attemptId = input.attemptId,
                                stage = TransactionDiagnostics.STAGE_DEDUP,
                                result = TransactionDiagnostics.RESULT_WARNING,
                                details = "Recent platform order ID suppressed",
                            )
                            return@forEachIndexed
                        }
                        if (dedupKey == null) {
                            val burstKey = noOrderIdBurstKey(stored)
                            val recentlyRepeated = synchronized(recentNoOrderIdKeys) {
                                val firstSeen = recentNoOrderIdKeys[burstKey]
                                if (firstSeen != null && now - firstSeen < NO_ORDER_ID_BURST_TTL_MS) {
                                    true
                                } else {
                                    recentNoOrderIdKeys[burstKey] = now
                                    recentNoOrderIdKeys.entries.removeAll {
                                        now - it.value > NO_ORDER_ID_BURST_TTL_MS
                                    }
                                    false
                                }
                            }
                            if (recentlyRepeated) {
                                store.mark(stored, CaptureCandidate.STATUS_IGNORED)
                                repository.recordDiagnostic(
                                    attemptId = input.attemptId,
                                    stage = TransactionDiagnostics.STAGE_DEDUP,
                                    result = TransactionDiagnostics.RESULT_WARNING,
                                    details = "Recent identical page capture suppressed",
                                )
                                return@forEachIndexed
                            }
                        }

                        if (!CaptureBookGate.mayWriteLedger(allowAuto)) {
                            // Hard gate: preview-only or auto-disabled passes keep the
                            // candidate in the local inbox for manual review and must
                            // not touch the ledger at all.
                            val alreadyPending = PaymentCardReviewQueue.isDuplicatePending(
                                stored,
                                store.pending().filter { it.candidateId != stored.candidateId },
                            )
                            store.mark(
                                stored,
                                if (alreadyPending) CaptureCandidate.STATUS_IGNORED else CaptureCandidate.STATUS_PENDING,
                            )
                            repository.recordDiagnostic(
                                attemptId = input.attemptId,
                                stage = TransactionDiagnostics.STAGE_DEDUP,
                                result = TransactionDiagnostics.RESULT_WARNING,
                                details = if (alreadyPending) {
                                    "Duplicate pending capture ignored"
                                } else {
                                    "Capture held for review; auto booking disabled"
                                },
                            )
                            return@forEachIndexed
                        }
                        // 页面识别属于「另一条采集通道」：账本里可能已有一条通知/短信
                        // 记下的同额同方同平台记录。必须在这里显式传跨通道窗口——
                        // 默认 0 会让 CrossSourceDuplicatePolicy 整层跳过，这正是
                        // 「通知记一笔、点开页面又记一笔」的根因。
                        // 强证据（两侧同订单号）→ 不插新行，候选标记为已入账；
                        // 弱证据（通知缺商户 / 占位名，页面有真实商户）→ 同样不插新行，
                        // 但候选必须留在待确认列表并写明「疑似与已有记录重复」。
                        val result = repository.insertIfNotDuplicateResult(
                            transaction = mappedTransaction,
                            notifySuccess = false,
                            diagnosticInput = input,
                            crossSourceWindowMs = CrossSourceDuplicatePolicy.SCREENSHOT_WINDOW_MS,
                            holdWeakCrossSourceMatch = true,
                        )
                        when (PageCaptureResultPolicy.of(result)) {
                            PageCaptureOutcome.APPROVED ->
                                store.mark(stored, CaptureCandidate.STATUS_APPROVED)

                            PageCaptureOutcome.IGNORED ->
                                store.mark(stored, CaptureCandidate.STATUS_IGNORED)

                            PageCaptureOutcome.HOLD_FOR_REVIEW -> {
                                val existingId = (result as LedgerInsertResult.Duplicate)
                                    .existingTransactionId
                                PageCaptureReviewPolicy.holdPossibleDuplicate(result, stored, store)
                                repository.recordDiagnostic(
                                    attemptId = input.attemptId,
                                    stage = TransactionDiagnostics.STAGE_DEDUP,
                                    result = TransactionDiagnostics.RESULT_WARNING,
                                    details = "Page capture held as possible cross-channel duplicate",
                                    outputSummary = "疑似与已有 #$existingId 重复，保留待确认",
                                )
                            }

                            PageCaptureOutcome.RETRY -> {
                                val failure = (result as LedgerInsertResult.Failed).cause
                                throw (failure as? Exception)
                                    ?: IllegalStateException("page capture insert failed", failure)
                            }
                        }
                    } catch (failure: Exception) {
                        transaction?.let {
                            // Preserve retryability after a transient database error.
                            if (!candidate.orderId.isNullOrBlank()) {
                                synchronized(recentCaptureKeys) {
                                    recentCaptureKeys.remove(candidate.dedupKey())
                                }
                            } else {
                                synchronized(recentNoOrderIdKeys) {
                                    recentNoOrderIdKeys.remove(noOrderIdBurstKey(candidate))
                                }
                            }
                        }
                        repository.recordDiagnostic(
                            attemptId = input.attemptId,
                            stage = TransactionDiagnostics.STAGE_CAPTURE,
                            result = TransactionDiagnostics.RESULT_FAILURE,
                            details = "Payment page processing failed",
                        )
                    }
                }
                advancePageThrottle(firstStored)
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "processed ${candidates.size} card candidates")
                }
            } catch (failure: Exception) {
                Log.e(TAG, "candidate processing failed: ${failure.javaClass.simpleName}")
            } finally {
                if (recordOcrStoreTiming) {
                    ServiceHealthLog.record(
                        context = applicationContext,
                        channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
                        event = "ocr_store_timing",
                        summary = "OCR candidate storage and ledger processing",
                        detail = "id=${diagnosticAttemptId?.take(8)}, storeMs=${SystemClock.elapsedRealtime() - processingStarted}",
                    )
                }
                finishCapture()
            }
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private fun captureScreenshot(candidate: CaptureCandidate) {
        try {
            lastTakeScreenshotCallMs = SystemClock.elapsedRealtime()
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val bitmap = runCatching { screenshotToBitmap(screenshot) }.getOrNull()
                        val bytes = bitmap?.let(::compressScreenshot)
                        saveCandidate(
                            if (bytes == null) candidate.copy(reason = "screenshot decode failed")
                            else candidate,
                            bytes,
                        )
                    }

                    override fun onFailure(errorCode: Int) {
                        recordScreenshotFallback(errorCode)
                        saveCandidate(
                            candidate.copy(reason = "screenshot error $errorCode"),
                            null,
                        )
                    }
                },
            )
        } catch (failure: RuntimeException) {
            saveCandidate(candidate.copy(reason = "screenshot start failed"), null)
        }
    }

    @android.annotation.SuppressLint("NewApi")
    private fun screenshotToBitmap(
        result: AccessibilityService.ScreenshotResult,
    ): Bitmap? {
        val buffer = result.hardwareBuffer
        return try {
            val wrapped = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return null
            try {
                // Bitmap.wrapHardwareBuffer returns a Config.HARDWARE bitmap; drawing a
                // hardware bitmap onto a software Canvas throws IllegalArgumentException
                // ("Software rendering doesn't support hardware bitmaps") on Android 15/16.
                // Copy directly into a software ARGB_8888 bitmap instead.
                wrapped.copy(Bitmap.Config.ARGB_8888, false)
            } finally {
                wrapped.recycle()
            }
        } finally {
            buffer.close()
        }
    }

    private fun compressScreenshot(bitmap: Bitmap): ByteArray? {
        return try {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 75, out)
            out.toByteArray().takeIf { it.isNotEmpty() && it.size <= MAX_SCREENSHOT_BYTES }
        } finally {
            bitmap.recycle()
        }
    }

    private fun saveCandidate(candidate: CaptureCandidate, screenshot: ByteArray?) {
        scope.launch {
            try {
                val result = store.saveWithResult(candidate, screenshot)
                val stored = when (result) {
                    is CandidateSaveResult.Saved -> result.candidate
                    is CandidateSaveResult.Failed -> {
                        val indexFull = result.reason == CandidateSaveFailure.INDEX_FULL
                        recordCandidateSaveFailure(
                            if (indexFull) "Candidate index budget full; page candidate was not saved"
                            else "Page capture candidate save failed",
                        )
                        if (indexFull) {
                            ScreenshotReviewNotifier.notifyCandidateStorageFull(
                                applicationContext,
                                CandidateStorageIntakeKind.SCREENSHOT_PAGE,
                            )
                        }
                        Log.e(TAG, "candidate save failed: ${result.reason}")
                        return@launch
                    }
                }
                advancePageThrottle(stored)
                if (PageCaptureScreenshotPolicy.isUnavailable(stored, screenshot)) {
                    recordCandidateSaveFailure("Screenshot evidence unavailable; candidate saved without image")
                }
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "candidate saved identity=${candidate.pageIdentity}")
                }
            } catch (failure: Exception) {
                Log.e(TAG, "candidate save failed: ${failure.javaClass.simpleName}")
                recordCandidateSaveFailure("Page capture candidate save failed")
            } finally {
                finishCapture()
            }
        }
    }

    private fun isScreenshotBurstCooldown(
        windowId: Int,
        identity: String,
        nowMs: Long,
    ): Boolean = ScreenshotBurstCooldownPolicy.shouldSkip(
        previousWindowId = lastScreenshotWindowId,
        previousIdentity = lastScreenshotPageIdentity,
        previousAttemptAtMs = lastScreenshotAttemptAtMs,
        windowId = windowId,
        identity = identity,
        nowMs = nowMs,
        cooldownMs = SCREENSHOT_BURST_COOLDOWN_MS,
    )

    private fun recordScreenshotAttempt(
        windowId: Int,
        identity: String,
        nowMs: Long,
    ) {
        lastScreenshotWindowId = windowId
        lastScreenshotPageIdentity = identity
        lastScreenshotAttemptAtMs = nowMs
    }

    private fun advancePageThrottle(stored: CaptureCandidate?) {
        if (stored == null) return
        val current = PageCaptureThrottleState(
            identity = lastPageIdentity,
            eventId = lastPageEventId,
            capturedAtMs = lastCaptureAtMs,
        )
        val next = PageCaptureThrottlePolicy.afterVerifiedSave(
            current = current,
            stored = stored,
            savedAtMs = System.currentTimeMillis(),
        )
        updatePageThrottle(next)
    }

    private fun advancePageThrottleForBatch(
        intendedCandidateCount: Int,
        saved: List<CaptureCandidate>,
        failed: Int,
    ) {
        val current = PageCaptureThrottleState(
            identity = lastPageIdentity,
            eventId = lastPageEventId,
            capturedAtMs = lastCaptureAtMs,
        )
        val next = PageCaptureThrottlePolicy.afterVerifiedBatch(
            current = current,
            intendedCandidateCount = intendedCandidateCount,
            saved = saved,
            failed = failed,
            savedAtMs = System.currentTimeMillis(),
        )
        updatePageThrottle(next)
    }

    private fun updatePageThrottle(next: PageCaptureThrottleState) {
        lastPageIdentity = next.identity
        lastPageEventId = next.eventId
        lastCaptureAtMs = next.capturedAtMs
    }

    private suspend fun recordCandidateSaveFailure(details: String) {
        try {
            repository.recordDiagnostic(
                attemptId = TransactionDiagnostics.newAttemptId(),
                stage = TransactionDiagnostics.STAGE_SAVE,
                result = TransactionDiagnostics.RESULT_FAILURE,
                details = details,
            )
        } catch (diagnosticFailure: Exception) {
            Log.e(TAG, "candidate save diagnostic failed: ${diagnosticFailure.javaClass.simpleName}")
        }
    }

    override fun onInterrupt() {
        // onInterrupt is delivered on the main thread, same as the callbacks that
        // own these fields. The capture pipeline has no timeout: an interruption
        // during an in-flight screenshot/coroutine can leave `capturing` true
        // forever, so every later event would only be deferred and dropped.
        // Reset to the working initial state; never disableSelf() (that would
        // drop the user's accessibility grant) and there is no rebind API here.
        val state = InterruptRecoveryState(
            wasCapturing = capturing.get(),
            hadDeferredEvent = deferredPageEvent != null,
            hadInspectedPage = lastInspectedPage != null,
        )
        val recovery = InterruptRecoveryPolicy.decide(state)
        if (recovery.clearCapturing) capturing.set(false)
        if (recovery.clearDeferredEvent) deferredPageEvent = null
        if (recovery.clearInspectedPage) lastInspectedPage = null
        if (recovery.clearPageVisit) resetPageVisit()
        ServiceHealthLog.record(
            context = applicationContext,
            channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
            event = ServiceHealthLog.EVENT_INTERRUPTED,
            summary = "页面识别服务被系统中断",
            detail = recovery.detail,
        )
    }

    override fun onUnbind(intent: Intent?): Boolean {
        serviceConnected = false
        deferredPageEvent = null
        lastInspectedPage = null
        resetPageVisit()
        // An in-flight task remains serialized until its actual completion.
        // The detail is one read of the setting, not a cause: the system may
        // deliver this callback before the settings write lands.
        ServiceHealthLog.record(
            context = applicationContext,
            channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
            event = ServiceHealthLog.EVENT_DISCONNECTED,
            summary = "页面识别服务已解绑",
            detail = runCatching {
                ServiceSettingLabel.fromEnabledList(
                    Settings.Secure.getString(
                        contentResolver,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    ),
                    ComponentName(this, javaClass).flattenToString(),
                )
            }.getOrDefault(ServiceSettingLabel.UNREADABLE),
        )
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        serviceConnected = false
        deferredPageEvent = null
        lastInspectedPage = null
        resetPageVisit()
        capturing.set(false)
        ServiceHealthLog.record(
            context = applicationContext,
            channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
            event = ServiceHealthLog.EVENT_DESTROYED,
            summary = "页面识别服务已停止",
        )
        ocrEngine?.close()
        ocrEngine = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "BkPageRecognition"
        private const val PAGE_CAPTURE_DEDUP_MS = 5 * 60_000L
        private const val SCREENSHOT_BURST_COOLDOWN_MS = 3_000L
        private const val MIN_TAKE_SCREENSHOT_INTERVAL_MS = 1_200L
        private const val CAPTURE_KEY_TTL_MS = 10 * 60_000L
        private const val NO_ORDER_ID_BURST_TTL_MS = 15_000L

        private fun noOrderIdBurstKey(candidate: CaptureCandidate): String {
            val merchant = candidate.merchantCandidates.firstOrNull().orEmpty().trim()
            val event = if (candidate.eventTimeSource == CaptureCandidate.TIME_SOURCE_ACTUAL &&
                !candidate.eventTimeNeedsConfirmation) candidate.eventTimeMs else null
            return "${candidate.packageName}|${candidate.pageVisitId ?: candidate.pageIdentity}|" +
                "${candidate.kind}|${candidate.direction}|${candidate.amountCents}|$merchant|${event ?: ""}"
        }
        private const val MAX_SCREENSHOT_BYTES = 4 * 1024 * 1024
        private const val PAGE_RECOGNITION_CLASS =
            "com.google.android.accessibility.selecttospeak.SelectToSpeakService"

        /** True when the compatibility page-recognition service is enabled. */
        fun isEnabled(context: Context): Boolean {
            val expected = "${context.packageName}/$PAGE_RECOGNITION_CLASS"
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}

/** 页面识别拿到仓库结果之后要做什么；纯逻辑，方便 JVM 单测覆盖每条分支。 */
enum class PageCaptureOutcome {
    /** 已写入账本（新行或并入已有行）。 */
    APPROVED,

    /** 已确认是同一笔（同通道重发 / 跨通道同订单号），不再写第二行。 */
    IGNORED,

    /** 疑似与已有记录重复：不写新行，但候选必须留在待确认列表。 */
    HOLD_FOR_REVIEW,

    /** 写入失败：保留候选、记录异常，允许下次重试。 */
    RETRY,
}

internal object OcrPageOutcomePolicy {
    fun noCandidate(engineFailed: Boolean, empty: Boolean, cardCount: Int): String = when {
        engineFailed -> "engine_error"
        empty -> "empty_text"
        cardCount == 0 -> "no_transaction_cards"
        else -> "no_bookable_candidate"
    }
}

internal data class DeferredPaymentPageEvent(
    val packageName: String,
    val windowId: Int,
    val className: String,
    val windowStateChanged: Boolean,
)

internal data class DeferredPaymentPageKey(
    val packageName: String,
    val windowId: Int,
    val activity: String,
    val textHash: Int,
)

internal object DeferredPaymentPagePolicy {
    fun coalesce(previous: DeferredPaymentPageEvent?, latest: DeferredPaymentPageEvent): DeferredPaymentPageEvent =
        if (previous != null && previous.packageName == latest.packageName &&
            previous.windowId == latest.windowId && previous.windowId > 0 &&
            previous.windowStateChanged && !latest.windowStateChanged
        ) latest.copy(className = previous.className, windowStateChanged = true) else latest

    fun isCurrentWindow(hintedWindowId: Int, activeWindowId: Int): Boolean =
        hintedWindowId <= 0 || hintedWindowId == activeWindowId

    fun shouldReplay(previous: DeferredPaymentPageKey?, current: DeferredPaymentPageKey): Boolean =
        previous != current
}

data class PageCaptureThrottleState(
    val identity: String? = null,
    val eventId: String? = null,
    val capturedAtMs: Long = 0L,
)

/** Advances callback throttling only after the candidate store returned its verified row. */
object PageCaptureThrottlePolicy {
    fun afterVerifiedSave(
        current: PageCaptureThrottleState,
        stored: CaptureCandidate?,
        savedAtMs: Long,
    ): PageCaptureThrottleState = stored?.let {
        PageCaptureThrottleState(
            identity = it.pageIdentity,
            eventId = it.orderId?.trim()?.takeIf(String::isNotEmpty),
            capturedAtMs = savedAtMs,
        )
    } ?: current

    fun afterVerifiedBatch(
        current: PageCaptureThrottleState,
        intendedCandidateCount: Int,
        saved: List<CaptureCandidate>,
        failed: Int,
        savedAtMs: Long,
    ): PageCaptureThrottleState {
        if (failed != 0 || saved.size != intendedCandidateCount) return current
        return afterVerifiedSave(
            current = current,
            stored = saved.firstOrNull(),
            savedAtMs = savedAtMs,
        )
    }
}

/** Screenshot acquisition or storage failure always routes a page card to review. */
object PageCaptureScreenshotPolicy {
    fun isUnavailable(stored: CaptureCandidate, screenshot: ByteArray?): Boolean =
        (screenshot != null && stored.screenshotPath == null) ||
            stored.screenshotUnavailableReason != null ||
            stored.reason.startsWith(CaptureCandidateStore.SCREENSHOT_UNAVAILABLE_PREFIX) ||
            stored.reason == "screenshot decode failed" ||
            stored.reason == "screenshot start failed" ||
            stored.reason.startsWith("screenshot error ")
}

/** A page text hash is only safe to throttle when it carries the same strong event ID. */
object PageIdentityThrottlePolicy {
    fun shouldSuppress(
        previousIdentity: String?,
        previousEventId: String?,
        previousCapturedAtMs: Long,
        identity: String,
        eventId: String?,
        nowMs: Long,
        windowMs: Long,
    ): Boolean {
        val stableEventId = eventId?.trim()?.takeIf(String::isNotEmpty) ?: return false
        return previousIdentity == identity &&
            previousEventId?.trim() == stableEventId &&
            nowMs - previousCapturedAtMs < windowMs
    }
}

/**
 * Hardware screenshot calls have a system-enforced interval (~1s). Suppressing
 * sub-3s accessibility content bursts on the same window + page identity stops
 * back-to-back `ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT` failures without
 * suppressing distinct payment screens.
 */
object ScreenshotBurstCooldownPolicy {
    fun shouldSkip(
        previousWindowId: Int,
        previousIdentity: String?,
        previousAttemptAtMs: Long,
        windowId: Int,
        identity: String,
        nowMs: Long,
        cooldownMs: Long,
    ): Boolean {
        if (windowId == 0 || previousWindowId != windowId) return false
        if (previousIdentity != identity) return false
        return nowMs >= previousAttemptAtMs && nowMs - previousAttemptAtMs < cooldownMs
    }
}

/**
 * 把 [LedgerInsertResult] 翻译成页面识别的候选状态。
 *
 * 关键区分：[DuplicateReason.CROSS_SOURCE_WEAK] 是「弱证据」，只说明候选可能与
 * 账本里某条通知记录是同一笔，并不等于已经入账；把它当 [PageCaptureOutcome.IGNORED]
 * 会让候选从待确认列表消失，用户再也看不到这笔钱。所以它必须走
 * [PageCaptureOutcome.HOLD_FOR_REVIEW]。
 */
object PageCaptureResultPolicy {
    fun of(result: LedgerInsertResult): PageCaptureOutcome = when (result) {
        is LedgerInsertResult.Inserted, is LedgerInsertResult.Merged ->
            PageCaptureOutcome.APPROVED
        is LedgerInsertResult.Failed -> PageCaptureOutcome.RETRY
        is LedgerInsertResult.Duplicate -> when (result.reason) {
            DuplicateReason.CROSS_SOURCE_WEAK -> PageCaptureOutcome.HOLD_FOR_REVIEW
            DuplicateReason.SOURCE_ORDER_ID,
            DuplicateReason.CROSS_SOURCE,
            DuplicateReason.SAME_SOURCE_BURST -> PageCaptureOutcome.IGNORED
        }
    }
}

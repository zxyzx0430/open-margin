package com.qingheng.app.ui.screen.capture

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qingheng.app.capture.screenshot.CandidateStorageIntakeKind
import com.qingheng.app.capture.screenshot.CandidateStorageWarningQueue
import com.qingheng.app.capture.screenshot.ScreenshotIntakeFailureNotice
import com.qingheng.app.capture.screenshot.ScreenshotIntakeFailureNoticeQueue
import com.qingheng.app.data.diagnostics.TransactionDiagnosticInput
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.data.repository.ApprovedCandidateResult
import com.qingheng.app.data.repository.CrossSourceDuplicatePolicy
import com.qingheng.app.data.repository.LedgerInsertResult
import com.qingheng.app.data.repository.TransactionRepository
import com.qingheng.app.data.settings.SettingsPreferences
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.CaptureBookGate
import com.qingheng.app.notification.capture.CaptureCandidateStore
import com.qingheng.app.notification.capture.RestoreOutcome
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class CaptureReviewViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: TransactionRepository,
    private val settings: SettingsPreferences,
    private val diagnostics: TransactionDiagnostics,
) : ViewModel() {

    data class UiState(
        val pending: List<CaptureCandidate> = emptyList(),
        /** Ignored cards the user can bring back into review. */
        val ignored: List<CaptureCandidate> = emptyList(),
        /** True after the user clicks × on the ignored-only home banner. */
        val ignoredBannerDismissed: Boolean = false,
        /** The dialog body shows the ignored list instead of the pending list. */
        val showingIgnored: Boolean = false,
        /** A full-list reload is running; per-card writes use [busyIds]. */
        val busy: Boolean = false,
        /** Cards with a write in flight. One card never blocks another. */
        val busyIds: Set<String> = emptySet(),
        val approvingIds: Set<String> = emptySet(),
        val departures: List<CaptureDeparture> = emptyList(),
        val ledgerFeedback: CaptureLedgerFeedback? = null,
        /** An undo/restore write is in flight; both lists are stale until it lands. */
        val restoring: Boolean = false,
        /** The card just ignored, while its undo window is still open. */
        val undo: CaptureIgnoreUndo.Offer? = null,
        val message: String? = null,
        val storageWarningKinds: Set<CandidateStorageIntakeKind> = emptySet(),
        val intakeFailureNotice: ScreenshotIntakeFailureNotice? = null,
    )

    private data class ReviewSnapshot(
        val pending: List<CaptureCandidate>,
        val ignored: List<CaptureCandidate>,
        val storageWarningKinds: Set<CandidateStorageIntakeKind>,
        val intakeFailureNotice: ScreenshotIntakeFailureNotice?,
    )

    private val store = CaptureCandidateStore(context)
    private val bannerPrefs = context.getSharedPreferences("capture_review_banner", Context.MODE_PRIVATE)
    private val queue = CaptureReviewQueue()
    private var approvalSequence = 0L
    private val _state = MutableStateFlow(
        UiState(ignoredBannerDismissed = bannerPrefs.getBoolean("ignored_banner_dismissed", false)),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun dismissIgnoredBanner() {
        bannerPrefs.edit().putBoolean("ignored_banner_dismissed", true).apply()
        _state.update { it.copy(ignoredBannerDismissed = true) }
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val snapshot = withContext(Dispatchers.IO) {
                ReviewSnapshot(
                    pending = store.pending(),
                    ignored = store.ignored(),
                    storageWarningKinds = CandidateStorageWarningQueue.pendingKinds(context),
                    intakeFailureNotice = ScreenshotIntakeFailureNoticeQueue.pending(context),
                )
            }
            if (snapshot.ignored.isEmpty() && bannerPrefs.getBoolean("ignored_banner_dismissed", false)) {
                bannerPrefs.edit().putBoolean("ignored_banner_dismissed", false).apply()
            }
            queue.replacePending(snapshot.pending)
            _state.update {
                it.copy(
                    ignored = snapshot.ignored,
                    ignoredBannerDismissed = if (snapshot.ignored.isEmpty()) {
                        false
                    } else {
                        bannerPrefs.getBoolean("ignored_banner_dismissed", false)
                    },
                    storageWarningKinds = snapshot.storageWarningKinds,
                    intakeFailureNotice = snapshot.intakeFailureNotice,
                )
            }
            publish()
        }
    }

    fun acknowledgeStorageWarning() {
        viewModelScope.launch(Dispatchers.IO) {
            if (CandidateStorageWarningQueue.acknowledge(context)) {
                _state.update { it.copy(storageWarningKinds = emptySet()) }
            }
        }
    }

    fun acknowledgeIntakeFailureNotice() {
        viewModelScope.launch(Dispatchers.IO) {
            if (ScreenshotIntakeFailureNoticeQueue.acknowledge(context)) {
                _state.update { it.copy(intakeFailureNotice = null) }
            }
        }
    }

    fun acknowledgeLedgerFeedback(sequence: Long) {
        _state.update { if (it.ledgerFeedback?.sequence == sequence) it.copy(ledgerFeedback = null) else it }
    }

    private fun publish(message: String? = _state.value.message) {
        // copy() instead of a fresh UiState: the undo offer and the ignored list
        // must survive a list reload, or a passing refresh would eat the undo.
        _state.update {
            it.copy(
                pending = queue.pending(),
                busy = false,
                busyIds = queue.busyIds(),
                approvingIds = queue.approvingIds(),
                message = message,
            )
        }
    }

    fun approve(
        candidate: CaptureCandidate,
        merchant: String,
        categoryKey: String,
        direction: String? = null,
        confirmedTime: Boolean = false,
        manualAmount: String = "",
        editingAmount: Boolean = false,
        correctedTimeMs: Long? = null,
    ) {
        val withConfirmedTime = if (confirmedTime && candidate.eventTimeNeedsConfirmation) {
            candidate.copy(eventTimeNeedsConfirmation = false)
        } else {
            candidate
        }
        val resolved = CaptureReviewMapping.resolveApproval(withConfirmedTime, direction, manualAmount, editingAmount, correctedTimeMs)
        val blocked = CaptureReviewMapping.approvalBlockReason(resolved)
        if (blocked != null) {
            _state.update { it.copy(message = AppLanguage.tr(context, blocked)) }
            return
        }
        // Only this card is blocked while it writes; other cards stay actionable.
        if (!queue.beginApproval(candidate)) return
        publish(message = null)
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val evidenceImageName = com.qingheng.app.capture.screenshot.ReceiptEvidenceStore(context)
                        .archiveFromPath(resolved.screenshotPath)
                    val entity = CaptureReviewMapping.toTransactionEntity(
                        candidate = resolved,
                        merchant = merchant,
                        categoryKey = categoryKey,
                        evidenceImageName = evidenceImageName,
                        reviewed = true,
                    )
                    repository.insertApprovedCandidateResult(
                        candidateId = resolved.candidateId,
                        transaction = entity,
                        notifySuccess = false,
                        diagnosticInput = TransactionDiagnosticInput(
                            attemptId = candidate.diagnosticAttemptId
                                ?: TransactionDiagnostics.newAttemptId(),
                        ),
                        crossSourceWindowMs = CrossSourceDuplicatePolicy.SCREENSHOT_WINDOW_MS,
                    )
                }
            }
            val write = result.getOrNull()
            val ledgerResult = (write as? ApprovedCandidateResult.Processed)?.ledgerResult
            val error = result.exceptionOrNull() ?: (ledgerResult as? LedgerInsertResult.Failed)?.cause
            if (error != null) {
                if (error is CancellationException) throw error
                queue.rollback(candidate)
                publish(message = AppLanguage.tr(context, "记入失败，请稍后重试"))
                recordFailure(resolved, "approve: ledger write failed (${error.javaClass.simpleName})")
                return@launch
            }
            val booking = captureBooking(write) ?: run {
                queue.rollback(candidate)
                publish(message = AppLanguage.tr(context, "记入失败，请稍后重试"))
                return@launch
            }
            // 学习数据按分类 key 保存，自定义分类也参与商户学习。
            if (booking.kind == CaptureBookingKind.INSERTED && CaptureReviewMapping.canChooseCategory(resolved) &&
                merchant.isNotBlank() && categoryKey.isNotBlank()
            ) {
                runCatching { settings.recordCategoryLearning(merchant, categoryKey) }
                    .onFailure { if (it is CancellationException) throw it }
            }
            val markResult = runCatching {
                withContext(Dispatchers.IO) { store.mark(resolved, booking.candidateStatus) }
            }
            (markResult.exceptionOrNull() as? CancellationException)?.let { throw it }
            val marked = markResult.getOrDefault(false)
            if (!marked) {
                // The persisted ledger result is real, but the review didn't close:
                // no exit and no handoff until the candidate status also commits.
                queue.rollback(candidate)
                val statusText = AppLanguage.tr(context, CaptureReviewText.IGNORE_FAILED)
                publish(
                    message = if (booking.kind == CaptureBookingKind.INSERTED) {
                        AppLanguage.tr(context, "已记入账本") + " · " + statusText
                    } else if (booking.kind == CaptureBookingKind.HELD) {
                        AppLanguage.tr(context, "已保存，疑似重复，暂未计入统计") + " · " + statusText
                    } else {
                        statusText
                    },
                )
                recordFailure(resolved, "approve: ledger result ${booking.kind} but store.mark returned false")
                return@launch
            }
            val snapshot = withContext(Dispatchers.IO) { store.pending() to store.ignored() }
            val orderBefore = captureReviewRows(queue.pending(), _state.value.departures).map { it.candidateId }
            queue.finishApproval(candidate.candidateId)
            queue.replacePending(snapshot.first)
            approvalSequence += 1
            _state.update {
                it.copy(
                    pending = queue.pending(),
                    busyIds = queue.busyIds(),
                    approvingIds = queue.approvingIds(),
                    ignored = snapshot.second,
                    departures = it.departures + CaptureDeparture(candidate, orderBefore),
                    ledgerFeedback = CaptureLedgerFeedback(approvalSequence, booking),
                )
            }
            delay(CAPTURE_EXIT_MILLIS + 50L)
            _state.update { state ->
                state.copy(departures = state.departures.filterNot { it.candidate.candidateId == candidate.candidateId })
            }
        }
    }

    /**
     * Ignore one card, then offer to take it back for [CaptureIgnoreUndo.WINDOW_MS].
     *
     * The card is never deleted: it becomes IGNORED and stays in [CaptureCandidateStore.ignored],
     * so a missed tap costs a trip to the ignored list, not a lost bill.
     */
    fun ignore(candidate: CaptureCandidate) {
        // Only the same card is refused while it writes; a tap on another card
        // is never dropped, which is what made users tap twice.
        if (!queue.begin(candidate)) return
        publish(message = null)
        viewModelScope.launch {
            val marked = withContext(Dispatchers.IO) {
                store.mark(candidate, CaptureCandidate.STATUS_IGNORED)
            }
            val outcome = queue.settleIgnore(candidate, marked)
            if (outcome == IgnoreOutcome.IGNORED) {
                val snapshot = withContext(Dispatchers.IO) { store.pending() to store.ignored() }
                queue.replacePending(snapshot.first)
                _state.update {
                    it.copy(
                        ignored = snapshot.second,
                        undo = CaptureIgnoreUndo.Offer(candidate, SystemClock.elapsedRealtime()),
                    )
                }
            }
            publish(message = AppLanguage.tr(context, CaptureReviewText.ignore(outcome)))
            if (outcome == IgnoreOutcome.MARK_FAILED) {
                recordFailure(candidate, "ignore: store.mark returned false")
            }
        }
    }

    /**
     * Ignore every currently pending card in one batch; none are deleted and
     * all remain recoverable from the ignored list.
     */
    fun ignoreAllPending() {
        // Claim only cards present when the user confirms the batch, and
        // keep any simultaneous per-card approval out of this write.
        val candidates = queue.pending().filter(queue::begin)
        publish(message = null)
        viewModelScope.launch {
            val outcomes = withContext(Dispatchers.IO) {
                candidates.map { candidate -> candidate to store.mark(candidate, CaptureCandidate.STATUS_IGNORED) }
            }
            val ignoredCount = outcomes.count { (candidate, marked) ->
                queue.settleIgnore(candidate, marked) == IgnoreOutcome.IGNORED
            }
            val snapshot = withContext(Dispatchers.IO) { store.pending() to store.ignored() }
            queue.replacePending(snapshot.first)
            _state.update { it.copy(ignored = snapshot.second, undo = null) }
            publish(
                message = if (ignoredCount > 0) {
                    AppLanguage.tr(context, "已忽略 $ignoredCount 条待确认记录，可在已忽略中找回")
                } else {
                    AppLanguage.tr(context, "当前没有可忽略的待确认记录")
                },
            )
        }
    }

    /** Take back the card ignored a moment ago; the ledger was never touched. */
    fun undoIgnore() {
        val offer = _state.value.undo ?: return
        if (!offer.isOpen(SystemClock.elapsedRealtime())) {
            _state.update {
                it.copy(
                    undo = null,
                    message = AppLanguage.tr(context, CaptureReviewText.UNDO_EXPIRED),
                )
            }
            return
        }
        restore(offer.candidate, viaUndo = true)
    }

    /** The dialog calls this when the countdown reaches zero; a late call is a no-op. */
    fun expireUndo() {
        val offer = _state.value.undo ?: return
        if (offer.isOpen(SystemClock.elapsedRealtime())) return
        _state.update {
            it.copy(
                undo = null,
                message = AppLanguage.tr(context, CaptureReviewText.UNDO_CLOSED),
            )
        }
    }

    /** Open/close the "已忽略的截图" recovery list. */
    fun showIgnored(show: Boolean) {
        _state.update { it.copy(showingIgnored = show, message = null) }
        if (!show) return
        viewModelScope.launch {
            val ignored = withContext(Dispatchers.IO) { store.ignored() }
            _state.update { it.copy(ignored = ignored) }
        }
    }

    /** Permanently delete one ignored candidate. */
    fun deleteIgnored(candidate: CaptureCandidate) {
        if (_state.value.restoring) return
        val candidateId = candidate.candidateId
        _state.update { it.copy(restoring = true, message = null) }
        viewModelScope.launch {
            val deleted = withContext(Dispatchers.IO) { store.deleteIgnored(candidateId) }
            val ignored = withContext(Dispatchers.IO) { store.ignored() }
            _state.update {
                it.copy(
                    ignored = ignored,
                    restoring = false,
                    undo = it.undo?.takeUnless { offer -> deleted && offer.candidate.candidateId == candidateId },
                    message = if (deleted) AppLanguage.tr(context, "已删除")
                        else AppLanguage.tr(context, "删除失败，请重新打开已忽略记录核对。"),
                )
            }
        }
    }

    /** Permanently delete all ignored candidates. */
    fun clearAllIgnored() {
        if (_state.value.restoring) return
        _state.update { it.copy(restoring = true, message = null) }
        viewModelScope.launch {
            val count = withContext(Dispatchers.IO) { store.clearIgnored() }
            val ignored = withContext(Dispatchers.IO) { store.ignored() }
            _state.update {
                it.copy(
                    ignored = ignored,
                    restoring = false,
                    undo = null,
                    message = if (count > 0) AppLanguage.tr(context, "已删除") else null,
                )
            }
        }
    }

    /** Bring one card from the ignored list back to review. Never books it. */
    fun restoreIgnored(candidate: CaptureCandidate) = restore(candidate, viaUndo = false)

    private fun restore(candidate: CaptureCandidate, viaUndo: Boolean) {
        if (_state.value.restoring) return
        val candidateId = candidate.candidateId
        _state.update { it.copy(restoring = true) }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { store.restore(candidateId) }
            val snapshot = withContext(Dispatchers.IO) { store.pending() to store.ignored() }
            if (outcome == RestoreOutcome.RESTORED) {
                queue.allowRestored(candidateId)
                queue.replacePending(snapshot.first)
            }
            _state.update {
                it.copy(
                    ignored = snapshot.second,
                    restoring = false,
                    // Restoring from the list also spends this card's offer; never consume a sibling's.
                    undo = it.undo?.takeUnless { offer ->
                        outcome == RestoreOutcome.RESTORED && offer.candidate.candidateId == candidateId
                    },
                )
            }
            publish(
                message = AppLanguage.tr(
                    context,
                    if (outcome == RestoreOutcome.RESTORED && viaUndo) {
                        CaptureReviewText.UNDONE
                    } else {
                        CaptureReviewText.restore(outcome)
                    },
                ),
            )
            if (outcome == RestoreOutcome.WRITE_FAILED) {
                recordFailure(candidate, "restore: store.restore returned WRITE_FAILED")
            }
        }
    }

    /** One failure event per rejected write; diagnostics never change bookkeeping. */
    private suspend fun recordFailure(candidate: CaptureCandidate, details: String) {
        withContext(Dispatchers.IO) {
            diagnostics.record(
                attemptId = candidate.diagnosticAttemptId ?: TransactionDiagnostics.newAttemptId(),
                stage = TransactionDiagnostics.STAGE_EDIT,
                result = TransactionDiagnostics.RESULT_FAILURE,
                details = details,
            )
        }
    }
}

/**
 * Direction review rules for the capture inbox.
 *
 * A screenshot whose expense/income direction could not be read stays
 * [CaptureCandidate.DIRECTION_UNKNOWN] and [CaptureBookGate.mayConfirm] keeps
 * refusing it. The review UI breaks that dead end by asking the user for the
 * direction: a valid pick replaces the unknown value and marks it explicit, so
 * the same gate now allows the write. Pure so the rule is testable without
 * Android or Compose.
 */
object CaptureReviewDirection {
    /** The only directions the review UI may offer, in display order. */
    val directions: Set<String> = linkedSetOf(
        CaptureCandidate.DIRECTION_EXPENSE,
        CaptureCandidate.DIRECTION_INCOME,
    )

    fun isChoice(value: String?): Boolean = value != null && value in directions

    /** True when the candidate has no readable direction and needs a user pick. */
    fun requiresSelection(candidate: CaptureCandidate): Boolean =
        candidate.direction == CaptureCandidate.DIRECTION_UNKNOWN

    /**
     * Candidate handed to the confirm chain. A valid pick supplies the direction
     * and marks it explicit; no pick, or a value outside [directions], leaves the
     * candidate untouched so the gate keeps refusing the unknown direction.
     */
    fun resolve(candidate: CaptureCandidate, choice: String?): CaptureCandidate {
        if (!requiresSelection(candidate)) return candidate
        val picked = choice?.takeIf { isChoice(it) } ?: return candidate
        return candidate.copy(direction = picked, directionExplicit = true)
    }

    /** Whether the confirm action may book the candidate with [choice] applied. */
    fun canConfirm(candidate: CaptureCandidate, choice: String?): Boolean =
        CaptureBookGate.mayConfirm(resolve(candidate, choice))
}

/** Outcome of one ignore attempt, free of Android so the rules stay unit-testable. */
enum class IgnoreOutcome {
    IGNORED,
    MARK_FAILED,
}

/**
 * Per-card review queue: which candidates are still waiting and which ones
 * already have a write in flight.
 *
 * It is pure Kotlin on purpose. The dialog used to gate every card on one
 * global `busy` flag, so a tap on another card was silently dropped while a
 * write was running; keeping the rule here makes that behaviour directly
 * testable.
 */
class CaptureReviewQueue(initial: List<CaptureCandidate> = emptyList()) {

    private val items = mutableListOf<CaptureCandidate>()
    private val inFlight = linkedSetOf<String>()
    private val approvals = linkedMapOf<String, CaptureCandidate>()
    private val finishedApprovals = linkedSetOf<String>()

    init {
        replacePending(initial)
    }

    fun pending(): List<CaptureCandidate> = items.toList()

    fun busyIds(): Set<String> = inFlight.toSet()
    fun approvingIds(): Set<String> = approvals.keys.toSet()

    /** Preserve a pending approval until its ledger and candidate writes settle. */
    fun replacePending(list: List<CaptureCandidate>) {
        items.clear()
        val persistedIds = list.mapTo(mutableSetOf()) { it.candidateId }
        items.addAll(list.filter {
            it.candidateId !in finishedApprovals &&
                (it.candidateId !in inFlight || it.candidateId in approvals)
        })
        // An approval stays in its original slot even if a reload observes its
        // persisted status between the disk write and the UI result.
        approvals.values.filterNot { it.candidateId in persistedIds }.forEach { candidate ->
            val index = items.indexOfFirst { it.capturedAtMs > candidate.capturedAtMs }
            if (index < 0) items.add(candidate) else items.add(index, candidate)
        }
    }

    /**
     * Accept a tap for [candidate]: the card leaves the list and joins the
     * in-flight set. False means this card must not start another write.
     */
    fun begin(candidate: CaptureCandidate): Boolean {
        if (items.none { it.candidateId == candidate.candidateId }) return false
        // A card only blocks itself: two taps on the same card must not write
        // twice, while a write on A must never swallow a tap on B.
        if (!inFlight.add(candidate.candidateId)) return false
        items.removeAll { it.candidateId == candidate.candidateId }
        return true
    }

    fun beginApproval(candidate: CaptureCandidate): Boolean {
        val original = items.firstOrNull { it.candidateId == candidate.candidateId } ?: return false
        if (!inFlight.add(original.candidateId)) return false
        approvals[original.candidateId] = original
        return true
    }

    fun finishApproval(candidateId: String) {
        finish(candidateId)
        finishedApprovals.add(candidateId)
        if (finishedApprovals.size > 256) finishedApprovals.remove(finishedApprovals.first())
        items.removeAll { it.candidateId == candidateId }
    }

    fun allowRestored(candidateId: String) {
        finishedApprovals.remove(candidateId)
    }

    /** Settle an ignore write. A failed mark must put the card back. */
    fun settleIgnore(candidate: CaptureCandidate, marked: Boolean): IgnoreOutcome {
        if (!marked) {
            rollback(candidate)
            return IgnoreOutcome.MARK_FAILED
        }
        finish(candidate.candidateId)
        return IgnoreOutcome.IGNORED
    }

    /** Put a card back after a failed write, keeping capture-time order. */
    fun rollback(candidate: CaptureCandidate) {
        // Clear the in-flight mark even if a concurrent store refresh already
        // dropped this id from bookkeeping; a failed write must stay visible.
        finish(candidate.candidateId)
        if (items.any { it.candidateId == candidate.candidateId }) return
        val index = items.indexOfFirst { it.capturedAtMs > candidate.capturedAtMs }
        if (index < 0) items.add(candidate) else items.add(index, candidate)
    }

    fun finish(candidateId: String) {
        approvals.remove(candidateId)
        inFlight.remove(candidateId)
    }
}

/**
 * The short window in which the last ignore can be taken back.
 *
 * Ignoring must not be a one-way door: for [WINDOW_MS] the dialog still offers
 * "撤销", and afterwards the same card can be restored from the ignored list.
 * Clock readings are arguments, so the boundary is testable without a device.
 */
object CaptureIgnoreUndo {
    /** Long enough to notice a mis-tap, short enough to stay out of the way. */
    const val WINDOW_MS = 5_000L

    /** Strictly before the deadline: at exactly 5 s the offer is already gone. */
    fun isOpen(ignoredAtMs: Long, nowMs: Long): Boolean =
        nowMs >= ignoredAtMs && nowMs - ignoredAtMs < WINDOW_MS

    fun remainingMs(ignoredAtMs: Long, nowMs: Long): Long =
        (ignoredAtMs + WINDOW_MS - nowMs).coerceIn(0L, WINDOW_MS)

    /** The card the dialog may take back, plus the clock reading that started it. */
    data class Offer(val candidate: CaptureCandidate, val ignoredAtMs: Long) {
        fun isOpen(nowMs: Long): Boolean = CaptureIgnoreUndo.isOpen(ignoredAtMs, nowMs)
        fun remainingMs(nowMs: Long): Long = CaptureIgnoreUndo.remainingMs(ignoredAtMs, nowMs)
        /** The card to restore, or null once the window has closed. */
        fun take(nowMs: Long): CaptureCandidate? = candidate.takeIf { isOpen(nowMs) }
    }
}

/** User-visible source strings for ignore outcomes; translated at the UI edge. */
object CaptureReviewText {
    const val IGNORED = "扫描结果已忽略"
    const val IGNORE_FAILED = "候选状态未能更新，请重试"

    /** Undo result: the card is pending again and nothing reached the ledger. */
    const val UNDONE = "已撤销忽略，这笔已回到待确认"
    const val UNDO_EXPIRED = "撤销已过期，可在「已忽略的截图」里找回"
    const val UNDO_CLOSED = "已忽略，可在「已忽略的截图」里找回"

    /** Restore from the ignored list. */
    const val RESTORED = "已找回，这笔回到待确认"
    const val RESTORE_NOT_FOUND = "找不到这笔截图，可能已被清理"
    const val RESTORE_EXPIRED = "这笔截图已超过 7 天保留期，无法找回"
    const val RESTORE_NOT_IGNORED = "这笔截图已不在忽略列表里"

    fun ignore(outcome: IgnoreOutcome): String = when (outcome) {
        IgnoreOutcome.IGNORED -> IGNORED
        IgnoreOutcome.MARK_FAILED -> IGNORE_FAILED
    }

    fun restore(outcome: RestoreOutcome): String = when (outcome) {
        RestoreOutcome.RESTORED -> RESTORED
        RestoreOutcome.NOT_FOUND -> RESTORE_NOT_FOUND
        RestoreOutcome.EXPIRED -> RESTORE_EXPIRED
        RestoreOutcome.NOT_IGNORED -> RESTORE_NOT_IGNORED
        RestoreOutcome.WRITE_FAILED -> IGNORE_FAILED
    }
}

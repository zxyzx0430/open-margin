package com.bookkeeping.app.data.subscription

import android.content.Context
import android.content.SharedPreferences
import com.bookkeeping.app.data.local.dao.SubscriptionDao
import com.bookkeeping.app.data.local.dao.TransactionDao
import com.bookkeeping.app.data.local.entity.SubscriptionEntity
import com.bookkeeping.app.data.local.entity.TransactionEntity
import com.bookkeeping.app.sync.TransactionSyncWorker
import com.bookkeeping.app.sync.subscriptionFromServer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject

data class SubscriptionMonthOccurrence(
    val subscription: SubscriptionEntity,
    val dueMs: Long,
    val isPaidInCycle: Boolean,
)

@Singleton
class SubscriptionRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val subscriptionDao: SubscriptionDao,
    private val transactionDao: TransactionDao,
    private val fxRates: SubscriptionFxRates,
) {
    private val candidatePrefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val _dismissedCandidateKeys = MutableStateFlow(loadDismissedKeys())

    fun observeDismissedCandidateKeys(): StateFlow<Set<String>> = _dismissedCandidateKeys.asStateFlow()

    fun dismissRecurringCandidate(candidateKey: String) {
        if (candidateKey.isBlank()) return
        val updated = _dismissedCandidateKeys.value + candidateKey
        _dismissedCandidateKeys.value = updated
        candidatePrefs.edit().putStringSet(KEY_DISMISSED_CANDIDATES, updated).apply()
    }

    private fun loadDismissedKeys(): Set<String> =
        candidatePrefs.getStringSet(KEY_DISMISSED_CANDIDATES, emptySet())?.toSet() ?: emptySet()

    companion object {
        private const val PREFS_NAME = "subscription_candidate_prefs"
        private const val KEY_DISMISSED_CANDIDATES = "dismissed_recurring_candidates"
    }
    fun observeActive(): Flow<List<SubscriptionEntity>> = subscriptionDao.observeActive()

    fun observeAll(): Flow<List<SubscriptionEntity>> = subscriptionDao.observeAllNonDeleted()

    fun observeDirtyCount(): Flow<Int> = subscriptionDao.observeDirtyCount()

    fun observeSyncConflicts(): Flow<List<SubscriptionEntity>> = subscriptionDao.observeSyncConflicts()

    fun observeSubscriptionSyncStatus(): Flow<String?> = callbackFlow {
        val prefs = context.getSharedPreferences(TransactionSyncWorker.PREFS, Context.MODE_PRIVATE)
        val key = "subscription_sync_status"
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { shared, changed ->
            if (changed == key) trySend(shared.getString(key, null))
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(prefs.getString(key, null))
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun conflictServerCopy(local: SubscriptionEntity): SubscriptionEntity? =
        local.syncConflict?.let { subscriptionFromServer(JSONObject(it), local, fxRates.currentRates()) }

    suspend fun resolveSyncConflict(local: SubscriptionEntity, keepLocal: Boolean) {
        val remote = conflictServerCopy(local)
        val resolved = if (keepLocal) {
            local.copy(
                syncUuid = remote?.syncUuid ?: local.syncUuid,
                wallosId = remote?.wallosId,
                serverRevision = remote?.serverRevision ?: 0,
                updatedAtMs = maxOf(System.currentTimeMillis(), local.updatedAtMs + 1),
                restoreOnSync = remote?.deletedAtMs != null && local.deletedAtMs == null,
                syncConflict = null,
            )
        } else {
            remote ?: local.copy(
                deletedAtMs = local.deletedAtMs ?: System.currentTimeMillis(),
                dirty = false, syncConflict = null, restoreOnSync = false,
            )
        }
        if (subscriptionDao.resolveConflict(local, resolved) && resolved.dirty) {
            TransactionSyncWorker.requestImmediate(context)
        }
    }

    suspend fun getAll(): List<SubscriptionEntity> = subscriptionDao.getAllNonDeleted()

    suspend fun getActive(): List<SubscriptionEntity> = subscriptionDao.getActiveNonDeleted()

    suspend fun getById(id: Long): SubscriptionEntity? = subscriptionDao.getById(id)

    suspend fun save(
        subscription: SubscriptionEntity,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val normalizedDue = SubscriptionProjection.startOfDayMs(subscription.nextDueMs, timeZone)
        val cnyEstimate = fxRates.estimateCnyCents(subscription.amountCents, subscription.currency)
        val uuid = subscription.syncUuid.ifBlank { UUID.randomUUID().toString() }
        return subscriptionDao.upsert(
            subscription.copy(
                syncUuid = uuid,
                nextDueMs = normalizedDue,
                cnyEstimateCents = cnyEstimate,
                updatedAtMs = nowMs,
                deletedAtMs = null,
                dirty = true,
            ),
        )
    }

    suspend fun setAutoRenew(
        id: Long,
        autoRenew: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val current = subscriptionDao.getById(id) ?: return
        subscriptionDao.upsert(
            current.copy(autoRenew = autoRenew, updatedAtMs = nowMs, dirty = true),
        )
    }

    suspend fun setPendingCancel(
        id: Long,
        pendingCancel: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val current = subscriptionDao.getById(id) ?: return
        subscriptionDao.upsert(
            current.copy(pendingCancel = pendingCancel, updatedAtMs = nowMs, dirty = true),
        )
    }

    suspend fun setNotifySettings(
        id: Long,
        enabled: Boolean,
        daysBefore: Int,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val current = subscriptionDao.getById(id) ?: return
        subscriptionDao.upsert(
            current.copy(
                notifyEnabled = enabled,
                notifyDaysBefore = daysBefore.coerceIn(0, 365),
                updatedAtMs = nowMs,
                dirty = true,
            ),
        )
    }

    suspend fun setActive(
        id: Long,
        active: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val current = subscriptionDao.getById(id) ?: return
        subscriptionDao.upsert(
            current.copy(active = active, updatedAtMs = nowMs, dirty = true),
        )
    }

    suspend fun softDelete(id: Long, nowMs: Long = System.currentTimeMillis()) {
        subscriptionDao.softDelete(id = id, deletedAtMs = nowMs, updatedAtMs = nowMs)
    }

    suspend fun markPaidAndAdvance(
        id: Long,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): SubscriptionEntity? {
        val current = subscriptionDao.getById(id) ?: return null
        val anchorDay = SubscriptionProjection.dayOfMonth(current.startMs ?: current.nextDueMs, timeZone)
        val nextDue = SubscriptionProjection.advanceDueMs(
            dueMs = current.nextDueMs,
            cadence = current.cadence,
            anchorDayOfMonth = anchorDay,
            timeZone = timeZone,
        )
        val updated = current.copy(
            nextDueMs = nextDue,
            updatedAtMs = nowMs,
            dirty = true,
        )
        subscriptionDao.upsert(updated)
        return updated
    }

    suspend fun advanceOverdueAutoRenew(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Int {
        val todayStartMs = SubscriptionProjection.startOfDayMs(nowMs, timeZone)
        val activeSubs = subscriptionDao.getActiveNonDeleted()
        var advanced = 0
        for (sub in activeSubs) {
            if (!sub.autoRenew) continue
            val dueStartMs = SubscriptionProjection.startOfDayMs(sub.nextDueMs, timeZone)
            if (dueStartMs < todayStartMs) {
                val newDue = SubscriptionProjection.advancePast(
                    nextDueMs = dueStartMs,
                    cadence = sub.cadence,
                    referenceMs = todayStartMs,
                    startMs = sub.startMs,
                    timeZone = timeZone,
                )
                if (newDue > dueStartMs) {
                    subscriptionDao.upsert(
                        sub.copy(
                            nextDueMs = newDue,
                            updatedAtMs = nowMs,
                            dirty = true,
                        ),
                    )
                    advanced++
                }
            }
        }
        return advanced
    }

    suspend fun matchAndAdvanceOnCapturedTransaction(
        transaction: TransactionEntity,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): SubscriptionEntity? {
        val rates = fxRates.currentRates()
        val activeSubs = subscriptionDao.getActiveNonDeleted()
        val matched = activeSubs.firstOrNull { sub ->
            SubscriptionProjection.matchesTransaction(sub, transaction, rates, timeZone)
        } ?: return null
        val anchorDay = SubscriptionProjection.dayOfMonth(matched.startMs ?: matched.nextDueMs, timeZone)
        val nextDue = SubscriptionProjection.advanceDueMs(
            dueMs = matched.nextDueMs,
            cadence = matched.cadence,
            anchorDayOfMonth = anchorDay,
            timeZone = timeZone,
        )
        val updated = matched.copy(
            nextDueMs = nextDue,
            updatedAtMs = nowMs,
            dirty = true,
        )
        subscriptionDao.upsert(updated)
        return updated
    }

    suspend fun detectRecurringCandidates(
        months: Int = 12,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<RecurringCandidate> {
        val txs = transactionDao.observeAll().first()
        val subs = subscriptionDao.getAllNonDeleted()
        return RecurringCandidateDetector.detect(
            transactions = txs,
            existingSubscriptions = subs,
            nowMs = nowMs,
            lookbackMonths = months,
            timeZone = timeZone,
            dismissedKeys = _dismissedCandidateKeys.value,
        )
    }

    suspend fun projectMonth(
        year: Int,
        month: Int,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<SubscriptionMonthOccurrence> {
        val activeSubs = subscriptionDao.getActiveNonDeleted()
        val txs = transactionDao.observeAll().first()
        val rates = fxRates.currentRates()
        val out = mutableListOf<SubscriptionMonthOccurrence>()
        for (sub in activeSubs) {
            val dueDates = SubscriptionProjection.occurrencesInMonth(sub, year, month, timeZone)
            for (dueMs in dueDates) {
                val paid = txs.any { tx ->
                    SubscriptionProjection.matchesTransaction(
                        subscription = sub.copy(nextDueMs = dueMs),
                        transaction = tx,
                        fxRates = rates,
                        timeZone = timeZone,
                    )
                }
                out.add(SubscriptionMonthOccurrence(sub, dueMs, paid))
            }
        }
        return out.sortedBy { it.dueMs }
    }

    suspend fun forecast12Months(
        startYear: Int,
        startMonth: Int,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): TwelveMonthForecast = SubscriptionProjection.forecast12Months(
        subscriptions = subscriptionDao.getActiveNonDeleted(),
        startYear = startYear,
        startMonth = startMonth,
        fxRates = fxRates.currentRates(),
        timeZone = timeZone,
    )

    suspend fun monthlyEquivalentTotalCnyCents(): Long {
        val rates = fxRates.currentRates()
        return subscriptionDao.getActiveNonDeleted()
            .sumOf { SubscriptionProjection.monthlyEquivalentCnyCents(it, rates) }
    }

    suspend fun pendingCancelMonthlySavingsCnyCents(): Long {
        val rates = fxRates.currentRates()
        return subscriptionDao.getActiveNonDeleted()
            .filter { it.pendingCancel }
            .sumOf { SubscriptionProjection.monthlyEquivalentCnyCents(it, rates) }
    }
}

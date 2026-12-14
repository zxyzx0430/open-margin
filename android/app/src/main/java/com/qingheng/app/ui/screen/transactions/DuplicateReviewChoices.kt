package com.qingheng.app.ui.screen.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qingheng.app.data.ledger.isLedgerTotalsCandidate
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.repository.CaptureMergePolicy
import com.qingheng.app.data.repository.DuplicateReviewPolicy
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.QingConfirmationSheet
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun TransactionEntity.reviewAmount(): String =
    (if (currency == "CNY") "¥" else "$currency ") + BigDecimal.valueOf(amountCents, 2).toPlainString()

/** Show only a comparable pair's contribution, never the sum of unlike currencies or excluded rows. */
internal fun keptPairAmount(original: TransactionEntity, row: TransactionEntity): String? {
    if (!CaptureMergePolicy.needsManualReview(row)) return null
    val confirmed = DuplicateReviewPolicy.confirmedSeparate(row)
    if (!original.isLedgerTotalsCandidate() || !confirmed.isLedgerTotalsCandidate() ||
        original.id == row.id || row.duplicateOfId != original.id || original.type != row.type ||
        original.category == TransactionCategory.TRANSFER.name || row.category == TransactionCategory.TRANSFER.name ||
        original.remoteReviewStatus == ReviewStatus.TRANSFER ||
        original.type !in setOf(TransactionType.INCOME.name, TransactionType.EXPENSE.name)
    ) return null
    return "¥" + BigDecimal.valueOf(original.amountCents, 2).add(BigDecimal.valueOf(row.amountCents, 2)).toPlainString()
}

internal fun reviewOrderSuffix(order: String?): String? =
    order?.trim()?.takeIf { it.length >= 8 && it.takeLast(4).all(Char::isLetterOrDigit) }?.takeLast(4)

@Composable
private fun ReviewEvidence(label: String, row: TransactionEntity, modifier: Modifier = Modifier) {
    val direction = when (row.type) {
        TransactionType.INCOME.name -> tr("收入")
        TransactionType.EXPENSE.name -> tr("支出")
        else -> tr("方向待确认")
    }
    val time = remember(row.timestamp) {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(row.timestamp))
    }
    val details = buildList {
        add(ledgerTransactionSourceLabel(row.source))
        add(ledgerTransactionSourceTag(row))
        reviewOrderSuffix(row.sourceTransactionId)?.let { add(tr("订单尾号") + " ····" + it) }
        if (!row.evidenceImageName.isNullOrBlank()) add(tr("有截图凭据"))
    }.distinct().joinToString(" · ")
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            direction + " " + row.reviewAmount(),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(row.merchant.ifBlank { tr("未知商户") }, style = MaterialTheme.typography.bodyMedium)
        Text(
            time + (if (row.eventTimeNeedsConfirmation) " · " + tr("时间待确认") else "") + "\n" + details,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun DuplicateReviewChoices(
    original: TransactionEntity?,
    row: TransactionEntity,
    onMerge: (TransactionEntity, TransactionEntity) -> Unit,
    onKeepBoth: (TransactionEntity) -> Unit,
    onDeleteNew: (TransactionEntity) -> Unit,
) {
    // Bind consent to the exact pair, not a position in the review list.
    var confirming by remember(original, row) { mutableStateOf(false) }
    val target = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (original == null) {
        ReviewEvidence(tr("待确认记录："), row)
        Text(tr("原记录不可用（可能来自服务器）"), style = MaterialTheme.typography.bodySmall)
    } else {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            // Keep both sides visible together; don't squeeze them into single-character
            // columns on very narrow screens or when using accessibility font scales.
            if (maxWidth >= 240.dp * LocalDensity.current.fontScale) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ReviewEvidence(tr("疑似原记录："), original, Modifier.weight(1f))
                    ReviewEvidence(tr("新记录："), row, Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReviewEvidence(tr("疑似原记录："), original)
                    ReviewEvidence(tr("新记录："), row)
                }
            }
        }
        val mayMerge = DuplicateReviewPolicy.canMergeReviewedPair(original, row)
        val evidence = when {
            DuplicateReviewPolicy.matchingOrder(original, row) == false -> tr("同一平台的订单号不同，不能合并。")
            !mayMerge -> tr("记录信息冲突，不能合并。请核对后再处理。")
            DuplicateReviewPolicy.matchingOrder(original, row) == true -> tr("同一平台的完整订单号一致。")
            else -> tr("没有可比的订单号。仅凭同额和时间相近，不能判断是同一笔。")
        }
        Text(evidence, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (mayMerge) {
            OutlinedButton(onClick = { confirming = true }, modifier = target) {
                Text(tr("同一笔，保留") + " " + original.reviewAmount())
            }
            if (confirming) {
                QingConfirmationSheet(
                    onDismissRequest = { confirming = false },
                    title = { Text(tr("确认只记一笔？")) },
                    text = {
                        Text(
                            tr("疑似原记录：") + original.reviewAmount() + " · " +
                                original.merchant.ifBlank { tr("未知商户") } + "\n" +
                                tr("保留原记录的金额和时间，补充新记录的信息。新记录将被删除，开启同步后其他设备也会更新。"),
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            if (confirming) {
                                confirming = false
                                onMerge(original, row)
                            }
                        }) { Text(tr("合并为一笔")) }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirming = false }) { Text(tr("取消")) }
                    },
                )
            }
        }
    }
    val both = original?.let { keptPairAmount(it, row) }
    OutlinedButton(onClick = { onKeepBoth(row) }, modifier = target) {
        Text(when {
            original == null -> tr("确认不是重复")
            both != null -> tr("确实是两笔，共") + " " + both
            else -> tr("保留两笔")
        })
    }
    TextButton(onClick = { onDeleteNew(row) }, modifier = target) {
        Text(if (original == null) tr("删除此记录") else tr("删除新记录"), color = MaterialTheme.colorScheme.error)
    }
}

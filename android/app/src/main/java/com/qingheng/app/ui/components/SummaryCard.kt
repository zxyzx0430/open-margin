package com.qingheng.app.ui.components

import com.qingheng.app.ui.motion.rememberJourneyAmount

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qingheng.app.data.budget.BudgetStatus
import com.qingheng.app.data.budget.BudgetSummary
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.theme.QingAmountExpense
import com.qingheng.app.ui.theme.QingAmountIncome
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.theme.QingTypeTokens
import com.qingheng.app.ui.theme.qingColors

@Composable
fun MonthlySummaryCard(
    expenseCents: Long,
    incomeCents: Long,
    modifier: Modifier = Modifier,
    budget: BudgetSummary? = null,
    loading: Boolean = false,
    animateExpense: Boolean = false,
    expenseContext: Any? = null,
) {
    val colors = qingColors
    val diff = incomeCents - expenseCents
    WalletCardSurface(modifier = modifier.fillMaxWidth(), hero = true) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column {
                Text(tr("本月支出"), style = QingTypeTokens.supporting.copy(fontSize = 13.sp), color = colors.textSecondary)
                val displayed = rememberJourneyAmount(expenseCents, expenseContext, animateExpense)
                AutoSizeAmountText(if (loading) "—" else formatCny(displayed), QingTypeTokens.heroAmount,
                    modifier = Modifier.fillMaxWidth(), color = colors.textPrimary, minimumSizeSp = 14f)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryMetric(tr("本月收入"), if (loading) "—" else "+" + formatCny(incomeCents), QingAmountIncome, Modifier.weight(1f))
                SummaryMetric(tr("结余"), if (loading) "—" else (if (diff >= 0) "+" else "−") + formatCny(kotlin.math.abs(diff)),
                    if (diff >= 0) QingAmountIncome else QingAmountExpense, Modifier.weight(1f))
            }
            if (!loading && budget != null) {
                val over = budget.status == BudgetStatus.OVER
                val amount = if (over) budget.spentCents - budget.budgetCents else budget.remainingCents
                val fraction = budget.usedRatio.coerceIn(0f, 1f)
                val fill = if (over) colors.semanticWarning else colors.accentPrimary
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (over) tr("已超预算") else tr("预算剩余"),
                            style = QingTypeTokens.supporting,
                            color = colors.textSecondary,
                        )
                        AutoSizeAmountText(
                            formatCny(amount),
                            QingTypeTokens.numeric(QingTypeTokens.supporting),
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.End,
                            color = if (over) colors.semanticWarning else colors.textPrimary,
                        )
                    }
                    val pill = RoundedCornerShape(QingRadiusTokens.radiusPill)
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(pill).background(colors.accentPrimary.copy(alpha = 0.12f))) {
                        Box(Modifier.fillMaxWidth(fraction).height(4.dp).clip(pill).background(fill))
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryMetric(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = QingTypeTokens.supporting, color = qingColors.textSecondary)
        AutoSizeAmountText(value, QingTypeTokens.rowAmount.copy(fontSize = 15.sp), modifier = Modifier.fillMaxWidth(),
            color = color, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Start, minimumSizeSp = 14f)
    }
}

package com.qingheng.app.ui.screen.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.data.tag.TagSummaryRow
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.AnimatedAmountText
import com.qingheng.app.ui.components.SectionHeader
import com.qingheng.app.ui.components.WalletCardSurface
import com.qingheng.app.ui.components.categoryDisplayName
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary

/** 百分比列定宽。必须是定值：区间宽会让每行框宽随内容浮动，右边缘就齐不了。 */
private val PercentColumnWidth = 52.dp

/** 金额列定宽。按最长可能值（¥88888.88）留够，宁可有富余也不能随内容浮动。 */
private val AmountColumnWidth = 96.dp

/**
 * 分类占比与本月标签占比共用的那一块：同一张环图、同一套图例、同一段入场动画。
 *
 * 两个调用方只负责给数据和标题；环图高度、卡片内边距、图例行高与两列定宽都在
 * 这里定义一次，标签块因此在视觉上与分类块逐像素一致，不会各自漂移。
 *
 * @param labelOf 图例主文案；返回 null 时回落到 [categoryDisplayName]。
 * @param showsRowArrow 图例行尾部是否显示「可下钻」箭头。
 * @param customHeader 分类块下钻时替换标题行的自定义头部；普通场景直接用
 *   [title] + [trailing] 生成与分类块同形态的标题行。
 */
@Composable
internal fun StatsShareCard(
    title: String,
    stats: List<CategoryStat>,
    totalCents: Long,
    centerLabel: String,
    selectedKey: String?,
    onSelectedKeyChange: (String?) -> Unit,
    onRowClick: (CategoryStat) -> Unit,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    note: String? = null,
    emptyHint: String? = null,
    centerAmountPrefix: String = "",
    customHeader: (@Composable () -> Unit)? = null,
    labelOf: (CategoryStat) -> String? = { null },
    showsRowArrow: (CategoryStat) -> Boolean = { false },
    /** 扇区与图例色块共用；默认按分类取色，标签块注入自己的配色。 */
    colorOf: (String) -> Color = ::categoryColor,
) {
    val (revealModifier, revealed) = rememberViewportReveal()
    WalletCardSurface(modifier = modifier.fillMaxWidth().then(revealModifier)) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (customHeader != null) {
                customHeader()
            } else {
                SectionHeader(title) {
                    trailing?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelMedium,
                            color = QingTextSecondary,
                        )
                    }
                }
            }
            note?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
            }
            CategoryPieChart(
                stats = stats,
                totalCents = totalCents,
                centerLabel = centerLabel,
                // 环外不再有引线与标签，高度按圆环本体给：短边一半减去留白就是半径。
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                selectedCategory = selectedKey,
                onSliceClick = onSelectedKeyChange,
                contentLabel = title,
                centerAmountPrefix = centerAmountPrefix,
                colorOf = colorOf,
            )
            if (emptyHint != null && stats.isEmpty()) {
                Text(
                    text = emptyHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // 级联而不是齐滚：20 行金额同时跳数字像老虎机，逐行错开 60ms
                // 才读得出「从多到少」的顺序。
                stats.forEachIndexed { index, stat ->
                    CategoryLegendRow(
                        stat = stat,
                        selected = stat.categoryKey == selectedKey,
                        revealed = revealed,
                        index = index,
                        label = labelOf(stat),
                        showsDrilldown = showsRowArrow(stat),
                        dotColor = colorOf(stat.categoryKey),
                        onClick = { onRowClick(stat) },
                    )
                }
            }
        }
    }
}

/**
 * 本月标签占比：与分类占比共用 [StatsShareCard]，不另写一套环图/图例。
 *
 * 分母固定为标签金额合计（一笔账多个标签会分别计入每个标签），所以中心大字
 * 是「标签合计」，不是总支出；各段百分比按同一分母计算，严格合计 100%。
 */
@Composable
internal fun TagShareCard(
    stats: List<TagSummaryRow>,
    selectedKey: String?,
    onSelectedKeyChange: (String?) -> Unit,
    onTagClick: (TagSummaryRow) -> Unit,
) {
    if (stats.isEmpty()) return
    val totalCents = stats.sumOf { it.totalCents }
    val shareStats = tagShareStats(stats)
    val countLabel = tr("%d 个标签").format(stats.size)
    // 标签没有颜色列，直接拿标签名查 categoryColor 会全部落到灰色兜底，
    // 环图各段和图例色点就分不出来。这里按当前展示顺序从分类调色板取色：
    // 调色板本身经过两两色差测试，同一屏内任意两段都不会撞色。
    val colorByKey = remember(stats) {
        val palette = CATEGORY_PALETTE.values.toList()
        stats.mapIndexed { index, row -> row.name to palette[index % palette.size] }.toMap()
    }
    StatsShareCard(
        title = tr("本月标签占比"),
        trailing = countLabel,
        stats = shareStats,
        totalCents = totalCents,
        centerLabel = countLabel,
        centerAmountPrefix = tr("标签合计") + " ",
        selectedKey = selectedKey,
        onSelectedKeyChange = onSelectedKeyChange,
        onRowClick = { stat ->
            stats.firstOrNull { it.name == stat.categoryKey }?.let(onTagClick)
        },
        note = tr("一笔账单有多个标签时会分别计入两个标签"),
        labelOf = { "#${it.categoryKey}" },
        colorOf = { key -> colorByKey[key] ?: categoryColor(key) },
    )
}

/**
 * 纯映射：标签合计 → 环图/图例共用的 [CategoryStat]。
 *
 * 口径与 [com.qingheng.app.data.tag.TagSummaryPolicy.summarize] 完全一致：
 * `totalCents` 是每笔账在該标签下的金额之和，分母是所有标签金额之和，
 * 因此一笔账挂两个标签时会被两个标签各计一次。
 */
internal fun tagShareStats(rows: List<TagSummaryRow>): List<CategoryStat> {
    val total = rows.sumOf { it.totalCents }
    return rows.map { row ->
        CategoryStat(
            categoryKey = row.name,
            totalCents = row.totalCents,
            count = row.count,
            percentage = if (total > 0L) row.totalCents.toFloat() / total else 0f,
        )
    }
}

/**
 * 图例行：色块 + 分类名 + 百分比 + 金额。
 *
 * 色块用的是 [categoryColor]，和扇区同一份颜色映射，不在这里另算一遍，
 * 否则图例颜色和饼图对不上时用户就只能靠猜。选中分类时整行铺一层 surfaceVariant，
 * 环图与图例互相指认。
 */
@Composable
private fun CategoryLegendRow(
    stat: CategoryStat,
    selected: Boolean,
    onClick: () -> Unit,
    revealed: Boolean = true,
    index: Int = 0,
    label: String? = null,
    showsDrilldown: Boolean = false,
    dotColor: Color = categoryColor(stat.categoryKey),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) QingSurfaceVariant else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(50))
                .background(dotColor),
        )
        Text(
            text = label ?: tr(categoryDisplayName(stat.categoryKey)),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // 两列宽度必须是**定值**，不能是 widthIn 区间。
        //
        // widthIn(min = 48.dp, max = 52.dp) 看着像"够宽就行"，实际每行的框宽
        // 仍会随内容在 48~52 之间浮动：contentAlignment = CenterEnd 只保证内容
        // 贴住「自己这个框」的右边，框与框的右边缘并不齐。
        // 截图实测：¥2.00 比 ¥4.00 左移 27px，两者字形宽度一模一样；
        // 百分比列的 4.3% 同样比 48.4% 左偏。宽度钉死后右边缘才是常量。
        Box(
            modifier = Modifier.width(PercentColumnWidth),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                text = categoryPercentText(stat.percentage),
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier.width(AmountColumnWidth),
            contentAlignment = Alignment.CenterEnd,
        ) {
            AnimatedAmountText(
                targetCents = if (revealed) stat.totalCents else 0L,
                style = MaterialTheme.typography.bodyMedium,
                color = QingText,
                fontWeight = FontWeight.SemiBold,
                startDelayMillis = StatsAmountStartDelayMs +
                    QingMotionTokens.staggerDelayMillis(index).toLong(),
            )
        }
        if (showsDrilldown) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowRight,
                contentDescription = tr("查看子分类"),
                tint = QingTextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

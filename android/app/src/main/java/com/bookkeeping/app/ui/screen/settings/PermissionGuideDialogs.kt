package com.bookkeeping.app.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bookkeeping.app.i18n.tr
import com.bookkeeping.app.rom.DeviceRomDetector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.material3.OutlinedButton
import com.bookkeeping.app.rom.RomFamily

/**
 * 权限弹窗的统一骨架。
 *
 * 以前每个权限的引导散在三处：点一行直接甩去系统设置、行下面挂一段小字、
 * 少数几个又塞进折叠区。用户要的是「点进去什么都有」——所以全部收进一个弹窗，
 * 并且顺序固定：
 *
 *   1. 状态 + 配置按钮（在最顶端，用户点进来就是要开它）
 *   2. 通用路径（所有系统都成立的那一步）
 *   3. 机型专属路径（只显示本机这一家，其余折叠）
 *   4. 为什么需要
 *   5. 遇到问题怎么办（可选，具体问题具体给，不是固定模板）
 *
 * 顺序不是审美：把按钮放最上面，是因为用户从小字读不出「我该点哪」，
 * 越往下滚越容易以为这里只是说明。
 */
@Composable
internal fun PermissionGuideDialog(
    title: String,
    statusText: String,
    statusOk: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    SettingsDetailDialog(title, onDismiss) {
        // 状态放在按钮上方，只占一行：用户先要知道自己现在是什么情况，
        // 再决定要不要按那个按钮。
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelLarge,
            color = if (statusOk) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.error
            },
        )
        content()
    }
}

/** 弹窗里的「开启这一项」按钮，整行铺满，永远是第一个可点元素。 */
@Composable
internal fun PermissionGuideAction(
    text: String,
    onClick: () -> Unit,
    emphasized: Boolean = true,
) {
    if (emphasized) {
        Button(
            modifier = Modifier.fillMaxWidth(),
            onClick = onClick,
        ) { Text(text) }
    } else {
        OutlinedButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = onClick,
        ) { Text(text) }
    }
}

/** 通用路径：所有系统都长这样的一步，写在机型分支之前。 */
@Composable
internal fun PermissionGuidePath(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 分区小标题，让弹窗里几段长文字有可扫读的结构。 */
@Composable
internal fun PermissionGuideHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
    )
}

/**
 * 「为什么需要」用主色浅底，和正文区分开。
 *
 * 不用灰底：灰底在深色主题下和普通说明分不清，而这一段恰恰是要被读的
 * ——它回答「我凭什么开这个权限」，是说服力的落点。
 */
@Composable
internal fun PermissionGuideWhy(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = tr("为什么需要？"),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}

/**
 * 「遇到问题怎么办」——具体问题具体给，不是每个弹窗都有。
 *
 * 只有真的存在一个已知的、用户自己会撞上的坑时才挂这一段；
 * 凑数的通用建议不放，那只会让真正的问题被淹没。
 */
@Composable
internal fun PermissionGuideTrouble(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = tr("遇到问题怎么办？"),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}

/**
 * 机型路径：只把本机这一段摊开，其余收在「其他机型」下面。
 *
 * 六段品牌路径平铺的时候，用户要在里面找自己那台，另外五段是纯噪音；
 * 而识别机型的能力本来就写在 DeviceRomDetector 里，一直没有被界面用上。
 */
@Composable
internal fun RomPathSection(
    entries: List<RomPathEntry>,
    modifier: Modifier = Modifier,
) {
    val family = rememberRomFamily()
    val current = entries.firstOrNull { it.matches(family) }
    val others = entries.filter { it !== current }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (current != null) RomPathEntryCard(current, highlighted = true)
        if (others.isNotEmpty()) {
            OthersRomPaths(others)
        }
    }
}

/** 一条机型路径。 */
internal data class RomPathEntry(
    val brand: String,
    val path: String,
    val families: Set<RomFamily> = emptySet(),
) {
    fun matches(family: RomFamily): Boolean = family in families
}

@Composable
private fun RomPathEntryCard(entry: RomPathEntry, highlighted: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.brand,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (highlighted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f),
                )
                if (highlighted) {
                    Text(
                        text = tr("本机"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                text = entry.path,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 其他机型路径默认收起：不需要的人不会被打扰，需要的人点一下就能看。 */
@Composable
private fun OthersRomPaths(entries: List<RomPathEntry>) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        onClick = { expanded = !expanded },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tr("其他机型路径"),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (expanded) tr("收起") else tr("%d 个机型").format(entries.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (expanded) {
                entries.forEach { RomPathEntryCard(it, highlighted = false) }
            }
        }
    }
}

/** 机型只读一次：它不会在页面存活期间变化，每次重组去反射读系统属性是白费。 */
@Composable
private fun rememberRomFamily(): RomFamily = remember {
        runCatching { DeviceRomDetector.current().family }.getOrDefault(RomFamily.AOSP)
    }

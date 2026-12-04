package com.qingheng.app.ui.screen.settings

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

import androidx.compose.foundation.layout.heightIn
import com.qingheng.app.ui.components.WalletCardSurface
import com.qingheng.app.ui.theme.qingColors
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.qingheng.app.ui.components.QingSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.SoftBadge
import com.qingheng.app.ui.components.StatusTone
import com.qingheng.app.ui.theme.QingErrorContainer
import com.qingheng.app.ui.theme.QingMintSoft
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingWarning
import com.qingheng.app.ui.theme.QingWarningContainer

@Composable
fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    WalletCardSurface(modifier = modifier.fillMaxWidth(), onClick = onClick) {
        Column(modifier = Modifier.padding(horizontal = 18.dp), content = content)
    }
}

@Composable
fun SettingsRowDivider() {
    HorizontalDivider(thickness = 0.5.dp, color = qingColors.strokeHairline)
}

@Composable
fun SettingsIconBubble(icon: ImageVector, tone: StatusTone) {
    val tint = if (tone == StatusTone.NEUTRAL) qingColors.textSecondary else when (tone) {
        StatusTone.POSITIVE -> qingColors.accentPrimary
        StatusTone.WARNING -> qingColors.semanticWarning
        StatusTone.ERROR -> qingColors.semanticExpense
        StatusTone.NEUTRAL -> qingColors.textSecondary
    }
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
}

@Composable
private fun SettingsTrailingChevron(clickable: Boolean) {
    if (clickable) {
        Icon(
            Icons.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(16.dp),
        )
    } else {
        // Keep the trailing column width identical to clickable rows so badges
        // and chevrons share the same right edge without faking a tap target.
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
fun SettingsStatusRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    statusText: String,
    tone: StatusTone,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                }
            )
            .heightIn(min = 52.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsIconBubble(icon = icon, tone = tone)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SettingsRowTitle(title)
            SettingsRowSubtitle(subtitle)
        }
        SoftBadge(text = statusText, tone = tone)
        SettingsTrailingChevron(clickable = onClick != null)
    }
}

/**
 * 行标题固定单行：换行会把「双向同步」断成「双向同」+「步」，也很难扫读。
 * 放不下靠精简文案，省略号只是兜底。
 */
@Composable
fun SettingsRowTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun SettingsRowSubtitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onCheckedChange(it) },
            )
            .heightIn(min = 52.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsIconBubble(
            icon = icon,
            tone = if (checked) StatusTone.POSITIVE else StatusTone.NEUTRAL,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SettingsRowTitle(title)
            SettingsRowSubtitle(subtitle)
        }
        QingSwitch(checked = checked, onCheckedChange = null)
    }
}

@Composable
fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailing: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsIconBubble(icon = icon, tone = StatusTone.NEUTRAL)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SettingsRowTitle(title)
            SettingsRowSubtitle(subtitle)
        }
        if (trailing != null) {
            Text(
                trailing,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SettingsTrailingChevron(clickable = true)
    }
}

@Composable
fun SettingsHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
    )
}

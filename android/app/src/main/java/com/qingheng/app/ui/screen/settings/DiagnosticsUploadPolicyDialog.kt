package com.qingheng.app.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary

/**
 * 只读说明：诊断日志上传的内容、用途、保存期限与删除方式。
 * 文案必须与诊断页的实际行为一致，这里不提供任何上传开关或网络操作。
 */
@Composable
internal fun DiagnosticsUploadPolicyDialog(onDismiss: () -> Unit) {
    val sections = listOf(
        tr("你发送的是什么") to tr(
            "只有你主动点「直接发送给开发者」时，才会把最近 7 天的诊断日志传到清衡的自托管服务器。内容包括：每笔账的处理步骤和失败原因；待确认账单的金额、商户名和疑似重复标记；设备型号、Android 版本、App 版本；你填写的问题描述和可选联系方式；原始文本（通知内容、短信、页面识别文字、语音转写，未脱敏）：默认包含，发送前可以关掉。不会包含你的完整账本、截图原图、账户密码或通讯录。",
        ),
        tr("用来做什么") to tr(
            "仅用于定位和修复你报告的问题。不用于广告、不用于训练模型，不卖给或共享给任何第三方。",
        ),
        tr("存在哪里、谁能看") to tr(
            "存在清衡项目维护者自己的服务器上，只有维护者本人查看，不上传到任何第三方分析平台。",
        ),
        tr("保存多久") to tr("最长保留 7 天，到期自动删除。"),
        tr("怎么删除") to tr(
            "带上反馈编号，在 GitHub 仓库（github.com/zxyzx0430/open-margin）提 Issue 说明要删除，确认后删除对应记录。",
        ),
        tr("不想上传也可以") to tr(
            "诊断页提供「本地分享」，由你自己把日志文件发到邮件或提 GitHub Issue，全程不经过我们的服务器。",
        ),
    )

    SettingsDetailDialog(
        title = tr("清衡诊断日志上传说明"),
        onDismiss = onDismiss,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = QingSurfaceVariant.copy(alpha = 0.45f),
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)) {
                sections.forEachIndexed { index, (heading, body) ->
                    if (index > 0) {
                        HorizontalDivider(color = QingOutline.copy(alpha = 0.55f))
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = heading,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = QingText,
                        )
                        Text(
                            text = body,
                            style = MaterialTheme.typography.bodySmall,
                            color = QingTextSecondary,
                        )
                    }
                }
            }
        }
        Text(
            text = tr(
                "注：设置里的「反馈问题」走邮件 / GitHub，只带版本与机型，不含账本内容。",
            ),
            style = MaterialTheme.typography.bodySmall,
            color = QingTextSecondary,
        )
    }
}

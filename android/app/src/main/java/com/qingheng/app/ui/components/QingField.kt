package com.qingheng.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.theme.qingColors

/** 字段标签：框外、labelMedium 12sp/Medium、onSurfaceVariant。 */
@Composable
fun QingFieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * 字段容器：surfaceElevated 实底、14dp 圆角、无描边；聚焦时由调用方传
 * [focused] = true，容器才画 1dp QingPrimary 描边。内容自带 16dp / 14dp
 * 内边距，单行最小高 48dp。
 */
@Composable
fun QingFieldBox(
    modifier: Modifier = Modifier,
    focused: Boolean = false,
    content: @Composable () -> Unit,
) {
    val borderWidth = QingFieldSpec.borderWidthDp(focused)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = QingFieldSpec.CONTROL_MIN_HEIGHT_DP.dp),
        shape = RoundedCornerShape(QingRadiusTokens.radiusControl),
        color = qingColors.surfaceElevated,
        border = if (borderWidth > 0f) BorderStroke(borderWidth.dp, QingPrimary) else null,
    ) {
        Box(
            modifier = Modifier.padding(
                horizontal = QingFieldSpec.CONTROL_HORIZONTAL_PADDING_DP.dp,
                vertical = QingFieldSpec.CONTROL_VERTICAL_PADDING_DP.dp,
            ),
            contentAlignment = Alignment.CenterStart,
        ) {
            content()
        }
    }
}

/**
 * 标签在框外 + 实底控件的文本字段。编辑页与新增页共用，聚焦时容器出现
 * 1dp 主色描边，失焦无描边（与分类管理 sheet 搜索框同规则）。
 */
@Composable
fun QingField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    focusRequester: FocusRequester? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    placeholder: String? = null,
    errorText: String? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(QingFieldSpec.LABEL_GAP_DP.dp),
    ) {
        QingFieldLabel(label)
        QingFieldBox(focused = focused) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                leadingContent?.invoke()
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .weight(1f)
                        .then(
                            if (focusRequester != null) {
                                Modifier.focusRequester(focusRequester)
                            } else {
                                Modifier
                            }
                        )
                        .semantics {
                            // 标签在框外，读屏需要把它挂回输入框（旧 OutlinedTextField
                            // 的浮动标签自带这层关联）。
                            contentDescription = label
                            errorText?.let { error(it) }
                        },
                    singleLine = singleLine,
                    minLines = minLines,
                    maxLines = maxLines,
                    textStyle = textStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                    keyboardOptions = keyboardOptions,
                    keyboardActions = keyboardActions,
                    cursorBrush = SolidColor(QingPrimary),
                    interactionSource = interactionSource,
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty() && placeholder != null) {
                                Text(
                                    text = placeholder,
                                    style = textStyle,
                                    color = qingColors.textSecondary.copy(alpha = 0.45f),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            innerTextField()
                        }
                    },
                )
            }
        }
        errorText?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

package io.github.mangi.eta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 对话流里的确认卡：一句居中的提问 + 平分的一行动作按钮 + 可选逃逸口。
 *
 * 材质与选项卡（[ChoiceInlineCard]）同一套纯色卡片；流内的卡片不能采样背景，
 * 采样容器嵌套会让 HWUI 渲染栈溢出。
 *
 * @param title 一句话提问，居中，最多两行。
 * @param confirmText 动作按钮文案。
 * @param onConfirm 动作回调。
 * @param onCancel 取消回调。
 * @param modifier 根修饰符，由调用方决定外边距。
 * @param cancelText 取消按钮文案，为空时用默认「取消」。
 * @param destructive 破坏性动作：红色按钮并左置防误触。
 * @param allowCustom 是否显示逃逸口输入行。
 * @param customPlaceholder 逃逸口占位文案。
 * @param onCustom 逃逸口提交；内容原样回传，由调用方以 selected=custom 交回运行器。
 * @param subtitle 具体对象（命令原文、目标路径），让用户看到「要动的是哪一个」。
 * @param notice 补充提示，只在有问题时出现，例如正文没有列出影响范围。
 */
@Composable
internal fun PendingConfirmBar(
    title: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    cancelText: String? = null,
    destructive: Boolean = false,
    allowCustom: Boolean = false,
    customPlaceholder: String = "补充说明…",
    onCustom: (String) -> Unit = {},
    subtitle: String? = null,
    notice: String = "",
) {
    val scheme = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    var customText by remember { mutableStateOf("") }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(color = scheme.surfaceContainer, cornerRadius = 16.dp)
            .padding(horizontal = 14.dp, vertical = 15.dp),
    ) {
        Text(
            text = title,
            style = styles.body1.copy(fontWeight = FontWeight.SemiBold),
            color = scheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = styles.footnote1,
                color = scheme.onSurfaceSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (notice.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = notice,
                style = styles.footnote1,
                color = scheme.onSurfaceSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(13.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 破坏性动作左置，防拇指误触
            if (destructive) {
                ConfirmActionButton(
                    text = confirmText,
                    onClick = onConfirm,
                    destructive = true,
                    modifier = Modifier.weight(1f),
                )
                ConfirmActionButton(
                    text = cancelText ?: stringResource(R.string.action_cancel),
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                )
            } else {
                ConfirmActionButton(
                    text = cancelText ?: stringResource(R.string.action_cancel),
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                )
                ConfirmActionButton(
                    text = confirmText,
                    onClick = onConfirm,
                    primary = true,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (allowCustom) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = customText,
                    onValueChange = { customText = it },
                    singleLine = true,
                    textStyle = styles.footnote1.copy(color = scheme.onSurface),
                    cursorBrush = SolidColor(scheme.primary),
                    modifier = Modifier
                        .weight(1f)
                        .squircleSurface(color = scheme.onSurface.copy(alpha = 0.06f), cornerRadius = 10.dp)
                        .padding(horizontal = 11.dp, vertical = 9.dp),
                    decorationBox = { innerTextField ->
                        if (customText.isEmpty()) {
                            Text(
                                text = customPlaceholder,
                                style = styles.footnote1,
                                color = scheme.onSurfaceSecondary.copy(alpha = 0.6f),
                            )
                        }
                        innerTextField()
                    },
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "发送",
                    style = styles.footnote1,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurfaceSecondary.copy(
                        alpha = if (customText.isBlank()) 0.5f else 1f,
                    ),
                    modifier = Modifier
                        .clickable(enabled = customText.isNotBlank(), role = Role.Button) {
                            val text = customText.trim()
                            if (text.isNotEmpty()) {
                                customText = ""
                                onCustom(text)
                            }
                        }
                        .squircleSurface(color = scheme.onSurface.copy(alpha = 0.08f), cornerRadius = 10.dp)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
    }
}

/**
 * 确认卡里的一个动作按钮：42dp 高、平分一行。
 *
 * 三档语义：破坏性动作用 error 红，正向主操作用 primary 蓝，取消这类次操作用中性灰。
 * 主操作与次操作必须分开，否则两个按钮共用一套配色，看不出该按哪一个。
 */
@Composable
private fun ConfirmActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    primary: Boolean = false,
) {
    val scheme = MiuixTheme.colorScheme
    val background = when {
        destructive -> scheme.error.copy(alpha = 0.16f)
        primary -> scheme.primary.copy(alpha = 0.16f)
        else -> scheme.onSurface.copy(alpha = 0.08f)
    }
    val content = when {
        destructive -> scheme.error
        primary -> scheme.primary
        else -> scheme.onSurface
    }
    Box(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.button,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

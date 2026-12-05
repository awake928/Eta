package io.github.mangi.eta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.tool.ChoiceOption
import io.github.mangi.eta.ui.state.PendingChoice
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 选项卡（ask_user 的 options 形态）的内嵌卡片：标题 + 选项列表 + 逃逸口。
 *
 * 直接渲染在对话流（LazyColumn）里，不是弹窗；点选项或走逃逸口都是「点一次就回填」。
 */
@Composable
internal fun ChoiceInlineCard(
    pending: PendingChoice,
    onPick: (String) -> Unit,
    onCustom: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    var customText by remember { mutableStateOf("") }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(color = scheme.surfaceContainer, cornerRadius = 16.dp)
            .padding(14.dp),
    ) {
        if (pending.question.isNotBlank()) {
            Text(
                text = pending.question,
                style = styles.footnote1,
                color = scheme.onSurfaceSecondary,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }
        pending.options.forEachIndexed { index, option ->
            OptionCard(
                index = index,
                option = option,
                onClick = { onPick(option.label) },
                modifier = Modifier.padding(top = if (index == 0) 0.dp else 7.dp),
            )
        }
        // 逃逸口：选项都不合适时自己写一句
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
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
                            text = "都不满意？自己写一句…",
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
                color = if (customText.isBlank()) scheme.onSurfaceSecondary.copy(alpha = 0.5f) else scheme.primary,
                modifier = Modifier
                    .clickable(enabled = customText.isNotBlank(), role = Role.Button) {
                        val text = customText.trim()
                        if (text.isNotEmpty()) {
                            onCustom(text)
                            customText = ""
                        }
                    }
                    .squircleSurface(color = scheme.onSurface.copy(alpha = 0.08f), cornerRadius = 10.dp)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            )
        }
    }
}

/** 选项卡里的单个选项：淡色圆形序号 + 标题 + 徽章 + 说明。 */
@Composable
internal fun OptionCard(
    index: Int,
    option: ChoiceOption,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(color = scheme.onSurface.copy(alpha = 0.045f), cornerRadius = 12.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .background(scheme.onSurface.copy(alpha = 0.05f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = ('A' + index.coerceIn(0, 25)).toString(),
                style = styles.footnote1,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurfaceSecondary.copy(alpha = 0.75f),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = option.label,
                    style = styles.body1,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
                option.badge?.takeIf { it.isNotBlank() }?.let { badge ->
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = badge,
                        style = styles.footnote1,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .background(scheme.primary.copy(alpha = 0.16f), CircleShape)
                            .padding(horizontal = 8.dp, vertical = 1.dp),
                    )
                }
            }
            option.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                Text(
                    text = detail,
                    style = styles.footnote1,
                    color = scheme.onSurfaceSecondary,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

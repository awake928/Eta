package io.github.mangi.eta.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Send
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 对话流里只绘制主题底色和细边，不嵌套玻璃背景采样。 */
@Composable
internal fun InlineDecisionCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val radius = 24.dp
    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(color = colors.surfaceContainer, cornerRadius = radius)
            .squircleBorder(
                width = 0.5.dp,
                color = colors.outline.copy(alpha = colors.outline.alpha * 0.45f),
                cornerRadius = radius,
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content()
    }
}

@Composable
internal fun DecisionTitle(text: String, textAlign: TextAlign = TextAlign.Start) {
    if (text.isBlank()) return
    Text(
        text = text,
        style = MiuixTheme.textStyles.body1,
        fontWeight = FontWeight.SemiBold,
        color = MiuixTheme.colorScheme.onSurface,
        textAlign = textAlign,
        modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 4.dp),
    )
}

/** 与聊天输入栏一致的圆形发送键；输入法与点按走同一条回复通路。 */
@Composable
internal fun DecisionReplyField(placeholder: String, onCustom: (String) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val style = MiuixTheme.textStyles.footnote1
    val dark = colors.surface.luminance() < 0.5f
    val neutral = colors.onSurface.copy(alpha = if (dark) 0.10f else 0.06f)
    val draft = remember { TextFieldState() }
    val canSend = draft.text.isNotBlank()
    val sendColor by animateColorAsState(
        targetValue = if (canSend) colors.primary else neutral,
        animationSpec = tween(160),
        label = "decision_send",
    )
    fun submit() {
        val text = draft.text.toString().trim()
        if (text.isEmpty()) return
        draft.clearText()
        onCustom(text)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .squircleSurface(color = neutral, cornerRadius = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            state = draft,
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            onKeyboardAction = { submit() },
            textStyle = style.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier.weight(1f),
            decorator = { input ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (draft.text.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = style,
                            color = colors.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    input()
                }
            },
        )
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(enabled = canSend, role = Role.Button, onClick = ::submit)
                .padding(8.dp)
                .background(sendColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Send),
                contentDescription = stringResource(R.string.chat_send),
                tint = if (canSend) colors.onPrimary else colors.disabledOnSurface,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

package io.github.mangi.eta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.tool.ChoiceOption
import io.github.mangi.eta.ui.state.PendingChoice
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 选项为即时动作，推荐徽章不表示已选中。 */
@Composable
internal fun ChoiceInlineCard(
    pending: PendingChoice,
    onPick: (String) -> Unit,
    onCustom: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    InlineDecisionCard(modifier) {
        DecisionTitle(pending.question)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pending.options.forEachIndexed { index, option ->
                OptionCard(index, option, onClick = { onPick(option.label) })
            }
        }
        DecisionReplyField(stringResource(R.string.chat_choice_hint), onCustom)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionCard(index: Int, option: ChoiceOption, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    GlassDialogButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 26.dp, minHeight = 26.dp)
                .background(colors.surfaceContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = ('A' + index).toString(),
                style = styles.footnote1,
                fontWeight = FontWeight.Medium,
                color = colors.onSurfaceSecondary,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            // 窄屏或大字体下让徽章另起一行，优先完整显示选项标题。
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = option.label,
                    style = styles.body1,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                )
                option.badge?.takeIf { it.isNotBlank() }?.let { badge ->
                    Text(
                        text = badge,
                        style = styles.footnote2,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                        modifier = Modifier
                            .background(colors.primary.copy(alpha = 0.12f), CircleShape)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            option.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                Text(
                    text = detail,
                    style = styles.footnote1,
                    color = colors.onSurfaceVariantSummary,
                )
            }
        }
    }
}

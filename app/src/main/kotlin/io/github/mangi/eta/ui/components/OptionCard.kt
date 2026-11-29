package io.github.mangi.eta.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.agent.tool.ChoiceOption
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 选项卡（choose）里的单个竖排卡片项：编号圆标 + 标题 + 可选徽章 + 一行说明，整行可点。 */
@Composable
internal fun OptionCard(
    index: Int,
    option: ChoiceOption,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val letter = ('A' + index.coerceIn(0, 25)).toString()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(
                color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.045f),
                cornerRadius = 14.dp,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = letter,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurfaceSecondary,
            modifier = Modifier.width(24.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = option.label,
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                option.badge?.takeIf { it.isNotBlank() }?.let { badge ->
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = badge,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .squircleSurface(
                                color = MiuixTheme.colorScheme.primary.copy(alpha = 0.16f),
                                cornerRadius = 12.dp,
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            option.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                Text(
                    text = detail,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

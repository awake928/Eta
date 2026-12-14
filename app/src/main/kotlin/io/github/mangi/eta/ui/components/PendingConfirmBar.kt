package io.github.mangi.eta.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.tool.ToolRiskPreview
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 工具审批与 ask_user 共用确认卡；只有后者允许用文字补充回答。 */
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
    customPlaceholder: String = stringResource(R.string.chat_confirm_hint),
    onCustom: (String) -> Unit = {},
    subtitle: String? = null,
    notice: String = "",
    riskPreview: ToolRiskPreview? = null,
) {
    InlineDecisionCard(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DecisionTitle(title, textAlign = TextAlign.Center)
            if (riskPreview != null) {
                RiskDetails(riskPreview)
            } else if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (notice.isNotBlank()) {
                Text(
                    text = notice,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        DialogActions(
            confirmText = confirmText,
            cancelText = cancelText,
            onConfirm = onConfirm,
            onCancel = onCancel,
            destructive = destructive,
            actionsFirst = destructive,
        )
        if (allowCustom) {
            DecisionReplyField(customPlaceholder, onCustom)
        }
    }
}

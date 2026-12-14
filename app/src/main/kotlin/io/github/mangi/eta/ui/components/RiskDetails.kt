package io.github.mangi.eta.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.tool.ToolRiskPreview
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 只展示运行时提供的预览。展开与滚动不触发授权，也不向模型回传内容。 */
@Composable
internal fun RiskDetails(preview: ToolRiskPreview) = key(preview) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (preview.targets.isNotEmpty()) {
            if (preview.category == "删除文件") {
                Text(
                    text = stringResource(R.string.risk_delete_targets, preview.targets.size),
                    style = styles.footnote1,
                    color = colors.onSurfaceSecondary,
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth()
                    .squircleSurface(color = colors.surfaceVariant, cornerRadius = 14.dp)
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                preview.targets.forEachIndexed { index, target ->
                    val label = when (preview.category) {
                        "移动覆盖文件" -> if (index == 0) R.string.risk_source else R.string.risk_destination
                        "覆盖文件" -> R.string.risk_destination
                        else -> null
                    }
                    Column {
                        if (label != null) {
                            Text(stringResource(label), style = styles.footnote2, color = colors.onSurfaceSecondary)
                        }
                        val name = target.substringAfterLast('/').ifBlank { target }
                        Text(name, style = styles.footnote1, fontWeight = FontWeight.Medium, color = colors.onSurface)
                        if (name != target) {
                            Text(
                                text = target.removeSuffix(name),
                                style = styles.footnote2,
                                color = colors.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
        Text(
            text = stringResource(impactMessage(preview.category)),
            style = styles.footnote1,
            color = colors.onSurface,
        )
        if (preview.uncertain) {
            Text(
                text = stringResource(if (preview.truncated) R.string.risk_truncated else R.string.risk_unknown),
                style = styles.footnote1,
                color = colors.error,
            )
        }
        if (preview.command.isNotBlank()) {
            var expanded by remember { mutableStateOf(preview.uncertain) }
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(if (expanded) R.string.risk_hide_command else R.string.risk_show_command),
                    style = styles.footnote1,
                    color = colors.onSurfaceSecondary,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                    contentDescription = null,
                    modifier = Modifier.size(14.dp).rotate(if (expanded) -90f else 90f),
                    tint = colors.onSurfaceSecondary,
                )
            }
            if (expanded) {
                Text(
                    text = preview.command,
                    style = styles.footnote2.copy(fontFamily = EtaMonospace),
                    color = colors.onSurface,
                    modifier = Modifier.fillMaxWidth()
                        .squircleSurface(color = colors.surfaceVariant, cornerRadius = 14.dp)
                        .heightIn(max = 200.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                )
            }
        }
    }
}

private fun impactMessage(category: String) = when (category) {
    "删除文件" -> R.string.risk_delete
    "清空文件" -> R.string.risk_truncate
    "覆盖文件", "写入敏感目录" -> R.string.risk_write
    "移动覆盖文件" -> R.string.risk_move
    "卸载应用" -> R.string.risk_uninstall
    "清除应用数据" -> R.string.risk_clear
    "修改应用权限" -> R.string.risk_permissions
    "写入磁盘" -> R.string.risk_disk
    "格式化分区" -> R.string.risk_format
    "重启设备" -> R.string.risk_reboot
    "结束 Eta 进程" -> R.string.risk_stop
    "修改系统属性", "修改系统设置", "切换系统开关" -> R.string.risk_system
    else -> R.string.risk_other
}

package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.tool.ToolRiskPreview

/**
 * 界面上正在等待用户点选的工具确认。
 *
 * [riskPreview] 仅供当前审批展示，包含目标和可展开的命令，不含文件内容参数。
 * [summary] 是普通审批或旧事件的短摘要；
 * [notice] 是补充提示，例如正文没有列出影响范围，为空表示正文已经说清；
 * [actionLabel] 是动作按钮上的动词（删除／卸载／重启），为空时界面回退到通用文案。
 */
internal data class PendingToolConfirmation(
    val runId: String,
    val toolCallId: String,
    val toolName: String,
    val summary: String,
    val notice: String = "",
    val actionLabel: String = "",
    val riskPreview: ToolRiskPreview? = null,
)

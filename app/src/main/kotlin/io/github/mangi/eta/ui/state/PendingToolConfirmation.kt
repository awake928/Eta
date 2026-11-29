package io.github.mangi.eta.ui.state

/**
 * 界面上正在等待用户点选的工具确认。
 *
 * 只保留渲染必需的字段；原始参数不进这个对象，避免把敏感内容带进 UI 状态层。
 */
internal data class PendingToolConfirmation(
    val runId: String,
    val toolCallId: String,
    val toolName: String,
    val summary: String,
)

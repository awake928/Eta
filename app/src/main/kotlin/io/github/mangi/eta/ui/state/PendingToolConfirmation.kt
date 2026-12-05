package io.github.mangi.eta.ui.state

/**
 * 界面上正在等待用户点选的工具确认。
 *
 * 只保留渲染必需的字段；原始参数不进这个对象，避免把敏感内容带进 UI 状态层。
 *
 * [summary] 是这次动作的具体对象（命令原文等），让用户看到「要动的是哪一个」；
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
)

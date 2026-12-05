package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.tool.ChoiceOption

/** 界面上的确认卡片：一句话 + 两个按钮，可选的输入框当逃逸口。 */
data class PendingChoice(
    val runId: String,
    val toolCallId: String,
    val question: String,
    val confirmLabel: String,
    val cancelLabel: String,
    /** 动作不可恢复时用红色按钮并放到左边，防止拇指误触。 */
    val destructive: Boolean,
    /** 非空表示这是 ask_user 的选项卡形态：竖排渲染，点选后回传对应 label。 */
    val options: List<ChoiceOption> = emptyList(),
)

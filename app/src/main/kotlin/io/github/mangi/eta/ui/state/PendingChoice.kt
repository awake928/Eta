package io.github.mangi.eta.ui.state

/** 界面上的选项卡片；options 在这里已解析好，渲染层不再碰 JSON。 */
data class PendingChoice(
    val runId: String,
    val toolCallId: String,
    val question: String,
    val options: List<ChoiceOption>,
    val allowCustomText: Boolean,
)

data class ChoiceOption(
    val label: String,
    val detail: String,
)

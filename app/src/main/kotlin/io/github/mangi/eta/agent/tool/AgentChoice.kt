package io.github.mangi.eta.agent.tool

/**
 * 用户在选项卡片上的回答。
 *
 * [selected] 命中某个选项的 label 时表示点选；为 "custom" 时表示用户自己写了话，
 * 内容在 [text] 里——那句话可能是方案、疑问或否定，需要调用方自己判断意图。
 */
internal data class ChoiceAnswer(
    val selected: String,
    val text: String,
) {
    val isEmpty: Boolean get() = selected.isBlank() && text.isBlank()

    companion object {
        val EMPTY = ChoiceAnswer("", "")
    }
}

/**
 * 选项卡（ask_user 的 options 形态）里的一个可选项。
 *
 * [label] 是标题，用户点中后原样回传；[detail] 是一行说明；[badge] 是可选推荐标签，
 * 例如「我的首选」，渲染成胶囊徽章。三者都只在 UI 层消费，不进入执行逻辑。
 */
data class ChoiceOption(
    val label: String,
    val detail: String? = null,
    val badge: String? = null,
)

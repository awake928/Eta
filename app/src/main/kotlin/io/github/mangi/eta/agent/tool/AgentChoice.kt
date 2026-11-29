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

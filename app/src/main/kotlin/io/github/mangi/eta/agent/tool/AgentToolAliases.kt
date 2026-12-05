package io.github.mangi.eta.agent.tool

/**
 * 已合并或改名过的工具名 → 现用名。
 *
 * 一个名字消失后会留下三类死引用，都在这里归一：
 * - 持久会话里的历史 tool_calls（会话回放会把旧名字当成本轮响应的一部分发给模型）；
 * - 本地设置里的旧关闭项（关掉 ask_choice 的人不该在合并后发现它又开了）；
 * - 模型照着历史复读的旧名字（执行入口按现用名分发）。
 */
internal object AgentToolAliases {

    private val legacyToCurrent = mapOf(
        "ask_choice" to "ask_user",
        "choose" to "ask_user",
    )

    /** 现用名 → 它继承的全部历史名字（含自己），用于工具开关。 */
    private val currentToNames: Map<String, Set<String>> = buildMap {
        legacyToCurrent.forEach { (legacy, current) ->
            put(current, (get(current).orEmpty()) + legacy)
        }
        legacyToCurrent.values.toSet().forEach { current ->
            put(current, get(current).orEmpty() + current)
        }
    }

    /** 旧名字标记：留给「这段 JSON 里根本没有旧名字」的快速判定，避免每次回放都复制数组。 */
    val legacyMarkers: List<String> get() = legacyToCurrent.keys.toList()

    fun canonical(name: String): String = legacyToCurrent[name] ?: name

    fun namesOf(name: String): Set<String> {
        val current = canonical(name)
        return currentToNames[current] ?: setOf(current)
    }
}

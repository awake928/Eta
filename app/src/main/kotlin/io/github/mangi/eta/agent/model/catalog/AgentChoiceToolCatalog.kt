package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/**
 * 让用户在界面上点选的交互工具。
 *
 * 与确认弹窗共用同一套等待通道，区别在于它由模型主动调用，结果是一个选择或一句话。
 */
internal object AgentChoiceToolCatalog {
    const val ASK_CHOICE = "ask_choice"

    val names: Set<String> get() = setOf(ASK_CHOICE)

    fun appendTo(tools: JSONArray) {
        tools.put(schema())
    }

    fun schema(): JSONObject {
        val properties = JSONObject()
            .put("question", JSONObject().put("type", "string").put("maxLength", 200))
            .put("confirm_label", JSONObject().put("type", "string").put("maxLength", 12))
            .put("cancel_label", JSONObject().put("type", "string").put("maxLength", 12))
            .put("destructive", JSONObject().put("type", "boolean"))

        return AgentToolSchema.function(
            name = ASK_CHOICE,
            description = "让用户在界面上确认或选择后继续。只做二选一：确认执行，或取消。" +
                "question 写人话，比如「清理这 3 个文件？」「发送到「鱼」？」「删除这个目录？」，不要带工具名和参数。" +
                "confirm_label 是动作按钮的文字，写具体动作：清理／发送／卸载／允许，两到四个字。" +
                "cancel_label 省略时用「取消」。" +
                "destructive 为 true 表示这个动作不可恢复（删除、卸载、覆盖），界面会用红色按钮并把它放在左边防误触；" +
                "发送、上传这类用 false。" +
                "要让用户看的正文、清单、原文，先写在普通回复里，不要塞进 question。" +
                "返回 {\"selected\":\"confirm\"} 表示用户点了动作按钮，返回 {\"selected\":\"cancel\"} 表示取消，" +
                "返回 {\"kind\":\"message\",\"text\":\"...\"} 表示用户自己写了句话——先判断意图再行动；" +
                "返回 {\"code\":\"CHOICE_TIMEOUT\"} 表示用户没有响应，不要重试。" +
                "只在确实需要用户点头时调用，不要用它确认已经确定的事。",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray().put("question").put("confirm_label")),
        )
    }
}

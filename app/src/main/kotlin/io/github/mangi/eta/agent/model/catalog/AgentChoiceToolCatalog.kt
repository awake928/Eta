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
        val optionItem = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("label", JSONObject().put("type", "string").put("maxLength", 40))
                    .put("detail", JSONObject().put("type", "string").put("maxLength", 120)),
            )
            .put("required", JSONArray().put("label"))

        val options = JSONObject()
            .put("type", "array")
            .put("minItems", 2)
            .put("maxItems", 4)
            .put("items", optionItem)

        val properties = JSONObject()
            .put("question", JSONObject().put("type", "string").put("maxLength", 200))
            .put("options", options)
            .put("allow_custom_text", JSONObject().put("type", "boolean"))

        return AgentToolSchema.function(
            name = ASK_CHOICE,
            description = "向用户展示 2-4 个可选方案，让用户点选而不是打字回复。用户也可以在卡片里直接输入自己的方案或提问。" +
                "只传 2 个且都不带 detail 时，界面会渲染成一左一右两个按钮，此时【第一个必须是拒绝／取消，第二个必须是允许／继续】。" +
                "question 写成一两句人话，比如「删除这 3 个文件？」「发送这条消息？」，不要带参数名或工具名。" +
                "要让用户看的正文、清单、文件列表，先写在普通回复里，不要塞进 options。" +
                "返回 {\"selected\":\"<选项 label>\"} 表示用户选中了某项；" +
                "返回 {\"kind\":\"message\",\"text\":\"...\"} 表示用户说了一句话——这句话可能是方案、疑问或否定，" +
                "先判断意图再行动，不要当成确定的选择直接执行；" +
                "返回 {\"code\":\"CHOICE_TIMEOUT\"} 表示用户没有响应，不要重试。" +
                "只在确实需要用户做取舍时调用，不要用它确认已经确定的事，也不要用它代替普通提问。",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray().put("question").put("options")),
        )
    }
}

package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/**
 * 让用户在界面上点选的选项卡工具（竖排卡片，2-6 个互斥方案）。
 *
 * 与 [AgentChoiceToolCatalog]（ask_choice 二选一确认卡）共用同一条等待通道，但职责不同：
 * choose 只做内容选择、方案对比、偏好收集这类无害选择；危险动作确认永远走 ask_choice。
 */
internal object AgentChooseToolCatalog {
    const val CHOOSE = "choose"

    val names: Set<String> get() = setOf(CHOOSE)

    fun appendTo(tools: JSONArray) {
        tools.put(schema())
    }

    fun schema(): JSONObject {
        val optionSchema = JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("label", JSONObject().put("type", "string").put("maxLength", 40))
                    .put("detail", JSONObject().put("type", "string").put("maxLength", 120))
                    .put("badge", JSONObject().put("type", "string").put("maxLength", 20)),
            )
            .put("required", JSONArray().put("label"))

        val properties = JSONObject()
            .put("question", JSONObject().put("type", "string").put("maxLength", 200))
            .put(
                "options",
                JSONObject()
                    .put("type", "array")
                    .put("minItems", 2)
                    .put("maxItems", 6)
                    .put("items", optionSchema),
            )

        return AgentToolSchema.function(
            name = CHOOSE,
            description = "展示一组互斥方案让用户点选（竖排选项卡）。" +
                "用于方案对比、内容选择、偏好收集这类无害选择；危险动作（删除、外发、卸载等）的确认请用 ask_choice，不要用本工具。" +
                "question 写一句引导语；options 每个含 label（简短标题）、可选 detail（一行说明）、可选 badge（推荐标签，如「我的首选」）。" +
                "2 到 6 个选项。返回 {\"selected\":\"<label>\"} 表示用户选中该项；" +
                "返回 {\"kind\":\"message\",\"text\":\"...\"} 表示用户自己写了句话，先判断意图再行动；" +
                "返回 {\"code\":\"CHOICE_TIMEOUT\"} 表示用户未响应，不要重试。",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray().put("question").put("options")),
        )
    }
}

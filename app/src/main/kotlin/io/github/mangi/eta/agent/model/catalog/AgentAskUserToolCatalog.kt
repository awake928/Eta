package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.json.JSONObject

/**
 * 让用户在界面上做决定的唯一工具。
 *
 * 以前是两张卡两个工具（ask_choice 二选一确认、choose 竖排选项卡），合并后由 options 是否为空决定形态，
 * 两者共用同一条等待通道、同一份回传组装：
 * - options 省略或为空：二选一确认卡，回传 selected 为 confirm／cancel；
 * - options 给 2 到 6 个：竖排选项卡，回传 selected 为用户点中的 label 原文；
 * - 用户走逃逸口自己写一句话：回传 kind=message，原文在 text。
 *
 * 名字合并后旧名（ask_choice／choose）由 [io.github.mangi.eta.agent.tool.AgentToolAliases] 归一，
 * 旧会话的历史 tool_calls 和旧设置里的开关继续有效。
 */
internal object AgentAskUserToolCatalog {
    const val ASK_USER = "ask_user"

    val names: Set<String> get() = setOf(ASK_USER)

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
                    .put("maxItems", 6)
                    .put("items", optionSchema)
                    .put(
                        "description",
                        "省略或留空表示二选一确认卡；需要让用户挑方案时给 2 到 6 个选项。",
                    ),
            )
            .put("confirm_label", JSONObject().put("type", "string").put("maxLength", 12))
            .put("cancel_label", JSONObject().put("type", "string").put("maxLength", 12))
            .put("destructive", JSONObject().put("type", "boolean"))

        return AgentToolSchema.function(
            name = ASK_USER,
            description = "在界面上让用户做一个决定：不给 options 时是二选一确认卡，给 2 到 6 个 options 时是竖排选项卡。" +
                "question 写一句人话引导语，比如「这个方案选哪个？」，不要带工具名和参数。" +
                "删除、卸载、清数据、覆盖、结束自身进程、重启这类不可逆动作不要调用本工具：运行时会强制弹卡，" +
                "先在正文逐个列出要动的对象，涉及路径时照抄路径，不要自己再造一次确认。" +
                "需要动作确认但不是破坏性的事（比如要不要继续某个思路）可不给 options，走二选一确认卡：" +
                "confirm_label 是动作按钮的文字，写具体动作，两到四个字；cancel_label 省略时用「取消」；" +
                "destructive 为 true 表示这个动作不可恢复，界面会用红色按钮并把它放在左边防误触。" +
                "让人挑方案、挑内容、收集偏好时给 2 到 6 个 options：" +
                "每个含 label（简短标题，用户点中后原样回传）、可选 detail（一行说明）、可选 badge（推荐标签，如「我的首选」）；" +
                "选项卡形态没有确认语义，destructive 不生效。" +
                "要让用户看的正文、清单、原文，先写在普通回复里，不要塞进 question。" +
                "返回 {\"selected\":\"confirm\"} 表示用户点了动作按钮，{\"selected\":\"cancel\"} 表示取消，" +
                "{\"selected\":\"<label>\"} 表示用户点中某个选项；" +
                "返回 {\"kind\":\"message\",\"text\":\"...\"} 表示用户自己写了句话——先判断意图再行动；" +
                "返回 {\"code\":\"CHOICE_TIMEOUT\"} 表示用户没有响应，不要重试。" +
                "只在确实需要用户决定时调用，不要用它确认已经确定的事。",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray().put("question")),
        )
    }
}

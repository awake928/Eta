package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.tool.ChoiceAnswer
import org.json.JSONObject

/** 卡片类型：确认卡只有批准/拒绝，选项卡回传用户点中的选项 label。 */
internal enum class ChoiceCardKind { CONFIRM, OPTIONS }

/**
 * 两张卡（ask_choice / choose）共用的回传组装，顺序固定：
 * 逃逸口 > 取消 > 自定义但没内容 > 确认（仅确认卡）> 选项/标记 > 超时。
 *
 * 逃逸口永远排第一：只要 text 非空，用户原文就一定出现在模型看到的 text 字段里，
 * 不会被任何 selected 取值抢先吃掉。kind 只影响「选中了什么」的语义，不影响文字通路。
 * UI 侧以 selected = [AgentRuntimeRunExecutor.CHOICE_CUSTOM]、text = 原文回传。
 */
internal fun choiceAnswerPayload(answer: ChoiceAnswer, kind: ChoiceCardKind): String {
    val payload = when {
        answer.text.isNotBlank() ->
            JSONObject()
                .put("ok", true)
                .put("kind", "message")
                .put("text", answer.text)
                .put(
                    "selected",
                    answer.selected.ifBlank { AgentRuntimeRunExecutor.CHOICE_CUSTOM },
                )
        answer.selected == AgentRuntimeRunExecutor.CHOICE_CANCEL ->
            JSONObject()
                .put("ok", true)
                .put("selected", AgentRuntimeRunExecutor.CHOICE_CANCEL)
                .put("message", "用户取消，不要重试")
        answer.selected == AgentRuntimeRunExecutor.CHOICE_CUSTOM ->
            JSONObject()
                .put("ok", false)
                .put("code", "NO_ANSWER")
                .put("message", "用户点了自定义但没输入内容，本步没有可用回答")
        answer.selected == AgentRuntimeRunExecutor.CHOICE_CONFIRM && kind == ChoiceCardKind.CONFIRM ->
            JSONObject().put("ok", true).put("selected", AgentRuntimeRunExecutor.CHOICE_CONFIRM)
        answer.selected.isNotBlank() ->
            JSONObject().put("ok", true).put("selected", answer.selected)
        else ->
            JSONObject()
                .put("ok", false)
                .put("code", "CHOICE_TIMEOUT")
                .put("message", "用户没有回答，本步结束，不要重试")
    }
    return payload.toString()
}

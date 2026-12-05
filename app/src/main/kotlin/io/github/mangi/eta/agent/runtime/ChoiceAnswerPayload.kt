package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.tool.ChoiceAnswer
import org.json.JSONObject

/**
 * ask_user 的回传组装，顺序固定：
 * 逃逸口 > 取消 > 自定义但没内容 > 用户点中的值 > 超时。
 *
 * 逃逸口永远排第一：只要 text 非空，用户原文就一定出现在模型看到的 text 字段里，
 * 不会被任何 selected 取值抢先吃掉。UI 侧以 selected = [AgentRuntimeRunExecutor.CHOICE_CUSTOM]、
 * text = 原文回传。
 *
 * 确认卡与选项卡共用这一份组装，区别只在 selected 的取值：确认卡是 confirm／cancel，
 * 选项卡是 label 原文——所以不需要再按卡片类型分支：
 * 选项恰好叫 confirm 时，回传结果与确认卡的批准完全一致，语义也一致。
 */
internal fun choiceAnswerPayload(answer: ChoiceAnswer): String {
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

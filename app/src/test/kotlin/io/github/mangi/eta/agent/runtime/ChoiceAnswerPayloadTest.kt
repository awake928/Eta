package io.github.mangi.eta.agent.runtime

import io.github.mangi.eta.agent.tool.ChoiceAnswer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁住「用户在卡片上输入的文字必须原样到达模型」这条通路。
 *
 * 两张卡（ask_choice / choose）共用同一份组装实现，这里对两种卡片类型都覆盖，
 * 避免以后只改一边又出现「输入了却只收到一个标记」。
 */
class ChoiceAnswerPayloadTest {

    private fun payload(answer: ChoiceAnswer, kind: AgentRuntimeRunExecutor.ChoiceCardKind): JSONObject =
        JSONObject(AgentRuntimeRunExecutor.choiceAnswerPayload(answer, kind))

    private val confirmCard = AgentRuntimeRunExecutor.ChoiceCardKind.CONFIRM
    private val optionsCard = AgentRuntimeRunExecutor.ChoiceCardKind.OPTIONS

    @Test
    fun escapeTextIsDeliveredOnOptionsCard() {
        val json = payload(ChoiceAnswer("custom", "选项c"), optionsCard)
        assertTrue(json.getBoolean("ok"))
        assertEquals("message", json.getString("kind"))
        assertEquals("选项c", json.getString("text"))
    }

    @Test
    fun escapeTextIsDeliveredOnConfirmCard() {
        val json = payload(ChoiceAnswer("custom", "只删第 1 个，别的留"), confirmCard)
        assertTrue(json.getBoolean("ok"))
        assertEquals("message", json.getString("kind"))
        assertEquals("只删第 1 个，别的留", json.getString("text"))
    }

    @Test
    fun escapeTextSurvivesSpecialCharacters() {
        val raw = "先别删\n留着 /tmp 里的 a\"b\" 和 100% 的东西"
        val json = payload(ChoiceAnswer("custom", raw), confirmCard)
        assertEquals(raw, json.getString("text"))
    }

    @Test
    fun emptyCustomDoesNotFakeASelection() {
        val json = payload(ChoiceAnswer("custom", ""), confirmCard)
        assertFalse(json.getBoolean("ok"))
        assertEquals("NO_ANSWER", json.getString("code"))
    }

    @Test
    fun confirmKeepsItsMeaningOnConfirmCard() {
        val json = payload(ChoiceAnswer("confirm", ""), confirmCard)
        assertTrue(json.getBoolean("ok"))
        assertEquals("confirm", json.getString("selected"))
    }

    @Test
    fun cancelKeepsItsMeaningOnBothCards() {
        listOf(confirmCard, optionsCard).forEach { kind ->
            val json = payload(ChoiceAnswer("cancel", ""), kind)
            assertTrue(json.getBoolean("ok"))
            assertEquals("cancel", json.getString("selected"))
        }
    }

    @Test
    fun optionLabelRoundTripsUntouched() {
        val json = payload(ChoiceAnswer("底部固定条", ""), optionsCard)
        assertTrue(json.getBoolean("ok"))
        assertEquals("底部固定条", json.getString("selected"))
    }

    @Test
    fun optionLabelNamedConfirmIsNotMistakenForApproval() {
        // 确认卡专用的 confirm 判定不能污染选项卡
        val json = payload(ChoiceAnswer("confirm", ""), optionsCard)
        assertTrue(json.getBoolean("ok"))
        assertEquals("confirm", json.getString("selected"))
    }

    @Test
    fun noAnswerIsTimeout() {
        val json = payload(ChoiceAnswer("", ""), optionsCard)
        assertFalse(json.getBoolean("ok"))
        assertEquals("CHOICE_TIMEOUT", json.getString("code"))
    }
}

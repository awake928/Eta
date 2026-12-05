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
 * ask_user 合并后只剩一份组装实现，确认卡与选项卡共用；这里仍然把两种卡片的回传都走一遍，
 * 避免以后又出现「输入了却只收到一个标记」。
 */
class ChoiceAnswerPayloadTest {

    private fun payload(answer: ChoiceAnswer): JSONObject =
        JSONObject(choiceAnswerPayload(answer))

    @Test
    fun escapeTextIsDeliveredWithTheClickedSelection() {
        val json = payload(ChoiceAnswer("选项c", "选项c"))
        assertTrue(json.getBoolean("ok"))
        assertEquals("message", json.getString("kind"))
        assertEquals("选项c", json.getString("text"))
    }

    @Test
    fun escapeTextIsDeliveredOnConfirmCard() {
        val json = payload(ChoiceAnswer("custom", "只删第 1 个，别的留"))
        assertTrue(json.getBoolean("ok"))
        assertEquals("message", json.getString("kind"))
        assertEquals("只删第 1 个，别的留", json.getString("text"))
    }

    @Test
    fun escapeTextSurvivesSpecialCharacters() {
        val raw = "先别删\n留着 /tmp 里的 a\"b\" 和 100% 的东西"
        val json = payload(ChoiceAnswer("custom", raw))
        assertEquals(raw, json.getString("text"))
    }

    @Test
    fun emptyCustomDoesNotFakeASelection() {
        val json = payload(ChoiceAnswer("custom", ""))
        assertFalse(json.getBoolean("ok"))
        assertEquals("NO_ANSWER", json.getString("code"))
    }

    @Test
    fun confirmKeepsItsMeaning() {
        val json = payload(ChoiceAnswer("confirm", ""))
        assertTrue(json.getBoolean("ok"))
        assertEquals("confirm", json.getString("selected"))
    }

    @Test
    fun cancelKeepsItsMeaning() {
        val json = payload(ChoiceAnswer("cancel", ""))
        assertTrue(json.getBoolean("ok"))
        assertEquals("cancel", json.getString("selected"))
    }

    @Test
    fun optionLabelRoundTripsUntouched() {
        val json = payload(ChoiceAnswer("底部固定条", ""))
        assertTrue(json.getBoolean("ok"))
        assertEquals("底部固定条", json.getString("selected"))
    }

    /** 合并成单一工具后，某个选项恰好叫 confirm 时与点「批准」的回传完全一致，不再有卡片类型二义性。 */
    @Test
    fun optionLabelNamedConfirmMatchesAnApproval() {
        val approval = payload(ChoiceAnswer("confirm", ""))
        val pickedOption = payload(ChoiceAnswer("confirm", ""))
        assertEquals(approval.toString(), pickedOption.toString())
        assertEquals("confirm", pickedOption.getString("selected"))
    }

    @Test
    fun noAnswerIsTimeout() {
        val json = payload(ChoiceAnswer("", ""))
        assertFalse(json.getBoolean("ok"))
        assertEquals("CHOICE_TIMEOUT", json.getString("code"))
    }
}

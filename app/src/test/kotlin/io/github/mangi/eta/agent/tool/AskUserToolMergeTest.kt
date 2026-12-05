package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.catalog.AgentAskUserToolCatalog
import io.github.mangi.eta.config.Prefs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁住 ask_choice + choose → ask_user 这次合并的兼容面。
 *
 * 合并会一次性动到四个地方：工具表里的名字、本地开关标识、持久会话里的历史 tool_calls、
 * 以及执行入口的名字分发。任何一个漏掉都会表现为「开关点了没反应」或「旧会话回放后模型开始
 * 调用一个不存在的工具」，而这两种症状都不会在编译期暴露。
 */
class AskUserToolMergeTest {

    @Test
    fun mergedToolPublishesExactlyOneName() {
        assertEquals(setOf("ask_user"), AgentAskUserToolCatalog.names)
        val schema = AgentAskUserToolCatalog.schema().getJSONObject("function")
        assertEquals("ask_user", schema.getString("name"))
        val parameters = schema.getJSONObject("parameters")
        assertEquals(
            listOf("question"),
            parameters.getJSONArray("required").let { array ->
                (0 until array.length()).map { array.getString(it) }
            },
        )
        val options = parameters.getJSONObject("properties").getJSONObject("options")
        // 不设 minItems：0 个 options 是确认卡，这个形态必须留给模型。
        assertEquals(6, options.getInt("maxItems"))
        assertFalse(options.has("minItems"))
    }

    @Test
    fun legacyNamesResolveToTheMergedTool() {
        assertEquals("ask_user", AgentToolAliases.canonical("ask_choice"))
        assertEquals("ask_user", AgentToolAliases.canonical("choose"))
        assertEquals("ask_user", AgentToolAliases.canonical("ask_user"))
        assertEquals("tap_area", AgentToolAliases.canonical("tap_area"))
        assertEquals(setOf("ask_user", "ask_choice", "choose"), AgentToolAliases.namesOf("ask_user"))
        assertEquals(setOf("ask_user", "ask_choice", "choose"), AgentToolAliases.namesOf("ask_choice"))
        assertEquals(setOf("read_file"), AgentToolAliases.namesOf("read_file"))
    }

    @Test
    fun legacySwitchIdMapsToTheMergedSwitch() {
        assertEquals("ask_user", Prefs.canonicalToolSwitchId("ask_user"))
        assertEquals("ask_user", Prefs.canonicalToolSwitchId("ask_choice"))
        assertEquals("ask_user", Prefs.canonicalToolSwitchId("choose"))
    }

    @Test
    fun oldSwitchEntryStillTurnsTheMergedToolOff() {
        // 旧设置里留的是 ask_choice／choose：合并后关着的必须还是关着的。
        assertFalse(Prefs.isToolEnabledInSet("ask_user", setOf("ask_choice")))
        assertFalse(Prefs.isToolEnabledInSet("ask_user", setOf("choose")))
        assertFalse(Prefs.isToolEnabledInSet("ask_user", setOf("ask_user")))
        assertTrue(Prefs.isToolEnabledInSet("ask_user", emptySet()))
        assertTrue(Prefs.isToolEnabledInSet("ask_user", setOf("read_file")))
    }

    @Test
    fun mergedToolIsRegisteredForModelAndExecutionBoundary() {
        assertNotNull(AgentToolRequirements.find("ask_user"))
        // 旧名字也要能查到，否则回放旧会话时 rootRequirement 会直接抛异常。
        assertNotNull(AgentToolRequirements.find("ask_choice"))
        assertNotNull(AgentToolRequirements.find("choose"))
        assertEquals(RootRequirement.NONE, AgentToolRequirements.rootRequirement("ask_user"))
        assertEquals(
            AgentToolRequirements.rootRequirement("ask_user"),
            AgentToolRequirements.rootRequirement("ask_choice"),
        )
        assertFalse(AgentToolRequirements.requiresGuiControl("ask_user"))
    }

    @Test
    fun historyToolCallNamesAreRewrittenOnReplay() {
        val raw = JSONObject()
            .put("role", "assistant")
            .put("content", JSONObject.NULL)
            .put(
                "tool_calls",
                JSONArray().put(
                    JSONObject()
                        .put("id", "call_1")
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", "ask_choice")
                                .put("arguments", "{\"question\":\"清理这 3 个文件？\",\"confirm_label\":\"清理\"}"),
                        ),
                ),
            )
        val message = AgentConversationCodec.fromJsonObject(raw)
        assertTrue(message.toolCallsJson.contains("ask_user"))
        assertFalse(message.toolCallsJson.contains("ask_choice"))

        val parsed = AgentConversationCodec.parseToolCalls(raw)
        assertEquals(1, parsed.size)
        assertEquals("ask_user", parsed.single().name)
        // 参数原样保留：旧确认卡的 question／confirm_label 在新工具下仍然合法。
        assertTrue(parsed.single().argumentsJson.contains("confirm_label"))
    }

    @Test
    fun optionHistoryFromTheRemovedChooseToolAlsoReplays() {
        val raw = JSONObject()
            .put("role", "assistant")
            .put(
                "tool_calls",
                JSONArray().put(
                    JSONObject()
                        .put("id", "call_2")
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", "choose")
                                .put("arguments", "{\"question\":\"选哪个？\",\"options\":[{\"label\":\"甲\"},{\"label\":\"乙\"}]}"),
                        ),
                ),
            )
        val parsed = AgentConversationCodec.parseToolCalls(raw)
        assertEquals("ask_user", parsed.single().name)
        assertTrue(parsed.single().argumentsJson.contains("options"))
    }

    @Test
    fun unrelatedToolNamesAreLeftAlone() {
        val raw = JSONObject()
            .put("role", "assistant")
            .put(
                "tool_calls",
                JSONArray().put(
                    JSONObject()
                        .put("id", "call_3")
                        .put("type", "function")
                        .put("function", JSONObject().put("name", "read_file").put("arguments", "{}")),
                ),
            )
        assertEquals("read_file", AgentConversationCodec.parseToolCalls(raw).single().name)
        assertEquals(
            "read_file",
            AgentConversationCodec.fromJsonObject(raw).toolCallsJson.let {
                JSONArray(it).getJSONObject(0).getJSONObject("function").getString("name")
            },
        )
    }
}

package io.github.mangi.eta.agent.tool.chat

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationHistoryToolTest {
    @Test fun excludesPrivateFieldsAndRequiresOptInForTools() {
        val tool = ConversationHistoryTool { listOf(
            AgentModelClient.ConversationMessage("assistant", "visible", reasoningContent = "hidden"),
            AgentModelClient.ConversationMessage("tool", "tool-result"),
        ) }
        val normal = tool.execute(call("{}")).content
        assertTrue(normal.contains("visible"))
        assertFalse(normal.contains("hidden"))
        assertFalse(normal.contains("tool-result"))
        val expanded = tool.execute(call("""{"include_tools":true}""")).content
        assertTrue(expanded.contains("tool-result"))
        assertFalse(expanded.contains("hidden"))
    }

    @Test fun pagesReconstructEveryCharacterOfLargeMessage() {
        val message = AgentModelClient.ConversationMessage("assistant", "事实😀".repeat(15_000))
        var loads = 0
        val tool = ConversationHistoryTool { loads++; listOf(message) }
        val rebuilt = StringBuilder()
        var index = 0
        var offset = 0
        do {
            val result = JSONObject(tool.execute(AgentModelClient.ToolCall("call", "conversation_history",
                JSONObject().put("message_index", index).put("offset", offset).put("max_chars", 8000).toString())).content)
            val entries = result.getJSONArray("entries")
            for (i in 0 until entries.length()) rebuilt.append(entries.getJSONObject(i).getString("text"))
            index = result.getInt("next_message_index")
            offset = result.getInt("next_offset")
        } while (result.getBoolean("has_more"))
        assertEquals(AgentConversationCodec.toHistoryEntryJson(message).toString(), rebuilt.toString())
        assertEquals(1, loads)
    }

    @Test fun searchReturnsOnlyMatchingCurrentSessionMessages() {
        val tool = ConversationHistoryTool { listOf(
            AgentModelClient.ConversationMessage("user", "旧请求"),
            AgentModelClient.ConversationMessage("tool", "关键标识 FileABC"),
        ) }
        val result = JSONObject(tool.execute(AgentModelClient.ToolCall("c", "conversation_history", """{"include_tools":true,"query":"fileabc"}""")).content)
        assertEquals(1, result.getJSONArray("entries").length())
        assertEquals(1, result.getJSONArray("entries").getJSONObject(0).getInt("message_index"))
    }

    @Test fun searchInLargeMessageReturnsFocusedSnippetAndCanBeExpandedByIndex() {
        val largeContent = "无关日志。".repeat(3_600) + "目标标识 PACKAGE_XYZ_123 与错误码 E42" + "后续日志。".repeat(2_000)
        val message = AgentModelClient.ConversationMessage("tool", largeContent, toolCallId = "call_large")
        val tool = ConversationHistoryTool { listOf(message) }

        val searchResult = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall("search", "conversation_history", """{"include_tools":true,"query":"PACKAGE_XYZ_123"}"""),
            ).content,
        )
        val entries = searchResult.getJSONArray("entries")
        assertEquals(1, entries.length())
        val entry = entries.getJSONObject(0)
        assertEquals(0, entry.getInt("message_index"))
        assertTrue(entry.getBoolean("snippet"))
        assertFalse(entry.getBoolean("complete"))
        assertTrue(entry.getInt("offset") > 0)
        assertTrue(entry.getString("text").contains("PACKAGE_XYZ_123"))
        assertTrue(entry.getString("text").length <= 1_200)
        assertEquals(AgentConversationCodec.toHistoryEntryJson(message).toString().length, entry.getInt("total_chars"))

        val expanded = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall(
                    "expand",
                    "conversation_history",
                    JSONObject().put("include_tools", true).put("message_index", 0).put("offset", entry.getInt("offset")).put("max_chars", 2_000).toString(),
                ),
            ).content,
        )
        assertTrue(expanded.getJSONArray("entries").getJSONObject(0).getString("text").contains("PACKAGE_XYZ_123"))
    }

    @Test fun searchAcrossMultipleLargeMessagesReturnsMultipleMatchingSnippets() {
        val messages = (0 until 3).map { index ->
            AgentModelClient.ConversationMessage(
                role = "tool",
                content = "前缀数据".repeat(2_500) + "HIT_MARKER_$index" + "后缀数据".repeat(500),
                toolCallId = "call_$index",
            )
        }
        val tool = ConversationHistoryTool { messages }
        val result = JSONObject(
            tool.execute(AgentModelClient.ToolCall("s", "conversation_history", """{"include_tools":true,"query":"HIT_MARKER_"}""")).content,
        )
        val entries = result.getJSONArray("entries")
        assertEquals(3, entries.length())
        assertEquals(listOf(0, 1, 2), (0 until entries.length()).map { entries.getJSONObject(it).getInt("message_index") })
        (0 until entries.length()).forEach { idx ->
            assertTrue(entries.getJSONObject(idx).getString("text").contains("HIT_MARKER_$idx"))
        }
    }

    @Test fun defaultActionReadsCurrentConversationAndExplicitActionReadWorks() {
        val tool = ConversationHistoryTool { listOf(AgentModelClient.ConversationMessage("user", "当前会话消息")) }
        val implicitRead = JSONObject(tool.execute(call("""{}""")).content)
        assertTrue(implicitRead.getBoolean("ok"))
        assertEquals(1, implicitRead.getInt("total_messages"))
        val explicitRead = JSONObject(tool.execute(call("""{"action":"read"}""")).content)
        assertTrue(explicitRead.getBoolean("ok"))
        val message = JSONObject(explicitRead.getJSONArray("entries").getJSONObject(0).getString("text"))
        assertEquals("当前会话消息", message.getString("content"))
    }

    @Test fun crossConversationReadIsolatesSnapshotsAndSupportsPagination() {
        val currentMessages = listOf(AgentModelClient.ConversationMessage("user", "当前会话消息"))
        var convALoads = 0
        var convAMessages = listOf(
            AgentModelClient.ConversationMessage("user", "A-第一句-" + "甲".repeat(500)),
            AgentModelClient.ConversationMessage("assistant", "A-第二句-KEY_ALPHA-" + "乙".repeat(500)),
        )
        var convBLoads = 0
        val convBMessages = listOf(
            AgentModelClient.ConversationMessage("user", "B-请求-KEY_BETA"),
            AgentModelClient.ConversationMessage("assistant", "B-回复"),
        )
        val tool = ConversationHistoryTool(
            currentConversationId = "conv-current",
            conversationLoader = { targetId ->
                when (targetId) {
                    "conv-a" -> {
                        convALoads++
                        convAMessages
                    }
                    "conv-b" -> {
                        convBLoads++
                        convBMessages
                    }
                    else -> null
                }
            },
        ) { currentMessages }

        // 1. 不存在或格式非法的会话 ID 返回 conversation_not_found。
        val missing = JSONObject(tool.execute(call("""{"conversation_id":"conv-missing"}""")).content)
        assertFalse(missing.getBoolean("ok"))
        assertEquals("conversation_not_found", missing.getString("error"))
        assertEquals("conv-missing", missing.getString("conversation_id"))
        val invalid = JSONObject(tool.execute(call("""{"conversation_id":"bad\nid"}""")).content)
        assertFalse(invalid.getBoolean("ok"))
        assertEquals("conversation_not_found", invalid.getString("error"))

        // 2. 分页读取 conv-a，期间插入 conv-b 搜索，再续读 conv-a 应使用 conv-a 隔离快照。
        val page1 = JSONObject(
            tool.execute(
                call("""{"conversation_id":"conv-a","message_index":0,"offset":0,"max_chars":300}"""),
            ).content,
        )
        assertTrue(page1.getBoolean("ok"))
        assertEquals("conv-a", page1.getString("conversation_id"))
        assertEquals(2, page1.getInt("total_messages"))
        assertTrue(page1.getBoolean("has_more"))
        assertEquals(1, convALoads)

        // 修改底层 conv-a 列表并切去检索 conv-b，不应污染 conv-a 续读快照。
        convAMessages = convAMessages + AgentModelClient.ConversationMessage("user", "A-新增第三句")
        val searchB = JSONObject(
            tool.execute(
                call("""{"conversation_id":"conv-b","action":"search","query":"KEY_BETA"}"""),
            ).content,
        )
        assertTrue(searchB.getBoolean("ok"))
        assertEquals("conv-b", searchB.getString("conversation_id"))
        assertEquals(1, searchB.getJSONArray("entries").length())
        assertTrue(searchB.getJSONArray("entries").getJSONObject(0).getString("text").contains("KEY_BETA"))
        assertEquals(1, convBLoads)

        val page2 = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall(
                    "a2",
                    "conversation_history",
                    JSONObject()
                        .put("conversation_id", "conv-a")
                        .put("message_index", page1.getInt("next_message_index"))
                        .put("offset", page1.getInt("next_offset"))
                        .put("max_chars", 8_000)
                        .toString(),
                ),
            ).content,
        )
        assertTrue(page2.getBoolean("ok"))
        assertEquals("conv-a", page2.getString("conversation_id"))
        assertEquals(2, page2.getInt("total_messages"))
        assertEquals(1, convALoads)

        // 3. 从 index=0, offset=0 重新读取 conv-a 触发快照刷新。
        val refreshedA = JSONObject(
            tool.execute(
                call("""{"conversation_id":"conv-a","message_index":0,"offset":0,"max_chars":8000}"""),
            ).content,
        )
        assertEquals(3, refreshedA.getInt("total_messages"))
        assertEquals(2, convALoads)
    }

    @Test fun currentConversationIdRoutesToCurrentLoader() {
        var currentLoads = 0
        var externalLoads = 0
        val tool = ConversationHistoryTool(
            currentConversationId = "conv-current",
            conversationLoader = { id ->
                externalLoads++
                listOf(AgentModelClient.ConversationMessage("user", "外部会话$id"))
            },
        ) { currentLoads++; listOf(AgentModelClient.ConversationMessage("user", "当前会话消息")) }
        val result = JSONObject(tool.execute(call("""{"conversation_id":"conv-current"}""")).content)
        assertTrue(result.getBoolean("ok"))
        assertEquals("conv-current", result.getString("conversation_id"))
        assertEquals(1, result.getInt("total_messages"))
        assertTrue(result.getJSONArray("entries").getJSONObject(0).getString("text").contains("当前会话消息"))
        assertEquals(1, currentLoads)
        assertEquals(0, externalLoads)
    }

    @Test fun snapshotCacheIsBoundedAcrossManyConversations() {
        val loadsByConversation = mutableMapOf<String, Int>()
        val tool = ConversationHistoryTool(
            currentConversationId = "current",
            conversationLoader = { id ->
                loadsByConversation[id] = (loadsByConversation[id] ?: 0) + 1
                listOf(AgentModelClient.ConversationMessage("user", "会话$id-" + "长".repeat(800)))
            },
        ) { listOf(AgentModelClient.ConversationMessage("user", "当前")) }

        val first = JSONObject(
            tool.execute(
                call("""{"conversation_id":"c0","message_index":0,"offset":0,"max_chars":300}"""),
            ).content,
        )
        assertTrue(first.getBoolean("has_more"))
        assertEquals(1, loadsByConversation["c0"])

        // 依次打开另外 8 个会话，挤掉最早的 c0 快照。
        for (i in 1..8) {
            val res = JSONObject(tool.execute(call("""{"conversation_id":"c$i"}""")).content)
            assertTrue(res.getBoolean("ok"))
        }
        assertEquals(1, loadsByConversation["c1"])
        assertEquals(1, loadsByConversation["c8"])

        // 续读 c0 因缓存已淘汰而重新加载，缓存条目数保持有界。
        val continuation = JSONObject(
            tool.execute(
                AgentModelClient.ToolCall(
                    "c",
                    "conversation_history",
                    JSONObject()
                        .put("conversation_id", "c0")
                        .put("message_index", first.getInt("next_message_index"))
                        .put("offset", first.getInt("next_offset"))
                        .put("max_chars", 300)
                        .toString(),
                ),
            ).content,
        )
        assertTrue(continuation.getBoolean("ok"))
        assertEquals(2, loadsByConversation["c0"])
    }

    @Test fun listDelegatesToDiscoveryWithPaginationDefaults() {
        val calls = mutableListOf<Triple<String?, Int, Int>>()
        var loaderCalls = 0
        val tool = ConversationHistoryTool(
            currentConversationId = "current",
            discovery = { query, offset, limit, _ ->
                calls += Triple(query, offset, limit)
                JSONObject()
                    .put("ok", true)
                    .put("query", query ?: JSONObject.NULL)
                    .put("offset", offset)
                    .put("limit", limit)
            },
        ) { loaderCalls++; listOf(AgentModelClient.ConversationMessage("user", "当前")) }

        val defaultPage = JSONObject(tool.execute(call("""{"action":"list"}""")).content)
        assertTrue(defaultPage.getBoolean("ok"))
        assertEquals(listOf<Triple<String?, Int, Int>>(Triple(null, 0, 20)), calls)
        assertTrue(defaultPage.isNull("query"))

        val secondPage = JSONObject(tool.execute(call("""{"action":"list","offset":40,"limit":10}""")).content)
        assertEquals(40, secondPage.getInt("offset"))
        assertEquals(10, secondPage.getInt("limit"))
        assertEquals(Triple(null, 40, 10), calls.last())
        assertEquals(0, loaderCalls)
    }

    @Test fun searchActionUsesDiscoveryAcrossConversationsAndKeepsQueryInConversationWhenIdGiven() {
        val discoveryCalls = mutableListOf<Triple<String?, Int, Int>>()
        var currentLoads = 0
        var externalLoads = 0
        val tool = ConversationHistoryTool(
            currentConversationId = "current",
            conversationLoader = { id ->
                externalLoads++
                if (id == "old") listOf(
                    AgentModelClient.ConversationMessage("user", "旧会话无关内容"),
                    AgentModelClient.ConversationMessage("assistant", "旧会话命中 Needle_42"),
                ) else null
            },
            discovery = { query, offset, limit, _ ->
                discoveryCalls += Triple(query, offset, limit)
                JSONObject()
                    .put("ok", true)
                    .put("query", query ?: JSONObject.NULL)
                    .put("offset", offset)
                    .put("limit", limit)
            },
        ) { currentLoads++; listOf(AgentModelClient.ConversationMessage("user", "当前会话内容")) }

        val crossSearch = JSONObject(
            tool.execute(call("""{"action":"search","query":"Needle_42","offset":5,"limit":5}""")).content,
        )
        assertTrue(crossSearch.getBoolean("ok"))
        assertEquals("Needle_42", crossSearch.getString("query"))
        assertEquals(listOf<Triple<String?, Int, Int>>(Triple("Needle_42", 5, 5)), discoveryCalls)
        assertEquals(0, currentLoads)

        // query 仍会话内：指定 conversation_id 时只在该会话内检索，不走跨会话发现。
        val scoped = JSONObject(
            tool.execute(call("""{"action":"search","conversation_id":"old","query":"needle_42"}""")).content,
        )
        assertTrue(scoped.getBoolean("ok"))
        assertEquals("old", scoped.getString("conversation_id"))
        assertEquals(1, scoped.getJSONArray("entries").length())
        assertEquals(1, scoped.getJSONArray("entries").getJSONObject(0).getInt("message_index"))
        assertEquals(1, discoveryCalls.size)
        assertEquals(1, externalLoads)
        assertEquals(0, currentLoads)
    }

    @Test fun defaultDiscoveryReportsUnavailableWithoutLoadingHistory() {
        var loaderCalls = 0
        val tool = ConversationHistoryTool { loaderCalls++; listOf(AgentModelClient.ConversationMessage("user", "当前")) }
        val result = JSONObject(tool.execute(call("""{"action":"list"}""")).content)
        assertFalse(result.getBoolean("ok"))
        assertEquals("conversation_discovery_unavailable", result.getString("error"))
        assertEquals(0, loaderCalls)
    }

    @Test fun invalidArgumentsReturnRetriableError() {
        var discoveryCalls = 0
        val tool = ConversationHistoryTool(
            currentConversationId = "current",
            discovery = { _, _, _, _ -> discoveryCalls++; JSONObject().put("ok", true) },
        ) { listOf(AgentModelClient.ConversationMessage("user", "当前")) }
        val invalidArgs = listOf(
            JSONObject().put("action", "delete"),
            JSONObject().put("action", "search"),
            JSONObject().put("action", "search").put("query", "   "),
            JSONObject().put("action", "list").put("limit", 0),
            JSONObject().put("action", "list").put("limit", 51),
            JSONObject().put("action", "list").put("offset", -1),
            JSONObject().put("query", "长".repeat(501)),
            JSONObject().put("max_chars", 100),
            JSONObject().put("message_index", 5),
            JSONObject().put("message_index", -1),
        )
        invalidArgs.forEach { args ->
            val result = JSONObject(
                tool.execute(AgentModelClient.ToolCall("bad", "conversation_history", args.toString())).content,
            )
            assertFalse(args.toString(), result.getBoolean("ok"))
            assertEquals(args.toString(), "invalid_arguments", result.getString("error"))
        }
        assertEquals(0, discoveryCalls)
    }

    private fun call(argumentsJson: String) =
        AgentModelClient.ToolCall("call", "conversation_history", argumentsJson)
}

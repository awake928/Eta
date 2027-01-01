package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.data.db.ConversationEntity
import io.github.mangi.eta.data.db.ConversationMessageEntity
import io.github.mangi.eta.data.db.EtaDatabase
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HistoryDiscoveryTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
    }

    @Test
    fun listsConversationsNewestFirstExcludingCurrentAndPaginates() = runBlocking {
        insertConversation("current", "当前会话", createdAt = 1, updatedAt = 999)
        insertConversation("a", "甲", createdAt = 10, updatedAt = 300)
        insertConversation("b", "乙", createdAt = 20, updatedAt = 200)
        insertConversation("c", "丙", createdAt = 30, updatedAt = 100)

        val first = HistoryDiscovery.discover(context, "current", null, 0, 2)

        assertEquals("list", first.getString("mode"))
        assertTrue(first.isNull("query"))
        assertEquals(2, first.getInt("count"))
        assertEquals(2, first.getInt("next_offset"))
        assertTrue(first.getBoolean("has_more"))
        val entries = first.getJSONArray("entries")
        assertEquals(2, entries.length())
        assertEquals("a", entries.getJSONObject(0).getString("conversation_id"))
        assertEquals("甲", entries.getJSONObject(0).getString("title"))
        assertEquals(10L, entries.getJSONObject(0).getLong("created_at"))
        assertEquals(300L, entries.getJSONObject(0).getLong("updated_at"))
        assertEquals("", entries.getJSONObject(0).getString("snippet"))
        assertEquals("b", entries.getJSONObject(1).getString("conversation_id"))
        assertNull(findEntry(first, "current"))

        val second = HistoryDiscovery.discover(context, "current", null, 2, 2)

        val secondEntries = second.getJSONArray("entries")
        assertEquals(1, secondEntries.length())
        assertEquals("c", secondEntries.getJSONObject(0).getString("conversation_id"))
        assertFalse(second.getBoolean("has_more"))
        assertTrue(second.isNull("next_offset"))
    }

    @Test
    fun searchesTitlesAndMessagesButExcludesCurrentConversation() = runBlocking {
        insertConversation("current", "主题词 当前", createdAt = 1, updatedAt = 999)
        insertConversation("by-title", "主题词 标题", createdAt = 2, updatedAt = 300)
        insertConversation("by-body", "普通标题", createdAt = 3, updatedAt = 200)
        insertMessage("m-body", "by-body", 0, "user", "包含主题词的消息正文")
        insertMessage("m-current", "current", 0, "user", "包含主题词的消息正文")

        val result = HistoryDiscovery.discover(context, "current", "主题词", 0, 10)

        assertEquals("search", result.getString("mode"))
        assertEquals(2, result.getInt("count"))
        assertNull(findEntry(result, "current"))
        val titleEntry = findEntry(result, "by-title")!!
        assertEquals("title", titleEntry.getString("match_field"))
        assertTrue(titleEntry.getString("snippet").contains("主题词"))
        assertTrue(titleEntry.getString("snippet").length <= 240)
        val bodyEntry = findEntry(result, "by-body")!!
        assertEquals("content", bodyEntry.getString("match_field"))
        assertEquals("user", bodyEntry.getString("message_type"))
        assertEquals("m-body", bodyEntry.getString("message_id"))
        assertTrue(bodyEntry.getString("snippet").contains("主题词"))
        assertTrue(result.isNull("next_offset"))
    }

    @Test
    fun streamsChunkedLongMessageAndBoundsSnippet() = runBlocking {
        insertConversation("current", "当前", createdAt = 1, updatedAt = 999)
        insertConversation("long", "长对话", createdAt = 1, updatedAt = 100)
        val body = "前".repeat(20_000) + "关键命中词" + "后".repeat(20_000)
        insertMessage("m-long", "long", 0, "assistant", body)

        val stored = EtaDatabase.get(context).openHelper.readableDatabase.query(
            "SELECT content FROM conversation_messages WHERE id = ?",
            arrayOf("m-long"),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }
        assertTrue(stored.startsWith("@eta:chunks:v1:"))

        val result = HistoryDiscovery.discover(context, "current", "关键命中词", 0, 10)

        val entry = findEntry(result, "long")
        assertNotNull(entry)
        val snippet = entry!!.getString("snippet")
        assertTrue(snippet.contains("关键命中词"))
        assertTrue(snippet.length <= 240)
        assertEquals("content", entry.getString("match_field"))
        assertTrue(entry.optBoolean("snippet_truncated", false))
    }

    @Test
    fun coversCompactionArchiveSummaries() = runBlocking {
        insertConversation("current", "当前", createdAt = 1, updatedAt = 999)
        insertConversation("archive-notice", "压缩归档会话", createdAt = 1, updatedAt = 300)
        insertConversation("archive-message", "折叠摘要会话", createdAt = 1, updatedAt = 200)
        val summary = "### 摘要\n已完成数据库迁移并校验回读结果。"
        insertMessage(
            id = "m-compact-notice",
            conversationId = "archive-notice",
            sortIndex = 0,
            type = "system_notice",
            content = "context_compaction",
            argumentsSummary = JSONObject()
                .put("schema", "compaction_v1")
                .put("summary", summary)
                .put("covered_turns", 3)
                .toString(),
            resultSummary = "上下文已压缩（fold-2）",
            compactionArchiveId = "fold-2",
        )
        insertMessage(
            id = "m-fold-assistant",
            conversationId = "archive-message",
            sortIndex = 0,
            type = "assistant",
            content = "[Eta 上下文摘要 · 归档 fold-1] 早前讨论过归档恢复流程。",
        )

        val noticeResult = HistoryDiscovery.discover(context, "current", "数据库迁移", 0, 10)
        val noticeEntry = findEntry(noticeResult, "archive-notice")
        assertNotNull(noticeEntry)
        assertEquals("compaction", noticeEntry!!.getString("match_field"))
        assertEquals("fold-2", noticeEntry.getString("archive_id"))
        assertTrue(noticeEntry.getString("snippet").contains("数据库迁移"))
        assertTrue(noticeEntry.getString("snippet").length <= 240)

        val messageResult = HistoryDiscovery.discover(context, "current", "归档恢复流程", 0, 10)
        val messageEntry = findEntry(messageResult, "archive-message")
        assertNotNull(messageEntry)
        assertTrue(messageEntry!!.getString("snippet").contains("归档恢复流程"))
    }

    @Test
    fun pagesGlobalSearchHitsInUpdatedAtOrder() = runBlocking {
        insertConversation("current", "当前", createdAt = 1, updatedAt = 999)
        listOf("first" to 300L, "second" to 200L, "third" to 100L).forEach { (id, updatedAt) ->
            insertConversation(id, id, createdAt = 1, updatedAt = updatedAt)
            insertMessage("m-$id", id, 0, "user", "分页关键词 在 $id")
        }

        val first = HistoryDiscovery.discover(context, "current", "分页关键词", 0, 2)

        assertEquals(2, first.getInt("count"))
        assertEquals(2, first.getInt("next_offset"))
        assertTrue(first.getBoolean("has_more"))
        assertEquals("first", first.getJSONArray("entries").getJSONObject(0).getString("conversation_id"))
        assertEquals("second", first.getJSONArray("entries").getJSONObject(1).getString("conversation_id"))

        val second = HistoryDiscovery.discover(context, "current", "分页关键词", 2, 2)

        assertEquals(1, second.getInt("count"))
        assertEquals("third", second.getJSONArray("entries").getJSONObject(0).getString("conversation_id"))
        assertFalse(second.getBoolean("has_more"))
        assertTrue(second.isNull("next_offset"))
    }

    @Test
    fun matchesToolDetailColumnsAndTreatsBlankQueryAsNoHits() = runBlocking {
        insertConversation("current", "当前", createdAt = 1, updatedAt = 999)
        insertConversation("tool-conv", "工具会话", createdAt = 1, updatedAt = 100)
        insertMessage(
            id = "m-tool",
            conversationId = "tool-conv",
            sortIndex = 0,
            type = "tool",
            content = "ok",
            toolName = "run_command",
            argumentsSummary = "执行命令",
            resultSummary = "输出包含 工具关键词 的内容",
        )

        assertEquals(0, HistoryDiscovery.discover(context, "current", "工具关键词", 0, 10).getInt("count"))
        val result = HistoryDiscovery.discover(context, "current", "工具关键词", 0, 10, includeTools = true)
        val entry = findEntry(result, "tool-conv")
        assertNotNull(entry)
        assertEquals("tool", entry!!.getString("match_field"))
        assertTrue(entry.getString("snippet").contains("工具关键词"))

        val blank = HistoryDiscovery.discover(context, "current", "   ", 0, 10)
        assertEquals(0, blank.getJSONArray("entries").length())
        assertFalse(blank.getBoolean("has_more"))
        assertTrue(blank.isNull("next_offset"))
        assertEquals(0, blank.getInt("count"))
    }

    private suspend fun insertConversation(id: String, title: String, createdAt: Long, updatedAt: Long) {
        EtaDatabase.get(context).conversationDao().insertConversations(
            listOf(
                ConversationEntity(
                    id = id,
                    title = title,
                    thinkingEnabled = false,
                    createdAt = createdAt,
                    updatedAt = updatedAt,
                ),
            ),
        )
    }

    private suspend fun insertMessage(
        id: String,
        conversationId: String,
        sortIndex: Int,
        type: String,
        content: String,
        toolName: String? = null,
        argumentsSummary: String? = null,
        resultSummary: String? = null,
        compactionArchiveId: String? = null,
    ) {
        EtaDatabase.get(context).conversationDao().insertMessages(
            listOf(
                ConversationMessageEntity(
                    id = id,
                    conversationId = conversationId,
                    sortIndex = sortIndex,
                    type = type,
                    content = content,
                    toolName = toolName,
                    argumentsSummary = argumentsSummary,
                    resultSummary = resultSummary,
                    compactionArchiveId = compactionArchiveId,
                ),
            ),
        )
    }

    private fun findEntry(result: JSONObject, conversationId: String): JSONObject? {
        val entries: JSONArray = result.getJSONArray("entries")
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            if (entry.getString("conversation_id") == conversationId) return entry
        }
        return null
    }
}

package io.github.mangi.eta.data.repository

import android.content.Context
import android.database.Cursor
import androidx.room.withTransaction
import io.github.mangi.eta.data.db.ConversationDao
import io.github.mangi.eta.data.db.ConversationIdentity
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.openTextStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * 跨会话历史发现（只读）。
 *
 * - query == null：按 updated_at 倒序分页列出会话，排除 currentId。
 * - query != null：全局检索会话标题、消息正文（分块流式，含压缩归档摘要）与工具摘要，排除 currentId。
 *
 * 每次调用只保留当前页（最多 limit 条）的有界摘要，不恢复整份正文、不写库、不改库结构。
 * 分页通过 offset/limit 与 next_offset 完成；没有下一页时 next_offset 为 JSON null。
 */
internal object HistoryDiscovery {
    private const val MAX_LIMIT = 50
    private const val SNIPPET_CHARS = 240
    private const val SNIPPET_CONTEXT_BEFORE = 60
    private const val COMPACTION_NOTICE_CODE = "context_compaction"

    private val textMessageTypes = setOf("user", "assistant", "tool")

    suspend fun discover(
        context: Context,
        currentId: String,
        query: String?,
        offset: Int,
        limit: Int,
        includeTools: Boolean = false,
    ): JSONObject = withContext(Dispatchers.IO) {
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, MAX_LIMIT)
        val database = EtaDatabase.get(context.applicationContext)
        database.withTransaction {
            val dao = database.conversationDao()
            if (query == null) {
                listConversations(dao, currentId, safeOffset, safeLimit)
            } else {
                searchConversations(dao, currentId, query, includeTools, safeOffset, safeLimit)
            }
        }
    }

    private suspend fun listConversations(
        dao: ConversationDao,
        currentId: String,
        offset: Int,
        limit: Int,
    ): JSONObject {
        val rows = dao.conversationIdentityPage(currentId, limit + 1, offset)
        val hasMore = rows.size > limit
        val entries = JSONArray()
        rows.take(limit).forEach { identity ->
            entries.put(entryJson(identity, snippet = "", hit = null))
        }
        return resultJson("list", null, offset, limit, entries, hasMore)
    }

    private suspend fun searchConversations(
        dao: ConversationDao,
        currentId: String,
        rawQuery: String,
        includeTools: Boolean,
        offset: Int,
        limit: Int,
    ): JSONObject {
        val needle = rawQuery.trim()
        if (needle.isEmpty()) {
            return resultJson("search", rawQuery, offset, limit, JSONArray(), hasMore = false)
        }
        val cancellation = currentCoroutineContext()
        val checkCancelled = { cancellation.ensureActive() }
        // 与 historySearchCursor 使用同一条 SQL 排序，保证游标扫描顺序与身份列表对位。
        val identities = dao.conversationIdentitiesExcept(currentId)
        val entries = JSONArray()
        var matched = 0
        var hasMore = false
        dao.historySearchCursor(currentId).use { cursor ->
            var rowReady = cursor.moveToNext()
            var rowConversation = if (rowReady) cursor.getString(1) else null
            for (identity in identities) {
                checkCancelled()
                var hit: MessageHit? = null
                if (identity.title.contains(needle, ignoreCase = true)) {
                    val snippet = plainTextSnippet(identity.title, needle)
                    hit = MessageHit(
                        snippet = snippet?.text ?: identity.title.take(SNIPPET_CHARS),
                        field = "title",
                        truncated = snippet?.truncated ?: (identity.title.length > SNIPPET_CHARS),
                    )
                }
                while (rowReady && rowConversation == identity.id) {
                    checkCancelled()
                    if (hit == null) hit = scanMessageRow(cursor, dao, needle, includeTools, checkCancelled)
                    rowReady = cursor.moveToNext()
                    rowConversation = if (rowReady) cursor.getString(1) else null
                }
                if (hit == null) continue
                val index = matched++
                if (index < offset) continue
                if (index >= offset + limit) {
                    hasMore = true
                    break
                }
                entries.put(entryJson(identity, hit.snippet, hit))
            }
        }
        return resultJson("search", rawQuery, offset, limit, entries, hasMore)
    }

    private fun scanMessageRow(
        cursor: Cursor,
        dao: ConversationDao,
        needle: String,
        includeTools: Boolean,
        checkCancelled: () -> Unit,
    ): MessageHit? {
        checkCancelled()
        val messageId = cursor.getString(0)
        val type = cursor.getString(2).orEmpty()
        if (!includeTools && (type == "tool" || type == "tool_summary")) return null
        val content = cursor.getString(3)
        val archiveId = cursor.getString(8)?.takeIf { it.isNotBlank() }
        if (type in textMessageTypes && !content.isNullOrEmpty()) {
            val snippet = dao.openTextStream("conversation_messages", messageId, "content", content)
                .reader(Charsets.UTF_8)
                .use { reader ->
                    reader.findTextSnippet(needle, SNIPPET_CHARS, SNIPPET_CONTEXT_BEFORE, checkCancelled)
                }
            if (snippet != null) {
                return MessageHit(
                    snippet = snippet.text,
                    field = if (archiveId != null) "compaction" else "content",
                    messageType = type,
                    messageId = messageId,
                    archiveId = archiveId,
                    truncated = snippet.truncated,
                )
            }
        }
        checkCancelled()
        return when (type) {
            "tool" -> firstSnippet(needle, cursor.getString(4), cursor.getString(5), cursor.getString(6))
                ?.let { snippet ->
                    MessageHit(snippet.text, "tool", type, messageId, archiveId, snippet.truncated)
                }
            "system_notice" -> systemNoticeHit(cursor, type, messageId, archiveId, needle)
            "tool_summary" -> {
                val stored = cursor.getString(7)
                if (!stored.isNullOrEmpty() && toolNamesMatch(stored, needle)) {
                    val snippet = plainTextSnippet(stored, needle)
                        ?: TextSnippet(stored.take(SNIPPET_CHARS), stored.length > SNIPPET_CHARS)
                    MessageHit(snippet.text, "tool", type, messageId, archiveId, snippet.truncated)
                } else {
                    null
                }
            }
            else -> null
        }
    }

    private fun systemNoticeHit(
        cursor: Cursor,
        type: String,
        messageId: String,
        archiveId: String?,
        needle: String,
    ): MessageHit? {
        val code = cursor.getString(3).orEmpty()
        val argumentsSummary = cursor.getString(5)
        val resultSummary = cursor.getString(6)
        val compaction = code == COMPACTION_NOTICE_CODE || archiveId != null
        if (!compaction) return null
        val payload = if (compaction) compactionSummaryText(argumentsSummary) ?: argumentsSummary else argumentsSummary
        val snippet = firstSnippet(needle, resultSummary, payload) ?: return null
        return MessageHit(
            snippet = snippet.text,
            field = if (compaction) "compaction" else "notice",
            messageType = type,
            messageId = messageId,
            archiveId = archiveId,
            truncated = snippet.truncated,
        )
    }

    /** 压缩摘要以 JSON 存在 arguments_summary 中，优先检索解码后的摘要正文。 */
    private fun compactionSummaryText(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (!trimmed.startsWith("{")) return null
        return runCatching { JSONObject(trimmed).optString("summary").takeIf { it.isNotBlank() } }.getOrNull()
    }

    private fun firstSnippet(needle: String, vararg candidates: String?): TextSnippet? {
        for (candidate in candidates) {
            if (candidate.isNullOrEmpty()) continue
            val index = candidate.indexOf(needle, ignoreCase = true)
            if (index < 0) continue
            return buildTextSnippet(candidate, index, needle.length, SNIPPET_CHARS, SNIPPET_CONTEXT_BEFORE)
        }
        return null
    }

    private fun plainTextSnippet(text: String, needle: String): TextSnippet? {
        val index = text.indexOf(needle, ignoreCase = true)
        if (index < 0) return null
        return buildTextSnippet(text, index, needle.length, SNIPPET_CHARS, SNIPPET_CONTEXT_BEFORE)
    }

    private fun toolNamesMatch(stored: String, query: String): Boolean {
        val names = try { JSONArray(stored) } catch (_: JSONException) { return false }
        return (0 until names.length()).any { names.optString(it).contains(query, ignoreCase = true) }
    }

    private fun entryJson(identity: ConversationIdentity, snippet: String, hit: MessageHit?): JSONObject =
        JSONObject()
            .put("conversation_id", identity.id)
            .put("title", identity.title)
            .put("created_at", identity.createdAt)
            .put("updated_at", identity.updatedAt)
            .put("snippet", snippet)
            .apply {
                if (hit != null) {
                    put("match_field", hit.field)
                    hit.messageType?.let { put("message_type", it) }
                    hit.messageId?.let { put("message_id", it) }
                    hit.archiveId?.let { put("archive_id", it) }
                    if (hit.truncated) put("snippet_truncated", true)
                }
            }

    private fun resultJson(
        mode: String,
        query: String?,
        offset: Int,
        limit: Int,
        entries: JSONArray,
        hasMore: Boolean,
    ): JSONObject =
        JSONObject()
            .put("ok", true)
            .put("mode", mode)
            .put("query", query ?: JSONObject.NULL)
            .put("offset", offset)
            .put("limit", limit)
            .put("count", entries.length())
            .put("entries", entries)
            .put("has_more", hasMore)
            .put("next_offset", if (hasMore) offset + limit else JSONObject.NULL)

    private data class MessageHit(
        val snippet: String,
        val field: String,
        val messageType: String? = null,
        val messageId: String? = null,
        val archiveId: String? = null,
        val truncated: Boolean = false,
    )
}

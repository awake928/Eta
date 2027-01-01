package io.github.mangi.eta.agent.tool.chat

import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.hasUnsupportedControlCharacter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * 会话历史只读工具。
 *
 * - `action=read`（默认）：通过 [loader] 读取当前会话；传入其他 `conversation_id` 时通过 [conversationLoader] 只读加载对应会话；
 *   `query` 非空时在该会话内按关键词检索，语义与旧调用一致。
 * - `action=list` / `action=search`：通过 [discovery] 跨会话分页列出或按关键词检索历史会话，query 为 null 表示 list，按 offset/limit 分页。
 * - 快照按会话 ID 隔离并限制缓存数量，续读固定同一份历史，不追着本工具新产生的日志无限读取；
 *   所有读取只限制返回内容，不修改持久历史。
 */
internal class ConversationHistoryTool(
    private val currentConversationId: String = "",
    private val conversationLoader: (String) -> List<AgentModelClient.ConversationMessage>? = { null },
    private val discovery: (String?, Int, Int, Boolean) -> JSONObject = { _, _, _, _ ->
        JSONObject()
            .put("ok", false)
            .put("error", "conversation_discovery_unavailable")
            .put("message", "跨会话历史检索尚未接入")
    },
    private val loader: () -> List<AgentModelClient.ConversationMessage>,
) : AgentModelClient.ToolExecutor {
    private val snapshotLock = Any()
    private val readSnapshots = LinkedHashMap<String, List<AgentModelClient.ConversationMessage>>()

    override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        val args = JSONObject(toolCall.argumentsJson.ifBlank { "{}" })
        val action = args.optString("action").trim().lowercase().ifEmpty { ACTION_READ }
        if (action != ACTION_READ && action != ACTION_SEARCH && action != ACTION_LIST) {
            return invalidArguments("action 仅支持 read、search、list")
        }
        val query = args.optString("query")
        if (query.length > MAX_QUERY_CHARS) {
            return invalidArguments("query 最长 $MAX_QUERY_CHARS 字符")
        }
        val rawConversationId = args.optString("conversation_id").trim()
        val requestedConversationId = rawConversationId.takeIf { it.isNotEmpty() }
        if (
            requestedConversationId != null &&
            (requestedConversationId.length > MAX_CONVERSATION_ID_CHARS ||
                requestedConversationId.hasUnsupportedControlCharacter())
        ) {
            return notFoundResult(requestedConversationId.take(MAX_CONVERSATION_ID_CHARS))
        }
        return when {
            action == ACTION_LIST -> runDiscovery(query = null, args = args)
            action == ACTION_SEARCH && requestedConversationId == null -> {
                if (query.isBlank()) {
                    return invalidArguments("action=search 需要非空 query；列出会话请用 action=list")
                }
                runDiscovery(query = query, args = args)
            }
            else -> readHistory(args, query, requestedConversationId)
        }
    }

    private fun runDiscovery(
        query: String?,
        args: JSONObject,
    ): AgentModelClient.ToolResult {
        val offset = args.optInt("offset", 0)
        val limit = args.optInt("limit", DEFAULT_DISCOVERY_LIMIT)
        if (offset < 0) return invalidArguments("offset 需要为不小于 0 的整数")
        if (limit !in 1..MAX_DISCOVERY_LIMIT) {
            return invalidArguments("limit 取值范围 1..$MAX_DISCOVERY_LIMIT")
        }
        return AgentModelClient.ToolResult(discovery(query, offset, limit, args.optBoolean("include_tools", false)).toString())
    }

    private fun readHistory(
        args: JSONObject,
        query: String,
        requestedConversationId: String?,
    ): AgentModelClient.ToolResult {
        var index = args.optInt("message_index", 0)
        var offset = args.optInt("offset", 0)
        var remaining = args.optInt("max_chars", MAX_PAGE_CHARS)
        if (index < 0 || offset < 0) {
            return invalidArguments("message_index 与 offset 需要为不小于 0 的整数")
        }
        if (remaining !in MIN_PAGE_CHARS..MAX_PAGE_CHARS) {
            return invalidArguments("max_chars 取值范围 $MIN_PAGE_CHARS..$MAX_PAGE_CHARS")
        }
        val normalizedCurrentId = currentConversationId.trim()
        val externalConversationId = requestedConversationId?.takeIf { it != normalizedCurrentId }
        // 续读固定同一份历史，不能追着本工具新产生的日志无限读取；从零开始可刷新以包含最新轮次。
        val history = resolveHistorySnapshot(
            externalConversationId = externalConversationId,
            shouldRefresh = index == 0 && offset == 0,
        ) ?: return notFoundResult(requestedConversationId.orEmpty())
        if (index > history.size) {
            return invalidArguments("message_index 超出历史消息数量 ${history.size}")
        }
        val includeTools = args.optBoolean("include_tools", false)
        val entries = JSONArray()
        while (index < history.size && remaining > 0 && entries.length() < MAX_ENTRIES_PER_PAGE) {
            val message = history[index]
            val dialogue = message.role == "user" || message.role == "assistant"
            if ((!dialogue && !(includeTools && message.role == "tool")) ||
                (!includeTools && message.content.isBlank() && message.contentJson.isBlank())
            ) {
                index++
                offset = 0
                continue
            }
            val visible = message.copy(
                reasoningContent = "",
                toolCallsJson = if (includeTools) message.toolCallsJson else "",
                toolCallId = if (includeTools) message.toolCallId else "",
            )
            val text = AgentConversationCodec.toHistoryEntryJson(visible).toString()
            if (query.isBlank()) {
                if (offset > text.length) {
                    return invalidArguments("offset 超出消息总字符数 ${text.length}")
                }
                var end = minOf(text.length, offset + remaining)
                if (end < text.length && end > offset && text[end - 1].isHighSurrogate()) end--
                if (end == offset && offset < text.length) break
                entries.put(
                    buildEntry(
                        index = index,
                        message = message,
                        offset = offset,
                        text = text.substring(offset, end),
                        complete = end == text.length,
                        totalChars = text.length,
                    ),
                )
                remaining -= end - offset
                if (end < text.length) {
                    offset = end
                    break
                }
                index++
                offset = 0
                continue
            }

            if (offset > text.length) {
                index++
                offset = 0
                continue
            }
            val matchPos = text.indexOf(query, startIndex = offset, ignoreCase = true)
            if (matchPos < 0) {
                index++
                offset = 0
                continue
            }
            if (offset == 0 && text.length <= remaining && text.length <= SEARCH_FULL_MESSAGE_THRESHOLD) {
                entries.put(
                    buildEntry(
                        index = index,
                        message = message,
                        offset = 0,
                        text = text,
                        complete = true,
                        totalChars = text.length,
                        matchOffset = matchPos,
                    ),
                )
                remaining -= text.length
                index++
                offset = 0
                continue
            }

            val windowBudget = minOf(remaining, SEARCH_SNIPPET_CHARS)
            if (windowBudget < query.length && entries.length() > 0) break
            var sliceStart = (matchPos - windowBudget / 3).coerceAtLeast(offset)
            sliceStart = minOf(sliceStart, matchPos)
            if (sliceStart > offset && sliceStart < text.length && text[sliceStart].isLowSurrogate()) {
                sliceStart--
            }
            var sliceEnd = minOf(text.length, sliceStart + windowBudget)
            if (sliceEnd < text.length && sliceEnd > sliceStart && text[sliceEnd - 1].isHighSurrogate()) {
                sliceEnd--
            }
            if (sliceEnd <= sliceStart) break
            entries.put(
                buildEntry(
                    index = index,
                    message = message,
                    offset = sliceStart,
                    text = text.substring(sliceStart, sliceEnd),
                    complete = sliceStart == 0 && sliceEnd == text.length,
                    totalChars = text.length,
                    matchOffset = matchPos,
                    snippet = sliceStart > 0 || sliceEnd < text.length,
                ),
            )
            remaining -= sliceEnd - sliceStart
            val hasAnotherMatch = sliceEnd < text.length &&
                text.indexOf(query, startIndex = sliceEnd, ignoreCase = true) >= 0
            if (hasAnotherMatch) {
                offset = sliceEnd
                if (remaining < MIN_SEARCH_CONTINUATION_BUDGET) break
            } else {
                index++
                offset = 0
            }
        }
        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .apply {
                    if (requestedConversationId != null) put("conversation_id", requestedConversationId)
                }
                .put("total_messages", history.size)
                .put("entries", entries)
                .put("has_more", index < history.size)
                .put("next_message_index", index)
                .put("next_offset", offset)
                .toString(),
        )
    }

    private fun resolveHistorySnapshot(
        externalConversationId: String?,
        shouldRefresh: Boolean,
    ): List<AgentModelClient.ConversationMessage>? {
        val cacheKey = externalConversationId?.let { "ext:$it" } ?: CURRENT_SNAPSHOT_KEY
        synchronized(snapshotLock) {
            if (!shouldRefresh) readSnapshots[cacheKey]?.let { return it }
        }
        val loaded = if (externalConversationId == null) {
            loader()
        } else {
            conversationLoader(externalConversationId)
        }
        synchronized(snapshotLock) {
            readSnapshots.remove(cacheKey)
            if (loaded == null) return null
            readSnapshots[cacheKey] = loaded
            while (readSnapshots.size > MAX_CACHED_CONVERSATIONS) {
                val oldestKey = readSnapshots.keys.firstOrNull() ?: break
                readSnapshots.remove(oldestKey)
            }
            return loaded
        }
    }

    private fun invalidArguments(message: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", false)
                .put("error", ERROR_INVALID_ARGUMENTS)
                .put("message", message)
                .toString(),
        )

    private fun notFoundResult(conversationId: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", false)
                .put("error", ERROR_CONVERSATION_NOT_FOUND)
                .put("conversation_id", conversationId)
                .put("message", "未找到指定的历史会话，请确认会话 ID 是否正确或会话是否已被删除。")
                .toString(),
        )

    private fun buildEntry(
        index: Int,
        message: AgentModelClient.ConversationMessage,
        offset: Int,
        text: String,
        complete: Boolean,
        totalChars: Int,
        matchOffset: Int? = null,
        snippet: Boolean = false,
    ): JSONObject =
        JSONObject()
            .put("message_index", index)
            .put("role", message.role)
            .put("offset", offset)
            .put("total_chars", totalChars)
            .put("text", text)
            .put("complete", complete)
            .apply {
                if (message.compactionArchiveId.isNotBlank()) {
                    put("archive_id", message.compactionArchiveId)
                }
                if (matchOffset != null) put("match_offset", matchOffset)
                if (snippet) put("snippet", true)
            }

    private companion object {
        const val ACTION_READ = "read"
        const val ACTION_SEARCH = "search"
        const val ACTION_LIST = "list"
        const val CURRENT_SNAPSHOT_KEY = ""
        const val ERROR_INVALID_ARGUMENTS = "invalid_arguments"
        const val ERROR_CONVERSATION_NOT_FOUND = "conversation_not_found"
        const val MAX_QUERY_CHARS = 500
        const val MAX_CONVERSATION_ID_CHARS = 128
        const val MAX_CACHED_CONVERSATIONS = 8
        const val DEFAULT_DISCOVERY_LIMIT = 20
        const val MAX_DISCOVERY_LIMIT = 50
        const val MIN_PAGE_CHARS = 256
        const val MAX_PAGE_CHARS = 8_000
        const val MAX_ENTRIES_PER_PAGE = 20
        const val SEARCH_FULL_MESSAGE_THRESHOLD = 1_600
        const val SEARCH_SNIPPET_CHARS = 1_200
        const val MIN_SEARCH_CONTINUATION_BUDGET = 128
    }
}

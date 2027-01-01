package io.github.mangi.eta.data.repository

import java.io.Reader

/** 有界命中摘要；truncated 表示窗口两侧有被裁掉的正文。 */
internal data class TextSnippet(
    val text: String,
    val truncated: Boolean,
)

/** 跨块检索：缓冲区只保留当前块与跨块匹配所需的后缀，不拼接整份文本。 */
internal fun Reader.containsText(query: String, checkCancelled: () -> Unit): Boolean {
    if (query.isEmpty()) return true
    val buffer = CharArray(DEFAULT_BUFFER_SIZE)
    var overlap = ""
    while (true) {
        checkCancelled()
        val count = read(buffer)
        if (count < 0) return false
        if (count == 0) continue
        val candidate = overlap + String(buffer, 0, count)
        if (candidate.contains(query, ignoreCase = true)) return true
        overlap = candidate.takeLast(query.length - 1)
    }
}

/**
 * 流式读取到首个命中为止，产出不超过 maxChars 的摘要窗口。
 * carry 只保留 (query.length - 1 + contextBefore) 个字符，内存与文档总长无关。
 */
internal fun Reader.findTextSnippet(
    query: String,
    maxChars: Int = 240,
    contextBefore: Int = 60,
    checkCancelled: () -> Unit,
): TextSnippet? {
    if (query.isEmpty() || maxChars <= 0) return null
    val buffer = CharArray(DEFAULT_BUFFER_SIZE)
    val carryLimit = (query.length - 1).coerceAtLeast(0) + contextBefore.coerceAtLeast(0)
    var carry = ""
    while (true) {
        checkCancelled()
        val count = read(buffer)
        if (count < 0) return null
        if (count == 0) continue
        val candidate = carry + String(buffer, 0, count)
        val searchFrom = (carry.length - (query.length - 1)).coerceAtLeast(0)
        val match = candidate.indexOf(query, startIndex = searchFrom, ignoreCase = true)
        if (match >= 0) {
            return buildTextSnippet(candidate, match, query.length, maxChars, contextBefore)
        }
        carry = if (candidate.length <= carryLimit) candidate else candidate.takeLast(carryLimit)
    }
}

/** 已加载字符串上的同一套摘要窗口规则。 */
internal fun buildTextSnippet(
    text: String,
    matchIndex: Int,
    queryLength: Int,
    maxChars: Int,
    contextBefore: Int,
): TextSnippet? {
    if (maxChars <= 0 || matchIndex < 0 || matchIndex >= text.length) return null
    val matchLength = minOf(queryLength.coerceAtLeast(1), maxChars)
    val before = minOf(contextBefore.coerceAtLeast(0), (maxChars - matchLength).coerceAtLeast(0))
    var start = (matchIndex - before).coerceAtLeast(0)
    var end = minOf(text.length, start + maxChars)
    if (end < matchIndex + matchLength) end = minOf(text.length, matchIndex + matchLength)
    if (start > 0 && start < text.length && text[start].isLowSurrogate()) start--
    if (end < text.length && end > start && text[end - 1].isHighSurrogate()) end--
    if (end <= start) return null
    val raw = text.substring(start, end)
    val clipped = raw.length > maxChars
    val content = if (clipped) {
        var cut = maxChars
        if (cut > 0 && raw[cut - 1].isHighSurrogate()) cut--
        if (cut <= 0) raw.take(maxChars) else raw.substring(0, cut)
    } else {
        raw
    }
    if (content.isEmpty()) return null
    return TextSnippet(content, truncated = start > 0 || end < text.length || clipped)
}

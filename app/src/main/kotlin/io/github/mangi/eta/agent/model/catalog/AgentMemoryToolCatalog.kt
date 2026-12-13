package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.data.repository.AgentMemoryStore
import org.json.JSONArray
import org.json.JSONObject

/** 声明持久记忆的有界读取与原子局部更新工具。 */
internal object AgentMemoryToolCatalog {
    fun appendTo(tools: JSONArray, writable: Boolean = true) {
        tools
            .put(
                AgentToolSchema.function(
                    name = "memory_get",
                    description = "读取跨会话持久记忆 MEMORY.md。仅在用户要求查阅记忆、当前任务确需已保存的细节或发生 revision 冲突时调用；参考 <memory_headings>，优先用 query 定向检索，避免整文件通读。",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "query",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", 500)
                                        .put("description", "可选的全文检索词（不区分大小写）。"),
                                )
                                .put(
                                    "start_line",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 1)
                                        .put("description", "未传 query 时的分页起始行（从 1 开始，默认 1）。"),
                                )
                                .put(
                                    "max_chars",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", AgentMemoryStore.MIN_READ_CHARS)
                                        .put("maximum", AgentMemoryStore.MAX_READ_CHARS)
                                        .put("description", "最多返回字符数，默认 12000，上限 32000。"),
                                ),
                        ),
                ),
            )
        if (!writable) return
        tools
            .put(
                AgentToolSchema.function(
                    name = "memory_write",
                    description = "Maintain persistent MEMORY.md. Write only when the user explicitly asks you to remember or correct something — a fact merely being confirmed during work is not a request; do not write unprompted. Record only what this turn actually verified (paths from ls, commands that ran, values copied from tool output); impressions, guesses, and UI copy stay out. Never store secrets, credentials, verification codes, or one-off requests. Record values, not adjectives — #34A853, at most 3 columns, absolute paths. Every environment claim carries a date and its conditions; do not state an environment fact in present tense until re-verified this turn. Nearly every past memory error was an environment claim; preference entries have never been wrong. Skip one-off artifacts (record how to regenerate them instead), debugging trails, self-check lists, restatements of style, and state that must be re-queried anyway — versions, commit counts, inventories. Replace a same-topic entry instead of keeping two parallel copies; keep the core block concise and correct stale facts rather than layering corrections; long device or project dossiers belong in a skill, with one line here pointing to its id. Use the revision from the most recent memory_write or memory_get result, or the session memory snapshot if neither has run.",
                    parameters = JSONObject()
                        .put("type", "object")
                        .put(
                            "properties",
                            JSONObject()
                                .put(
                                    "mode",
                                    JSONObject()
                                        .put("type", "string")
                                        .put(
                                            "enum",
                                            JSONArray()
                                                .put("replace_range")
                                                .put("append")
                                                .put("clear"),
                                        )
                                        .put("description", "replace_range 替换起止行（含两端，1 起始）；append 追加独立章节；clear 清空全部记忆。"),
                                )
                                .put(
                                    "revision",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("minLength", 64)
                                        .put("maxLength", 64)
                                        .put("description", "最近一次 memory_write/memory_get 或会话快照返回的 64 位 SHA-256 revision。"),
                                )
                                .put(
                                    "start_line",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 1)
                                        .put("description", "replace_range 必填，起始行号（从 1 开始，含）。"),
                                )
                                .put(
                                    "end_line",
                                    JSONObject()
                                        .put("type", "integer")
                                        .put("minimum", 1)
                                        .put("description", "replace_range 必填，结束行号（从 1 开始，含）。"),
                                )
                                .put(
                                    "content",
                                    JSONObject()
                                        .put("type", "string")
                                        .put("maxLength", AgentMemoryStore.MAX_WRITE_CONTENT_CHARS)
                                        .put("description", "替换或追加的 Markdown 正文，最多 3500 字；replace_range 传空字符串表示删除对应行段。"),
                                ),
                        )
                        .put("required", JSONArray().put("mode").put("revision")),
                ),
            )
    }
}

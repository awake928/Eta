package io.github.mangi.eta.agent.tool

/** 仅用于展示，绝不作为授权或执行参数。空清单不代表没有风险。 */
internal data class ToolRiskPreview(
    val category: String,
    val targets: List<String>,
    val command: String,
    val truncated: Boolean,
) {
    val uncertain: Boolean
        get() = truncated || (targets.isEmpty() && !(category == "重启设备" && command.trim() == "reboot"))

    companion object {
        // 预算与运行时结果同量级，避免大脚本占满 Binder；超限绝不将片段当成完整命令解析。
        private const val MAX_COMMAND = 64_000
        private const val MAX_TARGETS = 64
        private const val MAX_TARGET_CHARS = 8_192
        private val packageAction = Regex(
            """(?:pm[ \t]+(clear|uninstall)|cmd[ \t]+package[ \t]+(uninstall))(?:[ \t]+--user[ \t]+(?:[0-9]+|current))?[ \t]+([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)""",
        )
        private val simpleFlags = Regex("-[fiIv]+")
        private val unsafe = Regex("""[\p{Cc}\p{Cf}${'$'}`\\*?\[\]{}~<>();|&#]""")
        private val word = Regex("""'[^']+'|"[^"]+"|[^ \t'"]+""")

        fun from(risk: ToolRisk, rawCommand: String, redact: (String) -> String): ToolRiskPreview {
            // 文件工具只用策略判定的目标（含项目目录投影），不传文件内容或其他参数。
            if (risk.category == "写入敏感目录") {
                return ToolRiskPreview(risk.category, risk.targets, "", false)
            }
            val display = redact(rawCommand.take(MAX_COMMAND))
            val truncated = rawCommand.length > MAX_COMMAND || display.length > MAX_COMMAND
            val targets = if (truncated || display != rawCommand) emptyList() else parseTargets(risk.category, rawCommand)
            return ToolRiskPreview(risk.category, targets, display.take(MAX_COMMAND), truncated)
        }

        // 只解释完整匹配的单条命令。策略的 targets 还可能包含只读源、查找起点或部分路径，不能拿它宣称删除数量。
        private fun parseTargets(category: String, raw: String): List<String> {
            val command = raw.trim(' ', '\t')
            if (category == "卸载应用" || category == "清除应用数据") {
                val match = packageAction.matchEntire(command) ?: return emptyList()
                val clear = match.groupValues[1] == "clear"
                return if (clear == (category == "清除应用数据")) listOf(match.groupValues[3]) else emptyList()
            }
            if (category !in setOf("删除文件", "覆盖文件", "移动覆盖文件") ||
                command.length > MAX_TARGET_CHARS || unsafe.containsMatchIn(command)
            ) return emptyList()
            // 拒绝未闭合的引号、拼接词、相对路径和不认识的选项，避免把一个文件拆成多个。
            val words = mutableListOf<String>()
            var start = 0
            while (start < command.length) {
                val match = word.matchAt(command, start) ?: return emptyList()
                val token = match.value
                words += if (token.startsWith('\'') || token.startsWith('"')) token.substring(1, token.lastIndex) else token
                start = match.range.last + 1
                if (start < command.length && command[start] != ' ') return emptyList()
                while (start < command.length && command[start] == ' ') start++
            }
            val verb = words.firstOrNull() ?: return emptyList()
            val args = words.drop(1).dropWhile { simpleFlags.matches(it) }.let {
                if (it.firstOrNull() == "--") it.drop(1) else it
            }
            if (args.size !in 1..MAX_TARGETS || args.any { !it.startsWith('/') }) return emptyList()
            return when {
                category == "删除文件" && verb == "rm" -> args.distinct()
                category == "覆盖文件" && verb == "cp" && args.size == 2 -> listOf(args.last())
                category == "移动覆盖文件" && verb == "mv" && args.size == 2 -> args
                else -> emptyList()
            }
        }
    }
}

package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.BuildConfig
import org.json.JSONObject

/**
 * 一次工具调用的风险判定。
 *
 * [category] 是给用户看的动作类别；[targets] 是这次调用会动到的对象（路径、包名），
 * 既用于判断是否落在自己的地盘内，也用于核对正文有没有如实列出清单；
 * [scoped] 为 true 表示目标全部在自己的地盘里，属于日常动作，不打扰用户。
 */
internal data class ToolRisk(
    val category: String,
    val targets: List<String>,
    val scoped: Boolean,
)

/**
 * 工具级风险策略表：执行边界上的唯一事实来源。
 *
 * 只判「动作是什么、会动到哪」，不判「该不该做」——后者取决于用户意图和上下文，
 * 静态参数里没有这个信息，继续交给提示词。命中返回 [ToolRisk]，未命中返回 null 表示直接放行。
 *
 * 判定口径：
 * - 危险动词只在真正会被 shell 执行的部分里找；heredoc 正文是数据，不参与匹配。
 * - 删除、移动覆盖类：目标全部落在 [ownScopes] 之下且严格长于该前缀时豁免；
 *   等于前缀本身（如 `rm -rf /workspace`）不豁免。
 * - 卸载、写盘、改系统状态、自断类：一律不豁免。
 * - 目标里带 `..`、以 `~/` 开头或无法解析时按不豁免处理，宁可多问一次。
 */
internal object ToolRiskPolicy {

    /**
     * 自己的地盘：工作区、构建产物、App 私有目录。这些地方的日常清理不该变成确认噪音。
     *
     * 包名取编译期常量，debug 变体或改名时自动跟随；Linux 环境的两条只是默认值，
     * 运行时会用实际工作区与共享挂载目录补充——换设备、换挂载点都不必改代码。
     */
    private val ownScopes: List<String> = buildList {
        add("/workspace")
        add("/data/local/tmp/eta")
        val pkg = BuildConfig.APPLICATION_ID
        add("/data/user/0/" + pkg)
        add("/data/data/" + pkg)
        add("/storage/emulated/0/Android/data/" + pkg)
    }

    private data class CommandRule(val pattern: Regex, val category: String)

    /** 顺序有意义：先匹配到的类别即生效，越具体的规则排在越前面。 */
    private val commandRules = listOf(
        CommandRule(Regex("""\bpm\s+uninstall\b"""), "卸载应用"),
        CommandRule(Regex("""\bcmd\s+package\s+uninstall\b"""), "卸载应用"),
        CommandRule(Regex("""\bpm\s+clear\b"""), "清除应用数据"),
        CommandRule(Regex("""\bpm\s+(?:disable|enable|grant|revoke|reset-permissions)\b"""), "修改应用权限"),
        CommandRule(Regex("""\bappops\s+set\b"""), "修改应用权限"),
        CommandRule(Regex("""\bfind\b[^|;]*-delete\b"""), "删除文件"),
        CommandRule(Regex("""\bxargs\s+rm\b"""), "删除文件"),
        CommandRule(Regex("""\brm\s+"""), "删除文件"),
        CommandRule(Regex("""\btruncate\b"""), "清空文件"),
        CommandRule(Regex("""\bdd\s+if="""), "写入磁盘"),
        CommandRule(Regex("""\bmkfs\."""), "格式化分区"),
        CommandRule(Regex("""\bsetprop\b"""), "修改系统属性"),
        CommandRule(Regex("""\bsettings\s+(?:put|delete)\b"""), "修改系统设置"),
        CommandRule(Regex("""\bsvc\s+(?:power|data|wifi|usb)\b"""), "切换系统开关"),
        CommandRule(Regex("""\b(?:kill|am\s+force-stop)\b[^|;]*mangi"""), "结束 Eta 进程"),
        CommandRule(Regex("""\breboot\b"""), "重启设备"),
        CommandRule(Regex("""\bmv\s+"""), "移动覆盖文件"),
        CommandRule(Regex("""\b(?:cp|install|tee)\s+"""), "覆盖文件"),
        CommandRule(Regex("""(?:^|[\s;|&])>{1,2}\s*\S"""), "覆盖文件"),
    )

    /** 这些类别即使目标在自己的地盘内也要问一次。 */
    private val neverScoped = setOf(
        "卸载应用",
        "清除应用数据",
        "修改应用权限",
        "写入磁盘",
        "格式化分区",
        "修改系统属性",
        "修改系统设置",
        "切换系统开关",
        "结束 Eta 进程",
        "重启设备",
    )

    /** 会写文件的工具：只判目标路径是否越出自己的地盘。 */
    private val writingFileTools = setOf("write_file", "edit_file")

    /** 多个工具共用同一个 `command` 参数。 */
    private val commandTools = setOf("terminal", "terminal_job", "terminal_daemon")

    /** heredoc 正文：`<<'TAG'` 之后到行首 TAG 为止。 */
    private val heredocBody = Regex("""<<-?\s*['"]?([A-Za-z_][A-Za-z0-9_]*)['"]?[\s\S]*?\n\1""")

    /** 单双引号包住的内容。双引号用 \x22 写，避免和原始字符串的结束标记撞上。 */
    private val quotedBody = Regex("""'[^']*'|\x22[^\x22]*\x22""")

    /** 命令分段：这些符号之后是另一条命令。 */
    private val segmentSeparators = Regex("""(?:&&|\|\||;|\||\n)+""")

    private val tokenWhitespace = Regex("""\s+""")

    /** 重定向目标：`>` 后面那一个参数。 */
    private val redirectTarget = Regex("""(?:^|[\s;|&])>{1,2}\s*([^\s|;&<>]+)""")

    /** 命令边界后面的 `cd` 及其目录参数。 */
    private val cdTarget = Regex("""(?:^|&&|;|\|\|)\s*cd\s+([^\s|;&]+)""")

    /** 会动手改文件的命令首词。只有它们的参数才当成目标。 */
    private val destructiveVerbs = setOf(
        "rm", "rmdir", "mv", "cp", "tee", "dd", "truncate", "shred", "install", "ln",
    )

    /** 动作按钮上的动词。按钮回答「按下去会做什么」，所以写动作本身。 */
    private val actionLabels = mapOf(
        "删除文件" to "删除",
        "清空文件" to "清空",
        "移动覆盖文件" to "覆盖",
        "覆盖文件" to "覆盖",
        "写入 App 私有区外的文件" to "写入",
        "写入磁盘" to "写入",
        "格式化分区" to "格式化",
        "卸载应用" to "卸载",
        "清除应用数据" to "清除",
        "修改应用权限" to "修改",
        "修改系统属性" to "修改",
        "修改系统设置" to "修改",
        "切换系统开关" to "切换",
        "结束 Eta 进程" to "结束",
        "重启设备" to "重启",
    )

    /**
     * 判定一次调用。
     *
     * [extraScopes] 是运行时补充的地盘，例如实际工作区路径与共享挂载的宿主目录；
     * 不传就只用默认集合，保证这里是纯函数、单测好写。
     */
    fun assess(
        tool: String,
        arguments: JSONObject,
        extraScopes: List<String> = emptyList(),
    ): ToolRisk? {
        val scopes = resolveScopes(extraScopes)
        return when {
            tool in commandTools -> assessCommand(
                command = arguments.optString("command"),
                declaredCwd = arguments.optString("cwd"),
                scopes = scopes,
            )
            tool in writingFileTools -> assessWritePath(arguments.optString("path"), scopes)
            else -> null
        }
    }

    private fun resolveScopes(extra: List<String>): List<String> {
        if (extra.isEmpty()) return ownScopes
        val merged = ownScopes.toMutableList()
        for (raw in extra) {
            val path = raw.trim().trimEnd('/')
            if (path.startsWith("/") && merged.none { it == path }) merged.add(path)
        }
        return merged
    }

    /**
     * 确认卡动作按钮上的动词。
     *
     * 类别是表里固定的一组词，映射不到时返回 null，由界面回退到通用文案。
     */
    fun actionLabel(category: String): String? = actionLabels[category]

    /**
     * 正文里有没有如实列出这次动作的影响范围。
     *
     * 只做宽松匹配：路径整体出现，或它的父目录名出现，都算提到过。
     * 模型写「整个 build 目录」而不是逐条列路径时不该被判成没说明。
     *
     * 返回没被提到的目标；空表示正文已经覆盖。
     */
    fun missingFromNarrative(targets: List<String>, narrative: String): List<String> {
        if (narrative.isBlank()) return targets
        val missing = mutableListOf<String>()
        for (target in targets) {
            val trimmed = target.trimEnd('/')
            val mentioned = narrative.contains(trimmed) ||
                narrative.contains(trimmed.substringAfterLast('/'))
            if (!mentioned) missing.add(target)
        }
        return missing
    }

    private fun assessCommand(command: String, declaredCwd: String, scopes: List<String>): ToolRisk? {
        if (command.isBlank()) return null
        // 只看真正会被执行的部分：heredoc 正文和引号内容都是数据。
        // 写文件、跑脚本、grep 危险字样时那里满屏都是 rm、重定向、注释头，
        // 拿它们去匹配危险动词会让日常操作变成天天弹卡。
        val scanning = stripQuoted(stripHeredoc(command))
        val rule = commandRules.firstOrNull { it.pattern.containsMatchIn(scanning) } ?: return null
        // 目标只从动手命令的参数里取，只读引用（ls、cat、grep）不参与。
        val targets = extractTargets(command)
        // 工作目录不算被动目标，但它决定相对路径落在哪里：切进白名单外的目录再按相对路径删，
        // 实际动的是外面的东西。所以目录本身也参与豁免判断，且允许等于白名单根目录。
        val workingDirs = buildList {
            val cwd = declaredCwd.trim()
            if (cwd.isNotEmpty()) add(cwd)
            addAll(extractCdTargets(command))
        }
        val scoped = rule.category !in neverScoped &&
            allOwnScope(targets, scopes) &&
            workingDirs.all { isOwnScopeOrSelf(it, scopes) } &&
            !scanning.contains("~/")
        return ToolRisk(rule.category, targets, scoped)
    }

    /**
     * 相对路径、`content://` 之类交给各自的工具边界处理，这里只看能解析的绝对路径。
     */
    private fun assessWritePath(path: String, scopes: List<String>): ToolRisk? {
        val target = path.trim().trim('"', '\'')
        if (!target.startsWith("/")) return null
        return ToolRisk(
            category = "写入 App 私有区外的文件",
            targets = listOf(target),
            scoped = isOwnScope(target, scopes),
        )
    }

    /**
     * 去掉 heredoc 正文，只留下真正会被执行的部分。
     *
     * `python3 - <<'PY'` 之后到结束标记之间全是数据，里面的危险动词、注释头、`~/x`
     * 都只是字符串内容，不该被当成动作。没有结束标记时原样返回，宁可按原文判。
     */
    private fun stripHeredoc(command: String): String = heredocBody.replace(command, " ")

    /**
     * 去掉引号里的内容，只剩命令本身。
     *
     * `grep "rm -rf" /path` 是在搜索一段文字，不是在删东西；引号里的东西是数据。
     * 只用于危险动词匹配，提取目标路径时仍看全文，避免丢掉带空格的路径。
     */
    private fun stripQuoted(command: String): String = quotedBody.replace(command, "\"\"")


    /**
     * 从命令里捞出这次真正会被动手的路径。
     *
     * 只看每个命令段里「动手动词」后面的参数，外加重定向的目标。
     * 早先按全文扫绝对路径的做法行不通：`ls -la /workspace`、`grep -r x /workspace`
     * 这类只读引用会把白名单根目录带上，整条命令因此判成越界。
     *
     * 漏提取的后果是多问一次，不是漏问。
     */
    private fun extractTargets(command: String): List<String> {
        // heredoc 正文是数据，里面的路径不参与。
        val source = stripHeredoc(command)
        val result = mutableListOf<String>()
        for (segment in segmentSeparators.split(source)) {
            val tokens = segment.trim().split(tokenWhitespace).filter { it.isNotBlank() }
            if (tokens.isEmpty()) continue
            val verb = tokens.first().substringAfterLast('/')
            val handlesPaths = verb in destructiveVerbs ||
                (verb == "find" && segment.contains("-delete")) ||
                (verb == "xargs" && tokens.getOrNull(1) == "rm")
            if (handlesPaths) {
                for (token in tokens.drop(1)) addTarget(result, token)
            }
            for (match in redirectTarget.findAll(segment)) addTarget(result, match.groupValues[1])
        }
        return result
    }

    /**
     * 命令里 `cd` 去的目录。
     *
     * 切目录不是动手改它，所以不算被动目标；但它决定后续相对路径落在哪，
     * 只取紧跟在命令边界后面的 cd，避免把 echo 里的文字当成目录。
     */
    private fun extractCdTargets(command: String): List<String> {
        val result = mutableListOf<String>()
        for (match in cdTarget.findAll(stripHeredoc(command))) {
            val raw = match.groupValues[1].trim('"', '\'', ',', ';', ')', '(')
            // 这里不要求「像路径」的完整形态：`cd /` 只有一个斜杠，
            // 正是最该拦的那种，不能被长度规则漏掉。
            if ((raw.startsWith("/") || raw.startsWith("~/")) && result.none { it == raw }) {
                result.add(raw)
            }
        }
        return result
    }

    /**
     * 工作目录是否在自己的地盘内（允许等于白名单根目录）。
     *
     * 和被动目标的判断差这一点：`cd /workspace` 是正常操作，
     * 而 `rm -rf /workspace` 会把工作区本身带走，两者的严格程度不同。
     */
    private fun isOwnScopeOrSelf(target: String, scopes: List<String>): Boolean {
        if (target.contains("..")) return false
        val path = target.trimEnd('/')
        if (path.isEmpty()) return false
        for (scope in scopes) {
            if (path == scope || path.startsWith(scope + "/")) return true
        }
        return false
    }

    private fun addTarget(result: MutableList<String>, raw: String) {
        val token = raw.trim('"', '\'', ',', ';', ')', '(')
        if (!looksLikePath(token)) return
        if (token.length > 1 && result.none { it == token }) result.add(token)
    }

    /**
     * 只认真的像路径的片段。
     *
     * 注释开头（斜杠加星号）、`//` 这类连续斜杠都不是路径，误当路径会让整条命令判成越界、
     * 白白弹一次卡——写代码时几乎每条命令都带注释头，这个口子会天天误报。
     */
    private fun looksLikePath(token: String): Boolean {
        if (token.startsWith("~/")) return token.length > 2
        if (!token.startsWith("/") || token.length < 2) return false
        val next = token[1]
        return next.isLetterOrDigit() || next == '.' || next == '_' || next == '-' || next == '~'
    }

    /**
     * 目标是否全部落在自己的地盘内。
     *
     * 要求严格长于前缀：`rm -rf /workspace/build` 算日常，`rm -rf /workspace` 不算——
     * 后者会把工作区连同临时产物一起带走，值得停一下。空目标列表视为日常动作，
     * 因为命令里没有绝对路径时动作范围由 cwd 决定，而 cwd 默认就是工作区。
     */
    private fun allOwnScope(targets: List<String>, scopes: List<String>): Boolean {
        for (target in targets) {
            if (!isOwnScope(target, scopes)) return false
        }
        return true
    }

    private fun isOwnScope(target: String, scopes: List<String>): Boolean {
        if (target.contains("..")) return false
        val path = target.trimEnd('/')
        if (path.isEmpty()) return false
        for (scope in scopes) {
            if (path.startsWith(scope + "/")) return true
        }
        return false
    }
}

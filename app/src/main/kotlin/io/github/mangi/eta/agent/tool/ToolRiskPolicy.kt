package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.BuildConfig
import org.json.JSONObject

/**
 * 一次工具调用的风险判定。
 *
 * [category] 是给用户看的动作类别；[targets] 是这次调用会动到的对象（路径、包名），
 * 既用于判断是否落在自己的地盘内，也用于核对正文有没有如实列出清单；
 * [scoped] 为 true 表示这次动作落在日常范围内，属于日常动作，不打扰用户。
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
 * 判定口径（按代价分档，而不是一律从严）：
 * - 删除、清空：不可逆，用白名单。目标必须落在 [deleteAnchors] 之下才豁免。
 * - 覆盖、移动、写文件：可再生成或有原件，用黑名单。只有落到 [forbiddenPrefixes]
 *   或 [shallowProtected] 才问，其余放行。
 * - 卸载、清数据、改系统状态、自断、写盘：动作本身就是要问的东西，一律不豁免。
 * - 危险动词只在真正会被 shell 执行的部分里找；heredoc 正文和引号内容是数据。
 * - 目标里带 `..`、以 `~/` 开头或无法解析时按不豁免处理，宁可多问一次。
 */
internal object ToolRiskPolicy {

    /**
     * 自己的地盘：日常清理与日常写入的落点。
     *
     * 包名取编译期常量，debug 变体或改名时自动跟随；Linux 环境的两条只是默认值，
     * 运行时会用实际工作区与共享挂载目录补充——换设备、换挂载点都不必改代码。
     */
    private val ownScopes: List<String> = buildList {
        add("/workspace")
        // 工作区在宿主侧的 bind mount 端点，和 /workspace 是同一个目录。
        add("/data/local/tmp/eta")
        // Android 的公共临时区：解包、试装、搬 APK 都落在这里，做包的日常落点。
        add("/data/local/tmp")
        // Linux 环境自己的临时区，构建中间物基本只在这三处。
        add("/tmp")
        add("/var/tmp")
        add("/dev/shm")
        val pkg = BuildConfig.APPLICATION_ID
        add("/data/user/0/" + pkg)
        add("/data/data/" + pkg)
        add("/storage/emulated/0/Android/data/" + pkg)
        add("/sdcard/Android/data/" + pkg)
    }

    /**
     * Home 下由工具自己生成的构建缓存。
     *
     * gradle、pip、npm、cargo 的缓存全在 Home 里，不放进白名单的话，每清一次缓存都要确认一次；
     * 整个 Home 不进白名单，`.ssh`、`downloads`、Home 本身仍要问。
     */
    private val homeCacheEntries = listOf(
        ".gradle", ".m2", ".cache", ".npm", ".cargo", ".rustup", ".local",
        ".android", ".pub-cache", ".config", ".tmp",
    )

    /** `~` 展开成绝对路径时尝试的 Home：Linux root 身份与 App 自己的私有区。 */
    private val homePrefixes: List<String> = buildList {
        add("/root")
        val pkg = BuildConfig.APPLICATION_ID
        add("/data/user/0/" + pkg)
        add("/data/data/" + pkg)
    }

    private val homeScopes: List<String> = buildList {
        for (home in homePrefixes) {
            for (entry in homeCacheEntries) add(home + "/" + entry)
        }
    }

    /** 可删范围：删除、清空类只在这张表下豁免。要求严格长于前缀，`rm -rf /workspace` 仍要问。 */
    private val deleteAnchors: List<String> = ownScopes + homeScopes

    /**
     * 禁区前缀：覆盖、移动、写文件落到这里面要问一次。
     *
     * 这里只放「不该由 Agent 随手改」的地方：系统分区、别的应用私有数据、用户媒体、
     * 模块与系统库。自己的地盘优先，命中 [ownScopes] 时直接放行。
     */
    private val forbiddenPrefixes: List<String> = listOf(
        "/system", "/vendor", "/product", "/system_ext", "/odm", "/apex",
        "/boot", "/metadata", "/persist", "/efs", "/firmware",
        // Linux 环境里的系统目录：往这里装东西等于改命令解析结果。
        "/usr", "/etc", "/bin", "/sbin",
        "/data/data", "/data/user", "/data/app", "/data/system", "/data/misc",
        "/data/adb", "/data/media",
        "/storage/emulated/0/Android/data", "/storage/emulated/0/Android/obb",
        "/sdcard/Android/data", "/sdcard/Android/obb", "/sdcard/Android/media",
        "/sdcard/DCIM", "/sdcard/Pictures", "/sdcard/Movies", "/sdcard/Music",
        "/sdcard/Documents",
    )

    /**
     * 挂载点与根级目录：覆盖、写入落到这里要问。
     *
     * 比逐个枚举更耐漏：`cp x /data`、`cp x /storage/emulated/0` 这类动作
     * 不写进禁区表也能拦住。日常落点（`/workspace`、`/tmp`、`/data/local/tmp`）不在表里。
     */
    private val shallowProtected = setOf(
        "/", "/data", "/data/app", "/data/local", "/data/system", "/data/misc",
        "/dev", "/proc", "/sys", "/mnt", "/storage", "/storage/emulated",
        "/storage/emulated/0", "/sdcard", "/root", "/usr", "/etc", "/bin", "/sbin",
        "/boot", "/persist", "/efs",
    )

    /** 伪文件系统：写它们不落盘，也不代表动了哪个文件。 */
    private val deviceTargets = setOf(
        "/dev/null", "/dev/stdout", "/dev/stderr", "/dev/tty",
        "/dev/zero", "/dev/random", "/dev/urandom",
    )

    private data class CommandRule(val pattern: Regex, val category: String)

    /** 顺序有意义：先匹配到的类别即生效，越具体的规则排在越前面。 */
    private val commandRules = listOf(
        CommandRule(Regex("""\bpm\s+uninstall\b"""), "卸载应用"),
        CommandRule(Regex("""\bcmd\s+package\s+uninstall\b"""), "卸载应用"),
        CommandRule(Regex("""\bpm\s+clear\b"""), "清除应用数据"),
        // grant 可逆、调试常用，不在此列；撤销与禁用才动能力。
        CommandRule(Regex("""\bpm\s+(?:disable|enable|revoke|reset-permissions)\b"""), "修改应用权限"),
        // 只对影响面大的 op 弹：媒体、悬浮窗、后台运行、用量统计、精确闹钟。
        CommandRule(
            Regex(
                """\bappops\s+set\b[^|;]*\b(?:MANAGE_EXTERNAL_STORAGE|SYSTEM_ALERT_WINDOW|"""" +
                    """RUN_IN_BACKGROUND|RUN_ANY_IN_BACKGROUND|GET_USAGE_STATS|PACKAGE_USAGE_STATS|"""" +
                    """SCHEDULE_EXACT_ALARM|READ_SMS|READ_CALL_LOG|READ_CONTACTS|ACCESS_FINE_LOCATION)\b""",
            ),
            "修改应用权限",
        ),
        CommandRule(Regex("""\bfind\b[^|;]*-delete\b"""), "删除文件"),
        // `rsync --delete`、`tar --remove-files` 会在目标目录里删东西，和 rm 同级。
        CommandRule(Regex("""\b(?:rsync|tar)\b[^|;]*\s(?:--delete\b|--remove-files\b)"""), "删除文件"),
        // 脚本里的删除：单看引号内容会被剥掉，这几句的函数名本身就够说明问题。
        CommandRule(
            Regex("""\b(?:shutil\.rmtree|os\.remove|os\.unlink|os\.rmdir)\b"""),
            "删除文件",
        ),
        // 允许 `git -C <dir> clean` 这类带前置参数的写法；`git log --grep clean` 会被误判，
        // 但那个组合几乎不出现，宁可多问一次。
        CommandRule(Regex("""\bgit\b[^|;]*?\bclean\b"""), "删除文件"),
        CommandRule(Regex("""\bxargs\s+rm\b"""), "删除文件"),
        CommandRule(Regex("""\brm\s+"""), "删除文件"),
        CommandRule(Regex("""\btruncate\b"""), "清空文件"),
        CommandRule(Regex("""\bdd\s+if="""), "写入磁盘"),
        CommandRule(Regex("""\bmkfs\."""), "格式化分区"),
        CommandRule(Regex("""\bsetprop\b"""), "修改系统属性"),
        // secure 命名空间整体算高危；global、system 只挑影响面大的键。
        CommandRule(Regex("""\bsettings\s+(?:put|delete)\s+secure\b"""), "修改系统设置"),
        CommandRule(
            Regex(
                """\bsettings\s+(?:put|delete)\s+\w+\s+(?:airplane_mode_on|adb_enabled|"""" +
                    """development_settings_enabled|policy_control|user_setup_complete|"""" +
                    """device_provisioned|http_proxy|global_http_proxy_host|stay_on_while_plugged_in|"""" +
                    """accessibility_\w+)\b""",
            ),
            "修改系统设置",
        ),
        CommandRule(Regex("""\bsvc\s+(?:power|data|wifi|usb)\b"""), "切换系统开关"),
        CommandRule(Regex("""\b(?:kill|am\s+force-stop)\b[^|;]*mangi"""), "结束 Eta 进程"),
        CommandRule(Regex("""\breboot\b"""), "重启设备"),
        CommandRule(Regex("""\bln\s+"""), "移动覆盖文件"),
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

    /** 不可逆，用 [deleteAnchors] 白名单判。 */
    private val deleteCategories = setOf("删除文件", "清空文件")

    /** 有原件或有可再生的产物，用禁区黑名单判。 */
    private val overwriteCategories = setOf("覆盖文件", "移动覆盖文件")

    /** 会写文件的工具：只判目标路径是否落进禁区。 */
    private val writingFileTools = setOf("write_file", "edit_file")

    /** 多个工具共用同一个 `command` 参数。 */
    private val commandTools = setOf("terminal", "terminal_job", "terminal_daemon")

    /** heredoc 正文：`<<'TAG'` 之后到行首 TAG 为止。 */
    private val heredocBody = Regex("""<<-?\s*['"]?([A-Za-z_][A-Za-z0-9_]*)['"]?[\s\S]*?\n\1""")

    /**
     * 解释器包裹：`sh -c '...'`、`python3 -c "..."`。
     *
     * 这类写法里真正的命令藏在引号里，剥引号时会被一并丢掉，等于彻底看不见。
     * 它多半不是遮掩，而是抄来的命令或需要先设环境的顺手写法，值得展开再判一次。
     */
    private val interpreterWrapper = Regex(
        """\b(?:sh|bash|dash|zsh|ksh|python[0-9.]*|perl|ruby)\s+(?:-\S+\s+)*-c\s+(['"])([\s\S]*?)\1""",
    )

    /** 单双引号包住的内容。双引号用 \x22 写，避免和原始字符串的结束标记撞上。 */
    private val quotedBody = Regex("""'[^']*'|\x22[^\x22]*\x22""")

    /** 命令分段：这些符号之后是另一条命令。 */
    private val segmentSeparators = Regex("""(?:&&|\|\||;|\||\n)+""")

    private val tokenWhitespace = Regex("""\s+""")

    /** 重定向目标：`>` 后面那一个参数。 */
    private val redirectTarget = Regex("""(?:^|[\s;|&])>{1,2}\s*([^\s|;&<>]+)""")

    /** 命令边界后面的 `cd` 及其目录参数。 */
    private val cdTarget = Regex("""(?:^|&&|;|\|\|)\s*cd\s+([^\s|;&]+)""")

    /** `git -C <目录>` 与 cd 同义：它决定仓库命令在哪儿落地。 */
    private val gitDirTarget = Regex("""(?:^|&&|;|\|\|)\s*git\s+-C\s+([^\s|;&]+)""")

    /** 会动手改文件的命令首词。只有它们的参数才当成目标。 */
    private val destructiveVerbs = setOf(
        "rm", "rmdir", "mv", "cp", "tee", "dd", "truncate", "shred", "install", "ln",
        // 只在带 --delete 时需要取目标，平时不命中任何规则，加进来不影响误报。
        "rsync", "tar",
    )

    /**
     * 只读源、只写末尾那一个参数的命令。
     *
     * `cp`、`install`、`ln` 不会改动源：从 `/data/app` 提取安装包、从相册取素材
     * 都是读，只有落点才决定这次动作往哪儿写。`mv` 不在此列——源会被真的移走。
     */
    private val destinationOnlyVerbs = setOf("cp", "install", "ln")

    /** 动作按钮上的动词。按钮回答「按下去会做什么」，所以写动作本身。 */
    private val actionLabels = mapOf(
        "删除文件" to "删除",
        "清空文件" to "清空",
        "移动覆盖文件" to "覆盖",
        "覆盖文件" to "覆盖",
        "写入敏感目录" to "写入",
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

    /** 主会话、子会话和外部 MCP 共用，防止合并工具或改名绕过逐次确认。 */
    val confirmationTools: Set<String> = setOf("app_state_control")

    fun assessConfirmation(
        tool: String,
        arguments: JSONObject,
        extraScopes: List<String> = emptyList(),
        confirmTools: Set<String> = confirmationTools,
        projectArguments: ((String, JSONObject) -> JSONObject?)? = null,
    ): ToolConfirmationAssessment {
        val resolved = AgentConsolidatedTools.resolve(AgentToolAliases.canonical(tool), arguments)
        // 非法判别器由执行器返回 INVALID_ARGUMENT，不对不存在的动作弹卡。
        if (resolved !is AgentConsolidatedTools.Resolution.Matched) {
            return ToolConfirmationAssessment(tool, null, false)
        }
        val name = resolved.legacyName
        val args = resolved.legacyArgs
        val original = assess(name, args, extraScopes)
        val risk = if (original?.scoped == false) original else {
            projectArguments?.invoke(name, args)?.let { assess(name, it, extraScopes) } ?: original
        }
        val required = risk?.scoped == false || AgentToolRequirements.requiresConfirmation(name, confirmTools) ||
            AgentConsolidatedTools.parentOf(name)?.name in confirmTools
        val summary = if (required && name == "app_state_control") {
            val action = when (args.optString("action").lowercase()) {
                "force_stop" -> "强行停止"
                "freeze" -> "冻结"
                "unfreeze" -> "解冻"
                else -> "管理应用状态"
            }
            "$action · ${args.optString("package_name")}".take(160)
        } else null
        return ToolConfirmationAssessment(name, risk, required, summary)
    }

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
        // 写入侧用自己的地盘判禁区，删除侧还要加上 Home 缓存这类可删范围。
        val scopes = resolveScopes(ownScopes, extraScopes)
        val anchors = resolveScopes(deleteAnchors, extraScopes)
        return when {
            tool == "android_toolkit" && arguments.optString("action") == "release_sign" ->
                ToolRisk("使用本机发布密钥签名", listOf(arguments.optString("path")), false)
            tool == "android_toolkit" && arguments.optString("action") == "bundle_install" ->
                ToolRisk("下载 Google Bundletool", listOf("bundletool-1.18.3.jar"), false)
            tool == "android_toolkit" && arguments.optString("action") == "sdk_install" ->
                ToolRisk("下载指定组件并接受 Android SDK 许可", listOfNotNull(
                    arguments.optString("api").takeIf { it.isNotBlank() }?.let { "android-$it" },
                    arguments.optString("build_tools").takeIf { it.isNotBlank() }?.let { "build-tools/$it" },
                ), false)
            tool == "android_toolkit" && arguments.optString("action") == "repair" ->
                ToolRisk("下载工具并接受 Android SDK 许可", listOf("Debian Android SDK / APK"), false)
            tool == "android_toolkit" && arguments.optString("action") == "build" ->
                ToolRisk("运行项目构建脚本", listOf(arguments.optString("project")), false)
            tool in commandTools -> assessCommand(
                command = arguments.optString("command"),
                declaredCwd = arguments.optString("cwd"),
                scopes = scopes,
                anchors = anchors,
            )
            tool in writingFileTools -> assessWritePath(arguments.optString("path"), scopes)
            else -> null
        }
    }

    private fun resolveScopes(base: List<String>, extra: List<String>): List<String> {
        if (extra.isEmpty()) return base
        val merged = base.toMutableList()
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

    private fun assessCommand(
        command: String,
        declaredCwd: String,
        scopes: List<String>,
        anchors: List<String>,
    ): ToolRisk? {
        if (command.isBlank()) return null
        // 解释器包裹里的内容才是真正要执行的命令，先展开再判：
        // 否则 `sh -c 'rm -rf ...'` 会在剥引号那一步整个消失。
        val wrapped = interpreterWrapper.containsMatchIn(command)
        val effective = unwrapInterpreters(command)
        // 只看真正会被执行的部分：heredoc 正文和引号内容都是数据。
        // 写文件、跑脚本、grep 危险字样时那里满屏都是 rm、重定向、注释头，
        // 拿它们去匹配危险动词会让日常操作变成天天弹卡。
        val scanning = stripQuoted(stripHeredoc(effective))
        val rule = commandRules.firstOrNull { it.pattern.containsMatchIn(scanning) } ?: return null
        // 目标只从动手命令的参数里取，只读引用（ls、cat、grep）不参与。
        val targets = extractTargets(effective)
        // 覆盖类再取一份「只含落点」的列表用于判定：`cp 源 落点` 的源是读，不该按写入禁区问。
        val gateTargets = if (rule.category in overwriteCategories) {
            extractTargets(effective, destinationsOnly = true)
        } else {
            targets
        }
        // 工作目录不算被动目标，但它决定相对路径落在哪里：切进禁区再按相对路径写，
        // 实际动的是禁里的东西。所以目录本身也参与判断，但不要求严格长于前缀。
        val workingDirs = buildList {
            val cwd = declaredCwd.trim()
            if (cwd.isNotEmpty()) add(cwd)
            addAll(extractCdTargets(effective))
        }
        val scoped = when {
            rule.category in neverScoped -> false
            rule.category in deleteCategories ->
                // 包裹里判不清范围时按越界处理：看得见删除动作却看不见它删哪儿，就该问一次。
                if (wrapped && targets.isEmpty() && workingDirs.isEmpty()) {
                    false
                } else {
                    allAnchored(targets, anchors) && workingDirs.all { isAnchoredOrSelf(it, anchors) }
                }
            rule.category in overwriteCategories ->
                gateTargets.none { hitsForbidden(it, scopes) } &&
                    workingDirs.none { hitsForbidden(it, scopes) }
            else -> false
        }
        return ToolRisk(rule.category, targets, scoped)
    }

    /**
     * 展开解释器包裹：把 `-c` 后面的内容提到命令层面参与判定。
     *
     * 允许套一层（`sh -c "bash -c '…'"`）。替换结果不再带原来的引号，
     * 所以后面的剥引号不会把它连带清掉。
     */
    private fun unwrapInterpreters(command: String): String {
        var text = command
        repeat(2) {
            val replaced = interpreterWrapper.replace(text) { match -> " " + match.groupValues[2] + " " }
            if (replaced == text) return text
            text = replaced
        }
        return text
    }

    /**
     * 写文件工具的目标。
     *
     * 写盘失败由文件系统兜底，这里只拦「落到禁区」的情况：系统分区、别的应用私有区、
     * 用户媒体。写工作区、临时区、共享挂载一律放行，不再逐次确认。
     */
    private fun assessWritePath(path: String, scopes: List<String>): ToolRisk? {
        val target = path.trim().trim('"', '\'')
        if (!target.startsWith("/") && !target.startsWith("~") && !target.startsWith("\$HOME")) return null
        return ToolRisk(
            category = "写入敏感目录",
            targets = listOf(target),
            scoped = !hitsForbidden(target, scopes),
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
    private fun extractTargets(command: String, destinationsOnly: Boolean = false): List<String> {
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
                val params = tokens.drop(1).filter { looksLikePath(it.trim('"', '\'', ',', ';', ')', '(')) }
                // 覆盖类只判落点：`cp 源 落点` 里源是读，落点才是写到的位置。
                val picked = if (destinationsOnly && verb in destinationOnlyVerbs) {
                    listOfNotNull(params.lastOrNull())
                } else {
                    params
                }
                for (token in picked) addTarget(result, token)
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
            if (isHomeForm(raw) || raw.startsWith("/")) {
                if (result.none { it == raw }) result.add(raw)
            }
        }
        for (match in gitDirTarget.findAll(stripHeredoc(command))) {
            val raw = match.groupValues[1].trim('"', '\'', ',', ';', ')', '(')
            if (isHomeForm(raw) || raw.startsWith("/")) {
                if (result.none { it == raw }) result.add(raw)
            }
        }
        return result
    }

    /** `~`、`~/x`、`$HOME`、`$HOME/x` 这几种写法。 */
    private fun isHomeForm(token: String): Boolean =
        token == "~" || token.startsWith("~/") ||
            token == "\$HOME" || token.startsWith("\$HOME/") ||
            token == "\${HOME}" || token.startsWith("\${HOME}/")

    /**
     * 把 `~`、`$HOME` 展开成候选绝对路径。
     *
     * 身份可能是 Linux 的 root，也可能是 App 自己，两边的 Home 不同，
     * 所以展开成多个候选，只要有一个落在自己的地盘里就算自家动作。
     */
    private fun expandHome(target: String): List<String> {
        val raw = target.trim()
        val rest = when {
            raw == "~" -> ""
            raw.startsWith("~/") -> raw.removePrefix("~")
            raw == "\$HOME" -> ""
            raw.startsWith("\$HOME/") -> raw.removePrefix("\$HOME")
            raw == "\${HOME}" -> ""
            raw.startsWith("\${HOME}/") -> raw.removePrefix("\${HOME}")
            else -> return listOf(raw)
        }
        return homePrefixes.map { home -> home + rest }
    }

    /** 折叠重复斜杠并去掉尾部斜杠；含 `..` 时返回 null，表示无法安全解析。 */
    private fun normalizePath(path: String): String? {
        if (path.contains("..")) return null
        val collapsed = path.replace(Regex("""/+"""), "/")
        val trimmed = collapsed.trimEnd('/')
        return trimmed.ifEmpty { "/" }
    }

    /**
     * 删除、清空类：目标必须落在可删范围之内，且严格长于锚点前缀。
     *
     * `~` 在 Linux root 与 App 身份下指向不同目录，只有所有候选都落在可删范围里才算安全：
     * `~/.gradle/caches` 两边都是构建缓存，`~/downloads` 在 Linux 那侧就是用户目录，仍要问。
     */
    private fun isAnchored(target: String, scopes: List<String>): Boolean {
        val candidates = expandHome(target)
        if (candidates.isEmpty()) return false
        return candidates.all { candidate ->
            val path = normalizePath(candidate) ?: return@all false
            scopes.any { path.startsWith(it + "/") }
        }
    }

    /** 工作目录是否在可删范围内（允许等于锚点根目录）。候选规则同 [isAnchored]。 */
    private fun isAnchoredOrSelf(target: String, scopes: List<String>): Boolean {
        val candidates = expandHome(target)
        if (candidates.isEmpty()) return false
        return candidates.all { candidate ->
            val path = normalizePath(candidate) ?: return@all false
            scopes.any { path == it || path.startsWith(it + "/") }
        }
    }

    /**
     * 覆盖、移动、写文件类：目标是否落进禁区。
     *
     * 自己的地盘优先：工作区、临时区、App 私有区里写什么都不算越界。
     * 其次是挂载点与根级目录，最后才是禁区前缀。
     */
    private fun hitsForbidden(target: String, scopes: List<String>): Boolean {
        val candidates = expandHome(target)
        if (candidates.isEmpty()) return true
        return candidates.all { candidate ->
            val path = normalizePath(candidate) ?: return@all true
            when {
                scopes.any { path.startsWith(it + "/") } -> false
                path in shallowProtected -> true
                else -> forbiddenPrefixes.any { path == it || path.startsWith(it + "/") }
            }
        }
    }

    private fun addTarget(result: MutableList<String>, raw: String) {
        val token = raw.trim('"', '\'', ',', ';', ')', '(')
        if (token.isEmpty() || isDeviceTarget(token)) return
        if (!looksLikePath(token)) return
        // `~` 只有一个字符，但它会把整个 Home 带走，不能按长度挡掉。
        if (result.none { it == token }) result.add(token)
    }

    /** 伪文件系统与设备号：写它们不落盘，也不代表动了哪个文件。 */
    private fun isDeviceTarget(token: String): Boolean =
        token in deviceTargets ||
            token.startsWith("/proc/") || token.startsWith("/sys/") || token.startsWith("/dev/fd/")

    /**
     * 只认真的像路径的片段。
     *
     * 注释开头（斜杠加星号）、`//` 这类连续斜杠都不是路径，误当路径会让整条命令判成越界、
     * 白白弹一次卡——写代码时几乎每条命令都带注释头，这个口子会天天误报。
     *
     * `~` 单独也算一种目标：`rm -rf ~` 会把整个 Home 带走，不能因为「不像路径」放过。
     */
    private fun looksLikePath(token: String): Boolean {
        if (isHomeForm(token)) return token.length > 1 || token == "~"
        if (!token.startsWith("/") || token.length < 2) return false
        val next = token[1]
        return next.isLetterOrDigit() || next == '.' || next == '_' || next == '-' || next == '~'
    }

    /** 删除类的目标是否全部落在可删范围内。空目标列表视为日常动作。 */
    private fun allAnchored(targets: List<String>, scopes: List<String>): Boolean {
        for (target in targets) {
            if (!isAnchored(target, scopes)) return false
        }
        return true
    }
}

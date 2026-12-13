package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.terminal.ShellProcessSupervisor
import io.github.mangi.eta.agent.terminal.TerminalDirectoryBrowser
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.androidPathOf
import io.github.mangi.eta.agent.terminal.isLinuxPrivatePath
import io.github.mangi.eta.agent.terminal.linux.SharedFolderMounts
import io.github.mangi.eta.agent.terminal.runOneShotShell
import io.github.mangi.eta.agent.terminal.shellQuote
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.Project
import io.github.mangi.eta.data.model.ProjectWorkingDirKind
import io.github.mangi.eta.data.model.toDomain
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 项目持久化与工作区目录校验仓库。
 *
 * 删除项目永远不会删除磁盘上的任何物理目录或文件。
 */
internal object ProjectRepository {
    const val MAX_NAME_LENGTH = 80
    const val MAX_INSTRUCTIONS_LENGTH = 16_000
    private val INVALID_SEGMENT_CHARS = Regex("[\\u0000\\r\\n]")

    suspend fun list(context: Context): List<Project> = withContext(Dispatchers.IO) {
        EtaDatabase.get(context.applicationContext).projectDao().projects().map { it.toDomain() }
    }

    suspend fun get(context: Context, projectId: String): Project? = withContext(Dispatchers.IO) {
        EtaDatabase.get(context.applicationContext).projectDao().projectById(projectId)?.toDomain()
    }

    suspend fun create(
        context: Context,
        name: String,
        instructions: String = "",
        workingDirKind: ProjectWorkingDirKind = ProjectWorkingDirKind.NONE,
        workingDirPath: String? = null,
        createDirIfMissing: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): Project = withContext(Dispatchers.IO) {
        val cleanName = name.trim().take(MAX_NAME_LENGTH)
        require(cleanName.isNotEmpty()) { "project_name_empty" }
        val (resolvedKind, resolvedPath) = normalizeWorkingDir(workingDirKind, workingDirPath)
        if (createDirIfMissing) ensureLinuxDirectory(context.applicationContext, resolvedKind, resolvedPath)
        val project = Project(
            id = "proj-" + UUID.randomUUID().toString(),
            name = cleanName,
            instructions = instructions.trim().take(MAX_INSTRUCTIONS_LENGTH),
            workingDirKind = resolvedKind,
            workingDirPath = resolvedPath,
            createdAt = now,
            updatedAt = now,
        )
        EtaDatabase.get(context.applicationContext).projectDao().upsert(project.toEntity())
        project
    }

    suspend fun update(
        context: Context,
        project: Project,
        createDirIfMissing: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): Project = withContext(Dispatchers.IO) {
        val cleanName = project.name.trim().take(MAX_NAME_LENGTH)
        require(cleanName.isNotEmpty()) { "project_name_empty" }
        val (resolvedKind, resolvedPath) = normalizeWorkingDir(project.workingDirKind, project.workingDirPath)
        if (createDirIfMissing) ensureLinuxDirectory(context.applicationContext, resolvedKind, resolvedPath)
        val updated = project.copy(
            name = cleanName,
            instructions = project.instructions.trim().take(MAX_INSTRUCTIONS_LENGTH),
            workingDirKind = resolvedKind,
            workingDirPath = resolvedPath,
            updatedAt = now,
        )
        EtaDatabase.get(context.applicationContext).projectDao().upsert(updated.toEntity())
        updated
    }

    suspend fun deleteAndDetach(context: Context, projectId: String) = withContext(Dispatchers.IO) {
        EtaDatabase.get(context.applicationContext).projectDao().deleteAndDetach(projectId)
    }

    suspend fun touch(context: Context, projectId: String, now: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            EtaDatabase.get(context.applicationContext).projectDao().touch(projectId, now)
        }

    /** 规范化工作区相对路径；拒绝绝对路径、空字符与父目录穿越。 */
    fun normalizeWorkspaceRelativePath(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || INVALID_SEGMENT_CHARS.containsMatchIn(trimmed)) return null
        val stripped = when {
            trimmed == TerminalRuntime.LINUX_WORKSPACE_PATH ||
                trimmed == "${TerminalRuntime.LINUX_WORKSPACE_PATH}/" -> "."
            trimmed.startsWith("${TerminalRuntime.LINUX_WORKSPACE_PATH}/") ->
                trimmed.removePrefix("${TerminalRuntime.LINUX_WORKSPACE_PATH}/")
            trimmed.startsWith("/") -> return null
            else -> trimmed
        }
        val segments = mutableListOf<String>()
        for (part in stripped.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> return null
                else -> segments += part
            }
        }
        return if (segments.isEmpty()) "." else segments.joinToString("/")
    }

    /** 将任意项目名转为适合做工作区目录名的短 slug。 */
    fun suggestWorkspaceSlug(name: String): String {
        val raw = name.trim().lowercase(Locale.ROOT)
        val ascii = buildString {
            var lastDash = false
            for (ch in raw) {
                when {
                    ch in 'a'..'z' || ch in '0'..'9' || ch == '_' -> {
                        append(ch)
                        lastDash = false
                    }
                    ch == '-' || ch == ' ' || ch == '.' || ch == '/' -> {
                        if (isNotEmpty() && !lastDash) {
                            append('-')
                            lastDash = true
                        }
                    }
                }
            }
        }.trim('-').take(40)
        return ascii.ifBlank { "project-" + UUID.randomUUID().toString().take(6) }
    }

    /** 规范化 Linux 绝对目录；拒绝相对路径、根目录、父目录穿越与控制字符。 */
    fun normalizeLinuxPath(raw: String): String? {
        if (INVALID_SEGMENT_CHARS.containsMatchIn(raw) || ".." in raw.split('/')) return null
        return SharedFolderMounts.normalizeSourcePath(raw)
    }

    /** 项目目录在 Linux 中的绝对路径；Android 目录不在此列。 */
    fun linuxPathOf(project: Project): String? = linuxPathOf(project.workingDirKind, project.workingDirPath)

    private fun linuxPathOf(kind: ProjectWorkingDirKind, rawPath: String?): String? {
        val raw = rawPath ?: return null
        return when (kind) {
            ProjectWorkingDirKind.WORKSPACE -> normalizeWorkspaceRelativePath(raw)?.let { relative ->
                if (relative == ".") TerminalRuntime.LINUX_WORKSPACE_PATH else "${TerminalRuntime.LINUX_WORKSPACE_PATH}/$relative"
            }
            ProjectWorkingDirKind.LINUX -> normalizeLinuxPath(raw)
            ProjectWorkingDirKind.NONE, ProjectWorkingDirKind.ANDROID -> null
        }
    }

    private fun normalizeWorkingDir(
        kind: ProjectWorkingDirKind,
        rawPath: String?,
    ): Pair<ProjectWorkingDirKind, String?> {
        val trimmed = rawPath?.trim().orEmpty()
        if (kind == ProjectWorkingDirKind.NONE || trimmed.isEmpty()) {
            return ProjectWorkingDirKind.NONE to null
        }
        return when (kind) {
            ProjectWorkingDirKind.NONE -> ProjectWorkingDirKind.NONE to null
            ProjectWorkingDirKind.WORKSPACE -> {
                val normalized = normalizeWorkspaceRelativePath(trimmed)
                    ?: throw IllegalArgumentException("invalid_workspace_path")
                ProjectWorkingDirKind.WORKSPACE to normalized
            }
            ProjectWorkingDirKind.LINUX -> {
                val normalized = normalizeLinuxPath(trimmed)
                    ?: throw IllegalArgumentException("invalid_linux_path")
                ProjectWorkingDirKind.LINUX to normalized
            }
            ProjectWorkingDirKind.ANDROID -> {
                val normalized = SharedFolderMounts.normalizeSourcePath(trimmed)
                    ?: throw IllegalArgumentException("invalid_android_path")
                ProjectWorkingDirKind.ANDROID to normalized
            }
        }
    }

    /** 旧 WORKSPACE 与新 LINUX 项目共用相同物理边界；Android 项目只选择已有目录。 */
    private fun ensureLinuxDirectory(context: Context, kind: ProjectWorkingDirKind, path: String?) {
        val linuxPath = linuxPathOf(kind, path) ?: return
        val executionContext = TerminalExecutionContext.capture(context)
        val mounts = SharedFolderMounts.LINUX_MOUNTS_ROOT
        val hostWorkspace = executionContext.linuxHostWorkspacePath
        val hostPath = executionContext.androidPathOf(linuxPath)
        when {
            linuxPath == mounts -> throw IOException("project_mount_unavailable")
            linuxPath.startsWith("$mounts/") -> {
                // 挂载点不是 workspace 中的普通子目录，必须以配置的源目录为边界。
                val mountName = linuxPath.removePrefix("$mounts/").substringBefore('/')
                val mountRoot = "$mounts/$mountName"
                val source = executionContext.androidPathOf(mountRoot) ?: throw IOException("project_mount_unavailable")
                ensureWorkspaceDirectory(File(source), linuxPath.removePrefix(mountRoot), executionContext.linuxIdentity)
            }
            // 包括 chroot 中与 /workspace 指向同一物理目录的 /data/local/tmp/eta。
            hostPath != null && (hostPath == hostWorkspace || hostPath.startsWith("$hostWorkspace/")) -> {
                val relative = hostPath.removePrefix(hostWorkspace)
                val identity = if (hostWorkspace == TerminalRuntime.ROOT_WORKSPACE_PATH) "root" else "user"
                ensureWorkspaceDirectory(File(hostWorkspace), relative, identity)
            }
            !executionContext.linuxReady && executionContext.isLinuxPrivatePath(linuxPath) -> {
                // 未安装环境时保留宿主侧创建，但不要让 rootfs 内的链接按宿主语义越界。
                val rootfs = executionContext.linuxRootfsPath ?: throw IOException("project_rootfs_unavailable")
                ensureWorkspaceDirectory(File(rootfs), linuxPath, executionContext.linuxIdentity)
            }
            else -> TerminalDirectoryBrowser(executionContext).use { browser ->
                if (!browser.ensureDirectory(executionContext.linuxEnvironment, linuxPath)) {
                    throw IOException("project_linux_directory_create_failed")
                }
            }
        }
    }

    private fun ensureWorkspaceDirectory(root: File, suffix: String, identity: String) {
        val segments = suffix.split('/').filter { it.isNotEmpty() }
        require(segments.none { it == "." || it == ".." }) { "invalid_workspace_path" }
        if (identity == "user") {
            // App 工作区只用 App 身份创建；失败不升级为 Root 写入 App 私有目录。
            val workspaceRoot = root.canonicalFile.toPath()
            Files.createDirectories(workspaceRoot)
            var current = workspaceRoot
            for (segment in segments) {
                val target = current.resolve(segment)
                checkWorkspaceContainment(workspaceRoot, target.toFile().canonicalFile.toPath())
                // 逐层创建；若已存在，只有实际目录才算成功。
                if (!Files.isDirectory(target)) Files.createDirectory(target)
                current = target.toRealPath()
                checkWorkspaceContainment(workspaceRoot, current)
            }
            return
        }

        val supervisor = ShellProcessSupervisor()
        try {
            val result = runOneShotShell(
                processSupervisor = supervisor,
                identity = "root",
                command = rootWorkspaceMkdirCommand(root, segments),
                timeoutSeconds = 10,
                environment = TerminalEnvironment.ANDROID,
                maxOutputBytes = 4 * 1024,
            )
            if (result.exitCode != 0) throw IOException("project_workspace_create_failed")
        } finally {
            supervisor.beginClosing()
        }
    }

    private fun checkWorkspaceContainment(root: Path, target: Path) {
        if (!target.startsWith(root)) throw IOException("workspace_path_escapes_root")
    }

    // App 可能看不到 chroot 工作区，用实际创建目录的 Root 身份检查每一层物理路径。
    // 调用方已经完成相对路径校验；每个片段带 ./ 并单独引用，不会被当成选项。
    internal fun rootWorkspaceMkdirCommand(root: File, segments: List<String>): String = buildString {
        val quotedRoot = shellQuote(root.absolutePath)
        appendLine("mkdir -p $quotedRoot && cd -P $quotedRoot || exit 1")
        appendLine("workspace_root=\"\$PWD\"")
        for (segment in segments) {
            val child = shellQuote("./$segment")
            appendLine("[ -d $child ] || mkdir $child || [ -d $child ] || exit 1")
            appendLine("cd -P $child || exit 1")
            appendLine("case \"\$PWD/\" in \"\$workspace_root/\"*) ;; *) exit 1 ;; esac")
        }
        appendLine("[ -d . ]")
    }
}

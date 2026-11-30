package io.github.mangi.eta.agent.runtime

import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityKeeper
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.catalog.AgentChoiceToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentChooseToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.tool.chat.ConversationHistoryTool
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.imagegen.ImageGenToolCatalog
import io.github.mangi.eta.agent.imagegen.ImageGenToolExecutor
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.memory.AgentMemoryContextBuilder
import io.github.mangi.eta.agent.memory.ConversationMemoryPins
import io.github.mangi.eta.agent.roleplay.CharacterMemoryTools
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolExecutor
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentExecutor
import io.github.mangi.eta.agent.mcp.McpRunSnapshot
import io.github.mangi.eta.agent.mcp.McpToolExecutor
import io.github.mangi.eta.agent.mcp.RoutingToolExecutor
import io.github.mangi.eta.agent.overlay.AgentOverlayVisibilityPolicy
import io.github.mangi.eta.agent.skill.SkillCompatibilityChecker
import io.github.mangi.eta.agent.skill.SkillContext
import io.github.mangi.eta.agent.skill.SkillRuntime
import io.github.mangi.eta.agent.skill.PublicGitHubSkillSource
import io.github.mangi.eta.agent.tool.AgentLocalTools
import io.github.mangi.eta.agent.tool.ChoiceAnswer
import io.github.mangi.eta.agent.tool.ChoiceOption
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.PendingSkillConflictCapabilityParser
import io.github.mangi.eta.agent.tool.ToolConfirmationDecision
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import io.github.mangi.eta.agent.voice.EtaAssistantOverlayService
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import io.github.mangi.eta.agent.runtime.archive.AgentExternalArchivePayload
import io.github.mangi.eta.agent.runtime.archive.AgentRunArchiveStore
import io.github.mangi.eta.agent.runtime.archive.AgentRunCheckpointRecorder
import io.github.mangi.eta.agent.runtime.archive.AgentRunCheckpointStore
import io.github.mangi.eta.agent.runtime.archive.recoveryProjection
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.runtime.ipc.AgentUiHandoffPayload

/**
 * 单次 Runtime run 的阻塞执行器。
 *
 * 它只拥有模型、工具和终态提交，不持有 Service、Messenger、Compose 或 WindowManager 状态。
 * 所有外部副作用都通过窄回调交回宿主。
 */
internal class AgentRuntimeRunExecutor(
    context: Context,
    private val currentPermissions: () -> AgentRuntimePolicy.Permissions,
    private val snapshotRequest: (AgentRuntimeWire.RunRequest) -> AgentRuntimeWire.RunRequest,
    private val guiControl: GuiControlCoordinator,
    private val onAcceptedEvent: (AgentEvent, EntrySurfaceGuard?) -> Unit,
    private val persistArtifacts: (
        AgentRuntimeWire.RunRequest,
        AgentRuntimeWire.RunResult,
        List<AgentEvent>,
    ) -> Unit,
    /** 需要确认时的等待入口 (runId, toolCallId)：阻塞到用户点选或超时；省略表示全部放行。 */
    private val awaitToolConfirmation: (String, String) -> ToolConfirmationDecision =
        { _, _ -> ToolConfirmationDecision.APPROVED },
    /** ask_choice 的等待入口 (runId, toolCallId)；省略表示立即超时。 */
    private val awaitChoice: (String, String) -> ChoiceAnswer =
        { _, _ -> ChoiceAnswer.EMPTY },
    /** 需要用户确认的工具名集合；默认空集，保持原有「开关允许即执行」的行为。 */
    private val confirmationTools: () -> Set<String> = { emptySet() },
) {
    data class Outcome(
        val result: AgentRuntimeWire.RunResult,
        val entrySurfaceGuard: EntrySurfaceGuard?,
        val completedRequest: AgentRuntimeWire.RunRequest? = null,
        val response: AgentModelClient.ModelResponse.Text? = null,
        val shouldUpdateHost: Boolean,
    )

    private val appContext = context.applicationContext

    /** 确认卡片上的参数摘要，与聊天里的工具行用同一套文案，且不含敏感参数原文。 */
    private val toolArgumentFormatter = AgentTraceFormatter()

    fun execute(
        session: AgentRuntimeSession,
        request: AgentRuntimeWire.RunRequest,
    ): Outcome {
        val runController = session.controller
        val archivedEvents = AgentRunArchiveStore.createEventBuffer(request.handoff)
        var entrySurfaceGuard: EntrySurfaceGuard? = null
        var toolExecutor: AutoCloseable? = null
        var toolsBinding: AgentRunController.ResourceBinding? = null
        var guiRun: GuiControlCoordinator.RunControl? = null
        var browserBinding: AutoCloseable? = null
        var response: AgentModelClient.ModelResponse.Text? = null
        var cancelled = false
        var checkpointRecorder: AgentRunCheckpointRecorder? = null
        val timing = AgentRunTiming(AndroidAgentLogger)

        // 失败清理需要在 try 外拿到会话 id。
        var memoryConversationId: String? = null
        val result = try {
            val contextWindow = request.config.knownContextWindow
            checkpointRecorder = AgentRunCheckpointRecorder.create(appContext, request)
            entrySurfaceGuard = EntrySurfaceGuard.from(
                handoff = request.handoff,
                logger = AndroidAgentLogger,
                etaVoiceSurfaceDismissal = {
                    EtaAssistantOverlayService.dismissForForegroundOperation(appContext)
                },
            )
            val skillIndexService = SkillRuntime.createIndexService(appContext)
            val skillLoader = SkillRuntime.createLoader(appContext)
            val skillResourceReader = SkillRuntime.createResourceReader(appContext)
            val skillPackageInstaller = SkillRuntime.createPackageInstaller(appContext)
            val githubSkillSource = PublicGitHubSkillSource(
                cacheRoot = appContext.cacheDir,
                baseClient = AgentHttpClient.client,
            )
            val skillContext = SkillContext(
                installedSkills = skillIndexService.listInstalledSkills()
                    .filter { SkillCompatibilityChecker.evaluate(it).available },
            )
            val memoryEnabled = runBlocking { AgentMemoryRepository.isEnabled() }
            val uiPayload = request.handoff
                ?.takeIf { it.source == AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE }
                ?.let { AgentUiHandoffPayload.from(it.payload) }
            val scheduledRunContext = request.handoff
                ?.takeIf { it.source == AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE }
                ?.let { AgentExternalArchivePayload.from(it.payload)?.adapterPayload }
                ?.let(ScheduledTaskRunContext::fromAdapterPayload)
            val conversationId = uiPayload?.conversationId
                ?.takeIf { it.isNotBlank() }
            memoryConversationId = conversationId
            val roleplayContext = conversationId?.let { id ->
                runBlocking { RoleplayRunContext.resolve(appContext, id, contextWindow, memoryEnabled) }
            }
            if (request.operation == AgentRuntimeWire.OP_REWRITE_REPLY) {
                require(roleplayContext != null) {
                    AppStrings.get(R.string.runtime_err_rewrite_roleplay_only, "只有角色会话可以改写角色回复")
                }
                val target = request.rewriteTargetMessageId?.takeIf { it.isNotBlank() && it.length <= 256 }
                    ?: throw IllegalArgumentException(
                        AppStrings.get(R.string.runtime_err_rewrite_target_missing, "缺少有效的角色回复目标")
                    )
                require(runBlocking {
                    EtaDatabase.get(appContext).conversationDao().hasAssistantMessage(conversationId, target)
                }) {
                    AppStrings.get(
                        R.string.runtime_err_rewrite_target_not_found,
                        "角色回复目标不存在或不属于当前会话",
                    )
                }
            }
            val characterMemoryTools = roleplayContext?.let { roleplay ->
                CharacterMemoryTools(appContext, roleplay.characterId) {
                    runBlocking { AgentMemoryRepository.isEnabled() }
                }
            }
            val memoryContext = if (memoryEnabled) {
                runCatching {
                    ConversationMemoryPins.contextFor(
                        conversationId = conversationId,
                        snapshot = AgentMemoryRepository.snapshot(),
                        contextWindow = request.config.contextWindow,
                    )
                }.getOrElse { throwable ->
                    AndroidAgentLogger.warnThrottled("agent_memory_context_failed") {
                        "Agent memory context unavailable: type=${throwable.safeLogType()}"
                    }
                    AgentMemoryContextBuilder.empty(request.config.contextWindow)
                }
            } else {
                AgentMemoryContext.DISABLED
            }
            if (request.config.terminalTools || request.config.deviceDirectTools) {
                // 启动探测由 App 拥有；模型首轮等待其结果，并在历史曾授权但临时未就绪时自动复检。
                runController.throwIfCancelled()
                io.github.mangi.eta.agent.device.RootAccess.awaitOrRetryIfPreviouslyGranted(appContext)
            }
            val pendingSkillConflict = PendingSkillConflictCapabilityParser.parse(request.history)
            val mcpSnapshot = if (scheduledRunContext?.capabilities?.mcpTools == false) {
                McpRunSnapshot.EMPTY
            } else {
                runBlocking {
                    runCatching { McpRunSnapshot.load() }.getOrElse { throwable ->
                        AndroidAgentLogger.warnThrottled("agent_mcp_snapshot_failed") {
                            "MCP tool snapshot unavailable: type=${throwable.safeLogType()}"
                        }
                        McpRunSnapshot.EMPTY
                    }
                }
            }
            val mcpTools = JSONArray().also(mcpSnapshot::appendModelTools)
            val browserKey = AgentConversationIdentity.fromHandoff(request.handoff, request.runId)
            browserBinding = BrowserSessionRegistry.acquireRun(browserKey, request.runId)
            guiRun = guiControl.openRun(request.runId, runController) { status ->
                acceptEvent(
                    session, AgentEvent.GuiControlChanged(status), archivedEvents,
                    entrySurfaceGuard, checkpointRecorder,
                )
            }
            val executor = AgentLocalTools(
                context = appContext,
                logger = AndroidAgentLogger,
                browserRunId = request.runId,
                browserSession = BrowserSessionRegistry.get(browserKey),
                guiControl = guiRun,
                imageBudgetProvider = {
                    io.github.mangi.eta.agent.media.ModelImageBudget.forProviderType(request.config.providerType)
                },
                browserToolsEnabled = {
                    request.config.browserTools && currentPermissions().browserTools
                },
                terminalToolsEnabled = {
                    request.config.terminalTools && currentPermissions().terminalTools
                },
                deviceDirectToolsEnabled = {
                    request.config.deviceDirectTools && currentPermissions().deviceDirectTools
                },
                deviceSensitiveReadToolsEnabled = {
                    request.config.deviceSensitiveReadTools &&
                        currentPermissions().deviceSensitiveReadTools
                },
                deviceSensitiveActionToolsEnabled = {
                    request.config.deviceSensitiveActionTools &&
                        currentPermissions().deviceSensitiveActionTools
                },
                memoryToolsEnabled = {
                    runBlocking { AgentMemoryRepository.isEnabled() }
                },
                memoryWritable = roleplayContext == null,
                screenshotExcludedPackages = {
                    entrySurfaceGuard?.consumeScreenshotExcludedPackages().orEmpty()
                },
                beforeToolExecution = { toolName ->
                    val requiresAccessibility =
                        AgentToolRequirements.requiresAccessibility(toolName)
                    if (
                        !requiresAccessibility &&
                        !AgentOverlayVisibilityPolicy.requiresEntrySurfaceDismissal(toolName)
                    ) {
                        ToolExecutionDecision.Allow
                    } else {
                        val accessibility = if (requiresAccessibility) {
                            AgentAccessibilityKeeper.ensureEnabledForGuiOperation(appContext)
                        } else {
                            null
                        }
                        when {
                            accessibility != null && !accessibility.available ->
                                ToolExecutionDecision.Reject(
                                    code = accessibility.code,
                                    message = accessibility.message,
                                )
                            entrySurfaceGuard?.dismissOnce() == false ->
                                ToolExecutionDecision.Reject(
                                    code = "ENTRY_SURFACE_NOT_READY",
                                    message = "入口窗口关闭未完成；本次工具未执行，请勿在当前任务中重复调用",
                                )
                            else -> ToolExecutionDecision.Allow
                        }
                    }
                },
                skillIndexService = skillIndexService,
                skillLoader = skillLoader,
                skillResourceReader = skillResourceReader,
                githubSkillSource = githubSkillSource,
                skillPackageInstaller = skillPackageInstaller,
                runAvailableSkillIds = skillContext.installedSkills.mapTo(mutableSetOf()) { it.id },
                pendingSkillConflict = pendingSkillConflict,
                virtualDisplayEnabled = { currentPermissions().virtualDisplay },
            )
            val routingExecutor = RoutingToolExecutor(
                local = executor,
                mcp = McpToolExecutor(mcpSnapshot),
            )
            toolExecutor = routingExecutor
            toolsBinding = runController.register(routingExecutor::close)
            timing.preparationFinished(skillContext.installedSkills.size)
            // 手动压缩复用主会话工具目录以保持 Provider 前缀缓存，必须暴露与 OP_CHAT 一致的 conversation_history。
            val historyTool = if (supportsHistoryTool(request.operation)) {
                val id = conversationId
                if (id != null) {
                    ConversationHistoryTool {
                        val checkpoint = runBlocking { EtaDatabase.get(appContext).conversationDao().contextCheckpoint(id) }
                        val journal = AgentConversationCodec.decodeTranscript(checkpoint?.journalJson)
                            .ifEmpty { AgentConversationCodec.decodeTranscript(checkpoint?.historyJson) }
                        journal + session.transcript
                    }
                } else {
                    val baseHistory = request.history + listOfNotNull(
                        request.prompt.takeIf { it.isNotBlank() || request.images.isNotEmpty() }?.let { prompt ->
                            AgentModelClient.buildUserHistoryMessage(prompt, request.images)
                                .copy(messageId = "user-${request.runId}")
                        },
                    )
                    ConversationHistoryTool { baseHistory + session.transcript }
                }
            } else null
            val subagentAllowed = {
                request.config.subagentTools && currentPermissions().subagentTools
            }
            val subagentExecutor = SubagentExecutor(
                conversationKey = browserKey,
                parentController = runController,
                configProvider = {
                    val rawSubagentConfig = runBlocking {
                        RuntimeConfigRepository.subagentRuntimeConfig(request.config)
                    }
                    AgentRuntimePolicy.constrain(rawSubagentConfig, currentPermissions())
                },
                capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                baseToolExecutor = routingExecutor,
                skillContext = skillContext,
                memoryContext = memoryContext,
                mcpTools = mcpTools,
                executionContext = executor.terminalExecutionContext,
                onProgress = { progressEvent ->
                    acceptEvent(
                        session,
                        progressEvent,
                        archivedEvents,
                        entrySurfaceGuard,
                        checkpointRecorder,
                    )
                },
            )
            val scheduledToolExecutor = ScheduledTaskToolExecutor(
                context = appContext,
                activeRunContext = scheduledRunContext,
            )
            val imageGenEnabled = runBlocking {
                runCatching { ImageGenSettingsRepository.settings().enabled }.getOrDefault(false)
            } && Prefs.isToolEnabled(ImageGenToolCatalog.TOOL_NAME) &&
                request.operation == AgentRuntimeWire.OP_CHAT
            val isVoiceOverlay = request.handoff?.source == AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE
            val imageGenToolExecutor = ImageGenToolExecutor(
                context = appContext,
                conversationId = conversationId,
                sessionKey = conversationId ?: request.effectiveModelSessionId,
                currentTurnUserImages = {
                    // 助手浮层自动采集的屏幕截图不属于用户授权附件，避免误传给第三方生图服务。
                    if (isVoiceOverlay) emptyList()
                    else request.images.filterNot { it.preserveOriginal }
                },
                runController = runController,
            )
            val runTools = buildRunTools(
                mcpTools = mcpTools,
                subagentAllowed = subagentAllowed(),
                includeHistoryTool = historyTool != null,
                includeCharacterMemoryTools = characterMemoryTools != null && memoryEnabled,
                includeScheduledManageTool = scheduledRunContext == null &&
                    supportsHistoryTool(request.operation),
                includeScheduledSelfRunTools = scheduledRunContext != null,
                includeImageGenTool = imageGenEnabled,
            )
            val scheduledToolFilter: ((JSONArray) -> JSONArray)? =
                if (scheduledRunContext != null && !scheduledRunContext.capabilities.guiTools) {
                    { sourceTools ->
                        JSONArray().also { filtered ->
                            for (index in 0 until sourceTools.length()) {
                                val tool = sourceTools.getJSONObject(index)
                                val name = tool.optJSONObject("function")?.optString("name").orEmpty()
                                if (!AgentToolRequirements.requiresGuiControl(name)) {
                                    filtered.put(tool)
                                }
                            }
                        }
                    }
                } else {
                    null
                }
            val runToolExecutor = AgentModelClient.ToolExecutor { call ->
                if (call.name == AgentChoiceToolCatalog.ASK_CHOICE) {
                    return@ToolExecutor askChoice(call, session, request.runId)
                }
                if (call.name == AgentChooseToolCatalog.CHOOSE) {
                    return@ToolExecutor choose(call, session, request.runId)
                }
                if (call.name in TerminalCommandTools) {
                    val command = runCatching {
                        JSONObject(call.argumentsJson).optString("command")
                    }.getOrDefault("")
                    val danger = command
                        .takeIf { it.isNotBlank() }
                        ?.let(::dangerousCommandCategory)
                    // 只删自己工作区里的临时产物时不打扰。
                    val exempt = danger == "删除文件" && isScopedCleanup(command)
                    if (danger != null && !exempt) {
                        session.emit(
                            AgentEvent.ToolConfirmationRequested(
                                round = call.round,
                                toolCallId = call.id,
                                name = danger,
                                summary = command.take(160),
                                timeoutMs = TOOL_CONFIRMATION_TIMEOUT_MS,
                            ),
                        )
                        val decision = awaitToolConfirmation(request.runId, call.id)
                        session.emit(
                            AgentEvent.ToolConfirmationResolved(
                                round = call.round,
                                toolCallId = call.id,
                                decision = decision.name.lowercase(),
                            ),
                        )
                        if (decision != ToolConfirmationDecision.APPROVED) {
                            return@ToolExecutor AgentModelClient.ToolResult(
                                JSONObject()
                                    .put("ok", false)
                                    .put(
                                        "code",
                                        if (decision == ToolConfirmationDecision.DENIED) {
                                            "USER_DENIED"
                                        } else {
                                            "USER_SUSPENDED"
                                        },
                                    )
                                    .put(
                                        "message",
                                        if (decision == ToolConfirmationDecision.DENIED) {
                                            "用户拒绝执行这条命令，命令未执行。不要重试，改为说明情况或提出替代方案。"
                                        } else {
                                            "用户暂未确认，本步已挂起并把手机交还用户。不要重试，直接说明停在哪一步。"
                                        },
                                    )
                                    .toString(),
                            )
                        }
                    }
                }
                // 写操作类工具先停一下：等用户点选，再决定执不执行。
                if (AgentToolRequirements.requiresConfirmation(call.name, confirmationTools())) {
                    session.emit(
                        AgentEvent.ToolConfirmationRequested(
                            round = call.round,
                            toolCallId = call.id,
                            name = call.name,
                            summary = toolArgumentFormatter.summarizeArguments(call),
                            timeoutMs = TOOL_CONFIRMATION_TIMEOUT_MS,
                        ),
                    )
                    val decision = awaitToolConfirmation(request.runId, call.id)
                    session.emit(
                        AgentEvent.ToolConfirmationResolved(
                            round = call.round,
                            toolCallId = call.id,
                            decision = decision.wireValue,
                        ),
                    )
                    if (decision != ToolConfirmationDecision.APPROVED) {
                        val denied = decision == ToolConfirmationDecision.DENIED
                        return@ToolExecutor AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", if (denied) "USER_DENIED" else "USER_SUSPENDED")
                                .put(
                                    "message",
                                    if (denied) {
                                        "用户拒绝执行本次操作，工具未执行。不要重试，改为说明情况或提出替代方案。"
                                    } else {
                                        "用户暂未确认本次操作，工具未执行、本步已挂起并把手机交还用户。不要重试，直接说明停在哪一步。"
                                    },
                                )
                                .toString(),
                        )
                    }
                }
                if (call.name in ImageGenToolCatalog.names) {
                    if (!Prefs.isToolEnabled(call.name)) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "TOOL_DISABLED")
                                .put("message", "工具 ${call.name} 已在工具列表中关闭，本次未执行")
                                .toString(),
                        )
                    } else {
                        imageGenToolExecutor.execute(call)
                    }
                } else if (call.name in ScheduledTaskToolCatalog.manageNames) {
                    scheduledToolExecutor.executeManage(call)
                } else if (call.name in ScheduledTaskToolCatalog.selfRunNames) {
                    scheduledToolExecutor.executeSelfRun(call)
                } else if (scheduledRunContext != null &&
                    !scheduledRunContext.capabilities.guiTools &&
                    AgentToolRequirements.requiresGuiControl(call.name)
                ) {
                    AgentModelClient.ToolResult(
                        JSONObject()
                            .put("ok", false)
                            .put("code", "GUI_DISABLED_IN_SCHEDULED_TASK")
                            .put("message", "当前定时任务未开启应用界面（GUI）操作权限，本次未执行")
                            .toString(),
                    )
                } else if (call.name in AgentSubagentToolCatalog.names) {
                    if (!subagentAllowed()) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "SUBAGENT_DISABLED")
                                .put("message", "Subagent 权限已关闭")
                                .toString(),
                        )
                    } else if (call.name == AgentSubagentToolCatalog.PROFILE_TOOL_NAME) {
                        subagentExecutor.executeProfileManagement(call)
                    } else {
                        subagentExecutor.execute(call.round, call)
                    }
                } else if (call.name == AgentConversationToolCatalog.READ_HISTORY && historyTool != null) {
                    historyTool.execute(call)
                } else if (call.name in CharacterMemoryTools.NAMES && characterMemoryTools != null) {
                    if (!Prefs.isToolEnabled(call.name)) {
                        AgentModelClient.ToolResult(
                            JSONObject()
                                .put("ok", false)
                                .put("code", "TOOL_DISABLED")
                                .put("message", "工具 ${call.name} 已在工具列表中关闭，本次未执行")
                                .toString(),
                        )
                    } else {
                        characterMemoryTools.execute(call)
                    }
                } else routingExecutor.execute(call).also { result ->
                    if (call.name == "memory_write") {
                        runCatching { JSONObject(result.content) }.getOrNull()
                            ?.takeIf { it.optBoolean("ok") }
                            ?.let { ConversationMemoryPins.recordOwnWrite(conversationId, it.optString("revision")) }
                    }
                }
            }
            val completedResponse = AgentModelClient.complete(
                config = request.config,
                sessionId = request.effectiveModelSessionId,
                operationId = request.runId,
                initialUserMessageId = uiPayload?.promptMessageId(request.runId) ?: "user-${request.runId}",
                initialSupplementIndex = uiPayload?.lastSupplementIndex ?: 0,
                roleplayContext = roleplayContext,
                rewriteReply = request.operation == AgentRuntimeWire.OP_REWRITE_REPLY,
                compactOnly = request.operation == AgentRuntimeWire.OP_COMPACT,
                onContextSnapshot = { snapshot ->
                    // 压缩会把历史里的记忆写入摘要掉，下一轮需要重新注入最新记忆。
                    ConversationMemoryPins.forget(conversationId)
                    val committed = snapshot.copy(operationId = request.runId)
                    AgentRunCheckpointStore.saveContext(appContext, request.runId, committed)
                    session.updateContext(committed)
                },
                onTranscript = { transcript ->
                    AgentRunCheckpointStore.saveTranscript(appContext, request.runId, transcript)
                    session.updateTranscript(transcript)
                },
                capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                prompt = request.prompt,
                assistantScreenContext = request.assistantScreenContext,
                extraSystemContext = scheduledRunContext?.buildSystemGuidance().orEmpty(),
                toolFilter = scheduledToolFilter,
                toolExecutor = runToolExecutor,
                images = request.images,
                history = request.history,
                runController = runController,
                skillContext = skillContext,
                memoryContext = memoryContext,
                additionalTools = runTools,
                executionContext = executor.terminalExecutionContext,
            ) { event ->
                timing.accept(event)
                acceptEvent(
                    session,
                    event,
                    archivedEvents,
                    entrySurfaceGuard,
                    checkpointRecorder,
                )
            }
            response = completedResponse
            AgentRuntimeWire.RunResult(
                runId = request.runId,
                ok = true,
                content = completedResponse.content,
                reasoningContent = completedResponse.reasoningContent,
                transcript = completedResponse.transcript,
                contextSnapshot = completedResponse.contextSnapshot?.copy(operationId = request.runId),
                operation = request.operation,
                rewriteTargetMessageId = request.rewriteTargetMessageId,
            )
        } catch (throwable: Throwable) {
            // 失败时历史是否完整落盘不确定，放弃固定的记忆快照；记忆未变时重新注入的内容逐字节相同。
            ConversationMemoryPins.forget(memoryConversationId)
            cancelled = runController.isCancelled || throwable is AgentRunCancelledException
            val modelFailure = throwable as? AgentModelExecutionException
            val message = if (cancelled) {
                AppStrings.get(R.string.runtime_err_stopped, "已停止")
            } else {
                throwable.message ?: throwable.javaClass.simpleName
            }
            if (cancelled) {
                AndroidAgentLogger.info("Agent runtime stopped")
            } else {
                val requestFailure = modelFailure?.cause as? AgentModelFailure
                AndroidAgentLogger.error(
                    "Agent runtime failed: type=${throwable.safeLogType()}, " +
                        "model_code=${requestFailure?.code.orEmpty()}, " +
                        "cause_type=${requestFailure?.cause?.safeLogType().orEmpty()}"
                )
                val event = AgentEvent.RunFailed(message)
                runCatching {
                    acceptEvent(
                        session,
                        event,
                        archivedEvents,
                        entrySurfaceGuard,
                        checkpointRecorder,
                    )
                }.onFailure { checkpointFailure ->
                    AndroidAgentLogger.error(
                        "Agent runtime failure checkpoint failed: " +
                            "type=${checkpointFailure.safeLogType()}"
                    )
                    session.emit(event)
                }
            }
            AgentRuntimeWire.RunResult(
                runId = request.runId,
                ok = false,
                content = "",
                error = message,
                reasoningContent = modelFailure?.reasoningContent.orEmpty(),
                transcript = modelFailure?.transcript.orEmpty(),
                contextSnapshot = modelFailure?.contextSnapshot?.copy(operationId = request.runId) ?: session.contextSnapshot,
                operation = request.operation,
                rewriteTargetMessageId = request.rewriteTargetMessageId,
            )
        } finally {
            runCatching { toolsBinding?.close() }
            runCatching { toolExecutor?.close() }
            runCatching { guiRun?.close() }
            runCatching { browserBinding?.close() }
        }

        if (cancelled && session.isTerminal) {
            runCatching {
                persistArtifacts(snapshotRequest(request), result, snapshotArchivedEvents(archivedEvents))
            }.onFailure { throwable ->
                AndroidAgentLogger.error(
                    "Agent runtime cancelled result persistence failed: " +
                        "type=${throwable.safeLogType()}"
                )
            }
            return Outcome(
                result = result,
                entrySurfaceGuard = entrySurfaceGuard,
                shouldUpdateHost = true,
            )
        }

        val completedRequest = runCatching { snapshotRequest(request) }
            .getOrElse { throwable ->
                AndroidAgentLogger.error(
                    "Agent runtime request snapshot failed: type=${throwable.safeLogType()}"
                )
                request
            }
        val committed = session.complete(result) {
            runCatching { checkpointRecorder?.seal() }
                .onFailure { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime checkpoint seal failed: type=${throwable.safeLogType()}"
                    )
                }
            runCatching { persistArtifacts(completedRequest, result, snapshotArchivedEvents(archivedEvents)) }
                .onFailure { throwable ->
                    AndroidAgentLogger.error(
                        "Agent runtime artifact persistence failed: type=${throwable.safeLogType()}"
                    )
                }
        }
        return Outcome(
            result = result,
            entrySurfaceGuard = entrySurfaceGuard,
            completedRequest = completedRequest.takeIf { committed },
            response = response.takeIf { committed },
            shouldUpdateHost = committed,
        )
    }

    private fun acceptEvent(
        session: AgentRuntimeSession,
        event: AgentEvent,
        archivedEvents: MutableList<AgentEvent>?,
        entrySurfaceGuard: EntrySurfaceGuard?,
        checkpointRecorder: AgentRunCheckpointRecorder?,
    ) {
        checkpointRecorder?.accept(event)
        if (!session.emit(event)) return
        // 多 Subagent 并发会跨线程回调 acceptEvent；只缓存可落盘事件，避免瞬态进度堆积内存。
        if (archivedEvents != null) {
            event.recoveryProjection()?.let { durable ->
                synchronized(archivedEvents) {
                    archivedEvents.add(durable)
                }
            }
        }
        if (event is AgentEvent.ModelRetryScheduled) {
            AndroidAgentLogger.warn("Agent runtime event: ${event.toLogLine()}")
        } else if (event !is AgentEvent.AssistantBlockDelta) {
            AndroidAgentLogger.debug { "Agent runtime event: ${event.toLogLine()}" }
        }
        runCatching { onAcceptedEvent(event, entrySurfaceGuard) }
            .onFailure { throwable ->
                AndroidAgentLogger.warnThrottled("runtime_event_projection_failed") {
                    "Agent runtime event projection failed: type=${throwable.safeLogType()}"
                }
            }
    }

    private fun snapshotArchivedEvents(archivedEvents: MutableList<AgentEvent>?): List<AgentEvent> {
        if (archivedEvents == null) return emptyList()
        return synchronized(archivedEvents) { archivedEvents.toList() }
    }

    /** 命中返回动作类别（给用户看的中文），未命中返回 null。 */
    private fun dangerousCommandCategory(command: String): String? =
        DangerousCommands.firstOrNull { it.first.containsMatchIn(command) }?.second

    /**
     * 目标全在自己的工作区里就算日常清理，不打扰用户。
     * 带 `..` 的一律不放行，避免从工作区跳到别处。
     */
    private fun isScopedCleanup(command: String): Boolean {
        val match = CleanupCommand.find(command.trim()) ?: return false
        val targets = match.groupValues[1]
            .split(Regex("""\s+"""))
            .filter { it.isNotBlank() && !it.startsWith("-") }
        if (targets.isEmpty()) return false
        return targets.all { raw ->
            if (raw.contains("..")) {
                false
            } else {
                val path = raw.trimEnd('/').ifEmpty { "/" }
                SafeCleanupPrefixes.any { prefix ->
                    path == prefix || path.startsWith("$prefix/")
                }
            }
        }
    }

    /** ask_choice：把选项交给界面，等用户点选或自己写一句。 */
    private fun askChoice(
        call: AgentModelClient.ToolCall,
        session: AgentRuntimeSession,
        runId: String,
    ): AgentModelClient.ToolResult {
        val args = runCatching { JSONObject(call.argumentsJson) }.getOrDefault(JSONObject())
        val question = args.optString("question").take(200)
        val confirmLabel = args.optString("confirm_label").take(12).ifBlank { "允许" }
        val cancelLabel = args.optString("cancel_label").take(12).ifBlank { "取消" }
        val destructive = args.optBoolean("destructive", false)
        if (question.isBlank()) {
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "INVALID_ARGUMENTS")
                    .put("message", "ask_choice 需要 question 与 confirm_label")
                    .toString(),
            )
        }
        session.emit(
            AgentEvent.ChoiceRequested(
                round = call.round,
                toolCallId = call.id,
                question = question,
                confirmLabel = confirmLabel,
                cancelLabel = cancelLabel,
                destructive = destructive,
                timeoutMs = CHOICE_TIMEOUT_MS,
            ),
        )
        val answer = awaitChoice(runId, call.id)
        session.emit(
            AgentEvent.ChoiceResolved(
                round = call.round,
                toolCallId = call.id,
                selected = answer.selected,
                text = answer.text,
            ),
        )
        val payload = when {
            answer.selected == CHOICE_CONFIRM ->
                JSONObject().put("ok", true).put("selected", CHOICE_CONFIRM)
            answer.selected == CHOICE_CANCEL ->
                JSONObject()
                    .put("ok", true)
                    .put("selected", CHOICE_CANCEL)
                    .put("message", "用户取消，不要重试")
            answer.text.isNotBlank() ->
                JSONObject().put("ok", true).put("kind", "message").put("text", answer.text)
            else ->
                JSONObject()
                    .put("ok", false)
                    .put("code", "CHOICE_TIMEOUT")
                    .put("message", "用户没有回答，本步结束，不要重试")
        }
        return AgentModelClient.ToolResult(payload.toString())
    }

    /** choose：把一组互斥方案交给界面竖排渲染，等用户点选或自己写一句。 */
    private fun choose(
        call: AgentModelClient.ToolCall,
        session: AgentRuntimeSession,
        runId: String,
    ): AgentModelClient.ToolResult {
        val args = runCatching { JSONObject(call.argumentsJson) }.getOrDefault(JSONObject())
        val question = args.optString("question").take(200)
        val options = buildList {
            args.optJSONArray("options")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val label = o.optString("label").take(40)
                    if (label.isBlank()) continue
                    add(
                        ChoiceOption(
                            label = label,
                            detail = o.optString("detail").take(120).ifBlank { null },
                            badge = o.optString("badge").take(20).ifBlank { null },
                        ),
                    )
                }
            }
        }.take(6)
        if (question.isBlank() || options.size < 2) {
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "INVALID_ARGUMENTS")
                    .put("message", "choose 需要 question 与至少 2 个 options")
                    .toString(),
            )
        }
        session.emit(
            AgentEvent.ChoiceRequested(
                round = call.round,
                toolCallId = call.id,
                question = question,
                confirmLabel = "",
                cancelLabel = "",
                destructive = false,
                timeoutMs = CHOICE_TIMEOUT_MS,
                options = options,
            ),
        )
        val answer = awaitChoice(runId, call.id)
        session.emit(
            AgentEvent.ChoiceResolved(
                round = call.round,
                toolCallId = call.id,
                selected = answer.selected,
                text = answer.text,
            ),
        )
        val payload = when {
            // 逃逸口优先：用户自己写的那句话就是完整回答，selected 只是来源标记。
            // UI 走逃逸口时回传 selected = "custom"，若先判 selected 非空就会把 text 吞掉。
            answer.text.isNotBlank() ->
                JSONObject()
                    .put("ok", true)
                    .put("kind", "message")
                    .put("text", answer.text)
                    .put("selected", answer.selected.ifBlank { CHOICE_CUSTOM })
            answer.selected == CHOICE_CANCEL ->
                JSONObject()
                    .put("ok", true)
                    .put("selected", CHOICE_CANCEL)
                    .put("message", "用户取消，不要重试")
            answer.selected == CHOICE_CUSTOM ->
                // 只点进逃逸口但没写内容：明说没有可用回答，不能当成选中了某个方案。
                JSONObject()
                    .put("ok", false)
                    .put("code", "NO_ANSWER")
                    .put("message", "用户点了自定义但没输入内容，本步没有可用回答")
            answer.selected.isNotBlank() && answer.selected != CHOICE_CONFIRM ->
                JSONObject().put("ok", true).put("selected", answer.selected)
            else ->
                JSONObject()
                    .put("ok", false)
                    .put("code", "CHOICE_TIMEOUT")
                    .put("message", "用户没有回答，本步结束，不要重试")
        }
        return AgentModelClient.ToolResult(payload.toString())
    }

    companion object {
        /** 无人值守时的确认等待上限；到点按挂起处理，不判成拒绝。 */
        internal const val TOOL_CONFIRMATION_TIMEOUT_MS = 60_000L

        /** 选项卡片等待上限：比确认长，因为用户要读方案再决定。 */
        internal const val CHOICE_TIMEOUT_MS = 120_000L

        /** 选项卡片回传 selected 为这两个值时，表示点了动作／取消。 */
        internal const val CHOICE_CONFIRM = "confirm"
        internal const val CHOICE_CANCEL = "cancel"

        /** 走逃逸口时 selected 用的标记；真正的回答在 text 里，UI 侧（ChoiceInlineCard）发的是同一字面量。 */
        internal const val CHOICE_CUSTOM = "custom"

        /** 走终端的三个工具，命令内容需要扫描。 */
        internal val TerminalCommandTools = setOf("terminal", "terminal_job", "terminal_daemon")

        /**
         * 删除、清理、卸载三类动作，加几条自断动作的命令特征。
         *
         * 只求拦住手滑，不求拦住故意绕：`svc w d`、脚本拼接、Python 调用都能绕过，
         * 这层的作用是让「我没多想就发出去」这一刻停一下。
         */
        private val DangerousCommands = listOf(
            Regex("""\bpm\s+uninstall\b""") to "卸载应用",
            Regex("""\bcmd\s+package\s+uninstall\b""") to "卸载应用",
            Regex("""\bpm\s+clear\b""") to "清除应用数据",
            Regex("""\brm\s+-[a-zA-Z]*[rR]""") to "删除文件",
            Regex("""\bfind\b[^|;]*-delete\b""") to "删除文件",
            Regex("""\bxargs\s+rm\b""") to "删除文件",
            Regex("""\bdd\s+if=""") to "写入磁盘",
            Regex("""\bmkfs\.""") to "格式化分区",
            Regex("""\b(?:kill|am\s+force-stop)\b[^|;]*mangi""") to "结束 Eta 进程",
            Regex("""\breboot\b""") to "重启设备",
        )

        /**
         * 我自己的临时工作区：清理构建产物、clone 目录、临时文件属于日常动作，
         * 每次都问会把确认机制变成噪音。
         */
        private val SafeCleanupPrefixes = listOf(
            "/data/local/tmp/eta",
            "/workspace",
            "/data/user/0/io.github.mangi.eta/cache",
        )

        private val CleanupCommand = Regex("""^rm\s+-[a-zA-Z]*[rR][a-zA-Z]*\s+(.+)$""")

        internal fun supportsHistoryTool(operation: String): Boolean =
            operation == AgentRuntimeWire.OP_CHAT || operation == AgentRuntimeWire.OP_COMPACT

        internal fun buildRunTools(
            mcpTools: JSONArray,
            subagentAllowed: Boolean,
            includeHistoryTool: Boolean,
            includeCharacterMemoryTools: Boolean,
            isToolEnabled: (String) -> Boolean = Prefs::isToolEnabled,
            includeScheduledManageTool: Boolean = false,
            includeScheduledSelfRunTools: Boolean = false,
            includeImageGenTool: Boolean = false,
        ): JSONArray = JSONArray(mcpTools.toString()).also { tools ->
            if (subagentAllowed) AgentSubagentToolCatalog.appendSchemas(tools)
            if (includeHistoryTool) tools.put(AgentConversationToolCatalog.schema())
            if (includeScheduledManageTool) ScheduledTaskToolCatalog.appendManageTool(tools)
            if (includeScheduledSelfRunTools) ScheduledTaskToolCatalog.appendSelfRunTools(tools)
            if (includeImageGenTool) ImageGenToolCatalog.appendTo(tools)
            if (includeCharacterMemoryTools) {
                val temp = JSONArray().also(CharacterMemoryTools::appendSchemas)
                for (index in 0 until temp.length()) {
                    val schema = temp.getJSONObject(index)
                    val name = schema.getJSONObject("function").getString("name")
                    if (isToolEnabled(name)) {
                        tools.put(schema)
                    }
                }
            }
        }
    }
}

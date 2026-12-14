package io.github.mangi.eta.agent.runtime

import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityKeeper
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.device.AgentDeviceProfile
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.catalog.AgentAskUserToolCatalog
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
import io.github.mangi.eta.agent.project.ProjectRunContext
import io.github.mangi.eta.agent.roleplay.RoleplayRunContext
import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskRunContext
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolCatalog
import io.github.mangi.eta.agent.scheduler.ScheduledTaskToolExecutor
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import io.github.mangi.eta.agent.subagent.SubagentExecutor
import io.github.mangi.eta.agent.subagent.SubagentSessionStore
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
import io.github.mangi.eta.agent.tool.AgentToolAliases
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.tool.PendingSkillConflictCapabilityParser
import io.github.mangi.eta.agent.tool.ToolConfirmationAssessment
import io.github.mangi.eta.agent.tool.ToolConfirmationDecision
import io.github.mangi.eta.agent.tool.ToolConfirmationUnansweredException
import io.github.mangi.eta.agent.tool.ToolExecutionDecision
import io.github.mangi.eta.agent.tool.ToolRisk
import io.github.mangi.eta.agent.tool.ToolRiskPolicy
import io.github.mangi.eta.agent.tool.ToolRiskPreview
import io.github.mangi.eta.agent.voice.EtaAssistantOverlayService
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.repository.AgentMemoryRepository
import io.github.mangi.eta.data.repository.ImageGenSettingsRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import java.util.concurrent.atomic.AtomicReference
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
    private val onFinalizing: () -> Unit = {},
    private val persistArtifacts: (
        AgentRuntimeWire.RunRequest,
        AgentRuntimeWire.RunResult,
        List<AgentEvent>,
    ) -> Unit,
    /** 等待方负责先登记，再调用 publish；没有宿主时不放行。 */
    private val awaitToolConfirmation: (String, String, publish: () -> Unit) -> ToolConfirmationDecision =
        { _, _, publish ->
            publish()
            ToolConfirmationDecision.SUSPENDED
        },
    /** ask_user 的等待同样在登记后发布；没有宿主时立即超时。 */
    private val awaitChoice: (String, String, publish: () -> Unit) -> ChoiceAnswer =
        { _, _, publish ->
            publish()
            ChoiceAnswer.EMPTY
        },
    /** 需要用户确认的工具名集合；默认空集，保持原有「开关允许即执行」的行为。 */
    private val confirmationTools: () -> Set<String> = { ToolRiskPolicy.confirmationTools },
) {
    data class Outcome(
        val result: AgentRuntimeWire.RunResult,
        val entrySurfaceGuard: EntrySurfaceGuard?,
        val completedRequest: AgentRuntimeWire.RunRequest? = null,
        val response: AgentModelClient.ModelResponse.Text? = null,
        val shouldUpdateHost: Boolean,
    )

    private val appContext = context.applicationContext

    /** 确认卡片的排队锁：同一时刻只允许一张卡在等，避免并行批次互相覆盖。 */
    private val confirmationLock = Any()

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

        /**
         * 危险动作第一次因为「正文没交代影响范围」被退回时置位。
         *
         * 只退回一次：补了正文就正常弹卡，没补也不会无限来回，
         * 否则模型每次都忘写正文就会卡死在同一个调用上。
         */
        var narrativeReturned = false

        /**
         * 危险动作没人应答时记下类别。
         *
         * 异常要穿过工具批次的 catch（那里会把 Exception 转成 TOOL_ERROR），
         * 所以终止原因靠这个标志带回来，而不是靠异常类型逐层识别。
         */
        var unansweredCategory: String? = null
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
            val baseTerminalContext = TerminalExecutionContext.capture(appContext)
            val projectContext = conversationId?.let { id ->
                runBlocking { ProjectRunContext.resolve(appContext, id, baseTerminalContext) }
            }
            val effectiveTerminalContext = projectContext?.applyTo(baseTerminalContext) ?: baseTerminalContext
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
            fun createLocalTools(
                targetBrowserRunId: String,
                targetBrowserSession: io.github.mangi.eta.agent.browser.AgentBrowserSession? = null,
                targetBrowserSessionProvider: (() -> io.github.mangi.eta.agent.browser.AgentBrowserSession)? = null,
                targetGuiControl: GuiControlCoordinator.RunControl?,
            ): AgentLocalTools = AgentLocalTools(
                context = appContext,
                logger = AndroidAgentLogger,
                browserRunId = targetBrowserRunId,
                browserSession = targetBrowserSession,
                browserSessionProvider = targetBrowserSessionProvider,
                guiControl = targetGuiControl,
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
                terminalExecutionContextOverride = effectiveTerminalContext,
            )

            val executor = createLocalTools(
                targetBrowserRunId = request.runId,
                targetBrowserSession = BrowserSessionRegistry.get(browserKey),
                targetGuiControl = guiRun,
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
                if (scheduledRunContext != null) {
                    { sourceTools ->
                        JSONArray().also { filtered ->
                            for (index in 0 until sourceTools.length()) {
                                val tool = sourceTools.getJSONObject(index)
                                val name = tool.optJSONObject("function")?.optString("name").orEmpty()
                                if ((scheduledRunContext.capabilities.guiTools || !AgentToolRequirements.requiresGuiControl(name)) &&
                                    AgentToolAliases.canonical(name) !in InteractiveChoiceTools
                                ) {
                                    filtered.put(tool)
                                }
                            }
                        }
                    }
                } else {
                    null
                }
            val deviceProfile = AgentDeviceProfile.current()
            val extraSystemContext = listOfNotNull(
                projectContext?.buildSystemGuidance()?.takeIf { it.isNotBlank() },
                scheduledRunContext?.buildSystemGuidance()?.takeIf { it.isNotBlank() },
            ).joinToString("\n\n")

            val forkHistoryProviderRef = AtomicReference<() -> List<AgentModelClient.ConversationMessage>> {
                request.history
            }

            val subagentExecutor = SubagentExecutor(
                appContext = appContext,
                parentRunId = request.runId,
                sessionScopeKey = browserKey,
                conversationId = conversationId,
                parentController = runController,
                settingsProvider = {
                    runBlocking { RuntimeConfigRepository.subagentSettings() }
                },
                configProvider = { forked ->
                    val rawSubagentConfig = runBlocking {
                        RuntimeConfigRepository.subagentRuntimeConfig(
                            primaryConfig = request.config,
                            forked = forked,
                        )
                    }
                    AgentRuntimePolicy.constrain(rawSubagentConfig, currentPermissions())
                },
                capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
                scopedToolsFactory = { subagentId, childController, resourceScope ->
                    val childGuiRun = if (scheduledRunContext != null && !scheduledRunContext.capabilities.guiTools) {
                        null
                    } else {
                        guiControl.openRun("${request.runId}:$subagentId", childController).also {
                            resourceScope.attachCloseable(it)
                        }
                    }
                    val childLocalTools = createLocalTools(
                        targetBrowserRunId = resourceScope.browserRunId,
                        targetBrowserSessionProvider = resourceScope::acquireIsolatedBrowserSession,
                        targetGuiControl = childGuiRun,
                    )
                    val childRouting = RoutingToolExecutor(
                        local = childLocalTools,
                        mcp = McpToolExecutor(mcpSnapshot),
                    )
                    resourceScope.attachCloseable(childRouting)
                    AgentModelClient.ToolExecutor { subCall ->
                        // 子调用的 ID、正文和资源均属于子会话，不能冒用父会话的确认/选择卡。
                        childController.throwIfCancelled()
                        rejectSubagentInteractiveCall(subCall, effectiveTerminalContext, confirmationTools())?.let {
                            return@ToolExecutor it
                        }
                        if (scheduledRunContext != null &&
                            !scheduledRunContext.capabilities.guiTools &&
                            AgentToolRequirements.requiresGuiControl(subCall.name)
                        ) {
                            AgentModelClient.ToolResult(
                                JSONObject()
                                    .put("ok", false)
                                    .put("code", "GUI_DISABLED_IN_SCHEDULED_TASK")
                                    .put("message", "当前定时任务未开启应用界面（GUI）操作权限，本次未执行")
                                    .toString(),
                            )
                        } else if (subCall.name == AgentConversationToolCatalog.READ_HISTORY && historyTool != null) {
                            historyTool.execute(subCall)
                        } else if (subCall.name in CharacterMemoryTools.NAMES && characterMemoryTools != null) {
                            if (!Prefs.isToolEnabled(subCall.name)) {
                                AgentModelClient.ToolResult(
                                    JSONObject()
                                        .put("ok", false)
                                        .put("code", "TOOL_DISABLED")
                                        .put("message", "工具 ${subCall.name} 已在工具列表中关闭，本次未执行")
                                        .toString(),
                                )
                            } else {
                                characterMemoryTools.execute(subCall)
                            }
                        } else {
                            childRouting.execute(subCall)
                        }
                    }
                },
                skillContext = skillContext,
                memoryContext = memoryContext,
                roleplayContext = roleplayContext,
                extraSystemContext = extraSystemContext,
                deviceProfile = deviceProfile,
                additionalToolsProvider = { JSONArray(runTools.toString()) },
                parentToolFilter = scheduledToolFilter,
                forkHistoryProvider = { forkHistoryProviderRef.get().invoke() },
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
            val runToolExecutor = AgentModelClient.ToolExecutor { call ->
                // 合并前的 ask_choice／choose 只在历史里存在；模型照历史复读时按现用名执行。
                if (AgentToolAliases.canonical(call.name) == AgentAskUserToolCatalog.ASK_USER) {
                    // 旧会话可直接复读旧名，不能只依赖目录过滤来限制交互。
                    if (scheduledRunContext != null || !Prefs.isToolEnabled(call.name)) {
                        return@ToolExecutor AgentModelClient.ToolResult(
                            JSONObject().put("ok", false).put("code", "TOOL_DISABLED")
                                .put("message", "当前会话未开放 ask_user，本次未执行").toString(),
                        )
                    }
                    return@ToolExecutor askUser(call, session, request.runId)
                }
                // 卡片对模型是不可见的一层：确认与否在结果里原本没有任何痕迹，
                // 只能靠「命令执行成功了」去反推，容易把「确认后执行」误判成「没被拦」。
                var confirmedByUser = false
                // 执行边界：策略表判出的风险与用户指定的逐工具确认，合成一次确认。
                val callArgs = runCatching { JSONObject(call.argumentsJson) }.getOrDefault(JSONObject())
                val confirmation = assessToolConfirmation(
                    call.name, callArgs, effectiveTerminalContext, confirmationTools(),
                )
                val risk = confirmation.risk
                // 判定留痕：只记要弹卡的那几次，量很小。以后调规则时靠它看是误伤还是真该问，
                // 比复现一条命令省事。debug 级会被 R8 整段删掉，所以用 info。
                if (risk != null && !risk.scoped) {
                    AndroidAgentLogger.info(
                        "工具边界确认 " + risk.category + " · " + call.name +
                            " · 目标 " + risk.targets.take(3).joinToString("、"),
                    )
                }
                if (confirmation.required) {
                    // 同一 run 内一次只弹一张卡，也在同一把锁中检查「首次补正文」状态。
                    synchronized(confirmationLock) {
                        runController.throwIfCancelled()
                        // 危险动作先在本轮正文列出影响范围，卡片只承载决定。
                        if (risk != null && !risk.scoped && !narrativeReturned && risk.targets.isNotEmpty()) {
                            val narrative = lastAssistantText(session)
                            if (ToolRiskPolicy.missingFromNarrative(risk.targets, narrative).size == risk.targets.size) {
                                narrativeReturned = true
                                return@ToolExecutor AgentModelClient.ToolResult(
                                    JSONObject()
                                        .put("ok", false)
                                        .put("code", "NEED_NARRATIVE")
                                        .put(
                                            "message",
                                            "本次操作会影响 " + risk.targets.joinToString("、") +
                                                "。请先用一条正文消息列出这些对象、说明要做什么，" +
                                                "再重新发起同样的调用；卡片只承载决定，清单写在正文里。",
                                        )
                                        .toString(),
                                )
                            }
                        }
                        val confirmName = risk?.category ?: confirmation.name
                        val preview = risk?.let {
                            ToolRiskPreview.from(it, callArgs.optString("command"), toolArgumentFormatter::redactDisplaySecrets)
                        }
                        val summary = confirmation.summary ?: if (preview != null) {
                            // 旧界面的短摘要；新版展示独立的目标清单和命令详情。
                            preview.command.ifBlank { preview.targets.joinToString("、") }.take(160)
                        } else {
                            toolArgumentFormatter.summarizeArguments(call)
                        }
                        val decision = awaitToolConfirmation(request.runId, call.id) {
                            session.emit(
                                AgentEvent.ToolConfirmationRequested(
                                    round = call.round,
                                    toolCallId = call.id,
                                    name = confirmName,
                                    summary = summary,
                                    timeoutMs = TOOL_CONFIRMATION_TIMEOUT_MS,
                                    notice = risk?.let { narrativeNotice(session, it) }.orEmpty(),
                                    riskPreview = preview,
                                ),
                            )
                        }
                        session.emit(
                            AgentEvent.ToolConfirmationResolved(
                                round = call.round,
                                toolCallId = call.id,
                                decision = decision.wireValue,
                            ),
                        )
                        if (runController.isCancelled) throw AgentRunCancelledException()
                        if (decision == ToolConfirmationDecision.SUSPENDED) {
                            // 没人应答：整轮终止，不给「换个路径把同一动作再做一遍」留窗口。
                            if (unansweredCategory == null) unansweredCategory = confirmName
                            runController.cancel()
                            throw ToolConfirmationUnansweredException(confirmName)
                        }
                        if (decision == ToolConfirmationDecision.DENIED) {
                            return@ToolExecutor AgentModelClient.ToolResult(
                                JSONObject()
                                    .put("ok", false)
                                    .put("code", "USER_DENIED")
                                    .put(
                                        "message",
                                        "用户拒绝执行本次操作，工具未执行。不要重试，改为说明情况或提出替代方案。",
                                    )
                                    .toString(),
                            )
                        }
                        runController.throwIfCancelled()
                        confirmedByUser = true
                    }
                }
                val toolResult = if (call.name in ImageGenToolCatalog.names) {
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
                if (confirmedByUser) markConfirmed(toolResult) else toolResult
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
                extraSystemContext = extraSystemContext,
                deviceProfile = deviceProfile,
                toolFilter = scheduledToolFilter,
                subagentsDigestProvider = {
                    SubagentSessionStore.formatCompactionDigest(appContext, browserKey)
                },
                onForkHistoryProviderReady = { provider ->
                    forkHistoryProviderRef.set(provider)
                },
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
            val unanswered = unansweredCategory
            cancelled = runController.isCancelled ||
                throwable is AgentRunCancelledException ||
                unanswered != null
            val modelFailure = throwable as? AgentModelExecutionException
            val message = when {
                unanswered != null -> AppStrings.get(
                    R.string.runtime_err_confirmation_unanswered,
                    "没有确认，已停止；本次操作没有执行。",
                )
                cancelled -> AppStrings.get(R.string.runtime_err_stopped, "已停止")
                else -> throwable.message ?: throwable.javaClass.simpleName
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
            // 先标记收尾，再释放 GUI 控制权，防止释放胶囊到 session.complete 落盘之间出现灵动岛误提升空窗。
            try {
                onFinalizing()
            } catch (_: Exception) {
                // 收尾标记失败不影响后续资源释放。
            }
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

    /** 只取本轮助手消息；本轮正文为空时不能借用上一轮的说明。 */
    private fun lastAssistantText(session: AgentRuntimeSession): String =
        session.transcript
            .lastOrNull { it.role == "assistant" }
            ?.content
            .orEmpty()

    /**
     * 给「经用户确认后执行」的结果加上标记。
     *
     * 卡片是模型看不见的一层：不标这一笔，模型只能凭「命令执行成功」反推有没有被拦，
     * 会把「确认后执行」误判成「没有护栏」。加上 `confirmed` 之后，行为与日志一致，
     * 也不必再翻 logcat 才能确认判定是否在工作。
     */
    private fun markConfirmed(result: AgentModelClient.ToolResult): AgentModelClient.ToolResult {
        val json = runCatching { JSONObject(result.content) }.getOrNull() ?: return result
        json.put("confirmed", true)
        return result.copy(content = json.toString())
    }

    private fun narrativeNotice(session: AgentRuntimeSession, risk: ToolRisk): String {
        if (risk.targets.isEmpty()) return ""
        val narrative = lastAssistantText(session)
        if (narrative.isBlank()) return ""
        val missing = ToolRiskPolicy.missingFromNarrative(risk.targets, narrative)
        if (missing.isEmpty()) return ""
        return if (missing.size == risk.targets.size) {
            "正文没有列出这次要动的对象"
        } else {
            "正文只列了 ${risk.targets.size - missing.size}/${risk.targets.size} 项"
        }
    }

    /**
     * ask_user：一屏一个决定，形态由 options 决定。
     *
     * 合并前是 ask_choice（二选一确认卡）与 choose（竖排选项卡）两个工具、两条几乎相同的等待通道；
     * 现在只剩一条：options 为空走确认卡，2 到 6 个走选项卡，等待、超时与回传统一由
     * [choiceAnswerPayload] 组装，卡片怎么画由 UI 按 options 是否为空决定。
     */
    private fun askUser(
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
        if (question.isBlank()) {
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "INVALID_ARGUMENTS")
                    .put("message", "ask_user 需要 question")
                    .toString(),
            )
        }
        // 只给 1 个选项既不能当确认也不能当比选，退回让模型重写，别渲染成一张奇怪的卡。
        if (options.size == 1) {
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "INVALID_ARGUMENTS")
                    .put("message", "ask_user 的 options 要么省略走确认卡，要么给 2 到 6 个")
                    .toString(),
            )
        }
        val asOptions = options.size >= 2
        val confirmLabel = if (asOptions) {
            ""
        } else {
            args.optString("confirm_label").take(12).ifBlank { "允许" }
        }
        val cancelLabel = if (asOptions) {
            ""
        } else {
            args.optString("cancel_label").take(12).ifBlank { "取消" }
        }
        // destructive 只作用于确认卡：选项卡没有确认语义，不可逆动作必须走不带 options 的形态。
        val destructive = !asOptions && args.optBoolean("destructive", false)
        val answer = awaitChoice(runId, call.id) {
            session.emit(
                AgentEvent.ChoiceRequested(
                    round = call.round,
                    toolCallId = call.id,
                    question = question,
                    confirmLabel = confirmLabel,
                    cancelLabel = cancelLabel,
                    destructive = destructive,
                    timeoutMs = CHOICE_TIMEOUT_MS,
                    options = options,
                ),
            )
        }
        session.emit(
            AgentEvent.ChoiceResolved(
                round = call.round,
                toolCallId = call.id,
                selected = answer.selected,
                text = answer.text,
            ),
        )
        if (session.controller.isCancelled) throw AgentRunCancelledException()
        return AgentModelClient.ToolResult(choiceAnswerPayload(answer))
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

        /**
         * 需要人当场做决定的交互工具。
         *
         * 定时任务没有人在场，给了它们只会白等一个超时，所以不进工具列表。
         * 这里单独列出来，不走 gui 标记：gui 标记会去抢 GUI 独占队列，弹卡期间持有它会死锁。
         */
        internal val InteractiveChoiceTools = setOf(AgentAskUserToolCatalog.ASK_USER)

        private fun assessToolConfirmation(
            name: String,
            arguments: JSONObject,
            executionContext: TerminalExecutionContext,
            confirmTools: Set<String>,
        ): ToolConfirmationAssessment {
            // 实际工作区与共享挂载目录补充策略默认范围；项目 cwd 本身不加入白名单。
            val riskScopes = with(executionContext) {
                listOf(userWorkspacePath, linuxHostWorkspacePath, linuxWorkspacePath) + sharedMounts.map { it.sourcePath }
            }
            return ToolRiskPolicy.assessConfirmation(name, arguments, riskScopes, confirmTools) { effectiveName, args ->
                projectRiskArguments(effectiveName, args, executionContext)
            }
        }

        /** 上游的项目默认 cwd 可能在工作区之外；只补充判定，不修改实际工具参数。 */
        private fun projectRiskArguments(
            name: String,
            arguments: JSONObject,
            context: TerminalExecutionContext,
        ): JSONObject? {
            val projectCwd = when (arguments.optString("environment").ifBlank { "android" }.lowercase()) {
                "android" -> context.projectAndroidCwd
                "linux" -> context.projectLinuxCwd
                else -> null
            }?.takeIf { it.isNotBlank() } ?: return null
            val declaredCwd = arguments.optString("cwd")
            val cwd = when {
                declaredCwd.isBlank() -> projectCwd
                declaredCwd.startsWith("/") || declaredCwd.startsWith("~") -> declaredCwd
                else -> "${projectCwd.trimEnd('/')}/$declaredCwd"
            }
            return when (name) {
                "terminal", "terminal_job", "terminal_daemon" ->
                    if (cwd == declaredCwd) null else JSONObject(arguments.toString()).put("cwd", cwd)
                "write_file", "edit_file" -> {
                    val path = arguments.optString("path")
                    if (path.isBlank() || path.startsWith("/") || path.startsWith("~") || path.startsWith("\$HOME")) null
                    else JSONObject(arguments.toString()).put("path", "${cwd.trimEnd('/')}/$path")
                }
                else -> null
            }
        }

        /** 与父会话使用同一确认判定；不能安全弹卡的子调用不进入任何工具执行器。 */
        internal fun rejectSubagentInteractiveCall(
            call: AgentModelClient.ToolCall,
            executionContext: TerminalExecutionContext,
            confirmTools: Set<String>,
        ): AgentModelClient.ToolResult? {
            val name = AgentToolAliases.canonical(call.name)
            val args = runCatching { JSONObject(call.argumentsJson) }.getOrDefault(JSONObject())
            val code = when {
                name in InteractiveChoiceTools -> "MAIN_AGENT_ONLY"
                assessToolConfirmation(name, args, executionContext, confirmTools).required -> "SUBAGENT_CONFIRMATION_REQUIRED"
                else -> return null
            }
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", code)
                    .put("message", "工具 $name 需要用户在父会话中作出决定，本次未执行；请在交接报告中交由主 Agent 处理。")
                    .toString(),
            )
        }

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

package io.github.mangi.eta.ui.state

import android.content.Context
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.ConversationTitleGenerator
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AssistantStopReason
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.openai.OpenAiChatCompletionsProvider
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.model.AgentChatHomeUiState
import io.github.mangi.eta.ui.model.UserMessageUi
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "zh-rCN")
class AgentAppStateConversationTitleTest {
    private lateinit var context: Context
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Main.immediate)

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(RuntimeEnvironment.getApplication()).declareActionUnbindable(AgentRuntimeWire.ACTION_BIND)
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
        Prefs.initLocal(context)
        Prefs.localAgentPreferences()?.edit()?.clear()?.commit()
        SettingsDataStore.init(context)
        ProviderRepository.init(context)
        seedProvider()
    }

    @After
    fun tearDown() {
        Prefs.localAgentPreferences()?.edit()?.clear()?.commit()
        scope.cancel()
        awaitCondition { job.isCompleted }
        EtaDatabase.closeForTests()
    }

    @Test
    fun firstTurnGeneratesSearchableTitleOnlyOnce() {
        val generationCalls = AtomicInteger(0)
        val generatedTitles = ArrayDeque(listOf("北半球星图推荐", "不应被改写的标题"))
        val state = AgentAppState(
            context = context,
            scope = scope,
            titleGenerator = fakeTitleGenerator(generationCalls) { generatedTitles.removeFirstOrNull() },
        )
        awaitCondition { state.modelPickerState.selectedModel != null }

        assertEquals(null, state.currentConversationTitle)
        state.sendCurrentMessage("请推荐几本适合初学者的星图")
        val conversationId = checkNotNull(state.conversationPaneState.selectedConversationId)
        assertEquals("请推荐几本适合初学者的星图", state.currentConversationTitle)
        awaitCondition { !state.homeState.isStreaming }

        // 首轮回复完成后生成主题标题。
        state.maybeGenerateConversationTitle(conversationId, "可以先从北半球星图入手。")
        awaitCondition { state.currentConversationTitle == "北半球星图推荐" }
        assertEquals(1, generationCalls.get())
        val updatedSummary = summaryFor(state, conversationId)
        assertEquals("北半球星图推荐", updatedSummary.title)

        state.updateSearchQuery("北半球")
        awaitCondition { state.conversationPaneState.conversations.any { it.id == conversationId } }
        state.updateSearchQuery("")

        // 后续轮次完成后不再改写标题。
        state.sendCurrentMessage("哪本适合在城市里使用")
        awaitCondition { !state.homeState.isStreaming }
        state.maybeGenerateConversationTitle(conversationId, "优先选择只标亮星的版本。")
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertEquals(1, generationCalls.get())
        assertEquals("北半球星图推荐", state.currentConversationTitle)
    }

    @Test
    fun manualRenameBeforeFirstReplyIsNotOverwritten() {
        val generationCalls = AtomicInteger(0)
        val state = AgentAppState(
            context = context,
            scope = scope,
            titleGenerator = fakeTitleGenerator(generationCalls) { "不应该覆盖" },
        )
        awaitCondition { state.modelPickerState.selectedModel != null }

        state.sendCurrentMessage("先聊聊今天的计划")
        val conversationId = checkNotNull(state.conversationPaneState.selectedConversationId)
        state.renameConversation(conversationId, "我的今日计划")
        awaitCondition { !state.homeState.isStreaming }
        state.maybeGenerateConversationTitle(conversationId, "好的，我们从最重要的事项开始整理。")
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

        assertEquals(0, generationCalls.get())
        assertEquals("我的今日计划", state.currentConversationTitle)
    }

    @Test
    fun failedTitleGenerationOnFirstTurnDoesNotTriggerAgainOnSecondTurn() {
        val generationCalls = AtomicInteger(0)
        val responses = ArrayDeque<String?>(listOf(null, "延迟触发的标题"))
        val state = AgentAppState(
            context = context,
            scope = scope,
            titleGenerator = fakeTitleGenerator(generationCalls) { responses.removeFirstOrNull() },
        )
        awaitCondition { state.modelPickerState.selectedModel != null }

        state.sendCurrentMessage("今晚能看到木星吗")
        val conversationId = checkNotNull(state.conversationPaneState.selectedConversationId)
        awaitCondition { !state.homeState.isStreaming }
        state.maybeGenerateConversationTitle(conversationId, "今晚大气视宁度很好，木星的四颗伽利略卫星非常清晰。")
        awaitCondition { generationCalls.get() == 1 }
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertEquals("今晚能看到木星吗", state.currentConversationTitle)

        // 首轮失败或未启用后，第二轮完成不能消耗残留标记去改写标题。
        state.sendCurrentMessage("帮我调整望远镜焦距")
        awaitCondition { !state.homeState.isStreaming }
        state.maybeGenerateConversationTitle(conversationId, "已经微调好了目镜焦距，现在可以清楚看到条纹。")
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

        assertEquals(1, generationCalls.get())
        assertEquals("今晚能看到木星吗", state.currentConversationTitle)
    }

    @Test
    fun imageOnlyFirstTurnCanGenerateTitleAfterRecovery() {
        val generationCalls = AtomicInteger(0)
        val initialState = AgentChatHomeUiState(
            messages = listOf(
                UserMessageUi(id = "user-1", content = "", images = listOf("data:image/jpeg;base64,AA==")),
            ),
            history = emptyList(),
            journal = emptyList(),
            input = "",
            isStreaming = false,
            thinkingEnabled = false,
            isConversationLoaded = true,
            modelId = "model-1",
        )
        val snapshot = AgentConversationStore.Snapshot(
            selectedConversationId = "conv-img",
            conversationsById = mapOf("conv-img" to initialState),
            titles = mapOf("conv-img" to ""),
            updatedAt = mapOf("conv-img" to 1L),
        )
        val state = AgentAppState(
            context = context,
            scope = scope,
            initialConversations = snapshot,
            titleGenerator = fakeTitleGenerator(generationCalls) { "日落海边照片分享" },
        )

        state.maybeGenerateConversationTitle("conv-img", "这片日落海滩的晚霞太美了，海面全都是橘金色的倒影。")
        awaitCondition { state.currentConversationTitle == "日落海边照片分享" }
        assertEquals(1, generationCalls.get())
    }

    @Test
    fun pagedConversationWithEarlierMessagesDoesNotRegenerateTitle() {
        val generationCalls = AtomicInteger(0)
        val pagedState = AgentChatHomeUiState(
            messages = listOf(UserMessageUi(id = "user-last", content = "接下来去哪里")),
            history = emptyList(),
            journal = emptyList(),
            input = "",
            isStreaming = false,
            thinkingEnabled = false,
            hasEarlierMessages = true,
            isConversationLoaded = true,
            modelId = "model-1",
        )
        val snapshot = AgentConversationStore.Snapshot(
            selectedConversationId = "conv-paged",
            conversationsById = mapOf("conv-paged" to pagedState),
            titles = mapOf("conv-paged" to "接下来去哪里"),
            updatedAt = mapOf("conv-paged" to 1L),
        )
        val state = AgentAppState(
            context = context,
            scope = scope,
            initialConversations = snapshot,
            titleGenerator = fakeTitleGenerator(generationCalls) { "不该覆盖分页长对话" },
        )

        state.maybeGenerateConversationTitle("conv-paged", "我们去港口看看。")
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)

        assertEquals(0, generationCalls.get())
        assertEquals("接下来去哪里", state.currentConversationTitle)
    }

    @Test
    fun creatingBlankConversationClearsPreviousTitleFromTopBar() {
        val state = AgentAppState(context = context, scope = scope)
        awaitCondition { state.modelPickerState.selectedModel != null }

        state.sendCurrentMessage("整理待办事项")
        awaitCondition { !state.homeState.isStreaming }
        assertEquals("整理待办事项", state.currentConversationTitle)

        state.createConversation()
        assertEquals(null, state.currentConversationTitle)
    }

    private fun summaryFor(state: AgentAppState, conversationId: String) =
        state.conversationPaneState.conversations.first { it.id == conversationId }

    private fun fakeTitleGenerator(
        calls: AtomicInteger,
        nextTitle: () -> String?,
    ): ConversationTitleGenerator {
        val config = AgentModelClient.ModelConfig(
            baseUrl = "https://fixture.invalid/v1",
            apiKey = "fixture",
            model = "fixture-small",
            systemPrompt = "",
            reasoningEffort = ReasoningEffort.OFF,
            thinkingEnabled = false,
        )
        return ConversationTitleGenerator(
            loadConfig = { config },
            providerFor = {
                object : AgentProviderClient {
                    override val id = "fixture"
                    override val capabilities = OpenAiChatCompletionsProvider.capabilities
                    override fun complete(
                        request: ProviderRequest,
                        runController: AgentRunController,
                        onEvent: (ProviderEvent) -> Unit,
                    ): ProviderResponse {
                        calls.incrementAndGet()
                        val title = nextTitle()
                        val stop = if (title == null) "length" else "stop"
                        return ProviderResponse(
                            AgentMessage.assistant(
                                content = title.orEmpty(),
                                stopReason = AssistantStopReason.fromWireValue(stop),
                                rawStopReason = stop,
                            ),
                        )
                    }
                }
            },
        )
    }

    private fun seedProvider() = runBlocking {
        ProviderRepository.addProvider(
            OpenAiCompatibleProviderSetting(
                id = "provider-test",
                name = "Test Provider",
                baseUrl = "https://example.invalid/v1",
                apiKey = "test-key",
                models = listOf(Model(id = "model-1", modelId = "test-model", displayName = "Test Model")),
            ),
        )
        RuntimeConfigRepository.setSelectedModelId("model-1")
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
            Thread.sleep(1)
        }
        assertTrue("条件未在限定时间内满足", condition())
    }
}

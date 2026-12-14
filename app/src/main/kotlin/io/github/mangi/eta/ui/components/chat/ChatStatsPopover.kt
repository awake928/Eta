package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.provider.ProviderSourceRegistry
import io.github.mangi.eta.data.repository.DeepSeekBalanceRepository
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.model.AgentContextUsageUi
import io.github.mangi.eta.ui.model.TokenUsageUi
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassPopupAnchor
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.color
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.label
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 单轮回答底部的轻量性能统计胶囊：
 * 平时仅展示最关键的速度/首字读数，点击弹出锚定统计卡片（模型用时、工具用时、TTFT、TPS）。
 */
@Composable
internal fun TurnStatsPill(
    usage: TokenUsageUi,
    modifier: Modifier = Modifier,
) {
    if (!usage.hasPerformanceStats) return
    var open by remember { mutableStateOf(false) }
    val steps = (usage.stepCount ?: 1).coerceAtLeast(1)
    val llmMs = usage.llmMs ?: 0L
    val toolMs = usage.toolMs ?: 0L
    val ttftSteps = usage.ttftSteps ?: if (usage.ttftMs != null) 1 else 0
    val avgTtftMs = if (ttftSteps > 0 && usage.ttftMs != null) usage.ttftMs / ttftSteps else null
    val decodeTokens = usage.decodeTokens ?: usage.outputTokens
    val tps = if (usage.decodeMs != null && usage.decodeMs > 0L && decodeTokens != null && decodeTokens > 0) {
        decodeTokens.toDouble() / (usage.decodeMs.toDouble() / 1_000.0)
    } else {
        null
    }
    val speedText = tps?.let { "${formatTokensPerSecond(it)} tok/s" }
    val avgTtftText = avgTtftMs?.let { statDurationText(it) }
    val llmTimeText = if (llmMs > 0L) statDurationText(llmMs) else null
    val pillLabel = when {
        avgTtftText != null && speedText != null -> "$avgTtftText · $speedText"
        speedText != null -> speedText
        llmTimeText != null -> llmTimeText
        avgTtftText != null -> "TTFT $avgTtftText"
        else -> return
    }

    val interactionSource = remember { MutableInteractionSource() }
    val restingTint = MiuixTheme.colorScheme.onSurfaceVariantActions
    val activeBg = if (open) {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    } else {
        Color.Transparent
    }
    val popupAnchor = rememberGlassPopupAnchor()
    val overlayBackdrop = currentGlassOverlayBackdrop()
    val pillContent: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .height(AnswerActionSize)
                .padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = ChatActionIcons.Gauge,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = restingTint,
            )
            Text(
                text = pillLabel,
                style = MiuixTheme.textStyles.footnote1.copy(
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = restingTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    val statsBody: @Composable ColumnScope.() -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            StatsSectionHeader(
                icon = ChatActionIcons.Gauge,
                title = stringResource(R.string.stats_session_title),
                value = formatTurnsAndSteps(turns = 1, steps = steps),
            )
            StatsSectionDivider()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (llmMs > 0L) {
                    StatsDetailRow(
                        label = stringResource(R.string.stats_llm_time),
                        value = statDurationText(llmMs),
                    )
                }
                if (toolMs > 0L) {
                    StatsDetailRow(
                        label = stringResource(R.string.stats_tool_time),
                        value = statDurationText(toolMs),
                    )
                }
                if (avgTtftMs != null && avgTtftMs > 0L) {
                    StatsDetailRow(
                        label = stringResource(R.string.stats_avg_ttft),
                        value = statDurationText(avgTtftMs),
                    )
                }
                if (speedText != null) {
                    StatsDetailRow(
                        label = stringResource(R.string.stats_output_speed),
                        value = speedText,
                    )
                }
            }
        }
    }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .glassPopupAnchor(anchor = popupAnchor, cornerRadius = 8.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(activeBg, RoundedCornerShape(8.dp))
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = { open = !open },
                )
                .glassPopupAnchorContent(popupAnchor),
        ) {
            pillContent()
        }

        if (overlayBackdrop != null) {
            TopLayer {
                GlassTransformPopup(
                    show = open,
                    onDismissRequest = { open = false },
                    anchor = popupAnchor,
                    backdrop = overlayBackdrop,
                    sizing = GlassPopupSizing(minWidth = 256.dp, maxWidth = 328.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    anchorContent = { pillContent() },
                    content = statsBody,
                )
            }
        } else if (open) {
            ChatStatsPopoverPopup(onDismissRequest = { open = false }, content = statsBody)
        }
    }
}

/**
 * 输入框右下角上下文圆环弹出的统计卡片：
 * 整合当前上下文窗口占用、会话累计 Token 明细（含缓存命中率）以及整场会话性能统计。
 */
@Composable
internal fun ContextUsageStatsPopoverPopup(
    usage: AgentContextUsageUi,
    summaryText: String,
    detailText: String,
    canCompact: Boolean,
    onCompact: () -> Unit,
    onDismissRequest: () -> Unit,
    show: Boolean = true,
    anchor: GlassPopupAnchor? = null,
    anchorContent: (@Composable () -> Unit)? = null,
    gap: Dp = 0.dp,
    maxHeight: Dp = GlassPopupDefaults.MaxHeight,
    onMeasured: ((Size) -> Unit)? = null,
) {
    val stats = usage.sessionStats
    val cacheHit = if (stats.promptTokens > 0 && stats.cachedTokens > 0) {
        formatCacheHitPercent(stats.cachedTokens, stats.promptTokens)
    } else {
        null
    }
    val avgTtftMs = if (stats.ttftSteps > 0) stats.ttftMs / stats.ttftSteps else null
    val sessionSpeed = if (stats.decodeMs > 0L && stats.decodeTokens > 0) {
        "${formatTokensPerSecond(stats.decodeTokens.toDouble() / (stats.decodeMs.toDouble() / 1_000.0))} tok/s"
    } else {
        null
    }

    val balanceInteraction = remember { MutableInteractionSource() }

    // GlassTransformPopup 内部 GlassPopupColumn 仅采样前 8 个直接子节点的固有高度；
    // 整张统计卡包成单一 Column，避免末尾「压缩上下文」按钮落到第 9 个子节点而被漏算裁切。
    val body: @Composable ColumnScope.() -> Unit = {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 取数放在弹层内容内部：弹层未组合时不订阅 Flow，避免输入栏层被反复重组。
            val balancePanel = rememberBalancePanel()
            // 账户余额：整行可点即刷新，平时不画「点按刷新」之类的小字；拿不到余额接口时整块不渲染。
            if (balancePanel.balanceText != null) {
                val refreshBalance = balancePanel.onRefresh
                val balanceModifier: Modifier = if (refreshBalance != null) {
                    Modifier.clickable(
                        interactionSource = balanceInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = refreshBalance,
                    )
                } else {
                    Modifier
                }
                // 热区扩到 30dp 左右：这一行本身就是刷新按钮，别让人点空。
                Box(modifier = Modifier.fillMaxWidth().then(balanceModifier).padding(vertical = 6.dp)) {
                    StatsSectionHeader(
                        icon = ChatActionIcons.Wallet,
                        title = stringResource(R.string.stats_balance_title),
                        value = balancePanel.balanceText,
                        hint = balancePanel.balanceHint,
                    )
                }
                StatsSectionDivider()
            }
            StatsSectionHeader(
                icon = ChatActionIcons.Database,
                title = stringResource(if (stats.hasTokenUsage) R.string.stats_token_usage else R.string.ui_contextual_usage_d12810),
                value = if (stats.hasTokenUsage) "${formatExactTokenCount(stats.totalTokens)} tok" else null,
            )
            StatsSectionDivider()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (usage.contextTokens != null && usage.contextWindow != null && usage.contextWindow > 0) {
                    StatsDetailRow(
                        label = stringResource(R.string.ui_contextual_usage_d12810),
                        value = summaryText.replace(" tokens · ", " · "),
                    )
                } else {
                    Text(
                        text = detailText,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        ),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                if (stats.hasTokenUsage) {
                    if (stats.promptTokens > 0 || stats.outputTokens > 0) {
                        if (cacheHit != null) {
                            StatsDetailRow(label = stringResource(R.string.stats_cache_hit), value = "$cacheHit%")
                        }
                        StatsDetailRow(
                            label = stringResource(R.string.stats_cache_miss),
                            value = "${formatExactTokenCount(stats.uncachedInputTokens)} tok",
                        )
                        if (stats.hasCacheWriteTokens || stats.cacheWriteTokens > 0) {
                            StatsDetailRow(
                                label = stringResource(R.string.stats_cache_write),
                                value = "${formatExactTokenCount(stats.cacheWriteTokens)} tok",
                            )
                        }
                        if (stats.cachedTokens > 0) {
                            StatsDetailRow(
                                label = stringResource(R.string.stats_cache_read),
                                value = "${formatExactTokenCount(stats.cachedTokens)} tok",
                            )
                        }
                        StatsOutputRow(
                            outputTokens = stats.outputTokens,
                            reasoningTokens = stats.reasoningTokens,
                        )
                    }
                    if (stats.compactionCount > 0) {
                        val lastIn = stats.lastCompactionPromptTokens ?: stats.compactionPromptTokens
                        val lastCached = stats.lastCompactionCachedTokens ?: stats.compactionCachedTokens
                        val lastHit = formatCacheHitPercent(lastCached, lastIn)
                        val label = when {
                            stats.compactionCount == 1 && stats.lastCompactionArchiveId.isNotBlank() ->
                                stringResource(R.string.stats_last_compaction_id, stats.lastCompactionArchiveId)
                            stats.compactionCount == 1 -> stringResource(R.string.stats_last_compaction)
                            else -> pluralStringResource(
                                R.plurals.stats_compaction_requests,
                                stats.compactionCount,
                                stats.compactionCount,
                            )
                        }
                        val lastHitLabel = lastHit?.let { stringResource(R.string.stats_hit_percent, it) }
                        val detailValue = buildString {
                            append("${formatExactTokenCount(lastIn)} tok")
                            lastHitLabel?.let { append(" · "); append(it) }
                        }
                        StatsDetailRow(label = label, value = detailValue)
                        if (stats.compactionCount > 1) {
                            StatsDetailRow(
                                label = stringResource(R.string.stats_compaction_total),
                                value = "${formatExactTokenCount(stats.compactionPromptTokens + stats.compactionOutputTokens)} tok",
                            )
                        }
                        stats.lastCompactionPaybackTurns?.let { paybackTurns ->
                            val paybackValue = if (stats.lastCompactionPaidBack) {
                                pluralStringResource(
                                    R.plurals.stats_payback_done,
                                    stats.lastCompactionTurnsAfter,
                                    stats.lastCompactionTurnsAfter,
                                )
                            } else {
                                stringResource(
                                    R.string.stats_payback_needed,
                                    paybackTurns,
                                    stats.lastCompactionTurnsAfter,
                                )
                            }
                            StatsDetailRow(label = stringResource(R.string.stats_compaction_payback), value = paybackValue)
                        }
                    }
                    if (stats.subagentCount > 0) {
                        val subLabel = if (stats.subagentCount == 1) {
                            stringResource(R.string.stats_subagent_single)
                        } else {
                            pluralStringResource(
                                R.plurals.stats_subagent_count,
                                stats.subagentCount,
                                stats.subagentCount,
                            )
                        }
                        val subHit = formatCacheHitPercent(stats.subagentCachedTokens, stats.subagentPromptTokens)
                        val subHitLabel = subHit?.let { stringResource(R.string.stats_hit_percent, it) }
                        val subValue = buildString {
                            append("${formatExactTokenCount(stats.subagentPromptTokens)} tok")
                            subHitLabel?.let { append(" · "); append(it) }
                        }
                        StatsDetailRow(label = subLabel, value = subValue)
                        val uncached = stats.subagentUncachedTokens
                        val share = (stats.subagentPromptTokens.toLong() + stats.subagentOutputTokens) * 100 / stats.totalTokens.coerceAtLeast(1)
                        if (stats.lastTurnDelegatedTokens > 0) {
                            StatsDetailRow(label = stringResource(R.string.sub_policy_recent), value = formatExactTokenCount(stats.lastTurnDelegatedTokens))
                        }
                        StatsDetailRow(label = stringResource(R.string.sub_policy_main), value = formatExactTokenCount(stats.uncachedInputTokens))
                        StatsDetailRow(label = stringResource(R.string.sub_policy_sub), value = formatExactTokenCount(uncached))
                        StatsDetailRow(label = stringResource(R.string.sub_policy_out), value = formatExactTokenCount(stats.subagentOutputTokens))
                        StatsDetailRow(label = stringResource(R.string.sub_policy_stats), value = "$share%")
                    }
                    if (stats.ttlOrPrefixMissTokens > 5_000) {
                        StatsDetailRow(
                            label = stringResource(R.string.stats_non_incremental_miss),
                            value = "${formatExactTokenCount(stats.ttlOrPrefixMissTokens)} tok",
                        )
                    }
                }
            }

            if (stats.hasPerformanceStats) {
                Spacer(Modifier.height(14.dp))
                StatsSectionHeader(
                    icon = ChatActionIcons.Gauge,
                    title = stringResource(R.string.stats_session_title),
                    value = formatTurnsAndSteps(turns = stats.turns, steps = stats.steps),
                )
                StatsSectionDivider()
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (stats.llmMs > 0L) {
                        StatsDetailRow(
                            label = stringResource(R.string.stats_llm_time),
                            value = statDurationText(stats.llmMs),
                        )
                    }
                    if (stats.toolMs > 0L) {
                        StatsDetailRow(
                            label = stringResource(R.string.stats_tool_time),
                            value = statDurationText(stats.toolMs),
                        )
                    }
                    if (avgTtftMs != null && avgTtftMs > 0L) {
                        StatsDetailRow(
                            label = stringResource(R.string.stats_avg_ttft),
                            value = statDurationText(avgTtftMs),
                        )
                    }
                    if (sessionSpeed != null) {
                        StatsDetailRow(
                            label = stringResource(R.string.stats_output_speed),
                            value = sessionSpeed,
                        )
                    }
                }
            }

            if (canCompact) {
                Spacer(Modifier.height(12.dp))
                val compactLabel = stringResource(R.string.context_compact_action)
                TextButton(
                    text = compactLabel,
                    onClick = {
                        onDismissRequest()
                        onCompact()
                    },
                    minWidth = 0.dp,
                    minHeight = 34.dp,
                    cornerRadius = 17.dp,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    val overlayBackdrop = currentGlassOverlayBackdrop()
    if (anchor != null && anchorContent != null && overlayBackdrop != null) {
        TopLayer {
            GlassTransformPopup(
                show = show,
                onDismissRequest = onDismissRequest,
                anchor = anchor,
                backdrop = overlayBackdrop,
                gap = gap,
                sizing = GlassPopupSizing(
                    minWidth = 256.dp,
                    maxWidth = 328.dp,
                    maxHeight = maxHeight,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                onMeasured = onMeasured,
                anchorContent = anchorContent,
                content = body,
            )
        }
    } else if (show) {
        ChatStatsPopoverPopup(onDismissRequest = onDismissRequest, content = body)
    }
}

@Composable
internal fun ChatStatsPopoverPopup(
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val positionProvider = remember(density) { StatsPopoverPositionProvider(density) }

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        val cardModifier = Modifier
            .widthIn(min = 256.dp, max = 328.dp)
            .dropShadow(
                shape = RoundedCornerShape(18.dp),
                shadow = Shadow(radius = 16.dp, color = Color.Black, alpha = 0.12f),
            )
            .squircleSurface(
                color = MiuixTheme.colorScheme.surfaceContainer,
                cornerRadius = 18.dp,
            )
            .squircleBorder(
                width = 0.5.dp,
                color = MiuixTheme.colorScheme.outline.copy(alpha = 0.5f),
                cornerRadius = 18.dp,
            )

        Column(
            modifier = cardModifier.padding(horizontal = 16.dp, vertical = 14.dp),
            content = content,
        )
    }
}

private const val CnyCurrencyCode = "CNY"

/** 统计面板顶部账户区块的展示态：余额拿不到时整个区块不渲染。 */
private data class BalancePanelUi(
    val balanceText: String? = null,
    val balanceHint: String? = null,
    val onRefresh: (() -> Unit)? = null,
)

/**
 * 解析当前 provider，产出账户余额的展示态。
 *
 * 余额只在 DeepSeek 官方源（或跑 DeepSeek 模型的中转站）上出现；拿不到时整个区块不渲染。
 * 这里刻意不做任何「会话花费估算」：目录价 × 硬编码汇率 × 内存窗口内的 token，
 * 三项都会失真，估算值对不上账单；真实花费以余额（官方接口实时值）的减少量为准。
 */
@Composable
private fun rememberBalancePanel(): BalancePanelUi {
    val initialProviders = remember { ProviderRepository.cachedProviders() }
    // Flow 必须按实例固定：这两条底层都会新建 Flow，若在重组里现取现订阅，
    // 每次重组都会取消并重建 Room / DataStore 订阅，进而触发新一轮重组。
    val providersFlow = remember { ProviderRepository.providersFlow() }
    val selectedProviderFlow = remember { RuntimeConfigRepository.selectedProviderIdFlow() }
    val providers by providersFlow
        .collectAsStateWithLifecycle(initialValue = initialProviders)
    val selectedProviderId by selectedProviderFlow
        .collectAsStateWithLifecycle(initialValue = RuntimeConfigRepository.cachedSelectedProviderId())
    val provider = remember(providers, selectedProviderId) {
        providers.firstOrNull { it.id == selectedProviderId }
            ?: initialProviders.firstOrNull { it.id == selectedProviderId }
    }
    val providerSourceType = remember(provider) {
        provider?.let { current -> ProviderSourceRegistry.resolve(current) }.orEmpty()
    }
    val isDeepSeekSource = providerSourceType == ProviderSourceTypes.DEEPSEEK
    val showBalance = isDeepSeekSource && provider != null && provider.apiKey.isNotBlank()

    var balance by remember(provider?.id) {
        mutableStateOf<DeepSeekBalanceRepository.BalanceState>(DeepSeekBalanceRepository.BalanceState.Idle)
    }
    val scope = rememberCoroutineScope()
    val refreshing = balance is DeepSeekBalanceRepository.BalanceState.Loading

    LaunchedEffect(provider?.id, showBalance) {
        val current = provider
        if (current == null || !showBalance) {
            balance = DeepSeekBalanceRepository.BalanceState.Idle
            return@LaunchedEffect
        }
        // 60 秒内命中存储层缓存，不会重复请求。
        balance = DeepSeekBalanceRepository.BalanceState.Loading
        balance = DeepSeekBalanceRepository.fetch(current, force = false)
    }

    if (!isDeepSeekSource || !showBalance) return BalancePanelUi()

    val balanceText = when (val state = balance) {
        DeepSeekBalanceRepository.BalanceState.Idle -> null
        DeepSeekBalanceRepository.BalanceState.Loading -> "…"
        is DeepSeekBalanceRepository.BalanceState.Loaded -> formatMoney(state.total, state.currency)
        DeepSeekBalanceRepository.BalanceState.Failed -> stringResource(R.string.stats_balance_failed)
    }
    // 整行就是刷新按钮，只在真正取数时给一行进度提示，平时不写字。
    val hint = if (balanceText != null && refreshing) {
        stringResource(R.string.stats_balance_refreshing)
    } else {
        null
    }
    val refreshTarget = provider
    val onRefresh: (() -> Unit)? = if (refreshTarget != null && showBalance && !refreshing) {
        {
            scope.launch {
                balance = DeepSeekBalanceRepository.BalanceState.Loading
                balance = DeepSeekBalanceRepository.fetch(refreshTarget, force = true)
            }
        }
    } else {
        null
    }
    return BalancePanelUi(
        balanceText = balanceText,
        balanceHint = hint,
        onRefresh = onRefresh,
    )
}

/** 金额展示：CNY 用 ¥，其余按 $ 处理；不足 0.01 用 `<0.01` 形式，否则两位小数。 */
private fun formatMoney(amount: Double, currency: String?): String {
    val symbol = if (currency == CnyCurrencyCode) "\u00A5" else "\$"
    return if (amount < 0.01) {
        "<" + symbol + "0.01"
    } else {
        symbol + String.format(Locale.US, "%.2f", amount)
    }
}

@Composable
private fun StatsSectionHeader(
    icon: ImageVector,
    title: String,
    value: String?,
    hint: String? = null,
) {
    val primaryColor = MiuixTheme.colorScheme.onSurface
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f, fill = false),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = primaryColor,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = title,
                style = MiuixTheme.textStyles.footnote1.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = primaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!value.isNullOrBlank() || !hint.isNullOrBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!value.isNullOrBlank()) {
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = value,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        color = primaryColor,
                        maxLines = 1,
                    )
                }
                if (!hint.isNullOrBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = hint,
                        style = MiuixTheme.textStyles.footnote1.copy(
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                        ),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsSectionDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 10.dp)
            .height(0.5.dp)
            .background(MiuixTheme.colorScheme.dividerLine),
    )
}

@Composable
private fun StatsDetailRow(
    label: String,
    value: String,
) {
    val labelColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val valueColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.82f)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.sp,
                lineHeight = 18.sp,
            ),
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text = value,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.sp,
                lineHeight = 18.sp,
                fontFeatureSettings = "tnum",
            ),
            color = valueColor,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StatsOutputRow(
    outputTokens: Int,
    reasoningTokens: Int,
) {
    val labelColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val valueColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.82f)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.stats_output),
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.sp,
                lineHeight = 18.sp,
            ),
            color = labelColor,
        )
        Spacer(Modifier.width(16.dp))
        val reasoningSuffix = if (reasoningTokens > 0) {
            stringResource(R.string.stats_output_reasoning_suffix, formatExactTokenCount(reasoningTokens))
        } else {
            null
        }
        val text = buildAnnotatedString {
            withStyle(SpanStyle(color = valueColor)) {
                append("${formatExactTokenCount(outputTokens)} tok")
            }
            if (reasoningSuffix != null) {
                withStyle(SpanStyle(color = labelColor)) {
                    append(reasoningSuffix)
                }
            }
        }
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.sp,
                lineHeight = 18.sp,
                fontFeatureSettings = "tnum",
            ),
            textAlign = TextAlign.End,
            maxLines = 1,
        )
    }
}

private class StatsPopoverPositionProvider(
    density: Density,
) : PopupPositionProvider {
    private val marginPx = with(density) { 12.dp.roundToPx() }
    private val verticalGapPx = with(density) { 8.dp.roundToPx() }

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val minX = marginPx
        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(minX)
        val preferredX = if (layoutDirection == LayoutDirection.Rtl) {
            anchorBounds.right - popupContentSize.width
        } else {
            anchorBounds.left
        }
        val x = preferredX.coerceIn(minX, maxX)

        val aboveY = anchorBounds.top - popupContentSize.height - verticalGapPx
        val belowY = anchorBounds.bottom + verticalGapPx
        val y = if (aboveY >= marginPx || belowY + popupContentSize.height > windowSize.height - marginPx) {
            aboveY.coerceAtLeast(marginPx)
        } else {
            belowY.coerceAtMost((windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx))
        }
        return IntOffset(x, y)
    }
}

@Composable
private fun formatTurnsAndSteps(turns: Int, steps: Int): String {
    val turnsText = pluralStringResource(R.plurals.stats_turns_count, turns, turns)
    val stepsText = pluralStringResource(R.plurals.stats_steps_count, steps, steps)
    return stringResource(R.string.stats_turns_steps_join, turnsText, stepsText)
}

@Composable
private fun statDurationText(ms: Long): String {
    val clampedMs = ms.coerceAtLeast(0L)
    val seconds = clampedMs / 1_000.0
    if (seconds < 60.0) {
        val tenths = (seconds * 10.0).roundToLong()
        val whole = tenths / 10L
        val decimal = tenths % 10L
        val secValue = if (decimal == 0L) whole.toString() else "$whole.$decimal"
        return stringResource(R.string.stats_duration_seconds, secValue)
    }
    val totalSeconds = seconds.roundToLong()
    val minutes = totalSeconds / 60L
    val remSeconds = totalSeconds % 60L
    return stringResource(R.string.stats_duration_min_sec, minutes, remSeconds)
}

internal fun formatStatDuration(ms: Long): String {
    val clampedMs = ms.coerceAtLeast(0L)
    val seconds = clampedMs / 1_000.0
    if (seconds < 60.0) {
        val tenths = (seconds * 10.0).roundToLong()
        val whole = tenths / 10L
        val decimal = tenths % 10L
        val secValue = if (decimal == 0L) whole.toString() else "$whole.$decimal"
        return AppStrings.get(R.string.stats_duration_seconds, "%1\$s秒", secValue)
    }
    val totalSeconds = seconds.roundToLong()
    val minutes = totalSeconds / 60L
    val remSeconds = totalSeconds % 60L
    return AppStrings.get(R.string.stats_duration_min_sec, "%1\$d分%2\$d秒", minutes, remSeconds)
}

internal fun formatTokensPerSecond(tps: Double): String {
    val clamped = tps.coerceAtLeast(0.0)
    if (clamped >= 10.0) {
        return clamped.roundToInt().toString()
    }
    val tenths = (clamped * 10.0).roundToInt()
    val whole = tenths / 10
    val decimal = tenths % 10
    return if (decimal == 0) whole.toString() else "$whole.$decimal"
}

internal fun formatExactTokenCount(tokens: Int, locale: Locale = Locale.getDefault()): String =
    NumberFormat.getIntegerInstance(locale).format(tokens.coerceAtLeast(0))

internal fun formatCacheHitPercent(cachedTokens: Int, promptTokens: Int): String? {
    if (promptTokens <= 0 || cachedTokens < 0) return null
    if (cachedTokens >= promptTokens) return "100"
    val ratio = cachedTokens.toDouble() / promptTokens.toDouble() * 100.0
    val rounded = ratio.roundToInt()
    if (rounded < 100) return rounded.toString()
    val oneDecimal = (ratio * 10.0).toInt() / 10.0
    return if (oneDecimal < 100.0) "%.1f".format(Locale.US, oneDecimal) else "99.9"
}

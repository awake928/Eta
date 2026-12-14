package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

/**
 * Subagent 运行与模型配置。
 *
 * - [modelId]：独立子分身（`fork = false`）的工作模型；为空表示跟随当前会话主模型并复用前缀缓存，
 *   指定轻量/快速模型时支持“主模型规划指挥 + 子智能体并行检索与编码执行”。
 * - `fork = true` 的派生子分身始终沿用父会话当前模型，以保证完整历史前缀缓存与推理块兼容。
 */
@Serializable
internal data class SubagentSettings(
    val modelId: String? = null,
    val reasoningEffort: String? = null,
    val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    val maxSteps: Int = DEFAULT_MAX_STEPS,
    val mode: String = "balanced",
    val lightModelId: String? = null,
    val flagshipModelId: String? = null,
    val maxDispatches: Int = 4,
    val inputBudget: Int = 100_000,
    val outputBudget: Int = 8_000,
    val totalBudget: Int = 160_000,
    val confirmFlagship: Boolean = true,
) {
    val dispatchLimit: Int
        get() = minOf(maxDispatches.coerceIn(1, 16), when (mode) {
            "save" -> 1
            "performance", "manual" -> 16
            else -> 2
        })

    fun modelFor(tier: String): String? = when (tier) {
        "light" -> lightModelId ?: modelId
        "flagship" -> flagshipModelId
        else -> modelId
    }

    fun needsApproval(tier: String, fork: Boolean, resume: Boolean): Boolean =
        mode == "manual" || (confirmFlagship && (fork || resume || tier == "flagship" ||
            modelFor(tier).isNullOrBlank() || modelFor(tier) == flagshipModelId))

    fun route(tier: String, effort: String): SubagentSettings {
        require(tier in TIERS) { "未知子智能体档位" }
        val requested = ReasoningEffort.fromWireValue(effort)
        require(effort.isBlank() || requested != null) { "无效的推理强度" }
        val limit = resolvedReasoningEffort
        val preferred = requested ?: if (tier == "light") ReasoningEffort.LOW else null
        val chosen = when {
            preferred == null -> limit
            limit == null || limit == ReasoningEffort.DEFAULT -> preferred
            preferred == ReasoningEffort.DEFAULT || preferred.rank > limit.rank -> limit
            else -> preferred
        }
        return copy(modelId = modelFor(tier), reasoningEffort = chosen?.wireValue)
    }

    val resolvedReasoningEffort: ReasoningEffort?
        get() = ReasoningEffort.fromWireValue(reasoningEffort)

    val effectiveMaxConcurrent: Int
        get() = maxConcurrent.coerceIn(MIN_MAX_CONCURRENT, MAX_MAX_CONCURRENT)

    val effectiveMaxSteps: Int
        get() = maxSteps.coerceIn(MIN_MAX_STEPS, MAX_MAX_STEPS)

    companion object {
        val MODES = listOf("manual", "save", "balanced", "performance")
        val TIERS = listOf("light", "standard", "flagship")
        const val DEFAULT_MAX_CONCURRENT = 2
        const val MIN_MAX_CONCURRENT = 1
        const val MAX_MAX_CONCURRENT = 8

        const val DEFAULT_MAX_STEPS = 24
        const val MIN_MAX_STEPS = 8
        const val MAX_MAX_STEPS = 64

        val CONCURRENT_CHOICES = listOf(1, 2, 3, 4, 6, 8)
        val MAX_STEPS_CHOICES = listOf(16, 24, 32, 48)
    }
}

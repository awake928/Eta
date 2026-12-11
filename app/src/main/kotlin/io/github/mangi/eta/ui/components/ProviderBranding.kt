package io.github.mangi.eta.ui.components

import androidx.annotation.DrawableRes
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.provider.ProviderSourceRegistry

@DrawableRes
internal fun providerBrandLogoRes(provider: ProviderSetting): Int? =
    providerBrandLogoRes(ProviderSourceRegistry.resolve(provider))

@DrawableRes
internal fun providerBrandLogoRes(sourceType: String): Int? =
    when (ProviderSourceRegistry.normalize(sourceType)) {
        ProviderSourceTypes.OPENAI -> R.drawable.provider_logo_openai
        ProviderSourceTypes.XAI -> R.drawable.model_logo_grok
        ProviderSourceTypes.GEMINI -> R.drawable.model_logo_gemini
        ProviderSourceTypes.ANTHROPIC -> R.drawable.provider_logo_anthropic
        ProviderSourceTypes.BAILIAN -> R.drawable.provider_logo_bailian
        ProviderSourceTypes.DEEPSEEK -> R.drawable.provider_logo_deepseek
        ProviderSourceTypes.VOLCENGINE -> R.drawable.model_logo_doubao
        ProviderSourceTypes.ZHIPU -> R.drawable.model_logo_zai
        ProviderSourceTypes.HUNYUAN -> R.drawable.model_logo_hunyuan
        ProviderSourceTypes.MOONSHOT -> R.drawable.provider_logo_kimi
        ProviderSourceTypes.MIMO -> R.drawable.provider_logo_mimo
        ProviderSourceTypes.MINIMAX -> R.drawable.provider_logo_minimax
        ProviderSourceTypes.STEPFUN -> R.drawable.provider_logo_stepfun
        ProviderSourceTypes.SILICONFLOW -> R.drawable.provider_logo_siliconflow
        ProviderSourceTypes.OPENROUTER -> R.drawable.provider_logo_openrouter
        else -> null
    }

@DrawableRes
internal fun modelBrandLogoRes(modelId: String): Int? {
    val normalized = modelId.trim().lowercase()
    if (normalized.isEmpty()) return null
    return MODEL_BRAND_RULES.firstOrNull { it.pattern.containsMatchIn(normalized) }?.logo
}

@DrawableRes
internal fun modelOrProviderBrandLogoRes(modelId: String?, sourceType: String?): Int? =
    modelId?.let(::modelBrandLogoRes)
        ?: sourceType?.let(::providerBrandLogoRes)

/** 空状态页用的大图标：纯图形、不带圆底，按品牌原色渲染。 */
internal data class ModelMarkUi(
    @param:DrawableRes val logo: Int,
    val followsTheme: Boolean = false,
)

internal fun modelMarkUi(modelId: String?): ModelMarkUi? {
    val normalized = modelId?.trim()?.lowercase() ?: return null
    if (normalized.isEmpty()) return null
    val rule = MODEL_MARK_RULES.firstOrNull { it.pattern.containsMatchIn(normalized) } ?: return null
    return ModelMarkUi(logo = rule.logo, followsTheme = rule.followsTheme)
}

private data class ModelMarkRule(
    @param:DrawableRes val logo: Int,
    val pattern: Regex,
    val followsTheme: Boolean = false,
)

/** OpenAI 的官方形象本身就是单色，跟随主题；其余品牌固定原色。 */
private val MODEL_MARK_RULES = listOf(
    ModelMarkRule(
        logo = R.drawable.model_mark_openai,
        pattern = modelFamilyPattern("gpt", "chatgpt", "o1", "o3", "o4", "codex"),
        followsTheme = true,
    ),
    ModelMarkRule(R.drawable.model_mark_claude, modelFamilyPattern("claude")),
    ModelMarkRule(R.drawable.model_mark_gemini, modelFamilyPattern("gemini")),
    ModelMarkRule(R.drawable.model_mark_deepseek, modelFamilyPattern("deepseek")),
    ModelMarkRule(R.drawable.model_mark_qwen, modelFamilyPattern("qwen", "qwq", "qvq")),
    ModelMarkRule(R.drawable.model_mark_minimax, modelFamilyPattern("minimax", "abab")),
    ModelMarkRule(R.drawable.model_mark_hunyuan, modelFamilyPattern("hunyuan")),
)

private data class ModelBrandRule(
    @param:DrawableRes val logo: Int,
    val pattern: Regex,
)

private val MODEL_BRAND_RULES = listOf(
    ModelBrandRule(
        logo = R.drawable.provider_logo_openai,
        pattern = modelFamilyPattern("gpt", "o1", "o3", "o4", "codex"),
    ),
    ModelBrandRule(R.drawable.model_logo_claude, modelFamilyPattern("claude")),
    ModelBrandRule(R.drawable.provider_logo_kimi, modelFamilyPattern("kimi", "moonshot")),
    ModelBrandRule(R.drawable.model_logo_qwen, modelFamilyPattern("qwen", "qwq", "qvq")),
    ModelBrandRule(R.drawable.provider_logo_deepseek, modelFamilyPattern("deepseek")),
    ModelBrandRule(R.drawable.provider_logo_mimo, modelFamilyPattern("mimo")),
    ModelBrandRule(R.drawable.provider_logo_minimax, modelFamilyPattern("minimax", "abab")),
    ModelBrandRule(
        logo = R.drawable.provider_logo_stepfun,
        pattern = Regex("(?:^|[/_:.-])(?:stepfun(?:$|[/_:.-]|\\d)|step[-_]?\\d)"),
    ),
    ModelBrandRule(
        logo = R.drawable.model_logo_zai,
        pattern = Regex("(?:^|[/_:.-])glm[-_]?[45](?:$|[/_:.-]|\\d)"),
    ),
    ModelBrandRule(R.drawable.model_logo_chatglm, modelFamilyPattern("glm", "chatglm")),
    ModelBrandRule(R.drawable.model_logo_gemini, modelFamilyPattern("gemini")),
    ModelBrandRule(R.drawable.model_logo_gemma, modelFamilyPattern("gemma")),
    ModelBrandRule(R.drawable.model_logo_grok, modelFamilyPattern("grok")),
    ModelBrandRule(R.drawable.model_logo_meta, modelFamilyPattern("llama")),
    ModelBrandRule(
        logo = R.drawable.model_logo_mistral,
        pattern = modelFamilyPattern("mistral", "mixtral", "codestral"),
    ),
    ModelBrandRule(R.drawable.model_logo_doubao, modelFamilyPattern("doubao")),
    ModelBrandRule(R.drawable.model_logo_hunyuan, modelFamilyPattern("hunyuan")),
    ModelBrandRule(R.drawable.model_logo_yi, modelFamilyPattern("yi")),
)

private fun modelFamilyPattern(vararg names: String): Regex {
    val alternatives = names.joinToString("|") { Regex.escape(it) }
    return Regex("(?:^|[/_:.-])(?:$alternatives)(?:$|[/_:.-]|\\d)")
}

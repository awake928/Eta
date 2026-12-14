package io.github.mangi.eta.ui.screens.subagent

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.SubagentSettings
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.FooterHint
import io.github.mangi.eta.ui.components.OptionalModelPickerContent
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

@Composable
internal fun SubagentSettingsScreen(
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val agentPrefs = remember { Prefs.localAgentPreferences() }
    val defaultEnabled = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_SUBAGENT_ENABLED)
    var subagentEnabled by remember(agentPrefs) {
        mutableStateOf(agentPrefs?.getBoolean(Prefs.Keys.AGENT_SUBAGENT_ENABLED, defaultEnabled) ?: defaultEnabled)
    }

    val providers by ProviderRepository.providersFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val primaryProviderId by RuntimeConfigRepository.selectedProviderIdFlow().collectAsStateWithLifecycle(initialValue = null)
    val primaryModelId by RuntimeConfigRepository.selectedModelIdFlow().collectAsStateWithLifecycle(initialValue = null)
    val subagentSettings by RuntimeConfigRepository.subagentSettingsFlow()
        .collectAsStateWithLifecycle(initialValue = SubagentSettings())

    LaunchedEffect(Unit) {
        RuntimeConfigRepository.ensureDefaults(EtaApp.serviceInstance)
    }

    val pickerState = remember(providers, primaryProviderId, primaryModelId) {
        AgentModelPickerProjector.project(providers, primaryProviderId, primaryModelId)
    }
    val resolvedSecondary = remember(providers, subagentSettings.modelId) {
        subagentSettings.modelId?.takeIf { it.isNotBlank() }?.let { id ->
            providers.enabledModel(id)
        }
    }
    val primaryModelName = pickerState.selectedModel?.displayName
    val modelSummary = when {
        resolvedSecondary != null -> {
            val providerDisplayName = BuiltinProviders.defaultNameRes(
                resolvedSecondary.provider.id,
                resolvedSecondary.provider.name,
            )?.let { stringResource(it) } ?: resolvedSecondary.provider.name
            "$providerDisplayName / ${resolvedSecondary.model.displayName}"
        }
        !primaryModelName.isNullOrBlank() -> stringResource(R.string.subagent_settings_follow_primary_named, primaryModelName)
        else -> stringResource(R.string.subagent_settings_follow_primary)
    }

    val effectiveCapabilities = remember(providers, resolvedSecondary, primaryModelId) {
        val target = resolvedSecondary ?: providers.enabledModel(primaryModelId)
        target?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
    }
    val effortOptions = remember(effectiveCapabilities) {
        listOf<ReasoningEffort?>(null) + effectiveCapabilities?.selectableEfforts.orEmpty()
    }
    val followDefaultEffortLabel = stringResource(R.string.subagent_settings_reasoning_follow_default)
    val autoEffortLabel = stringResource(R.string.subagent_i18n_reasoning_auto)
    val effortLabels = remember(effortOptions, followDefaultEffortLabel, autoEffortLabel) {
        effortOptions.map { effort ->
            when (effort) {
                null -> followDefaultEffortLabel
                ReasoningEffort.DEFAULT -> autoEffortLabel
                else -> effort.displayName
            }
        }
    }
    val selectedEffortIndex = remember(effortOptions, subagentSettings.reasoningEffort) {
        effortOptions.indexOf(subagentSettings.resolvedReasoningEffort).takeIf { it >= 0 } ?: 0
    }

    val concurrentOptions = remember(subagentSettings.effectiveMaxConcurrent) {
        (SubagentSettings.CONCURRENT_CHOICES + subagentSettings.effectiveMaxConcurrent).distinct().sorted()
    }
    val concurrentLabels = concurrentOptions.map { count ->
        stringResource(R.string.subagent_settings_max_concurrent_item, count)
    }
    val selectedConcurrentIndex = remember(concurrentOptions, subagentSettings.effectiveMaxConcurrent) {
        concurrentOptions.indexOf(subagentSettings.effectiveMaxConcurrent).coerceAtLeast(0)
    }

    val maxStepsOptions = remember(subagentSettings.effectiveMaxSteps) {
        (SubagentSettings.MAX_STEPS_CHOICES + subagentSettings.effectiveMaxSteps).distinct().sorted()
    }
    val maxStepsLabels = maxStepsOptions.map { steps ->
        stringResource(R.string.subagent_settings_max_steps_item, steps)
    }
    val selectedMaxStepsIndex = remember(maxStepsOptions, subagentSettings.effectiveMaxSteps) {
        maxStepsOptions.indexOf(subagentSettings.effectiveMaxSteps).coerceAtLeast(0)
    }

    var showModelSheet by remember { mutableStateOf(false) }
    var editingTier by remember { mutableStateOf("standard") }
    val titles = mapOf(
        "light" to stringResource(R.string.sub_policy_light),
        "standard" to stringResource(R.string.sub_policy_standard),
        "flagship" to stringResource(R.string.sub_policy_flagship),
    )
    val bindings = mapOf(
        "light" to subagentSettings.lightModelId,
        "standard" to subagentSettings.modelId,
        "flagship" to subagentSettings.flagshipModelId,
    )
    val save: (SubagentSettings) -> Unit = { changed ->
        scope.launch { RuntimeConfigRepository.setSubagentSettings(changed) }
    }

    val onToggleSubagent: (Boolean) -> Unit = { checked ->
        val targetPrefs = agentPrefs
        if (targetPrefs != null && targetPrefs.edit().putBoolean(Prefs.Keys.AGENT_SUBAGENT_ENABLED, checked).commit()) {
            subagentEnabled = checked
            Prefs.reconcileAgentPreferences(EtaApp.serviceInstance)
            scope.launch {
                RuntimeConfigRepository.syncToRemotePreferences(EtaApp.serviceInstance)
            }
        }
    }

    val onSelectModel: (String?) -> Unit = select@{ modelId ->
        showModelSheet = false
        if (editingTier != "standard") {
            save(if (editingTier == "light") subagentSettings.copy(lightModelId = modelId)
                else subagentSettings.copy(flagshipModelId = modelId))
            return@select
        }
        val target = (modelId?.takeIf { it.isNotBlank() }?.let { providers.enabledModel(it) })
            ?: providers.enabledModel(primaryModelId)
        val newCapabilities = target?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
        val currentEffort = subagentSettings.resolvedReasoningEffort
        val compatibleEffort = if (
            currentEffort != null &&
            newCapabilities?.selectableEfforts?.contains(currentEffort) == true
        ) {
            currentEffort.wireValue
        } else {
            null
        }
        scope.launch {
            RuntimeConfigRepository.setSubagentSettings(
                subagentSettings.copy(
                    modelId = modelId,
                    reasoningEffort = compatibleEffort,
                ),
            )
        }
    }

    val followPrimaryTitle = stringResource(R.string.subagent_settings_follow_primary)
    val followPrimarySubtitle = primaryModelName?.let {
        stringResource(R.string.subagent_settings_follow_primary_current, it)
    } ?: stringResource(R.string.subagent_settings_follow_primary_hint)

    ScaffoldPage(
        title = stringResource(R.string.ui_misc_route_subagents),
        onBack = onBack,
        overlay = {
            GlassBottomSheet(
                show = showModelSheet,
                backdrop = currentGlassOverlayBackdrop(),
                progressiveBlur = false,
                title = titles.getValue(editingTier),
                onDismissRequest = { showModelSheet = false },
                insideMargin = DpSize(0.dp, 0.dp),
            ) { _ ->
                OptionalModelPickerContent(
                    pickerState = pickerState,
                    selectedSecondaryModelId = bindings[editingTier],
                    followTitle = if (editingTier == "light") stringResource(R.string.sub_policy_follow) else followPrimaryTitle,
                    followSubtitle = if (editingTier == "light") modelSummary else followPrimarySubtitle,
                    onSelectModel = onSelectModel,
                )
            }
        },
    ) {
        item(key = "general_group") {
            SmallTitle(stringResource(R.string.subagent_settings_group_general))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                SwitchPreference(
                    title = stringResource(R.string.subagent_settings_enable),
                    checked = subagentEnabled,
                    enabled = agentPrefs != null,
                    onCheckedChange = onToggleSubagent,
                )
                GlassDropdownPreference(
                    title = stringResource(R.string.sub_policy_mode),
                    items = listOf(R.string.sub_policy_manual, R.string.sub_policy_save,
                        R.string.sub_policy_balanced, R.string.sub_policy_performance).map { stringResource(it) },
                    selectedIndex = SubagentSettings.MODES.indexOf(subagentSettings.mode).takeIf { it >= 0 } ?: 2,
                    backdrop = currentGlassOverlayBackdrop(),
                    enabled = subagentEnabled,
                    onSelectedIndexChange = { save(subagentSettings.copy(mode = SubagentSettings.MODES[it])) },
                )
                SubagentSettings.TIERS.forEach { tier ->
                    val id = bindings[tier]
                    val bound = id?.let { providers.enabledModel(it) }
                    ArrowPreference(
                        title = titles.getValue(tier),
                        summary = when {
                            bound != null -> "${bound.provider.name} / ${bound.model.displayName}"
                            !id.isNullOrBlank() -> stringResource(R.string.sub_policy_missing)
                            tier == "light" -> stringResource(R.string.sub_policy_follow)
                            else -> followPrimaryTitle
                        },
                        enabled = subagentEnabled,
                        onClick = { editingTier = tier; showModelSheet = true },
                    )
                }
                SwitchPreference(
                    title = stringResource(R.string.sub_policy_confirm),
                    checked = subagentSettings.confirmFlagship || subagentSettings.mode == "manual",
                    enabled = subagentEnabled && subagentSettings.mode != "manual",
                    onCheckedChange = { save(subagentSettings.copy(confirmFlagship = it)) },
                )
                if (effortOptions.size > 1) {
                    GlassDropdownPreference(
                        title = stringResource(R.string.subagent_settings_reasoning),
                        items = effortLabels,
                        selectedIndex = selectedEffortIndex,
                        backdrop = currentGlassOverlayBackdrop(),
                        enabled = subagentEnabled,
                        onSelectedIndexChange = { index ->
                            val chosen = effortOptions.getOrNull(index)
                            scope.launch {
                                RuntimeConfigRepository.setSubagentSettings(
                                    subagentSettings.copy(reasoningEffort = chosen?.wireValue),
                                )
                            }
                        },
                    )
                }
            }
        }

        item(key = "limits_group") {
            val dropdownBackdrop = currentGlassOverlayBackdrop()
            SmallTitle(stringResource(R.string.subagent_settings_group_limits))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                BudgetChoice(R.string.sub_policy_count, subagentSettings.maxDispatches, listOf(1, 2, 3, 4, 6, 8, 16), subagentEnabled) {
                    save(subagentSettings.copy(maxDispatches = it))
                }
                BudgetChoice(R.string.sub_policy_input, subagentSettings.inputBudget, listOf(25_000, 50_000, 100_000, 200_000, 0), subagentEnabled) {
                    save(subagentSettings.copy(inputBudget = it))
                }
                BudgetChoice(R.string.sub_policy_output, subagentSettings.outputBudget, listOf(2_000, 4_000, 8_000, 16_000, 0), subagentEnabled) {
                    save(subagentSettings.copy(outputBudget = it))
                }
                BudgetChoice(R.string.sub_policy_total, subagentSettings.totalBudget, listOf(40_000, 80_000, 160_000, 320_000, 0), subagentEnabled) {
                    save(subagentSettings.copy(totalBudget = it))
                }
                GlassDropdownPreference(
                    title = stringResource(R.string.subagent_settings_max_concurrent),
                    items = concurrentLabels,
                    selectedIndex = selectedConcurrentIndex,
                    backdrop = dropdownBackdrop,
                    enabled = subagentEnabled,
                    onSelectedIndexChange = { index ->
                        val chosen = concurrentOptions.getOrNull(index) ?: SubagentSettings.DEFAULT_MAX_CONCURRENT
                        scope.launch {
                            RuntimeConfigRepository.setSubagentSettings(
                                subagentSettings.copy(maxConcurrent = chosen),
                            )
                        }
                    },
                )
                GlassDropdownPreference(
                    title = stringResource(R.string.subagent_settings_max_steps),
                    items = maxStepsLabels,
                    selectedIndex = selectedMaxStepsIndex,
                    backdrop = dropdownBackdrop,
                    enabled = subagentEnabled,
                    onSelectedIndexChange = { index ->
                        val chosen = maxStepsOptions.getOrNull(index) ?: SubagentSettings.DEFAULT_MAX_STEPS
                        scope.launch {
                            RuntimeConfigRepository.setSubagentSettings(
                                subagentSettings.copy(maxSteps = chosen),
                            )
                        }
                    },
                )
            }
            FooterHint(text = stringResource(R.string.subagent_settings_footer_hint))
        }
    }
}

@Composable
private fun BudgetChoice(title: Int, current: Int, choices: List<Int>, enabled: Boolean, onChange: (Int) -> Unit) {
    val options = (choices + current).distinct()
    val off = stringResource(R.string.sub_policy_off)
    GlassDropdownPreference(
        title = stringResource(title),
        items = options.map { if (it == 0) off else "%,d".format(it) },
        selectedIndex = options.indexOf(current),
        backdrop = currentGlassOverlayBackdrop(),
        enabled = enabled,
        onSelectedIndexChange = { onChange(options[it]) },
    )
}

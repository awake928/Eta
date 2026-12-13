package io.github.mangi.eta.config

import android.content.SharedPreferences
import io.github.mangi.eta.data.model.ReasoningEffort
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsDefaultsTest {
    @Test
    fun reEnablingMergedToolsClearsOnlyTheirOldSwitches() {
        val disabled = setOf("ask_choice", "choose", "search_coloros_notes", "delete_note", "app_state_control")
        assertFalse(Prefs.isToolEnabledInSet("ask_user", disabled))
        assertFalse(Prefs.isToolEnabledInSet("search_notes", disabled))
        assertTrue(Prefs.isToolEnabledInSet("note", disabled))
        assertTrue(Prefs.isToolEnabledInSet("read_note", disabled))
        assertFalse(Prefs.isToolEnabledInSet("search_coloros_notes", setOf("search_notes")))
        assertFalse(Prefs.isToolEnabledInSet("note", disabled + setOf("create_note", "read_note")))
        assertFalse(Prefs.isToolEnabledInSet("app_state_control", disabled))
        assertTrue(Prefs.isToolEnabledInSet("device_control", disabled))
        val updated = Prefs.applyToolToggle(disabled, listOf("ask_user", "note"), enabled = true)
        assertEquals(setOf("app_state_control"), updated)
        assertEquals("personal_search", Prefs.canonicalToolSwitchId("search_coloros_memories"))
        assertFalse(Prefs.isToolEnabledInSet("search_coloros_memories", setOf("personal_search")))
    }

    @Test
    fun defaultsMatchRecommendedInitialSettings() {
        assertEquals(
            mapOf(
                Prefs.Keys.POWER_KEY_TAKEOVER to false,
                Prefs.Keys.ASSISTANT_AUTO_CONFIG to false,
                Prefs.Keys.GESTURE_BAR_CIRCLE_TO_SEARCH to true,
                Prefs.Keys.DOUBLE_FINGER_CIRCLE_TO_SEARCH to false,
                Prefs.Keys.AGENT_TERMINAL_TOOLS to true,
                Prefs.Keys.AGENT_BROWSER_TOOLS to true,
                Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS to true,
                Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS to true,
                Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS to true,
                Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED to true,
                Prefs.Keys.AGENT_SUBAGENT_ENABLED to true,
                Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED to true,
                Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED to true,
            ),
            Prefs.Keys.BOOLEAN_DEFAULTS,
        )
        assertFalse(
            Prefs.Keys.BOOLEAN_DEFAULTS.containsKey(Prefs.Keys.POWER_KEY_ASSISTANT_TARGET),
        )
    }

    @Test
    fun localAgentKeysMatchRuntimeOwnedSettings() {
        assertEquals(
            setOf(
                Prefs.Keys.AGENT_TERMINAL_TOOLS,
                Prefs.Keys.AGENT_BROWSER_TOOLS,
                Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS,
                Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS,
                Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
                Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED,
                Prefs.Keys.AGENT_SUBAGENT_ENABLED,
                Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED,
                Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED,
            ),
            Prefs.Keys.LOCAL_AGENT_KEYS,
        )
    }

    @Test
    fun defaultReasoningEffortParsesOffAndFallsBackFromMissingOrUnknownValues() {
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(null))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences(null)))
        assertEquals(ReasoningEffort.OFF, Prefs.defaultReasoningEffort(stringPreferences("off")))
        assertEquals(ReasoningEffort.OFF, Prefs.defaultReasoningEffort(stringPreferences("none")))
        assertEquals(ReasoningEffort.DEFAULT, Prefs.defaultReasoningEffort(stringPreferences("unknown")))
        assertEquals(ReasoningEffort.LOW, Prefs.defaultReasoningEffort(stringPreferences("low")))
        assertEquals(ReasoningEffort.HIGH, Prefs.defaultReasoningEffort(stringPreferences("HIGH")))
        assertEquals(ReasoningEffort.MAX, Prefs.defaultReasoningEffort(stringPreferences("max")))
    }

    @Test
    fun legacyThinkingSwitchOverridesStoredEffortOnlyWhenDisabled() {
        assertEquals(ReasoningEffort.OFF, Prefs.defaultReasoningEffort(stringPreferences("high", thinkingEnabled = false)))
        assertEquals(ReasoningEffort.OFF, Prefs.defaultReasoningEffort(stringPreferences(null, thinkingEnabled = false)))
        assertEquals(ReasoningEffort.HIGH, Prefs.defaultReasoningEffort(stringPreferences("high", thinkingEnabled = true)))
    }

    private fun stringPreferences(value: String?, thinkingEnabled: Boolean? = null): SharedPreferences =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "getString" -> {
                    val key = arguments?.get(0) as String
                    if (key == Prefs.Keys.AGENT_DEFAULT_REASONING_EFFORT) value else arguments[1]
                }
                "getBoolean" -> {
                    val key = arguments?.get(0) as String
                    if (key == "agent_thinking_enabled") thinkingEnabled ?: arguments[1] else arguments[1]
                }
                "equals" -> proxy === arguments?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "StringSharedPreferences"
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        } as SharedPreferences
}

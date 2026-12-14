package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.data.model.SubagentSettings
import java.util.concurrent.Executors
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentBudgetTest {
    @Test fun existingPreferencesRetainModelButGainBalancedLimits() {
        val prefs = Json.decodeFromString<SubagentSettings>("""{"modelId":"sol","maxConcurrent":4}""")
        assertEquals("sol", prefs.route("light", "").modelId)
        assertEquals(2, prefs.dispatchLimit)
        assertEquals(1, prefs.copy(mode = "save").dispatchLimit)
        assertEquals(4, prefs.copy(mode = "performance").dispatchLimit)
        assertEquals(1, prefs.copy(maxDispatches = 1).dispatchLimit)
    }

    @Test fun routesRespectModelAndReasoningCeilings() {
        val prefs = SubagentSettings(modelId = "standard-id", lightModelId = "light-id",
            flagshipModelId = "flagship-id", reasoningEffort = "medium")
        assertEquals("light-id", prefs.route("light", "").modelId)
        assertEquals("low", prefs.route("light", "").reasoningEffort)
        assertEquals("standard-id", prefs.route("standard", "low").modelId)
        assertEquals("medium", prefs.route("flagship", "high").reasoningEffort)
        assertEquals("flagship-id", prefs.route("flagship", "high").modelId)
        assertTrue(runCatching { prefs.route("arbitrary-model", "high") }.isFailure)
        assertTrue(runCatching { prefs.route("light", "invalid") }.isFailure)
        assertFalse(prefs.needsApproval("light", false, false))
        assertTrue(prefs.needsApproval("light", true, false))
        assertTrue(prefs.needsApproval("standard", false, true))
        assertTrue(prefs.needsApproval("flagship", false, false))
        assertTrue(prefs.copy(mode = "manual", confirmFlagship = false).needsApproval("light", false, false))
        assertTrue(SubagentSettings().needsApproval("standard", false, false))
    }

    @Test fun atomicDispatchCapSurvivesParallelCalls() {
        val ledger = SubagentBudget(SubagentSettings())
        val pool = Executors.newFixedThreadPool(5)
        try {
            val results = List(30) { pool.submit<Boolean> { ledger.admit() } }
            assertEquals(2, results.count { it.get() })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun cumulativeSnapshotsExcludeCacheAndResumeSharesBudget() {
        val ledger = SubagentBudget(SubagentSettings(inputBudget = 100, outputBudget = 10, totalBudget = 0))
        val meter = ledger.Meter("ui")
        val report = SubagentUsageSnapshot(inputTokens = 1050, cachedTokens = 1000, outputTokens = 3)
        repeat(5) { assertFalse(meter.reached(report)) }
        assertFalse(meter.reached(report.copy(inputTokens = 1090)))
        assertTrue(ledger.Meter("ui").reached(SubagentUsageSnapshot(inputTokens = 10)))
        assertTrue(meter.reached(null))
        assertTrue(ledger.Meter("docs").reached(SubagentUsageSnapshot(outputTokens = 10)))
    }

    @Test fun sharedBudgetStopsRunningAndFutureDispatches() {
        val ledger = SubagentBudget(SubagentSettings(inputBudget = 0, outputBudget = 0, totalBudget = 100))
        val a = ledger.Meter("a")
        assertTrue(ledger.admit())
        assertFalse(a.reached(SubagentUsageSnapshot(inputTokens = 500, cachedTokens = 410)))
        assertTrue(ledger.Meter("b").reached(SubagentUsageSnapshot(outputTokens = 10)))
        assertTrue(a.reached(null))
        assertFalse(ledger.admit())
    }
}

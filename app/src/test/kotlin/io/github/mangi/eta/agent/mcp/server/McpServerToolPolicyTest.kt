package io.github.mangi.eta.agent.mcp.server

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McpServerToolPolicyTest {
    /** 新增本地工具时必须显式决定是否对外：要么归入分级，要么登记在这里的不对外清单。 */
    @Test
    fun everyLocalToolIsClassifiedOrExplicitlyExcluded() {
        val excluded = setOf(
            "ask_user", "memory_get", "memory_write", "character_memory_get", "character_memory_write",
            "skills_list", "skills_read", "skills_read_resource", "skills_list_curated",
            "skills_inspect_github", "skills_install_from_github", "generate_image",
        )
        val unclassified = AgentToolRequirements.toolNames - McpServerToolPolicy.classifiedToolNames - excluded
        assertEquals(emptySet<String>(), unclassified)
        excluded.forEach { assertNull(it, McpServerToolPolicy.tierOf(it)) }
    }

    @Test
    fun serverIsDisabledByDefault() {
        val fixture = BridgeFixture(McpServerHostSettings())
        assertEquals(0, fixture.bridge.tools().length())
        assertNull(fixture.bridge.callTool("get_current_context", JSONObject(), "test"))
        assertEquals(0, fixture.executions)
    }

    @Test
    fun forkPerCallConfirmationNeverUsesTierApprovalOrMcpOptOut() {
        for (confirmSensitive in listOf(true, false)) {
            val fixture = BridgeFixture(enabledSettings(confirmSensitive))
            val calls = listOf(
                "app_state_control" to JSONObject(),
                "write_file" to JSONObject().put("path", "/etc/eta-test.txt"),
            )
            for ((tool, arguments) in calls) {
                val result = requireNotNull(fixture.bridge.callTool(tool, arguments, "test"))
                assertTrue(result.getBoolean("isError"))
                val payload = JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
                assertEquals("CONFIRMATION_UNAVAILABLE", payload.getString("code"))
            }
            assertEquals(0, fixture.executions)
            assertEquals(0, fixture.tierConfirmations)
            assertEquals(calls.map { it.first }, fixture.records.map { it.toolName })
            assertTrue(fixture.records.all { !it.ok && it.code == "CONFIRMATION_UNAVAILABLE" })
        }
    }

    @Test
    fun consolidatedAppStateCannotUseTierApprovalOrMcpOptOut() {
        for (confirmSensitive in listOf(true, false)) {
            val fixture = BridgeFixture(enabledSettings(confirmSensitive))
            val args = JSONObject().put("action", "app_state").put("app_action", "freeze").put("package_name", "example.app")
            val result = requireNotNull(fixture.bridge.callTool("device_control", args, "test"))
            assertTrue(result.getBoolean("isError"))
            assertEquals("CONFIRMATION_UNAVAILABLE", fixture.records.single().code)
            assertEquals("device_control(app_state)", fixture.records.single().toolName)
            assertEquals(0, fixture.tierConfirmations)
            assertEquals(0, fixture.executions)
        }
    }

    @Test
    fun consolidatedTierAndCapabilityFiltersApplyToBothSchemaAndInvocation() {
        val fixture = BridgeFixture(enabledSettings().copy(tiers = setOf(McpExposureTier.DEVICE_CONTROL)))
        val tools = fixture.bridge.tools()
        assertEquals(1, tools.length())
        val props = tools.getJSONObject(0).getJSONObject("inputSchema").getJSONObject("properties")
        assertEquals("[\"volume\"]", props.getJSONObject("action").getJSONArray("enum").toString())
        assertFalse(props.has("app_action"))
        fun call(action: String) = requireNotNull(
            fixture.bridge.callTool("device_control", JSONObject().put("action", action), "test"),
        ).getBoolean("isError")
        assertTrue(call("app_state")) // 分级关闭
        assertTrue(call("media")) // 同级，但本机未开放
        assertTrue(call("unknown"))
        assertFalse(call("volume"))
        assertEquals(listOf("TOOL_NOT_AVAILABLE", "TOOL_NOT_AVAILABLE", "INVALID_ARGUMENT", null), fixture.records.map { it.code })
        assertEquals(1, fixture.executions)
        assertEquals(0, fixture.tierConfirmations)
    }

    @Test
    fun ordinaryConsolidatedSettingUsesOnlyTierConfirmation() {
        val fixture = BridgeFixture(enabledSettings())
        val args = JSONObject().put("action", "setting")
        assertFalse(requireNotNull(fixture.bridge.callTool("device_control", args, "test")).getBoolean("isError"))
        assertEquals(1, fixture.tierConfirmations)
        assertEquals(1, fixture.executions)
        assertEquals("device_control(setting)", fixture.records.single().toolName)
    }

    @Test
    fun ordinaryToolsKeepWorkingAndSessionScopesAreUsed() {
        val fixture = BridgeFixture(enabledSettings(), riskScopes = { listOf("/etc/eta-test-workspace") })
        val routine = fixture.bridge.callTool("get_current_context", JSONObject(), "test")
        val scoped = fixture.bridge.callTool(
            "write_file", JSONObject().put("path", "/etc/eta-test-workspace/draft.txt"), "test",
        )
        assertFalse(requireNotNull(routine).getBoolean("isError"))
        assertFalse(requireNotNull(scoped).getBoolean("isError"))
        assertEquals(2, fixture.executions)
        assertEquals(0, fixture.tierConfirmations)
    }

    @Test
    fun tierOnlyConfirmationStillUsesExistingChannel() {
        val fixture = BridgeFixture(enabledSettings())
        val result = fixture.bridge.callTool("get_setting", JSONObject(), "test")
        assertFalse(requireNotNull(result).getBoolean("isError"))
        assertEquals(1, fixture.tierConfirmations)
        assertEquals(1, fixture.executions)
    }

    @Test
    fun policyInputFailureDoesNotExecuteTool() {
        val fixture = BridgeFixture(enabledSettings(), riskScopes = { error("scope unavailable") })
        val result = fixture.bridge.callTool("get_current_context", JSONObject(), "test")
        assertTrue(requireNotNull(result).getBoolean("isError"))
        assertEquals("CONFIRMATION_UNAVAILABLE", fixture.records.single().code)
        assertEquals(0, fixture.executions)
        assertEquals(0, fixture.tierConfirmations)
    }

    private fun enabledSettings(confirmSensitive: Boolean = true) = McpServerHostSettings(
        enabled = true,
        tiers = setOf(McpExposureTier.BASIC, McpExposureTier.TERMINAL, McpExposureTier.SYSTEM_MODIFY, McpExposureTier.PERSONAL),
        confirmSensitive = confirmSensitive,
    )

    private class BridgeFixture(settings: McpServerHostSettings, riskScopes: () -> List<String> = { emptyList() }) {
        var executions = 0
        var tierConfirmations = 0
        val records = mutableListOf<McpServerCallRecord>()
        val bridge = McpServerToolBridge(
            context = RuntimeEnvironment.getApplication(),
            settings = { settings },
            execute = { _, _ ->
                executions++
                AgentModelClient.ToolResult("{\"ok\":true}")
            },
            riskScopes = riskScopes,
            confirm = { _, _, _ ->
                tierConfirmations++
                McpServerConfirmation.Outcome.ALLOWED
            },
            onCall = { records.add(it) },
            availableTools = {
                listOf("get_current_context", "app_state_control", "write_file", "get_setting").map {
                    JSONObject().put("name", it)
                } + JSONObject(
                    """{"name":"device_control","parameters":{"type":"object","properties":{
                        "action":{"enum":["volume","app_state","setting"]},"app_action":{},"percent":{}
                    }}}""",
                )
            },
        )
    }

    @Test
    fun toolResultMapsErrorsAndDataUrlImages() {
        val result = McpServerToolBridge.toCallToolResult(
            AgentModelClient.ToolResult(
                content = JSONObject().put("ok", false).put("code", "NO_OBSERVATION").toString(),
                images = listOf(
                    AgentModelClient.ModelImage(reference = "data:image/png;base64,AAAA", mimeType = "image/png", bytes = 3),
                    AgentModelClient.ModelImage(reference = "/sdcard/a.png", mimeType = "image/png", bytes = 3),
                ),
            ),
        )
        assertTrue(result.getBoolean("isError"))
        val content = result.getJSONArray("content")
        assertEquals(3, content.length())
        assertEquals("NO_OBSERVATION", JSONObject(content.getJSONObject(0).getString("text")).getString("code"))
        assertEquals("image", content.getJSONObject(1).getString("type"))
        assertEquals("image/png", content.getJSONObject(1).getString("mimeType"))
        assertEquals("AAAA", content.getJSONObject(1).getString("data"))
        assertEquals("text", content.getJSONObject(2).getString("type"))

        val ok = McpServerToolBridge.toCallToolResult(AgentModelClient.ToolResult("{\"ok\":true}"))
        assertFalse(ok.getBoolean("isError"))
    }
}

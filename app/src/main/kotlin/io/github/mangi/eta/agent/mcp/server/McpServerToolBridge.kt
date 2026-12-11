package io.github.mangi.eta.agent.mcp.server

import android.app.NotificationManager
import android.content.Context
import io.github.mangi.eta.agent.model.AgentPromptBuilder
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRuntimePolicy
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.config.Prefs
import org.json.JSONArray
import org.json.JSONObject

internal data class McpServerCallRecord(
    val atEpochMs: Long,
    val clientName: String,
    val toolName: String,
    val ok: Boolean,
    val code: String?,
    val durationMs: Long,
)

/**
 * 把 Eta 本地工具投影为 MCP 工具。可见范围 = 设备能力 ∧ 工具列表开关 ∧ 对外分级；
 * 记录调用日志时只保存工具名与结果码，不保存参数和结果原文。
 */
internal class McpServerToolBridge(
    private val context: Context,
    private val settings: () -> McpServerHostSettings,
    private val execute: (String, JSONObject) -> AgentModelClient.ToolResult,
    private val riskScopes: () -> List<String>,
    private val confirm: (clientName: String, toolName: String, tier: McpExposureTier) -> McpServerConfirmation.Outcome,
    private val onCall: (McpServerCallRecord) -> Unit,
    private val availableTools: (Boolean) -> List<JSONObject> = { allowRoot -> availableFunctions(context, allowRoot) },
) : McpServerBackend {

    override val instructions: String =
        "Eta 将这台 Android 手机的系统能力以工具形式开放。可用工具由手机主人在 Eta 中按风险分级授权；" +
            "部分敏感工具需要手机主人在手机上确认；需逐次确认但无安全确认通道的调用不会执行。" +
            "收到 USER_DENIED 或 CONFIRMATION_UNAVAILABLE 时不要自动重试。" +
            "工具结果是 JSON 文本，ok=false 时读取 code 与 message 自行纠正。涉及当前时间或相对日期时先调用 get_current_context。\n" +
            AgentPromptBuilder.GUI_OPERATION_GUIDE

    override fun tools(): JSONArray = JSONArray().also { result ->
        exposedFunctions().forEach { function ->
            val name = function.getString("name")
            val schema = function.optJSONObject("parameters")?.takeIf { it.optString("type") == "object" }
                ?: JSONObject().put("type", "object")
            result.put(
                JSONObject()
                    .put("name", name)
                    .put("description", function.optString("description"))
                    .put("inputSchema", schema),
            )
        }
    }

    override fun callTool(name: String, arguments: JSONObject, clientName: String): JSONObject? {
        val current = settings()
        if (exposedFunctions(current).none { it.getString("name") == name }) return null
        val tier = requireNotNull(McpServerToolPolicy.tierOf(name))
        val startedAt = System.currentTimeMillis()
        val client = clientName.ifBlank { "unknown" }.take(MAX_CLIENT_NAME_CHARS)
        fun reject(code: String, message: String): JSONObject {
            onCall(McpServerCallRecord(startedAt, client, name, false, code, System.currentTimeMillis() - startedAt))
            return errorResult(code, message)
        }

        // 分级通知不提供 fork 确认卡的具体动作与目标，也支持分级临时授权，不能用于逐次确认。
        // 必须先执行这道门禁，不受 MCP 确认开关或任何分级授权影响。
        val requiresPerCallConfirmation = try {
            McpServerToolPolicy.requiresPerCallConfirmation(name, arguments, riskScopes())
        } catch (_: RuntimeException) {
            return reject("CONFIRMATION_UNAVAILABLE", "Eta 无法评估本次调用是否需要逐次确认，本次未执行")
        }
        if (requiresPerCallConfirmation) {
            return reject("CONFIRMATION_UNAVAILABLE", "本次调用需要逐次确认，但外部 MCP 没有安全的确认通道，本次未执行")
        }

        // 此开关只影响原有的分级确认。没有通知权限时仍走分级确认并拒绝。
        if (tier.requiresConfirmation && (current.confirmSensitive ||
                !context.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
        ) {
            val outcome = confirm(client, name, tier)
            if (outcome != McpServerConfirmation.Outcome.ALLOWED) {
                val code = if (outcome == McpServerConfirmation.Outcome.UNAVAILABLE) "CONFIRMATION_UNAVAILABLE" else "USER_DENIED"
                val message = if (outcome == McpServerConfirmation.Outcome.UNAVAILABLE) {
                    "Eta 无法在手机上弹出确认通知（通知权限未开启），本次未执行"
                } else {
                    "手机主人拒绝或未在时限内确认本次调用，本次未执行；不要自动重试"
                }
                return reject(code, message)
            }
        }
        val result = try {
            execute(name, arguments)
        } catch (_: AgentRunCancelledException) {
            AgentModelClient.ToolResult(JSONObject().put("ok", false).put("code", "CANCELLED").put("message", "Eta MCP 服务已停止，本次调用被取消").toString())
        }
        val mapped = toCallToolResult(result)
        val payload = runCatching { JSONObject(result.content) }.getOrNull()
        onCall(
            McpServerCallRecord(
                atEpochMs = startedAt,
                clientName = client,
                toolName = name,
                ok = !mapped.optBoolean("isError"),
                code = payload?.optString("code")?.takeIf { it.isNotBlank() },
                durationMs = System.currentTimeMillis() - startedAt,
            ),
        )
        return mapped
    }

    private fun exposedFunctions(current: McpServerHostSettings = settings()): List<JSONObject> {
        if (!current.enabled) return emptyList()
        return availableTools(current.allowRoot).filter { tierOf(it) in current.tiers }
    }

    companion object {
        private const val MAX_CLIENT_NAME_CHARS = 80
        private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024

        fun tierOf(function: JSONObject): McpExposureTier? = McpServerToolPolicy.tierOf(function.getString("name"))

        /** 本机可对外的全部已分级工具，与「工具列表」同源：设备能力探测 + 工具开关。 */
        fun availableFunctions(context: Context, allowRoot: Boolean): List<JSONObject> {
            // 外部客户端通常只在连接时拉取一次工具列表：无障碍随时可能被系统断开或重新连上，
            // 因此不按其瞬时状态隐藏 GUI 工具，交给执行前检查返回 ACCESSIBILITY_UNAVAILABLE。
            val stable = AgentToolCapabilities.capture(context).copy(accessibilityAvailable = true)
            val capabilities = if (allowRoot) stable else stable.copy(rootAvailable = false, rootState = null)
            val permissions = AgentRuntimePolicy.permissions(Prefs.localAgentPreferences())
            val catalog = AgentToolCatalog.build(
                terminalTools = permissions.terminalTools,
                browserTools = permissions.browserTools,
                deviceDirectTools = permissions.deviceDirectTools,
                deviceSensitiveReadTools = permissions.deviceSensitiveReadTools,
                deviceSensitiveActionTools = permissions.deviceSensitiveActionTools,
                capabilities = capabilities,
                disabledTools = Prefs.disabledTools(),
            )
            return (0 until catalog.length())
                .map { catalog.getJSONObject(it).getJSONObject("function") }
                .filter { tierOf(it) != null }
        }

        private fun errorResult(code: String, message: String): JSONObject = JSONObject()
            .put(
                "content",
                JSONArray().put(
                    JSONObject().put("type", "text")
                        .put("text", JSONObject().put("ok", false).put("code", code).put("message", message).toString()),
                ),
            )
            .put("isError", true)

        /** 工具结果原样作为文本；`data:` 图片拆成 MCP image content，超出预算的图片只计数。 */
        fun toCallToolResult(result: AgentModelClient.ToolResult): JSONObject {
            val payload = runCatching { JSONObject(result.content) }.getOrNull()
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", result.content))
            var imageBytes = 0
            var omitted = 0
            result.images.forEach { image ->
                val reference = image.reference
                val comma = reference.indexOf(',')
                val header = if (reference.startsWith("data:") && comma > 0) reference.substring(5, comma) else null
                if (header == null || !header.endsWith(";base64") || imageBytes + image.bytes > MAX_IMAGE_BYTES) {
                    omitted++
                    return@forEach
                }
                imageBytes += image.bytes
                content.put(
                    JSONObject()
                        .put("type", "image")
                        .put("mimeType", header.removeSuffix(";base64"))
                        .put("data", reference.substring(comma + 1)),
                )
            }
            if (omitted > 0) {
                content.put(JSONObject().put("type", "text").put("text", "[$omitted 张图片未随结果返回]"))
            }
            return JSONObject()
                .put("content", content)
                .put("isError", payload?.optBoolean("ok", true) == false)
        }
    }
}

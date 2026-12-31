package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.agent.tool.ToolRiskPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AndroidToolkitTest {
    private fun args(action: String) = JSONObject().put("action", action)
        .put("path", "/workspace/x 'test.apk").put("project", "/workspace/demo")

    @Test fun rejectsInvalidArguments() {
        for (input in listOf(args("exec"), args("build").put("variant", "debug;echo"),
            args("decode").put("path", "/workspace/../root/test"), args("inspect").put("path", "/etc/passwd"))) {
            assertTrue(runCatching { AndroidToolkit.command(input) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun confirmationForDownloadAndProjectCode() {
        for (action in listOf("repair", "build")) {
            assertEquals(false, ToolRiskPolicy.assess("android_toolkit", args(action))?.scoped)
        }
        assertNull(ToolRiskPolicy.assess("android_toolkit", args("status")))
    }

    @Test fun commandsParseAndDoNotConsumeArbitraryCommands() {
        for (action in AndroidToolkit.actions - "repair") {
            val script = AndroidToolkit.command(args(action).put("command", "not_a_user_command"))
            assertFalse(script.contains("not_a_user_command"))
            val proc = ProcessBuilder("sh", "-n", "-c", script).start()
            assertEquals(action, 0, proc.waitFor())
        }
    }
}

package io.github.mangi.eta.agent.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRiskPreviewTest {
    private fun preview(command: String, category: String = "删除文件") =
        ToolRiskPreview.from(ToolRisk(category, listOf("/partial"), false), command) { it }

    @Test
    fun literalPathsKeepSpacesAndLongCommands() {
        val paths = listOf("/sdcard/My files/a.txt", "/sdcard/" + "x".repeat(180) + ".txt")
        val command = "rm -f -- '${paths.first()}' \"${paths.last()}\""
        val details = preview(command)
        assertEquals(paths, details.targets)
        assertEquals(command, details.command)
        assertFalse(details.uncertain)
    }

    @Test
    fun neverClaimCompleteScopeFromPartialOrDynamicPaths() {
        for (command in listOf(
            "rm -rf /sdcard/Photos", "rm /sdcard/*.apk", "rm /sdcard/\$name", "rm /sdcard/a; reboot",
            "rm /sdcard/a\nrm /sdcard/b", "rm '/sdcard/a", "rm /sdcard/a' b'", "rm relative",
            "find /sdcard -delete", "sh -c 'rm /sdcard/a'", "rm /sdcard/a && echo ready",
        )) {
            val details = preview(command)
            assertTrue(command, details.uncertain)
            assertTrue(command, details.targets.isEmpty())
            assertEquals(command, details.command)
        }
    }

    @Test
    fun copyShowsOnlyDestinationAndMoveKeepsBothRoles() {
        assertEquals(listOf("/etc/b"), preview("cp /tmp/a /etc/b", "覆盖文件").targets)
        assertEquals(listOf("/tmp/a", "/etc/b"), preview("mv /tmp/a /etc/b", "移动覆盖文件").targets)
    }

    @Test
    fun filePreviewUsesProjectedTargetNotContent() {
        val risk = ToolRisk("写入敏感目录", listOf("/etc/config"), false)
        val details = ToolRiskPreview.from(risk, "not-a-command") { error("File content must not be used") }
        assertEquals(risk.targets, details.targets)
        assertEquals("", details.command)
    }

    @Test
    fun packageAndDeviceActions() {
        assertEquals(listOf("com.example.one"), preview("pm clear com.example.one", "清除应用数据").targets)
        val uninstall = preview("cmd package uninstall --user 0 com.example.one", "卸载应用")
        assertEquals(listOf("com.example.one"), uninstall.targets)
        assertTrue(preview("pm clear com.example.one && reboot", "清除应用数据").uncertain)
        assertFalse(preview("reboot", "重启设备").uncertain)
        assertTrue(preview("reboot recovery", "重启设备").uncertain)
    }

    @Test
    fun redactedCommandsCannotLeakOriginalPathsThroughTargets() {
        val risk = ToolRisk("删除文件", listOf("/sdcard/token=fixture"), false)
        val details = ToolRiskPreview.from(risk, "rm /sdcard/token=fixture") { it.replace("fixture", "***") }
        assertEquals("rm /sdcard/token=***", details.command)
        assertTrue(details.targets.isEmpty())
        assertTrue(details.uncertain)
    }

    @Test
    fun oversizedCommandsWarnAndNeverParseJustThePrefix() {
        val preview = preview("rm /sdcard/file" + " ".repeat(65000) + "/other")
        assertTrue(preview.truncated)
        assertTrue(preview.uncertain)
        assertTrue(preview.targets.isEmpty())
        assertEquals(64000, preview.command.length)
    }
}

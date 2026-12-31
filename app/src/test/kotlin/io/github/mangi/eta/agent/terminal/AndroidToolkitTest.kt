package io.github.mangi.eta.agent.terminal

import io.github.mangi.eta.agent.tool.ToolRiskPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AndroidToolkitTest {
    private fun args(action: String) = JSONObject().put("action", action)
        .put("path", "/workspace/x 'test.apk").put("project", "/workspace/demo").put("api", "37").put("density", 420)

    @Test fun rejectsInvalidArguments() {
        for (input in listOf(args("exec"), args("sdk_install").put("api", "37;echo"), args("bundle_apks").put("mode", "invalid"), args("build").put("variant", "debug;echo"),
            args("decode").put("path", "/workspace/../root/test"), args("inspect").put("path", "/etc/passwd"))) {
            assertTrue(runCatching { AndroidToolkit.command(input) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun confirmationForDownloadAndProjectCode() {
        for (action in listOf("repair", "build", "bundle_install", "release_sign", "sdk_install")) {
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

    @Test fun embeddedAlignmentPreservesEntriesAndAlignsStoredLibraries() {
        val dir = java.nio.file.Files.createTempDirectory("eta-align-test").toFile()
        try {
            val src = dir.resolve("EtaAlign.java")
            src.writeText(javaClass.getResource("/eta/EtaAlign.txt")!!.readText())
            val input = dir.resolve("in.apk")
            val output = dir.resolve("out.apk")
            val entries = listOf("assets/a", "lib/arm64-v8a/libtest.so", "resources.arsc")
            java.util.zip.ZipOutputStream(input.outputStream()).use { zip ->
                for (name in entries) {
                    val bytes = name.toByteArray()
                    val e = java.util.zip.ZipEntry(name)
                    if (name != entries.first()) {
                        e.method = 0
                        e.size = bytes.size.toLong()
                        e.crc = java.util.zip.CRC32().apply { update(bytes) }.value
                    }
                    zip.putNextEntry(e)
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            val proc = ProcessBuilder("java", src.path, input.path, output.path).redirectErrorStream(true).start()
            val log = proc.inputStream.bufferedReader().readText()
            assertEquals(log, 0, proc.waitFor())
            java.util.zip.ZipFile(output).use { zip ->
                for (name in entries) assertEquals(name, zip.getInputStream(zip.getEntry(name)).reader().readText())
            }
            val raw = output.readBytes().toString(Charsets.ISO_8859_1)
            assertEquals(16384, raw.indexOf(entries[1], 16384))
            assertEquals(0, raw.indexOf(entries[2], raw.indexOf(entries[2]) + 1) % 4)
        } finally { dir.deleteRecursively() }
    }
}

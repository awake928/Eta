package io.github.mangi.eta.agent.tool

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁住执行边界的判定口径。
 *
 * 这张表是安全边界的唯一事实来源，改动一行就可能让某类动作静默放行，
 * 所以每个类别至少压一条用例：命中要准（不多问），豁免要严（不漏问）。
 */
class ToolRiskPolicyTest {

    private fun command(tool: String, value: String): ToolRisk? =
        ToolRiskPolicy.assess(tool, JSONObject().put("command", value))

    private fun write(path: String): ToolRisk? =
        ToolRiskPolicy.assess("write_file", JSONObject().put("path", path))

    private fun commandIn(cwd: String, value: String): ToolRisk? =
        ToolRiskPolicy.assess(
            "terminal",
            JSONObject().put("command", value).put("cwd", cwd),
        )

    @Test
    fun `工作区内的目录删除算日常动作`() {
        val risk = command("terminal", "rm -rf /workspace/build")
        assertEquals("删除文件", requireNotNull(risk).category)
        assertTrue(risk.scoped)
    }

    @Test
    fun `工作区根目录本身不豁免`() {
        val risk = requireNotNull(command("terminal", "rm -rf /workspace"))
        assertFalse(risk.scoped)
    }

    @Test
    fun `别的应用私有目录不豁免`() {
        val risk = requireNotNull(command("terminal", "rm -rf /data/data/com.other.app"))
        assertFalse(risk.scoped)
    }

    @Test
    fun `卸载与清除数据永远要问`() {
        listOf(
            "pm uninstall com.example" to "卸载应用",
            "cmd package uninstall com.example" to "卸载应用",
            "pm clear com.example" to "清除应用数据",
        ).forEach { (cmd, category) ->
            val risk = requireNotNull(command("terminal", cmd)) { cmd }
            assertEquals(category, risk.category)
            assertFalse(risk.scoped)
        }
    }

    @Test
    fun `系统状态写即使目标是自己的地盘也要问`() {
        listOf(
            "settings put global airplane_mode_on 1",
            "appops set com.example MANAGE_EXTERNAL_STORAGE allow",
            "setprop persist.sys.x 1",
            "pm disable com.example",
            "svc power stayon true",
        ).forEach { cmd ->
            val risk = requireNotNull(command("terminal", cmd)) { cmd }
            assertFalse(risk.scoped)
        }
    }

    @Test
    fun `重定向覆盖在自家地盘内放行`() {
        val risk = requireNotNull(command("terminal", "echo hi > /data/local/tmp/eta/a.log"))
        assertEquals("覆盖文件", risk.category)
        assertTrue(risk.scoped)
    }

    @Test
    fun `重定向覆盖到系统目录要问`() {
        val risk = requireNotNull(command("terminal", "echo x > /system/etc/hosts"))
        assertEquals("覆盖文件", risk.category)
        assertFalse(risk.scoped)
    }

    @Test
    fun `没有绝对路径的命令按日常工作区动作处理`() {
        val risk = requireNotNull(command("terminal", "mv a.txt b.txt"))
        assertEquals("移动覆盖文件", risk.category)
        assertTrue(risk.scoped)
    }

    @Test
    fun `家目录目标不可判定`() {
        val risk = requireNotNull(command("terminal", "rm -rf ~/downloads"))
        assertFalse(risk.scoped)
    }

    @Test
    fun `带向上跳转的路径不豁免`() {
        val risk = requireNotNull(command("terminal", "rm -rf /workspace/../data/local/tmp/eta"))
        assertFalse(risk.scoped)
    }

    @Test
    fun `自身进程与重启属于自断动作`() {
        assertEquals("结束 Eta 进程", requireNotNull(command("terminal", "kill -9 $(pidof io.github.mangi.eta)")).category)
        assertEquals("重启设备", requireNotNull(command("terminal", "reboot")).category)
    }

    @Test
    fun `写文件只看可解析的绝对路径`() {
        assertNull(write("notes.txt"))
        assertNull(write("content://media/external/images/1"))
        assertTrue(requireNotNull(write("/data/user/0/io.github.mangi.eta/files/a.db")).scoped)
        assertFalse(requireNotNull(write("/system/build.prop")).scoped)
        assertFalse(requireNotNull(write("/data/data/com.other.app/shared_prefs/x.xml")).scoped)
    }

    @Test
    fun `未登记的工具直接放行`() {
        assertNull(ToolRiskPolicy.assess("web_search", JSONObject().put("query", "rm -rf /")))
    }

    @Test
    fun `代码里的箭头不算重定向`() {
        // `->` 在 Kotlin、Python 里满地都是，被当成重定向会让每条写代码的命令都弹卡。
        assertNull(command("terminal", "python3 -c \"print({'a': 1}['a'])\" # when { x -> y }"))
        assertNull(command("terminal", "kotlinc a.kt  # fold: acc -> acc + 1"))
    }

    @Test
    fun `注释开头不会被当成路径`() {
        // `/**` 以斜杠开头，但它是注释不是路径；当成路径会让整条命令判成越界。
        val risk = requireNotNull(
            command("terminal", "rm -rf /data/local/tmp/eta/x && echo /** done */"),
        )
        assertTrue(risk.scoped)
    }

    @Test
    fun `heredoc 正文里的危险字样不算命令`() {
        // 用 terminal 写代码时，脚本内容里满屏都是 rm、~/、注释头，不该据此弹卡。
        val script = """
            python3 - <<'PY'
            sample = "rm -rf /data/local/tmp/eta/x"
            other = "/** 注释 */"
            home = "~/downloads"
            PY
        """.trimIndent()
        assertNull(command("terminal", script))
    }

    @Test
    fun `heredoc 之外的删除仍然命中`() {
        val mixed = """
            rm -rf /data/local/tmp/eta/x
            cat <<'TXT'
            这里只是文字
            TXT
        """.trimIndent()
        val risk = requireNotNull(command("terminal", mixed))
        assertEquals("删除文件", risk.category)
    }

    @Test
    fun `cd 到工作区不是动手目标`() {
        // 以前 cd /workspace 会让 /workspace 等于白名单前缀本身，整条命令判成越界。
        val risk = requireNotNull(command("terminal", "cd /workspace && rm -rf build"))
        assertEquals("删除文件", risk.category)
        assertTrue(risk.scoped)
    }

    @Test
    fun `引号里搜索危险字样不算命令`() {
        assertNull(command("terminal", "grep -rn \"rm -rf\" /workspace"))
        assertNull(command("terminal", "echo 'dd if=/dev/zero'"))
    }

    @Test
    fun `引号里的路径仍然是目标`() {
        // 判定看剥离后的命令，目标仍从全文拿，避免漏掉真的会删的目录。
        val risk = requireNotNull(command("terminal", "rm -rf \"/workspace\""))
        assertFalse(risk.scoped)
    }

    @Test
    fun `只读引用不算动手目标`() {
        // 清理时常见「删完顺手 ls 一下」，ls 的路径不是被动对象，
        // 早先按全文扫路径会因此把整条命令判成越界。
        val risk = requireNotNull(
            command("terminal", "cd /workspace && rm -rf build && ls -la /workspace"),
        )
        assertTrue(risk.scoped)
    }

    @Test
    fun `不递归的删除同样要判`() {
        // 只匹配带 r 的形式会漏掉 rm -f，而 rm -f 一样能删掉用户的文件。
        val risk = requireNotNull(command("terminal", "rm -f /sdcard/Download/x.apk"))
        assertEquals("删除文件", risk.category)
        assertFalse(risk.scoped)
    }

    @Test
    fun `切到白名单外的目录后按相对路径删除要问`() {
        // cd 本身不是动手对象，但它决定相对路径落在哪里：
        // 切进外面的目录再相对删除，实际动的是外面的东西。
        val risk = requireNotNull(command("terminal", "cd /data && rm -rf build"))
        assertFalse(risk.scoped)
    }

    @Test
    fun `切到自己地盘内按相对路径删除放行`() {
        val risk = requireNotNull(command("terminal", "cd /data/local/tmp/eta && rm -rf build"))
        assertTrue(risk.scoped)
    }

    @Test
    fun `切到根目录再相对删除要问`() {
        // 根目录只有一个斜杠，别让「像路径」的长度规则把它漏掉。
        val risk = requireNotNull(command("terminal", "cd / && rm -rf build"))
        assertFalse(risk.scoped)
    }

    @Test
    fun `工具参数里的工作目录同样参与判断`() {
        assertFalse(requireNotNull(commandIn("/data", "rm -rf build")).scoped)
        assertTrue(requireNotNull(commandIn("/workspace", "rm -rf build")).scoped)
    }

    @Test
    fun `运行时补充的地盘也会豁免`() {
        // 换设备或换挂载点后，实际工作区由运行时注入，不必回头改默认常量。
        val args = JSONObject().put("command", "rm -rf /opt/work/build")
        assertFalse(requireNotNull(ToolRiskPolicy.assess("terminal", args)).scoped)
        assertTrue(
            requireNotNull(ToolRiskPolicy.assess("terminal", args, listOf("/opt/work"))).scoped,
        )
    }

    @Test
    fun `正文宽松匹配：路径或目录名出现都算提到`() {
        val targets = listOf("/data/local/tmp/eta/build", "/data/local/tmp/eta/x.bin")
        assertEquals(emptyList<String>(), ToolRiskPolicy.missingFromNarrative(
            targets,
            "要清掉 /data/local/tmp/eta/build 和整个 x.bin",
        ))
        assertEquals(emptyList<String>(), ToolRiskPolicy.missingFromNarrative(
            targets,
            "要清掉 build 目录和 x.bin",
        ))
    }

    @Test
    fun `正文一个都没提到时全部返回`() {
        val targets = listOf("/system/build.prop")
        assertEquals(targets, ToolRiskPolicy.missingFromNarrative(targets, "清理一下临时文件"))
        assertEquals(targets, ToolRiskPolicy.missingFromNarrative(targets, ""))
    }
}

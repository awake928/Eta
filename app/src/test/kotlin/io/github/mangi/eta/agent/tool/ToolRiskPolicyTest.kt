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
    fun consolidatedAppStateAndLegacyActionShareOneConfirmationDecision() {
        val args = JSONObject().put("action", "app_state").put("app_action", "freeze").put("package_name", "example.app")
        val consolidated = ToolRiskPolicy.assessConfirmation("device_control", args)
        val legacy = ToolRiskPolicy.assessConfirmation(
            "app_state_control", JSONObject().put("action", "freeze").put("package_name", "example.app"),
        )
        assertTrue(consolidated.required)
        assertEquals(legacy, consolidated)
        assertEquals("冻结 · example.app", consolidated.summary)
        assertEquals("app_state", args.getString("action"))
        assertFalse(ToolRiskPolicy.assessConfirmation("device_control", JSONObject().put("action", "volume")).required)
        assertTrue(ToolRiskPolicy.assessConfirmation("set_volume", JSONObject(), confirmTools = setOf("device_control")).required)
    }

    @Test
    fun confirmationCombinesPerToolAndProjectedRiskWithoutLosingTheTarget() {
        val assessment = ToolRiskPolicy.assessConfirmation(
            "write_file", JSONObject().put("path", "config"), confirmTools = setOf("write_file"),
        ) { _, _ -> JSONObject().put("path", "/etc/config") }
        assertTrue(assessment.required)
        assertEquals(listOf("/etc/config"), assessment.risk?.targets)
    }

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

    // ---- 覆盖、写入类改判禁区之后的口径 ----

    @Test
    fun `覆盖类只在落进禁区时问`() {
        // 从下载目录取素材、往下载目录导成品，是这类工作的固定动作。
        assertTrue(requireNotNull(command("terminal", "cp /sdcard/Download/app.apk /workspace/apk-out/")).scoped)
        assertTrue(
            requireNotNull(
                command("terminal", "cp /workspace/signed/a.apk /storage/emulated/0/Download/"),
            ).scoped,
        )
        assertFalse(requireNotNull(command("terminal", "cp /workspace/hosts /system/etc/hosts")).scoped)
        assertFalse(requireNotNull(command("terminal", "cp /workspace/a.jpg /sdcard/DCIM/")).scoped)
        assertFalse(requireNotNull(command("terminal", "cp /workspace/x /data/data/com.other.app/")).scoped)
    }

    @Test
    fun `复制只判落点，取源不算动禁区`() {
        // 提取安装包、从相册取素材都是读源，源不变；落点在自家地盘就该放行。
        assertTrue(
            requireNotNull(
                command("terminal", "cp /data/app/~~x/io.github.mangi.eta-1/base.apk /workspace/apk-out/"),
            ).scoped,
        )
        assertTrue(requireNotNull(command("terminal", "cp /sdcard/DCIM/photo.jpg /workspace/")).scoped)
        // 落点进禁区仍然要问。
        assertFalse(requireNotNull(command("terminal", "cp /workspace/a.jpg /sdcard/DCIM/")).scoped)
        // 移动会让源真的消失，所以源仍参与判断。
        assertFalse(requireNotNull(command("terminal", "mv /sdcard/DCIM/photo.jpg /workspace/")).scoped)
    }

    @Test
    fun `重定向到伪文件系统不算动手`() {
        // 诊断命令几乎句句带 > /dev/null，把它当目标会让每条命令都弹一次。
        assertTrue(requireNotNull(command("terminal", "java -jar t.jar d x.apk -o y > /dev/null")).scoped)
        assertTrue(requireNotNull(command("terminal", "bash build.sh > /tmp/build.log 2>&1")).scoped)
        assertFalse(requireNotNull(command("terminal", "echo x > /system/etc/hosts")).scoped)
    }

    @Test
    fun `删除类仍按地盘白名单判`() {
        // 覆盖放宽，删除不放宽：删用户目录里的东西照样问。
        assertTrue(requireNotNull(command("terminal", "rm -rf /data/local/tmp/build")).scoped)
        assertTrue(requireNotNull(command("terminal", "rm -rf /tmp/apk-out")).scoped)
        assertFalse(requireNotNull(command("terminal", "rm -f /sdcard/Download/old.apk")).scoped)
        assertFalse(requireNotNull(command("terminal", "rm -rf /data")).scoped)
    }

    @Test
    fun `家目录只放行构建缓存`() {
        assertTrue(requireNotNull(command("terminal", "rm -rf ~/.gradle/caches")).scoped)
        assertTrue(requireNotNull(command("terminal", "rm -rf /root/.cache/pip")).scoped)
        // Home 本身与其它子目录仍然要问，包括只有波浪号没斜杠的写法。
        assertFalse(requireNotNull(command("terminal", "rm -rf ~")).scoped)
        assertFalse(requireNotNull(command("terminal", "rm -rf ~/downloads")).scoped)
    }

    @Test
    fun `往系统目录放可执行文件要问`() {
        assertFalse(
            requireNotNull(
                command("terminal", "install -m 755 /workspace/bin/mytool /usr/local/bin/mytool"),
            ).scoped,
        )
        assertFalse(
            requireNotNull(
                command("terminal", "ln -sf /workspace/bin/mytool /system/bin/mytool"),
            ).scoped,
        )
        assertTrue(
            requireNotNull(
                command("terminal", "ln -sf /workspace/bin/mytool /workspace/bin/tool"),
            ).scoped,
        )
    }

    @Test
    fun `系统设置只对影响面大的键和 op 发问`() {
        assertNull(command("terminal", "pm grant com.example android.permission.CAMERA"))
        assertNull(command("terminal", "settings put global window_animation_scale 0.5"))
        assertNull(command("terminal", "appops set com.example VIBRATE allow"))
        assertFalse(requireNotNull(command("terminal", "settings put global airplane_mode_on 1")).scoped)
        assertFalse(
            requireNotNull(command("terminal", "appops set com.example SYSTEM_ALERT_WINDOW allow")).scoped,
        )
    }

    @Test
    fun `解释器包裹里的命令同样要判`() {
        // `sh -c '...'` 里的内容原本会在剥引号那步整个消失，等于完全看不见。
        assertFalse(requireNotNull(command("terminal", "sh -c 'rm -rf /sdcard/DCIM'")).scoped)
        assertFalse(requireNotNull(command("terminal", "bash -c \"rm -rf /sdcard/DCIM\"")).scoped)
        // 看得见动作、也判得清范围时照常放行。
        assertTrue(requireNotNull(command("terminal", "sh -c 'cd /workspace && rm -rf build'")).scoped)
        // 只读命令不命中任何类别，直接放行。
        assertNull(command("terminal", "sh -c 'ls /workspace'"))
        // 脚本里的删除函数：函数名本身就是证据，范围判不清就按越界处理。
        assertFalse(
            requireNotNull(
                command("terminal", "python3 -c \"import shutil; shutil.rmtree('/sdcard/DCIM')\""),
            ).scoped,
        )
    }

    @Test
    fun `批量删除类命令按落点判`() {
        assertFalse(
            requireNotNull(command("terminal", "rsync -a --delete /workspace/src/ /sdcard/DCIM/")).scoped,
        )
        // 没有 --delete 的同步只是复制，不该命中。
        assertNull(command("terminal", "rsync -a /workspace/src/ /workspace/dst/"))
        assertTrue(
            requireNotNull(command("terminal", "tar --remove-files -cf /tmp/a.tar /workspace/x")).scoped,
        )
    }

    @Test
    fun `git clean 按仓库位置判`() {
        assertTrue(requireNotNull(commandIn("/workspace/eta-fork", "git clean -fdx")).scoped)
        assertFalse(requireNotNull(commandIn("/sdcard", "git clean -fdx")).scoped)
        assertTrue(requireNotNull(command("terminal", "git -C /workspace/eta-fork clean -fdx")).scoped)
        assertFalse(requireNotNull(command("terminal", "git -C /sdcard clean -fdx")).scoped)
    }

    @Test
    fun `日常拆包打包命令的弹卡数量不超过上限`() {
        // 这组是真实拆包、打包、签名流程里出现过的写法。上限锁住噪音总量：
        // 以后谁改规则把某类日常动作判成越界，这里会立刻变红，而不是靠体感发现。
        val commands = listOf(
            "cd /workspace && rm -rf apk-out && mkdir -p apk-out",
            "cp /sdcard/Download/app.apk /workspace/apk-out/",
            "cp /sdcard/Download/app.apk /tmp/app.apk",
            "java -jar /workspace/bin/apktool.jar d -f /workspace/apk-out/x.apk -o /workspace/apk-out/src",
            "java -jar /workspace/bin/apktool.jar b /workspace/apk-out/src -o /workspace/apk-out/out.apk",
            "unzip -o app.apk -d /tmp/x",
            "mv /workspace/apk-out/out.apk /sdcard/Download/out.apk",
            "cp /workspace/signed/app-signed.apk /storage/emulated/0/Download/",
            "rm -rf /tmp/apk*",
            "echo done > /dev/null",
            "bash /workspace/xb/build.sh > /tmp/build.log 2>&1",
            "echo hi | tee /tmp/k.log",
            "find /workspace/build -name \"*.apk\" -delete",
            "cp -a /workspace/sdk /root/sdk",
            "rm -rf ~/.gradle/caches",
            "rm -rf /root/.cache/pip",
            "cp /workspace/out.apk /data/local/tmp/out.apk",
            "rm -rf /data/local/tmp/build",
            "mkdir -p /tmp/build && cd /tmp/build && cp /workspace/x.jar .",
            "java -jar /workspace/sdk/uber-apk-signer-1.3.0.jar --apks /workspace/signed",
            "chmod 755 /workspace/xb/build.sh",
            "zipalign -f 4 /workspace/in.apk /workspace/out.apk",
            "rm -rf /workspace/build",
            "cp /workspace/a.apk /workspace/b.apk",
            "mv /workspace/build/app-debug.apk /workspace/signed/",
            "pm grant com.example.test android.permission.CAMERA",
            "settings put global window_animation_scale 0.5",
            "appops set com.example.test VIBRATE allow",
            "ls -la /sdcard/Download",
            "dumpsys package io.github.mangi.eta | head -3",
            "git -C /workspace/eta-fork status --short",
            "cp /data/app/~~x/io.github.mangi.eta-1/base.apk /workspace/apk-out/",
        )
        val noisy = commands.filter { line ->
            val risk = ToolRiskPolicy.assess("terminal", JSONObject().put("command", line))
            risk != null && !risk.scoped
        }
        assertTrue("弹卡 ${noisy.size} 条，超过上限，先确认是不是误伤：$noisy", noisy.size <= 2)
    }
}

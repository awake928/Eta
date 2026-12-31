package io.github.mangi.eta.agent.terminal

import android.content.Context
import io.github.mangi.eta.agent.terminal.linux.LinuxAndroidBuildInstaller
import io.github.mangi.eta.agent.terminal.linux.LinuxApkAnalysisInstaller
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

internal object AndroidToolkit {
    val actions = listOf("status", "inspect", "resources", "decode", "decompile", "rebuild", "build", "sign", "verify", "align", "repair") + ToolkitExtras.actions

    fun execute(context: Context, env: TerminalExecutionContext, args: JSONObject, run: (String, JSONObject) -> String): String {
        val action = args.optString("action")
        fun result(ok: Boolean) = JSONObject().put("tool", "android_toolkit").put("action", action).put("ok", ok)
        if (!env.linuxReady) return result(false).put("error", "请在 Linux 环境设置安装 Debian 和常用工具").toString()
        if (action == "repair") {
            if (env.linuxEnvironment != TerminalEnvironment.DEBIAN) return result(false).put("error", "需要 Debian").toString()
            return runBlocking {
                val apk = LinuxApkAnalysisInstaller(context, LinuxDistribution.DEBIAN)
                val sdk = LinuxAndroidBuildInstaller(context, LinuxDistribution.DEBIAN)
                val first = apk.install()
                val second = if (apk.isReady()) sdk.install() else null
                result(apk.isReady() && sdk.isReady()).put("apk", first.toString()).put("sdk", second?.toString())
                    .put("next", "status").toString()
            }
        }
        val script = try { command(args) } catch (e: IllegalArgumentException) {
            return result(false).put("error", e.message).toString()
        }
        val job = action in setOf("build", "decode", "decompile", "rebuild", "sdk_install", "bundle_install", "bundle_apks", "extract_apks")
        val request = JSONObject().put("environment", "linux").put("cwd", "/workspace").put("command", script)
            .put("timeout_ms", if (job) 1800000 else 120000).put("action", if (job) "start" else "exec")
            .put("description", "Android toolkit: $action")
        val response = JSONObject(run(if (job) "terminal_job" else "terminal", request))
        if (job && response.has("job_id")) response.put("next", "terminal_job wait/read; check exit_code and output")
        if (response.has("exit_code") && response.optInt("exit_code", -1) != 0) response.put("ok", false)
        if (action == "status") {
            val tools = JSONObject()
            response.optString("stdout").lineSequence().filter { it.startsWith("tool:") }.forEach {
                tools.put(it.substringAfter(':').substringBefore('='), it.substringAfter('='))
            }
            response.put("components", tools)
        }
        return response.put("tool", "android_toolkit").put("action", action).toString()
    }

    internal fun command(args: JSONObject): String {
        val action = args.optString("action")
        require(action in actions && action != "repair") { "非法操作" }
        val variant = args.optString("variant", "debug")
        require(variant in listOf("debug", "release")) { "variant: debug/release" }
        val setup = """
            set -eu
            if [ -r /usr/local/share/android-tools/env.sh ]; then . /usr/local/share/android-tools/env.sh
            elif [ -r /etc/profile.d/eta-android.sh ]; then . /etc/profile.d/eta-android.sh; fi
            sdk=${'$'}{ANDROID_HOME:-/root/Android/Sdk}
            bt="${'$'}sdk/build-tools/36.0.0"
            export PATH="/usr/local/bin:${'$'}PATH:${'$'}bt"
            a=${'$'}(command -v aapt2x || command -v aapt2 || true)
            fail() { echo "${'$'}*" >&2; exit 2; }
        """.trimIndent() + "\n"
        if (action == "bundle_install") return setup + ToolkitExtras.setup + ToolkitExtras.installBundle
        if (action == "status") return setup + ToolkitExtras.setup + """
            if valid_bundle; then echo tool:bundletool=1.18.3; else echo tool:bundletool=missing; fi
            for t in android sdkmanager cmake ninja; do echo "tool:${'$'}t=${'$'}(command -v "${'$'}t" || echo missing)"; done
            ls -d "${'$'}sdk"/ndk/* 2>/dev/null || true
            for t in java javac jadx apktool smali baksmali aapt2x aapt2 apksigner zipalign keytool; do
              echo "tool:${'$'}t=${'$'}(command -v "${'$'}t" || echo missing)"
            done
            echo "tool:sdk=${'$'}sdk"
            echo "tool:gradle_home=${'$'}{GRADLE_USER_HOME:-${'$'}HOME/.gradle}"
            java -version 2>&1 || true
            apktool --version 2>&1 || true
            "${'$'}a" version 2>&1 || true
            apksigner version 2>&1 || true
            if zipalign -h 2>&1 | grep -q -- '-P'; then echo 'tool:alignment=zipalign'
            elif command -v javac >/dev/null; then echo 'tool:alignment=embedded-jdk-16k'
            else echo 'tool:alignment=unavailable'; fi
            ls -d "${'$'}sdk"/platforms/android-* "${'$'}sdk"/build-tools/* 2>/dev/null || true
        """.trimIndent()
        val path = args.optString(if (action in listOf("build", "sdk_check", "sdk_install")) "project" else "path")
        require(path.startsWith("/workspace/") && path.length <= 1024 && path.none { it.isISOControl() } &&
            path.split('/').none { it == ".." }) { "需要 /workspace 下的绝对路径，禁止 .." }
        val quoted = "'" + path.replace("'", "'\\''") + "'"
        val pre = setup + """
            p=${'$'}(realpath -e -- $quoted) || fail '输入不存在'
            case "${'$'}p" in /workspace/*) ;; *) fail '路径超出工作区';; esac
        """.trimIndent() + "\n"
        if (action == "sdk_check" || action == "sdk_install") return pre + ToolkitExtras.sdk(args)
        if (action == "build") return pre + """
            cd "${'$'}p"
            [ -f gradlew ] || fail '项目缺少 gradlew'
            set -- --max-workers=2 --console=plain
            if [ -x /workspace/bin/aapt2 ]; then set -- "${'$'}@" -Pandroid.aapt2FromMavenOverride=/workspace/bin/aapt2
            elif [ -x /usr/local/bin/aapt2 ]; then set -- "${'$'}@" -Pandroid.aapt2FromMavenOverride=/usr/local/bin/aapt2; fi
            buildlog=${'$'}(mktemp /workspace/eta-gradle.XXXXXXXX)
            echo "log=${'$'}buildlog"
            if sh ./gradlew "${'$'}@" assemble${variant.replaceFirstChar { it.uppercase() }} >"${'$'}buildlog" 2>&1; then
                tail -n 12 "${'$'}buildlog"
            else
                rc=${'$'}?
                p=${'$'}buildlog
                ${ToolkitExtras.diagnose}
                exit "${'$'}rc"
            fi
            find "${'$'}p" -type f -path '*/build/outputs/apk/*$variant/*.apk' -print
        """.trimIndent()
        val check = if (action == "rebuild") "[ -f \"${'$'}p/apktool.yml\" ] || fail '需要 Apktool 解包目录'\n" else
            "[ -f \"${'$'}p\" ] || fail '需要 APK 文件'\n"
        val out = "o=${'$'}(mktemp -d /workspace/eta-apk.XXXXXXXX)\necho \"output=${'$'}o\"\n"
        return pre + check + when (action) {
            "diagnose" -> ToolkitExtras.diagnose
            "release_sign" -> out + alignment() + ToolkitExtras.signing
            "bundle_check", "bundle_apks", "extract_apks" -> out + ToolkitExtras.setup + ToolkitExtras.bundle(action, args)
            "inspect" -> "\"${'$'}a\" dump badging \"${'$'}p\""
            "resources" -> "\"${'$'}a\" dump resources \"${'$'}p\""
            "verify" -> "apksigner verify --verbose --print-certs \"${'$'}p\""
            "decode" -> out + "apktool d -o \"${'$'}o/decoded\" \"${'$'}p\""
            "decompile" -> out + "jadx -j 2 -d \"${'$'}o/sources\" \"${'$'}p\""
            "rebuild" -> out + "apktool b \"${'$'}p\" -o \"${'$'}o/rebuilt.apk\""
            "align" -> out + alignment() + "echo 'unsigned: sign before installation'"
            "sign" -> out + alignment() + """
                p="${'$'}o/aligned.apk"
                ks="${'$'}HOME/.android/debug.keystore"
                if [ ! -f "${'$'}ks" ]; then
                    umask 077
                    mkdir -p "${'$'}HOME/.android"
                    keytool -genkeypair -keystore "${'$'}ks" -alias androiddebugkey -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Android,C=US'
                fi
                apksigner sign --ks "${'$'}ks" --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out "${'$'}o/debug-signed.apk" "${'$'}p"
                apksigner verify --verbose "${'$'}o/debug-signed.apk"
            """.trimIndent()
            else -> error("unsupported")
        }
    }

    private fun alignment(): String {
        val source = checkNotNull(AndroidToolkit::class.java.getResourceAsStream("/eta/EtaAlign.txt"))
            .bufferedReader().use { it.readText() }
        return """if zipalign -h 2>&1 | grep -q -- '-P'; then
    zipalign -P 16 4 "${'$'}p" "${'$'}o/aligned.apk"
    zipalign -c -P 16 4 "${'$'}o/aligned.apk"
else
    command -v javac >/dev/null || fail '需要 JDK 或支持 -P 的 zipalign'
    cat >"${'$'}o/EtaAlign.java" <<'ETA_ALIGN_SOURCE'
$source
ETA_ALIGN_SOURCE
    java "${'$'}o/EtaAlign.java" "${'$'}p" "${'$'}o/aligned.apk"
fi
echo "aligned=${'$'}o/aligned.apk"
"""
    }
}

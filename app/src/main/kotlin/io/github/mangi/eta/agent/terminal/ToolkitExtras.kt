package io.github.mangi.eta.agent.terminal

import org.json.JSONObject

internal object ToolkitExtras {
    val actions = listOf("bundle_install", "bundle_check", "bundle_apks", "extract_apks", "sdk_check", "sdk_install", "release_sign", "diagnose")
    private const val HASH = "a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29"
    val setup = """
        jar="${'$'}sdk/eta/bundletool-1.18.3.jar"
        valid_bundle() { [ -f "${'$'}jar" ] && echo "$HASH  ${'$'}jar" | sha256sum -c - >/dev/null 2>&1; }
    """.trimIndent() + "\n"
    val installBundle = """
        if ! valid_bundle; then
            mkdir -p "${'$'}sdk/eta"
            tmp=${'$'}(mktemp "${'$'}sdk/eta/bundle.XXXXXXXX")
            trap 'rm -f -- "${'$'}tmp"' EXIT
            curl --proto '=https' --proto-redir '=https' -fsSL --max-time 300 https://github.com/google/bundletool/releases/download/1.18.3/bundletool-all-1.18.3.jar -o "${'$'}tmp"
            echo "$HASH  ${'$'}tmp" | sha256sum -c -
            mv -T "${'$'}tmp" "${'$'}jar"
        fi
        java -jar "${'$'}jar" version
    """.trimIndent()

    fun bundle(action: String, args: JSONObject): String {
        val mode = args.optString("mode", "universal")
        require(mode == "default" || mode == "universal") { "mode: default/universal" }
        val pre = "valid_bundle || fail '先调用 bundle_install 安装或修复 Bundletool'\n"
        return pre + when (action) {
            "bundle_check" -> "java -jar \"${'$'}jar\" validate --bundle=\"${'$'}p\""
            "bundle_apks" -> """
                [ -x "${'$'}a" ] || fail 'AAPT2 不可用'
                java -jar "${'$'}jar" build-apks --bundle="${'$'}p" --output="${'$'}o/app.apks" --mode=$mode --aapt2="${'$'}a" --max-threads=2
                echo "apks=${'$'}o/app.apks"
                if [ '$mode' = universal ]; then unzip -p "${'$'}o/app.apks" universal.apk >"${'$'}o/universal.apk"; fi
            """.trimIndent()
            else -> {
                val api = args.optInt("api", 0)
                val density = args.optInt("density", 0)
                require(api in 21..99 && density in 72..1600) { "提取分包需要目标 API 和 density" }
                """
                    echo '{"supportedAbis":["arm64-v8a"],"supportedLocales":["zh-CN","en"],"screenDensity":$density,"sdkVersion":$api}' >"${'$'}o/device.json"
                    java -jar "${'$'}jar" extract-apks --apks="${'$'}p" --device-spec="${'$'}o/device.json" --output-dir="${'$'}o/splits"
                    find "${'$'}o/splits" -type f -name '*.apk'
                """.trimIndent()
            }
        }
    }

    fun sdk(args: JSONObject): String {
        val api = args.optString("api")
        val tools = args.optString("build_tools")
        require(api.isEmpty() || api.matches(Regex("[1-9][0-9]([.][0-9]{1,2})?"))) { "API 版本无效" }
        require(tools.isEmpty() || tools.matches(Regex("[0-9]{2}[.][0-9]{1,2}[.][0-9]{1,2}"))) { "Build Tools 版本无效" }
        val install = args.optString("action") == "sdk_install"
        require(!install || api.isNotEmpty() || tools.isNotEmpty()) { "先用 sdk_check，然后指定要安装的版本" }
        return """
            cd "${'$'}p"
            api='$api'; tools='$tools'
            for f in app/build.gradle.kts app/build.gradle build.gradle.kts build.gradle; do
                [ -f "${'$'}f" ] && [ ! -L "${'$'}f" ] || continue
                if [ -z "${'$'}api" ]; then
                    api=${'$'}(awk '/^[ \t]*compileSdk(Version)?[ \t=(]+[0-9]+/{match(${'$'}0,/[0-9]+/);print substr(${'$'}0,RSTART,RLENGTH);exit}
                    /compileSdk[ \t]*[{]/{block=1} block && /version *= *release\([0-9]+\)/ {match(${'$'}0,/[0-9]+/);v=substr(${'$'}0,RSTART,RLENGTH)}
                    block && /minorApiLevel *= *[0-9]+/{match(${'$'}0,/[0-9]+/);m="." substr(${'$'}0,RSTART,RLENGTH)} END{if(v)print v m}' "${'$'}f")
                fi
                if [ -z "${'$'}tools" ]; then tools=${'$'}(sed -nE "s/^[[:space:]]*buildToolsVersion[ =('\"]+([0-9]+[.][0-9]+[.][0-9]+).*/\1/p" "${'$'}f" | head -1); fi
            done
            echo "platform=${'$'}{api:-unresolved} build_tools=${'$'}{tools:-AGP-default}"
            set --
            if [ -n "${'$'}api" ] && [ ! -s "${'$'}sdk/platforms/android-${'$'}api/android.jar" ]; then set -- "${'$'}@" "platforms;android-${'$'}api"; fi
            if [ -n "${'$'}tools" ] && [ ! -f "${'$'}sdk/build-tools/${'$'}tools/source.properties" ]; then set -- "${'$'}@" "build-tools;${'$'}tools"; fi
            echo "missing=${'$'}*"
        """.trimIndent() + if (!install) "" else "\n" + """
            [ "${'$'}#" -gt 0 ] || exit 0
            set --
            if [ -n '$api' ] && [ ! -s "${'$'}sdk/platforms/android-$api/android.jar" ]; then set -- "${'$'}@" 'platforms;android-$api'; fi
            if [ -n '$tools' ] && [ ! -f "${'$'}sdk/build-tools/$tools/source.properties" ]; then set -- "${'$'}@" 'build-tools;$tools'; fi
            [ "${'$'}#" -gt 0 ] || exit 0
            if command -v android >/dev/null; then yes | android --no-metrics sdk install "${'$'}@"
            elif command -v sdkmanager >/dev/null; then yes | sdkmanager --sdk_root="${'$'}sdk" "${'$'}@"
            else fail '缺少 Android CLI/sdkmanager，现有 SDK 未修改'; fi
            [ -z '$api' ] || [ -s "${'$'}sdk/platforms/android-$api/android.jar" ] || fail 'SDK 校验失败'
            [ -z '$tools' ] || [ -f "${'$'}sdk/build-tools/$tools/source.properties" ] || fail 'Build Tools 校验失败'
        """.trimIndent()
    }

    val signing = """
        pkg=${'$'}("${'$'}a" dump badging "${'$'}p" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -1)
        case "${'$'}pkg" in ''|.*|*[!a-zA-Z0-9_.]*) fail '应用 ID 无效';; esac
        profile="${'$'}HOME/.config/eta/signing/${'$'}pkg"
        [ -d "${'$'}profile" ] && [ "${'$'}(stat -c %a "${'$'}profile")" = 700 ] || fail "缺少独立签名配置或权限不是 700：${'$'}pkg"
        for f in release.jks alias store.pass key.pass; do
            [ -f "${'$'}profile/${'$'}f" ] && [ ! -L "${'$'}profile/${'$'}f" ] || fail '签名配置不完整'
        done
        apksigner sign --ks "${'$'}profile/release.jks" --ks-key-alias "${'$'}(head -1 "${'$'}profile/alias")" --ks-pass "file:${'$'}profile/store.pass" --key-pass "file:${'$'}profile/key.pass" --out "${'$'}o/release.apk" "${'$'}o/aligned.apk"
        apksigner verify --verbose --print-certs "${'$'}o/release.apk"
    """.trimIndent()

    val diagnose = """
        log=${'$'}(mktemp)
        trap 'rm -f -- "${'$'}log"' EXIT
        tail -c 262144 "${'$'}p" >"${'$'}log"
        if grep -Eqi 'SDK location not found|Failed to find target|failed to find Build Tools|platforms;android-' "${'$'}log"; then echo 'SDK: 运行 sdk_check 核对平台和 Build Tools'
        elif grep -Eqi 'Unsupported class file|requires Java|JAVA_HOME|No matching toolchains' "${'$'}log"; then echo 'JDK: 对照 Gradle 和 AGP 所需 JDK'
        elif grep -Eqi 'AAPT2|resource linking failed|resource compilation failed' "${'$'}log"; then echo 'RES: 检查资源引用和 ARM64 AAPT2 入口'
        elif grep -Eqi 'outofmemory|heap space|daemon disappeared' "${'$'}log"; then echo 'MEM: 减少 workers 并检查可用内存'
        elif grep -Eqi 'Could not resolve|Could not GET|offline mode|UnknownHost' "${'$'}log"; then echo 'DEPS: 核对缓存、仓库和网络'
        elif grep -Eqi 'keystore|signingconfig' "${'$'}log"; then echo 'SIGN: 核对签名配置，不要输出口令'
        else echo 'UNKNOWN: 未识别常见错误，检查首个失败任务'; fi
    """.trimIndent()
}

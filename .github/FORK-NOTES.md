# 本 fork 的构建说明（awake928/Eta）

上游是 `Mangi-11/Eta`。本文件记录 fork 对上游构建流程的偏离，避免以后同步上游时重新踩坑。

## 唯一使用的构建入口

`build-debug.yml`（名字「自建 APK（Release）」，`workflow_dispatch`），未被 push 触发，必须手动派发：

```bash
curl -X POST \
  -H "Authorization: Bearer $GH_TOKEN" \
  -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/awake928/Eta/actions/workflows/build-debug.yml/dispatches" \
  -d '{"ref":"main","inputs":{"build_metadata":"","publish_release":true}}'
```

inputs 说明：

- `build_metadata`：版本名附加标记，留空则不带
- `publish_release`：挂到 `custom-release` release，拿免登录直链，默认 true

只出 Release APK（R8 + 资源裁剪，固定签名 `ETA_KEYSTORE_BASE64`，可覆盖安装）。Debug 构建 job 已删除：debug 包 37 MB、未混淆、签名随机，只能卸载重装，实际装机用不到。

## 对上游文件的偏离

### `android-release.yml`（上游文件，4 处改动）

1. `on:` 去掉 `push: branches: [main]`，只保留 `tags: ["v*"]` 与 `workflow_dispatch`。
   原因：每次 push main 都会派生一条必然失败的 run（fork 没有上游的 Release Secrets，且既有单测本身就是红的），实测 73 次 push run 里 47 取消 / 26 失败 / 0 成功。
2. 删除 `verify` job（`lintDebug` + `testDebugUnitTest`）。自用 fork 不需要每次 push 都重跑全量单测。
3. 「还原发布证书」改为 `id: keystore`，缺 Secrets 时输出 `signed=false` 并 `exit 0`（warning 而非 error），构建步骤按 `signed` 只跑 `assembleDebug`；Release 校验与上传也只在 `signed=true` 时执行。
4. `draft-release` 的 `needs` 从 `[verify, build-apks]` 改为 `[build-apks]`。

同步上游时若嫌麻烦，可直接取上游版本再重放这 4 条：

```bash
git checkout upstream/main -- .github/workflows/android-release.yml
```

### `build-debug.yml`（自建文件，上游没有）

在 `build-debug.yml` 的基础上删掉了 Debug job 与对应开关，现在只有 `build-release` 一个 job。

### `.github/actions/setup-build/action.yml`（上游文件，1 处改动）

关掉 `gradle/actions/setup-gradle` 自带的 basic 缓存（`cache-disabled: true`），改为显式 `actions/cache` 缓存 `~/.gradle/caches` 与 `~/.gradle/wrapper`，key 用固定文件清单的 hash。

原因：basic 缓存每次构建生成不同 key，实测堆了 11 份 `setup-java-Linux-x64-gradle-<hash>`、合计 8.5 GB 且从未命中，逼近 10 GB 配额。改后连续两次构建验证：第一次 restore-keys 命中旧份，第二次主 key 命中（日志 `Cache hit occurred on the primary key …`），Gradle 阶段 15 秒。

注意 key 里不要用 `**/*.gradle*` 通配：会扫到构建产物，同一套依赖在两次构建间算出不同 hash。

### 已删除

- `build-release.yml`：从未运行过，与 release job 完全重复。
- `pr-check.yml`：只在 `pull_request` 触发，累计 0 次运行，功能与 `unit-tests.yml` 重叠。删除后若仓库规则集引用了它的 job 名「Lint / Test / Debug Build」，需要在仓库设置里同步移除该必需检查。

## 追上游更新

```bash
cd /data/local/tmp/eta/eta-fork
git fetch upstream main          # upstream 已配置为 https://github.com/Mangi-11/Eta.git
git log --oneline HEAD..upstream/main | head -30
git merge upstream/main
```

冲突处理原则：

- 我们的自有改动集中在 confirm 卡片（21 个文件）与 workflow 上，上游重构（例如移除搜索建议 WebView）若动了同一处，优先取上游实现再补我们的功能，不要整块保留旧实现。
- `android-release.yml` 冲突按上面 4 条重放。
- 合并后必须走一次 `build-debug.yml` 派发验证，确认能出包再装机。

## 已知的既有失败（与出包无关）

`unit-tests.yml`（**只手动派发**，跑 lint + 全量单测）与出包链路无关，红了不影响 APK。
之前它挂 `push: branches: [main]`，每次推送都派生一条必然失败的 run，还会发失败邮件；
加上基线里 6 条语音面板时序用例长期 flaky，红 run 一多就没人看了，所以改成只手动跑。
历史失败两类：

- 断言过期：`AgentPromptBuilderTest` 里 26 条「系统提示必须包含某句原文」的断言，改提示词就会失配。已修 `:141`（改为断言记忆章节按 `enabled` 门控）。
- flaky：`AgentAppStateConversationLoadingTest:145`（`repeatedPrefetchRequestsLoadOnlyOnePage`），10 次并发预取后断言消息数正好 256，对时序敏感，偶发失败。

改提示词后记得同步 `AgentPromptBuilderTest` 的 contains 断言。

单测总数和失败条数每次都在变，不写死在这里。要看当前基线：

```
# run_id 从 /actions/runs 拿，job_id 从 /actions/runs/{run_id}/jobs 拿
curl -sL -H "Authorization: Bearer $GH_TOKEN" \
  "https://api.github.com/repos/awake928/Eta/actions/jobs/<job_id>/logs" \
  | grep -E "tests completed|FAILED" | tail -20
```

判断标准是「失败集合里有没有 `ToolRiskPolicyTest`」这类本次改动相关的用例，而不是总数是否为零。

## 2026-11-30 同步快照

- 分叉点 `26e98351`（2026-11-25），上游领先 72 个提交，重叠文件只有 `AgentModelClient.kt` 与 `AgentModelClientLoopTest.kt`。
- Actions 缓存从 21 份 9487.7 MB 清理到 4 份 1064 MB，主 key `gradle-deps-Linux-b08b5800…` 已验证可命中。

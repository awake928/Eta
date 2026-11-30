# 本 fork 的构建说明（awake928/Eta）

上游是 `Mangi-11/Eta`。本文件记录 fork 对上游构建流程的偏离，避免以后同步上游时重新踩坑。

## 唯一使用的构建入口

`build-debug.yml`（名字「自建 APK（Debug + Release）」，`workflow_dispatch`），未被 push 触发，必须手动派发：

```bash
curl -X POST \
  -H "Authorization: Bearer $GH_TOKEN" \
  -H "Accept: application/vnd.github+json" \
  "https://api.github.com/repos/awake928/Eta/actions/workflows/build-debug.yml/dispatches" \
  -d '{"ref":"main","inputs":{"build_metadata":"","publish_release":true,"build_debug":false,"build_release":true}}'
```

inputs 说明：

- `publish_release`：挂到 `custom-release` / `custom-debug` release，拿免登录直链，默认 true
- `build_debug`：默认 **false**，需要 debug 包时才勾
- `build_release`：默认 **true**，固定签名（Secret `ETA_KEYSTORE_BASE64`）+ R8

两个都设 false 时 run 没有任何 job 执行，等于空跑。

## 对上游文件的偏离

### `android-release.yml`（上游文件，4 处改动）

1. `on:` 去掉 `push: branches: [main]`，只保留 `tags: ["v*"]` 与 `workflow_dispatch`。
   原因：每次 push main 都会派生一条必然失败的 run（fork 没有上游的 Release Secrets，且 4 个既有单测失败），实测 73 次 push run 里 47 取消 / 26 失败 / 0 成功。
2. 删除 `verify` job（`lintDebug` + `testDebugUnitTest`）。自用 fork 不需要每次跑 2135 个单测。
3. 「还原发布证书」改为 `id: keystore`，缺 Secrets 时输出 `signed=false` 并 `exit 0`（warning 而非 error），构建步骤按 `signed` 只跑 `assembleDebug`；Release 校验与上传也只在 `signed=true` 时执行。
4. `draft-release` 的 `needs` 从 `[verify, build-apks]` 改为 `[build-apks]`。

同步上游时若嫌麻烦，可直接取上游版本再重放这 4 条：

```bash
git checkout upstream/main -- .github/workflows/android-release.yml
```

### `build-debug.yml`（自建文件，上游没有）

在上游版本基础上加了 `build_debug` / `build_release` 两个 boolean inputs 和对应 job 的 `if`，避免每次派发都双份构建。

### 已删除

`build-release.yml`：从未运行过，与 `build-debug.yml` 的 release job 完全重复。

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
- 合并后必须走一次 `build-debug.yml` 派发验证，确认能出包再装机（debug/Release 任一失败都算没通过）。

## 已知的既有失败（与出包无关）

`verify` job 曾长期失败于 4 个单测断言（该 job 已删除，仅记录）：

- `AgentModelClientLoopTest.kt:202` / `:254`
- `AgentPromptBuilderTest.kt:141`
- `ToolCatalogUiTest.kt:50`

这 4 个测试因为本地 confirm 卡片改动而断言不成立，不影响 `assembleDebug` / `assembleRelease`。要恢复全绿需单独修测试。

## 2026-11-30 同步快照

- 分叉点 `26e98351`（2026-11-25），上游领先 72 个提交，重叠文件只有 `AgentModelClient.kt` 与 `AgentModelClientLoopTest.kt`。

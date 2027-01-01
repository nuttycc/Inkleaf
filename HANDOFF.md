# Inkleaf · KiteJS 插件运行时交接

## 1. 当前总目标与验收标准

让现有书源插件在不依赖 WebView `MESSAGE_PORTS` 的情况下通过 KiteJS 运行；验收要求 Debug APK 构建成功并包含 QuickJS 原生库，原问题设备无需升级 WebView 即可激活、浏览和阅读，且能验证每源独立进程、同源顶层 RPC 串行、调用内 4 路 HTTP、跨源并行、最多 3 个活跃实例，以及取消后安全复用、超时或进程死亡后按需重建且不重放请求。

## 2. 已完成改动清单

迁移已获授权并实施。基线 `cf5a2e3`，分支 `main`；`53cd7b5` 调整 RPC 与取消，`0d25422` 引入隔离服务，`9c45e72` 切换主进程和 JS 桥，`d38df97` 删除旧引擎，`ba77aa9` 更新文档。以下为 `git diff --name-status cf5a2e3 ba77aa9` 的全部 23 个路径；本次交接仅重写 `HANDOFF.md`。

| 状态 | 仓库相对路径 | 关键符号与变更 |
| --- | --- | --- |
| 修改 | `gradle/libs.versions.toml` | `kitejs`、`kitejs-quickjs` 固定为 `io.github.yuroyami:kitejs-quickjs:0.9.1`，移除 `androidx-javascriptengine`。 |
| 修改 | `app/build.gradle.kts` | `buildFeatures.aidl = true`，引入 `libs.kitejs.quickjs`，移除旧引擎依赖。 |
| 修改 | `app/src/main/AndroidManifest.xml` | 声明唯一的 `.plugin.PluginRuntimeService`，`exported=false`、`isolatedProcess=true`、`process=:plugin`。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/InkleafApplication.kt` | `applicationScope` 延迟创建；`onCreate` 在 `Process.isIsolated()` 时跳过诊断、缓存清理和 Room 预热。 |
| 新增 | `app/src/main/aidl/com/exio/inkleaf/plugin/IPluginRuntime.aidl` | 单向 Binder 接口 `connect` 传入两个管道 FD，`stop` 请求停止实例。 |
| 新增 | `app/src/main/java/com/exio/inkleaf/plugin/PluginPipes.kt` | `connect`、`read`、`writeLoop`、`sendRequest`、`sendScript`：两条单向管道传输 UTF-8 帧，分别校验脚本与 RPC 大小；`COMPLETE`、`FAILED` 标识完成和失败。 |
| 新增 | `app/src/main/java/com/exio/inkleaf/plugin/PluginRuntimeService.kt` | `runEngine`、`dispatch`、`startTurn`、`stopRuntime`：专用 JS 线程创建、调用和关闭引擎；绝对期限、`interruptWhen` 与独立于 JS 线程的 `watchdog` 处理超时。 |
| 新增 | `app/src/main/java/com/exio/inkleaf/plugin/KiteJsPluginRuntime.kt` | `start`、`bind`、`attach`、`fail`、`close`：主进程核对清单和版本，用唯一实例名调用 `bindIsolatedService`；每次绑定独享 RPC 客户端、Host 和读写任务，断连即失效。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/plugin/PluginRuntime.kt` | `PluginRuntime.start/failure`、`PluginRuntimeManager.acquire/withRuntime/retireLocked`：移除共享 Sandbox，按源排队、锁外启动和预热、淘汰最久未用的空闲实例；按对象身份回收，激活失败回滚。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/plugin/PluginRuntimePolicy.kt` | `MAX_PLUGIN_CONCURRENCY=1`、`MAX_MAIN_SCRIPT_BYTES=8 MiB`、`CANCEL_GRACE_MS=500`；保留 3 个实例、每源 4 路和全局 8 路 HTTP、1 MiB RPC、32 MiB 引擎预算与 10/30/60 秒期限。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/plugin/PluginPackageValidator.kt` | `maxMainScriptBytes` 与传输层共用 `PluginRuntimePolicy.MAX_MAIN_SCRIPT_BYTES`。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/plugin/PluginPackageStore.kt` | `recordFatalFailure(expectedVersion)` 校验活动版本，防止旧实例故障记到新版。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/plugin/PluginBootstrap.kt` | `script` 生成工厂闭包；`finishRegistration` 校验注册，`receive` 分发回包并报告完成，`hostCall` 传播取消并允许清理用的 `http.close`。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/plugin/PluginRpc.kt` | `PluginRpcTransport.sendRequest` 传递期限；`PluginRpcClient.call/awaitIdle/cancelAndDrain/onMessage/failAll` 跟踪唯一顶层调用和并发 Host 任务，核对完成帧，处理取消及断连。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/plugin/PluginHostApi.kt` | `PluginHostSession.httpRequest/executeHttp` 先取每源名额，再取全局名额，取消 OkHttp 并等回调收尾或连接关闭；`withBodyCleanup` 清除本次取消遗留的正文句柄，`persistIfOpen` 阻止旧 Cookie、KV 写回。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/ui/SourceDetailScreen.kt` | `SourceIdentityCard` 的未激活提示保留重装和导入指引，删除更新 WebView 的建议。 |
| 修改 | `app/src/main/java/com/exio/inkleaf/ui/SourceInstallCoordinator.kt` | `sourceFailureReason` 改为运行环境启动失败提示，保留 `updateAll` 遇到运行环境不可用时的停止与汇总逻辑。 |
| 修改 | `app/src/debug/AndroidManifest.xml` | 删除 `JS_DIAGNOSTIC` 和旧引擎 Activity，保留 `PluginDiagnosticActivity`。 |
| 删除 | `app/src/debug/java/com/exio/inkleaf/debug/JavaScriptEngineDiagnosticActivity.kt` | 删除 `JavaScriptEngineDiagnosticActivity` 及旧手动检查入口。 |
| 删除 | `app/src/debug/java/com/exio/inkleaf/debug/JavaScriptEngineDiagnosticRunner.kt` | 删除 `JavaScriptEngineDiagnosticRunner` 的 WebView 能力、终止和堆限制探针。 |
| 修改 | `STATE-MACHINES.md` | 更新书源运行时、隔离服务、RPC 和 Host 的状态流转。 |
| 修改 | `UI-ISSUES.md` | `UI-015` 保留旧设备证据，补充迁移后重新激活、阅读及失败提示的复核条件。 |
| 修改 | `HANDOFF.md` | 原启动提示见 `cf5a2e3`，本版记录实际交付、验证边界及下一次构建任务。 |

## 3. 已运行验证与真实结果

以下为静态核对，迁移代码版本 `ba77aa9`。本轮没有启动 Gradle、设备、测试或基准。

| 已执行命令 | 真实结果 |
| --- | --- |
| `git log -6 --oneline`、`git diff --name-status cf5a2e3 ba77aa9` | 确认基线之后有 5 个迁移提交，共 23 个路径：新增 4、修改 17、删除 2。 |
| `git diff --check cf5a2e3 ba77aa9` | 退出码 0，无输出，未发现补丁空白错误。 |
| `git grep`（完整命令见下） | 退出码 1，无输出；在 `app`、`gradle` 中无旧引擎引用，符合预期。 |
| `Select-Xml`（完整命令见下） | 两份源清单可解析；列出 `.MainActivity`、非导出隔离 `.plugin.PluginRuntimeService` 和通用 `PluginDiagnosticActivity`。尚未检查构建后的合并清单。 |
| `android docs search "bindIsolatedService"`、`android docs fetch kb://android/guide/topics/manifest/service-element` | 核对隔离服务权限边界；另查本机 SDK `android-37.2/data/api-versions.xml`，`bindIsolatedService` 自 API 29 可用，`Process.isIsolated()` 自 API 28 可用，项目 minSdk 29。 |

```powershell
git grep -n -i -E 'javascriptengine|javascriptsandbox|webview|JS_DIAGNOSTIC|MESSAGE_PORTS|MessagePort|getNamedPort' ba77aa9 -- app gradle
Select-Xml -Path app/src/main/AndroidManifest.xml,app/src/debug/AndroidManifest.xml -XPath '/manifest/application/service | /manifest/application/activity' | ForEach-Object { $_.Node.OuterXml.Split('>')[0] }
```

**失败与证据边界**：本次重写前 `git status --short --branch` 显示 ` D HANDOFF.md`，读取原样报错 `File not found: HANDOFF.md`，已按要求重新创建。旧设备 WebView `130.0.6723.108` 缺少 `JS_FEATURE_MESSAGE_PORTS`，旧版详情曾报 `Plugin has no active version`（`UI-015`）；迁移后尚未在该设备复核。当前没有构建或运行时失败日志可摘录，依赖解析、AIDL/Kotlin 编译、JNI 打包与装载、隔离 UID 终止、进程内存及书源兼容性均未验证。

## 4. 未完成事项与下一步第一条指令

**下一会话第一项任务：验证 KiteJS 迁移后的 Debug 构建和 APK 原生库打包，修复本次迁移造成的构建问题。** 文档本身不构成编译授权；仅当用户在新消息中明确要求构建时执行第 2 步。

1. 先读根目录 `HANDOFF.md`、`AGENTS.md`，执行 `git status --short --branch` 和 `git log -6 --oneline`，确认起点与并行改动；保留用户修改，不重新选型。
2. 获明确构建授权后，在仓库根目录用 PowerShell 执行 `.\gradlew.bat :app:assembleDebug --stacktrace`。从首个失败任务及根因定位，优先检查依赖解析、AIDL、Kotlin 和 JNI 打包；只修复迁移引入的问题并重跑同一命令。若环境阻塞，保留失败任务、首条原样报错和根因，不宣称构建通过。
3. 以 Gradle 退出码 0 且输出 `BUILD SUCCESSFUL` 为构建通过条件；用以下 PowerShell 命令从本次构建的元数据定位 APK，逐一核对目标 ABI 的 `libkitejs_quickjs.so`，记录 APK 路径和库条目，再执行 `git diff --check`。实机激活、并发、取消、超时、重建与内存观察另行安排，构建成功不能证明这些行为。

```powershell
$dir = 'app/build/outputs/apk/debug'
$outputs = Get-Content -Raw (Join-Path $dir 'output-metadata.json') | ConvertFrom-Json
foreach ($item in $outputs.elements) {
    $apk = Join-Path $dir $item.outputFile
    $apk
    jar tf $apk | Select-String '^lib/[^/]+/libkitejs_quickjs\.so$'
}
```

## 5. 关键约束与已排雷结论

- 中文沟通，工具查询用英文。遵守根目录 `AGENTS.md`：未经用户明确要求不执行 Gradle 编译；不写、不运行单元测试、仪器测试或其他测试文件；不跑基准，不开子代理；按 Conventional Commits 小批提交。按需读源码，留意 `session_monitor`，约 60% 上下文时评估余量。
- 选型与并发已定：每个活跃书源独立隔离进程、单引擎、单 JS 线程；同源 1 个顶层 RPC，调用内 4 路 HTTP，不同源并行。保留 `manifest.json`、`main.js`、`inkleaf.register`、`context.signal`、`ready`、原 JSON 消息和分块正文读取；不改现有插件包。插件身份由绑定决定，网络、Cookie、KV、Settings、包校验和 Host 方法校验留在主进程。改变契约、安全边界或用户体验前先与用户确认。
- 已有失败证据：旧 AndroidX 引擎在缺少消息端口能力的 WebView 上先于脚本执行失败。更换书源下载地址无法补齐该系统能力；不要恢复旧门槛或要求用户升级 WebView。大脚本走 FD 管道，Binder 仅负责连接和控制。
- 已从本机 `$env:TEMP/repos-research/KiteJS` 的 `v0.9.1` 源码核对 `QuickJsKiteJs.guarded` 与 `QuickJsFunction.callOn`：最外层调用重置指令预算并排空可运行微任务。单次指令预算无法覆盖跨多次 Host 回包的总时长；阻塞 JS 线程等待 Promise 会妨碍回包推进。沿用绝对期限，所有引擎句柄在创建线程使用和释放。32 MiB 是引擎分配限制，整进程占用另测。
- 排队取消只移除等待者；执行中先传播取消并保留 `http.close`。500 ms 协作宽限期是实施时选定的初值，尚无设备数据。只有 JS 已结束且旧 Host 任务收尾后才可复用；强制中断会丢弃待执行微任务，超时、无法确认停止或进程死亡时废弃该实例，禁止自动重试有副作用的请求。
- 后续实机参照 `plugin-sources/` 的 copycomic、zaimanhua、picacg、jmcomic、wnacg。重点看 `plugin-sources/picacg/src/main.js` 的四路分页，以及 `plugin-sources/shared/runtime.js`、`plugin-sources/copycomic/src/main.js` 的取消后清理；目前仅做了源码核对。

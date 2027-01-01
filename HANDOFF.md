# Inkleaf · KiteJS 插件运行时迁移

本轮代码迁移已获用户授权并实施，原始交接见 `cf5a2e3`。插件运行时已切到 KiteJS，保留现有插件包、Host API 和业务调用方式。当前只完成静态核对，尚未编译、运行测试或在设备验证。

后续先读 `AGENTS.md`，检查 `git status` 和用户本次要求。遇到需要改变插件契约、安全边界或用户体验的取舍，再用选项说明建议和代价。

## 已定方案

- **每个活跃插件一个隔离进程、一个引擎、一条 JS 线程。** 用单个非导出 `android:isolatedProcess="true"` Service 声明，通过 `bindIsolatedService` 绑定不同实例（minSdk 29）。沿用最多 3 个活跃实例和空闲淘汰机制。隔离进程跳过 `InkleafApplication` 中的诊断、缓存清理、Room 预热等主进程工作。
- **每插件同时执行 1 个顶层 RPC，单次调用内仍允许 4 个并发 HTTP。** 这是对原来 2 个顶层 RPC 的有意调整。同书源请求可以排队，不同书源继续并行。等待 Host 时让出 JS 线程，保证 `Promise.all` 和 Host 回包能推进。
- **主进程持有权限与资源。** 复用 `PluginRuntimeManager`、`PluginRpcClient`、`PluginHostSession`，继续由主进程校验插件包和 Host 方法，处理 OkHttp、Cookie、KV、Settings。插件身份由连接确定。保留 `manifest.json`、`main.js`、`inkleaf.register`、`context.signal` 和现有 JSON 消息。

## 已实施的路径

1. `53cd7b5`：`PluginRpcClient` 以一次顶层调用为单位跟踪 Host 任务。取消后等待调用结束及关联 OkHttp 回调收尾；500 ms 内无法确认则废弃连接，用户取消本身不计入插件健康失败。
2. `0d25422`：`IPluginRuntime.aidl` 传递两条单向管道的 FD。`PluginPipes` 帧头包含 64 位标记和 32 位字节长度，正文为 UTF-8；`main.js` 原文上限 8 MiB，普通 RPC 上限 1 MiB。`PluginRuntimeService` 在专用线程创建、使用并关闭引擎。
3. `9c45e72`：`PluginRuntimeManager` 按书源预留和回收实例。主进程 `KiteJsPluginRuntime` 每次绑定使用新实例名、读写任务和 RPC 客户端。`PluginBootstrap` 保留注册校验、`ready` 和生成的 Host 目录；出站由 Kotlin 绑定函数入队，入站通过 `JsFunction` 传入 JSON 字符串。
4. `d38df97`：移除 AndroidX 引擎、WebView 能力检查、旧引擎诊断入口和更新 WebView 的提示。通用 `PluginDiagnosticActivity` 仍保留。状态流转见 `STATE-MACHINES.md`，旧设备复核见 `UI-ISSUES.md` 的 UI-015。

## 最容易漏掉的行为

**取消后，确认前一次调用结束且旧任务清理完毕，才能复用引擎。** 排队时取消只移除等待者；执行中先传播 `AbortSignal`，取消对应 Host 任务与 OkHttp 请求。超时、强制中断、无法确认停止或进程死亡时，废弃该实例、释放资源，下一次调用重建。避免旧回调误伤新实例，不自动重试有副作用的请求。

KiteJS 的指令预算按最外层引擎调用重置，强制停止会丢弃整个运行时的待执行微任务。主进程按 `PluginRuntimePolicy.kt` 执行 10/30/60 秒期限，隔离端跨 Host 回包复用同一绝对期限，使用 `interruptWhen` 和独立于 JS 线程的超时处理。32 MiB 只限制引擎分配。隔离 UID 下的实际终止行为、整进程内存、设备兼容性及四路分页仍需实测。

## 现成资料与交付

- 依赖基线：`io.github.yuroyami:kitejs-quickjs:0.9.1`，内含 QuickJS-ng 0.19.0。本机已有 `$env:TEMP/repos-research/KiteJS`，按 `v0.9.1` 查 `QuickJsKiteJs.kt` 的 `guarded`、`QuickJsHandles.kt` 的 `QuickJsFunction` 和 `quickjs.c` 的 `JS_KiteDiscardPendingJobs`。按需查证，避免重新通读上游。
- 兼容性参照：`plugin-sources/` 下的 copycomic、zaimanhua、picacg、jmcomic、wnacg。重点看 `picacg/src/main.js` 的四路分页，以及 `shared/runtime.js` 和 `copycomic/src/main.js` 中取消后仍需执行的 `http.close`。
- 用中文沟通，工具查询用英文。不启动子代理；不写或运行测试，未经明确要求不编译、不跑基准。保留用户并行修改，按 Conventional Commits 小批提交。交付时说明实际改动、依据和仍待验证的行为。
- 前序会话曾触及 250K 上下文上限。用 `session_monitor` 定期检查余量，按符号读取必要片段；约 60% 时评估剩余工作，必要时提前整理已完成事项、用户选择和下一步。

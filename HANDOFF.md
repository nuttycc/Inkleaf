# Inkleaf · KiteJS 插件运行时迁移

请接手 Inkleaf 的插件运行时迁移。目标是让书源插件摆脱 WebView `MESSAGE_PORTS` 的版本门槛，同时保留现有插件包、Host API 和业务调用方式。用户已选定 KiteJS 并认可下方精简方案。选型和静态调研已完成，迁移代码尚未开始。

先读 `AGENTS.md`，检查 `git status` 和当前实现。若启动消息尚未明确授权实施，只需向用户确认是否开始改代码。获准后直接推进，工程细节自行判断；遇到需要改变插件契约、安全边界或用户体验的取舍，再用选项说明建议和代价。

## 已定方案

- **每个活跃插件一个隔离进程、一个引擎、一条 JS 线程。** 用单个非导出 `android:isolatedProcess="true"` Service 声明，通过 `bindIsolatedService` 绑定不同实例（minSdk 29）。沿用最多 3 个活跃实例和空闲淘汰机制。隔离进程跳过 `InkleafApplication` 中的诊断、缓存清理、Room 预热等主进程工作。
- **每插件同时执行 1 个顶层 RPC，单次调用内仍允许 4 个并发 HTTP。** 这是对原来 2 个顶层 RPC 的有意调整。同书源请求可以排队，不同书源继续并行。等待 Host 时让出 JS 线程，保证 `Promise.all` 和 Host 回包能推进。
- **主进程持有权限与资源。** 复用 `PluginRuntimeManager`、`PluginRpcClient`、`PluginHostSession`，继续由主进程校验插件包和 Host 方法，处理 OkHttp、Cookie、KV、Settings。插件身份由连接确定。保留 `manifest.json`、`main.js`、`inkleaf.register`、`context.signal` 和现有 JSON 消息。

## 建议实现路径

1. 从 `app/src/main/java/com/exio/inkleaf/plugin/PluginRuntime.kt` 入手。已有 `PluginRuntime` 接口，先解除 Manager 对 `AndroidJavaScriptPluginRuntime` 和共享 Sandbox 的具体依赖。主进程的 `KiteJsPluginRuntime` 管连接，隔离端的 `PluginRuntimeService` 管引擎、专用线程和执行期限。尽量复用已有状态机。
2. 在 `PluginRpcTransport.send(String)` 处替换传输。建议 Binder 负责建连、传 FD 和感知死亡，双向管道传带长度的 UTF-8 消息。`main.js` 原文上限 8 MiB，普通 RPC 上限 1 MiB，分别校验；保留现有 HTTP body handle 分块读取。让每次连接拥有独立的读写任务和 RPC 客户端，旧连接回包不能进入新实例。
3. 在 `PluginBootstrap.kt` 替换 `android.getNamedPort`：出站消息由 Kotlin 绑定函数入队，入站通过持有的 `JsFunction` 传入 JSON 字符串。引擎和句柄只在创建线程使用和释放。保留注册校验、`ready`、Promise 分发和 `PluginHostMethods.kt` 生成的 Host 目录。
4. 完成取消、回收和恢复，最后清理 AndroidX 引擎依赖、WebView 能力检查和相关诊断入口。同步实际受影响的项目文档。

## 最容易漏掉的行为

**取消后，确认前一次调用结束且旧任务清理完毕，才能复用引擎。** 排队时取消只移除等待者；执行中先传播 `AbortSignal`，取消对应 Host 任务与 OkHttp 请求。超时、强制中断、无法确认停止或进程死亡时，废弃该实例、释放资源，下一次调用重建。避免旧回调误伤新实例，不自动重试有副作用的请求。

KiteJS 的指令预算按最外层引擎调用重置，强制停止会丢弃整个运行时的待执行微任务。保留 `PluginRuntimePolicy.kt` 的 10/30/60 秒期限和 32 MiB 引擎预算；阻塞 JS 线程时仍须能触发超时处理。隔离 UID 下的实际终止行为、整进程内存和设备兼容性尚未实测。

## 现成资料与交付

- 依赖基线：`io.github.yuroyami:kitejs-quickjs:0.9.1`，内含 QuickJS-ng 0.19.0。本机已有 `$env:TEMP/repos-research/KiteJS`，按 `v0.9.1` 查 `QuickJsKiteJs.kt` 的 `guarded`、`QuickJsHandles.kt` 的 `QuickJsFunction` 和 `quickjs.c` 的 `JS_KiteDiscardPendingJobs`。按需查证，避免重新通读上游。
- 兼容性参照：`plugin-sources/` 下的 copycomic、zaimanhua、picacg、jmcomic、wnacg。重点看 `picacg/src/main.js` 的四路分页，以及 `shared/runtime.js` 和 `copycomic/src/main.js` 中取消后仍需执行的 `http.close`。
- 用中文沟通，工具查询用英文。不启动子代理；不写或运行测试，未经明确要求不编译、不跑基准。保留用户并行修改，按 Conventional Commits 小批提交。交付时说明实际改动、依据和仍待验证的行为。
- 前序会话曾触及 250K 上下文上限。用 `session_monitor` 定期检查余量，按符号读取必要片段；约 60% 时评估剩余工作，必要时提前整理已完成事项、用户选择和下一步。

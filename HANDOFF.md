# Inkleaf Android · 源仓库 UX 交接（2027-01-01）

## 1. 当前总目标与验收标准

让读者从无源的「发现」一次点击进入自动加载的源仓库，并在 Debug 构建成功、获准设备实测确认缓存与切仓安全、安装与更新可追踪、部分失败能逐源恢复、详情和返回来路正确且文件/URL 导入未退化后通过验收。

## 2. 已完成改动清单

仓库 `D:\uprivate\building\android-apps\Inkleaf`，分支 `main`。走查基线 `ea6b049`（当时的应用代码 `3ce38d4`）。本轮应用和走查文档共 7 个本地提交：`66a15a6` 入口与选址、`5a5f016` 下载恢复、`4167138` 进度与更新结果、`126650e` 兼容性、`2106530` 列表与信息面板、`eb6695a` 错误原因、`d216810` 走查文档。未推送。下表为该范围的全部 24 个文件，路径相对仓库根目录。

| 路径 | 关键符号与改动 |
| --- | --- |
| `app/src/main/java/com/exio/inkleaf/InkleafApplication.kt` | `pluginRepoRepository`：地址存入 `noBackupFilesDir/plugin-repo/address`，目录仍在 `cacheDir/plugin-repo/index-cache.json`。 |
| `app/src/main/java/com/exio/inkleaf/MainActivity.kt` | `sourceRepo`、`PluginDiscoverRoute`、`SourcesRoute`、`PluginRepoRoute`、`SourceDetailRoute`、`SourceAccountsRoute`：共享 Activity 状态，接通发现直达、详情信息与安装结束后的刷新，沿原导航栈返回。 |
| `app/src/main/java/com/exio/inkleaf/plugin/PluginRepoRepository.kt` | `restore`、`fetchIndex`、`writeAtomically`：迁入旧缓存地址，只使用匹配目录；校验 HTTPS，串行落盘，区分选址与刷新。 |
| `app/src/main/java/com/exio/inkleaf/plugin/PluginRepoModels.kt` | `PluginRepoIndexParser.parse`：拒绝重复 ID，明确空目录错误；保留 4 小时缓存寿命。 |
| `app/src/main/java/com/exio/inkleaf/plugin/PluginPackageDownloader.kt` | `PluginDownloadException`、`download`、`copyBounded`：可读下载错误；HTTP 416、大小或摘要不符时清除失效残包，允许下次重新下载。 |
| `app/src/main/java/com/exio/inkleaf/plugin/PluginPackageStore.kt` | `installedPlugin`：无活动版本时优先读兼容包，必要时只读不兼容包清单，以便显示名称和说明。 |
| `app/src/main/java/com/exio/inkleaf/plugin/PluginStorageModels.kt` | `PluginState.hasOnlyIncompatiblePackages`：空记录或损坏状态不推断为不兼容。 |
| `app/src/main/java/com/exio/inkleaf/plugin/PluginUpdatePlanner.kt` | `PluginEntryState`、`state`：区分同版摘要冲突、包不兼容和可更新；结合 `canRetryUpdate` 保留回退后的单独重试。 |
| `app/src/main/java/com/exio/inkleaf/ui/PluginDiscoverScreen.kt` | `PluginDiscoverScreen`、`NoSources`：无源直达仓库，不可用进管理；仅调试源可用时保留搜索和添加/管理。监听 `sourceRevision`。 |
| `app/src/main/java/com/exio/inkleaf/ui/PluginRepoState.kt` | `PluginRepoState.enter/refresh/edit/select/request`：按需恢复、缓存先显、到期刷新；草稿和有效地址分离，选址取消旧请求；共享 `installs` 与 `sourceRevision`。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceListScreen.kt` | `SourceListScreen`、`SourceListContent`、`DevelopmentToggle`：两处列表的入口、顶栏操作、重试、固定进度、批量按钮、调试分组和详情分流。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceRepoSheet.kt` | `SourceRepoSheetContent`：HTTPS 输入、加载/刷新/使用此仓库、恢复默认、错误和当前目录时间；按钮可换行。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceLifecycleModels.kt` | `SourceLifecycleRows`、`SourceRowAction`、`usageCondition`、`FIXTURE_SOURCE_ID`：设备顺序、源名和使用条件、版本和恢复动作；取消无依据的「本地导入」。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceRowComponents.kt` | `SourceLifecycleRowItem`、`UpdateBanner`、`SourceInfoSheet`：点行看信息，右侧按钮改包；窄窗大字时按钮下移；保留完整说明和读屏标签。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceInstallCoordinator.kt` | `runGuarded`、`readInstalled`、`install`、`updateEntries`：列表共享忙碌状态，单项显示对象、批量显示序号；逐项记录，运行环境无法启动时停止后续下载，完成后重读设备。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceUpdateReport.kt` | 新增 `SourceUpdateProblem`、`SourceUpdateReport.problemFor`、`SourceUpdateReportStore`：失败和未尝试记录存入 `noBackupFilesDir/plugin-repo/update-report.json`，按仓库及版本匹配，单项成功清除对应记录。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceInstallReporting.kt` | `sourceInstallMessage`、`failureReason`、`sourceFailureReason`：按源名反馈，区分校验拒绝、版本冲突、下载、存储、激活和运行环境错误。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceFeedback.kt` | `SourceSnackbarHost`：单项动作改为「查看详情」，只消费对应提示；批量持久结果另留在行内。 |
| `app/src/main/java/com/exio/inkleaf/ui/ImportSourceScreens.kt` | `InstallOutcomeCard`：文件和 URL 导入从安装包清单取名称，保留表单内结果。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceDetailScreen.kt` | `SourceIdentityCard`、`SourceDetailScreen`：点名称与版本看完整信息；区分不兼容、损坏和未激活。 |
| `app/src/main/java/com/exio/inkleaf/ui/SourceAccountsScreen.kt` | `SourceAccountsScreen`：安装操作结束时按 `sourceRevision` 刷新账号来源，保留管理修复入口。 |
| `UI-ISSUES.md` | UI-015～017 回查、UI-023～032 修改证据与验收条件，均待复核。 |
| `UI-MAP.md` | 「发现」「漫画源与账号」更新入口、操作落点、异常与返回路径。 |
| `STATE-MACHINES.md` | 「漫画源、运行时与账号」补充地址、缓存、批量结果、兼容性与导入状态。 |

本次另按用户最新指令覆盖根目录 `HANDOFF.md`；旧 KiteJS 交接可用 `git show d216810:HANDOFF.md` 查阅。源仓库设计取舍与备选已在实施会话中文交付，本机忽略笔记 `captures/ui/20270101-source-work/decisions.md` 仅作备查。

## 3. 已运行验证与真实结果

- `git diff --name-only ea6b049..d216810`、`git log --oneline ea6b049..HEAD`：写本交接前确认上述 24 个文件、7 个提交。`git status --short --branch` 当时仅输出 `## main...origin/main [ahead 10]`，其中 3 个领先提交在本轮前已存在。
- `git diff --check ea6b049..HEAD`（当时 HEAD 为 `d216810`）：退出码 0，无输出。核对变更文档中的本地文件链接，未发现缺失；检索旧入口和已替换符号，未发现残留调用。
- `git diff --name-only ea6b049 -- '*.kt'` 取变更文件；在 PowerShell 通过 `jshell --class-path ($jars -join ';') -s -` 从标准输入调用本机 Kotlin 2.5.0 的 `KotlinCoreEnvironment.createForProduction`、`KtPsiFactory.createFile` 和 `PsiTreeUtil.collectElementsOfType(..., PsiErrorElement.class)`。最终原样输出：`Kotlin PSI syntax: 21 files; 0 parser errors`。只做语法解析，未做类型检查、打包或运行验证。
- 首次解析器初始化失败，原样摘要：`java.lang.IllegalStateException: Extensions storage is not registered`，继发 `Cannot invoke "org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment.getProject()" because "REPL.$JShell$10.env" is null`。当次计数无效。先调用 `FrontendConfigurationKeysKt.setExtensionsStorage(config, new CompilerPluginRegistrar.ExtensionStorage())`，再将初始化和遍历放入同一 JShell 代码块，重跑成功。
- 对照解析版本的 Material 3 `1.6.0-alpha02`、Compose UI `1.14.0-alpha02`、Lifecycle `2.11.1` 源码核对列表测量、语义、提示队列与 ViewModel 生命周期；未通过浏览器模拟 Android 画面。
- **仍缺证据**：没有运行 Gradle 编译、单元或仪器测试，没有安装、覆盖、清除设备数据或操作账号。当前没有本轮构建失败日志；不能宣称构建或真机验收通过。旧设备曾锁屏，旧调试包早于改动；`captures/ui/20270101-b19771a/before/oldRepoEmpty.png` 和 `oldDeviceList.png` 仅供 360 dp 密度参考。

## 4. 未完成事项与下一步第一条指令

1. **第一条指令：先读本文件，执行 `git status --short --branch` 和 `git log -3 --oneline` 核对接手基线。** 下一轮优先验证源仓库改动的 Debug 构建。仅当用户明确要求构建时，在仓库根目录用 PowerShell 运行 `.\gradlew.bat :app:assembleDebug --stacktrace`，不安装 APK。保留首条实际错误、任务名及退出码；仅修复本轮引入的问题并重跑，直到 `BUILD SUCCESSFUL` 或能明确指出外部阻塞。核实 `app/build/outputs/apk/debug/` 下的 APK。
2. 取得设备和可丢弃数据的单独授权后，再按 `UI-REVIEW.md` 优先复核 UI-023、024：无缓存一次进目录、第二次安装，返回原入口；批量混合成功/下载失败/拒绝/运行环境中断，核对逐项原因、跳过、跨重启显示和单项重试不重做成功项。
3. 对照 UI-015～017、025～032：4 小时前后、离线重试、慢刷新与切仓、恢复默认及仅清缓存；同版冲突、不兼容、临时激活失败、回退；文件/URL 导入、账号、仅调试源与普通纯搜索源。补窄屏、大字、TalkBack、旋转和返回证据；按实际证据更新 `UI-ISSUES.md`，无对应交互证据继续待复核。

## 5. 关键约束与已排雷结论

- 遵守项目和用户的 `AGENTS.md`：中文交付，工具过程英文，Material 3 Expressive；用户未明确要求时不运行 Gradle 编译；不写、不跑任何测试文件。不擅自操作真实设备或账号，不开子代理，不改相邻仓库、不发布、不推送。仅提交任务文件，小批量 Conventional Commits。交接本身不授予构建、安装或数据写入权限。
- 只继续源仓库 UX。保留清爽列表、必要条件、异常反馈、无障碍与完整信息入口。新增设计取舍随做随记，交付列明采用方案、备选与理由。不要重启 KiteJS 迁移或覆盖其他工作。
- 目录缓存可被清理，不能作为唯一地址来源；旧缓存已消失且没有独立地址时无法追溯。手动选址失败不能替换有效地址，自动刷新不得抢写新选择。目录没收录也不能证明来自本地。
- 包已写入不等于已激活。同版不同摘要会被拒绝；确实不兼容时反复重装无效。兼容新版激活失败可能留在磁盘并回退，继续排除在批量之外，保留单独重试。短暂汇总无法支撑逐项恢复，当前只保存一份未解决记录，不是跨仓库历史，也不会重启后自动安装。
- 默认索引 v1 无通用调试用途和必需登录字段。仅 `io.inkleaf.fixture` 归入开发调试；仅搜索不能视为调试。`io.inkleaf.source.picacg` 结合登录能力提示使用前登录；其他源声明 `login` 不代表强制登录。通用识别需上游字段，本轮没有更改上游。

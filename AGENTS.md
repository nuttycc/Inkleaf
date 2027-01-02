# Inkleaf

个人开发中的 Android 漫画阅读器，尚未正式发布。已有安装和阅读数据，修改存储时要考虑升级与恢复。

## 开发约束

- 未经用户明确要求，不运行 Gradle 编译任务，也不通过构建、打包等任务间接触发编译。
- 不编写或运行单元测试、仪器测试或其他测试文件。审查时跳过通用技能中的变异测试和测试套件步骤。
- UI 使用 Jetpack Compose 和 Material 3 Expressive。修改共用阅读交互时，核对本地、在线和临时预览三种入口。
- 开始修改前看 `git status --short`。保留用户已有改动，只暂存本次任务涉及的文件或片段。

## 代码入口

应用只有 `:app` 一个 Gradle 模块。下列 Kotlin 路径相对 [应用包](app/src/main/java/com/exio/inkleaf)。

- `MainActivity.kt`：外部打开、导入、内外两层导航与返回目标。页面和 ViewModel 在 `ui/`。
- `ui/ReaderScreen.kt` 的 `SharedReaderScreen`：本地和在线共用的阅读界面。分别从 `ReaderViewModel`、`OnlineReaderViewModel` 追踪状态和持久化。
- `data/`：本地书库、ZIP/CBZ、PDF、图册、缓存与备份。Room 表、DAO 和迁移在 `data/db/`。核对数据库提交前后的文件归属及取消清理。
- `plugin/`：在线内容和插件宿主。KiteJS 在隔离服务中执行脚本，网络、Cookie 和存储由主进程宿主管理。跨进程接口见 [AIDL](app/src/main/aidl/com/exio/inkleaf/plugin/IPluginRuntime.aidl)。
- [plugin-sources/](plugin-sources)：各源入口为 `src/main.js`。按各源的 `plugin.build.json` 判断是否拼接 `shared/runtime.js`，不要直接改 `dist/` 产物。
- `update/` 和 `diagnostics/`：应用更新与本机诊断。改更新清单时同步核对[发布工作流](.github/workflows/android-release.yml)。

## 按任务查文档

按需阅读相关章节。文档与实现有出入时，核对当前源码和用户要求，说明差异。

| 任务 | 入口与维护时机 |
| --- | --- |
| 代码审查、缺陷与性能 | [code-review](.agents/skills/code-review/SKILL.md)：确定版本和范围，从调用方追到结果，按需加载专项指引。 |
| 架构分析、解耦与重构 | [architecture](.agents/skills/architecture/SKILL.md)：默认只读审计。规划和实施按用户要求分开。 |
| 领域概念与中文命名 | [CONTEXT.md](CONTEXT.md)：新增概念或改变术语含义时更新。 |
| 状态、取消、重试、进程恢复 | [STATE-MACHINES.md](STATE-MACHINES.md)：状态归属、事件顺序或恢复规则变化时更新对应行。 |
| 产品取舍、视觉与交互 | [PRODUCT.md](PRODUCT.md) 定优先级，[DESIGN.md](DESIGN.md) 记可复用的设计规则与例外。 |
| 页面入口、返回与能力差异 | [UI-MAP.md](UI-MAP.md)：路径或可用操作变化时更新。 |
| 界面走查与复核 | 按 [ui-review](.agents/skills/ui-review/SKILL.md) 走查，在 [UI-ISSUES.md](UI-ISSUES.md) 查重和跟进。只读请求仅在对话中反馈。 |

自维护技能按能力命名，避免使用应用名。上游版本、取舍与许可见 [UPSTREAM.md](.agents/skills/UPSTREAM.md)。

## 调研与验证

- 从 `git ls-files` 确定全仓扫描范围，另查本次相关的新文件。`.tmp/` 含外部仓库和旧任务资料，不能用来判断当前实现。临时交接放在本机，长期决策写入上表对应文档。
- 核实 Android 框架行为时，先查 [版本目录](gradle/libs.versions.toml) 和 [模块依赖](app/build.gradle.kts)，区分 Compose BOM 与单独指定的版本。按实际解析版本，从 Gradle 缓存或 Google Maven 查对应的 `-sources.jar`。
- 多步调研公开仓库时先找本地副本。没有副本再用 `git clone --depth 1` 克隆到系统临时目录下的 `repos-research/`，在本地分析源码。
- 检查改动及其调用方，运行 `git diff --check`，暂存后用 `git diff --cached --check` 复核。按文件类型选用静态检查，如工作流用 `actionlint`。
- 分开报告静态检查、编译和设备观察结果。语法解析不能证明类型正确；界面、手势、时序与迁移缺少实机证据时标为待验证。

## 提交

- 将本次仓库改动按独立目的分批提交，使用 Conventional Commits：`<type>[(scope)]: <description>`。
- 提交前检查暂存差异，提交后核对工作区。未经明确要求不推送；推送到 `main` 可能触发 APK 发布。

# Inkleaf 全项目静态审查交接 · 2027-01-01

## 1. 当前总目标与验收标准

完成 Inkleaf 全项目审查，修复可确认的故障、冗余和低效之处，将仍需用户决定或实测的事项按影响列在根目录 `REVIEW.md`，以变更通过静态复核、分批提交、没有遗漏的本轮改动且向用户如实报告验证边界为通过标准。

## 2. 已完成改动清单

目录 `D:\uprivate\building\android-apps\Inkleaf`，`main` 起点 `a159de8`，当时已有两个本地提交和未跟踪的 `Inkleaf-icon-preview.html`。本轮新增 13 个本地提交至 `cc90d89`，未推送。下表中每条 `.kt` 路径均精确相对于 `app/src/main/java/com/exio/inkleaf/`，其余路径相对于仓库根目录。

| 提交 | 路径、符号和内容 |
| --- | --- |
| `d188da8` | `plugin/PluginRepoRepository.kt` 的 `fetchAndParse` 和 `update/AppUpdateChecker.kt` 的 `fetchManifest` 先按字节限制响应；`update/AppUpdateApkDownloader.kt` 的 `download`、`isExistingFileValid` 流式校验、取消清理、独立临时文件及原子替换；`update/AppUpdateManifest.kt` 的 `validate` 校验 URL、可选长度和摘要；`update/AppUpdateInstaller.kt` 的 `hasInstallPermission`、`createPermissionIntent` 及 Checker 的 `installedVersionCode` 去除 minSdk 以下分支。 |
| `0c8a27a` | `data/ReadingSessionStateMachine.kt` 的 `copyForDispatch`、`onPageVisible`、`settle` 保持已达标的历史并恢复暂停计时；`data/ReadingSessionRepository.kt` 的 `dispatch`、`hydrateLocked`、`deletePermanent`、`clearHistory` 只在写入成功后发布状态，无写入跳过事务；`data/ReadingSessionMapping.kt` 的 `historySnapshot` 让删除的可续记录按检查点撤销为已结束记录，不占用活动槽。 |
| `c3c71e0` | `data/ReadingClock.kt` 的 `SystemReadingClock` 动态读取时区；`data/HistoryDateGrouping.kt` 的 `sessionZone` 回退设备时区；`ui/HistoryViewModel.kt` 的 `timeline`、`resolveSession`、`formatTimeRange` 在后台处理时间线、PDF 打开、定位和关闭。 |
| `37a0479` | `data/AlbumRepository.kt` 的 `stageUri`、`stageUris`、`stageFolder`、`folderImages`、`cleanupOnColdStart` 修复只读尺寸必返 null 导致转码失败、无 MIME 的文件过滤、批量取消及重复列目录；`data/LibraryBackup.kt` 的 `restore`、`mergeAlbum` 核对副本摘要、补齐页面后清缺失标记。 |
| `1e36f2e` | `data/ComicRepository.kt` 的 `backfillSeriesCover` 用缩略图尺寸渲染 PDF；`data/PdfComicVolume.kt` 的 `renderPageToPng` 检查压缩结果。 |
| `47fe293` | `data/ReaderCache.kt` 的 `storeThumbnail`、`enforceOnlineThumbnailBudget`、`cleanupOnColdStart` 统一缩略图原子写、临时文件清理；`data/OnlinePageCache.kt` 的 `enforceManifestBudget` 和缩略图预算都改为超额才排序，缓存修改时间。 |
| `ec455d7` | `plugin/PluginPackageDownloader.kt` 的 `PluginDownloadSource`、`download`、`copyBounded` 仅有摘要才复用或续传并检查取消；`ui/PluginRepoState.kt` 的 `downloadSource` 传目录项；`plugin/PluginManager.kt` 的 `installFile`、`installUrl`、`invalidateDerivedData`、`uninstall` 传递目录、后台清缓存；`plugin/PluginRuntime.kt` 的 `install` 转交给 `plugin/PluginPackageStore.kt` 的 `installLocked`，写入前核对 ID 和版本；`plugin/PluginStorageModels.kt` 新增 `CATALOG_MISMATCH`，`ui/SourceInstallReporting.kt` 的 `installReason` 提示；`plugin/PluginRepoRepository.kt` 的 `isCacheExpired` 识别未来时间。 |
| `e622d46` | `data/FavoriteRepository.kt` 的 `addSnapshot`、`remove`、`exportToGallery` 用 UUID 隔离文件、失败清理和流式导出；`data/db/FavoriteDao.kt` 删除多余 `getById`；`data/GalleryExport.kt` 的 `saveImageToGallery` 检查发布结果并保留原错误。 |
| `8c5a954` | `.scripts/setup-android-env.sh` 的 `read_project_config`、`install_sdk_packages` 识别 `release(37)` 与 `minorApiLevel = 2`，保留环境覆盖，精确匹配已装平台；`.github/workflows/android-check.yml` 对齐同 SHA 的 setup-java 版本注释。 |
| `f252d60` | `app/build.gradle.kts`、`gradle/libs.versions.toml` 删除三个未使用的 Paging 依赖；`data/HistoryDateGrouping.kt` 去掉 `withDateSeparators` 和 `HistoryTimelineEntry`；`data/db/ReadingSessionDao.kt` 删除 `countPermanent`；`data/db/ReadingSessionEntity.kt` 更新 `HistoryRowProjection` 注释。 |
| `9f9472c` | `MainActivity.kt` 删除 `CompactBottomBarPlaceholder`；`data/ComicRepository.kt` 的 `approveSeriesFolderExpansion` 按 ID 查询；`data/FavoriteRepository.kt` 清空行；`data/ReaderContentIdentity.kt` 去掉无调用的 `LocalContentIdentity` 和空接口；`plugin/OnlineContentRepository.kt` 删除 `listPageBookmarks`、`listPageFavorites`、`listReadingSessions`；`plugin/PluginHostApi.kt` 清导入；`ui/SettingsScreen.kt` 缓存 `installedVersion`；`app/src/main/res/xml/backup_rules.xml`、`app/src/main/res/xml/data_extraction_rules.xml` 清模板注释，排除规则未变。 |
| `5dc5b6b` | `data/AlbumRepository.kt` 的 `stagingBase`、`stagingRoot`、`cleanupOnColdStart` 隔离当前进程暂存目录；`data/AlbumExporter.kt` 的 `cleanupOnColdStart` 复用图册互斥锁。 |
| `cc90d89` | `ui/OnlineReadingSession.kt` 的 `begin`、`finish`、`FinishedOnlineSession` 在开始时保存时区；`ui/ReaderSessionRecorder.kt` 的 `OnlineReaderSessionRecorder.end` 使用开始时区。 |
| `98e0bce` | `ui/ReaderProgressWriteQueue.kt` 的 `writeLatest` 捕获独立 worker 的普通写入异常，保留取消，`onWriteFailure` 连续失败只通知一次；`ui/ReaderViewModel.kt`、`ui/OnlineReaderViewModel.kt` 的 `progressWriteQueue` 显示进度保存失败。已复核取消、后台排空和退出时最终写入。 |
| `fcf76af` | `data/db/FavoritePageEntity.kt`、`AppDatabase.kt`、`FavoriteDao.kt` 新增可空稳定页面身份及 v22→v23 迁移；本地收藏、收藏查看器和备份恢复按身份定位，新收藏跟随重排页面，旧收藏保留快照且不猜测跳转。 |
| **文档** | 根目录 `REVIEW.md` 列出高优先级问题、产品取舍、维护和设备复核清单；本文件已按本次接续结果更新。此前图片处理交接可从 `git show cc90d89:HANDOFF.md` 查阅。 |

## 3. 已运行验证与真实结果

- `git log --oneline a159de8..HEAD` 共 13 次提交；`git diff --shortstat a159de8..HEAD` 为 `43 files changed, 388 insertions(+), 454 deletions(-)`。`git diff --check a159de8` 在进度队列补丁前无输出。交接前 `git status --short --branch` 为 `main...origin/main [ahead 15]`，另有上面三份 Kotlin 修改、未跟踪 `REVIEW.md` 和既有图标 HTML；覆盖此文件后还应有 `HANDOFF.md`。
- 在 PowerShell 用 Python 内联调用 `jshell --class-path ... -`，从 Gradle 缓存加载 `kotlin-compiler-embeddable:2.5.0`、stdlib、coroutines、reflect、annotations，`KotlinCoreEnvironment.createForProduction` + `KtPsiFactory.createFile` + `PsiTreeUtil.findChildrenOfType(..., PsiErrorElement.class)`，输出 `Kotlin files parsed: 222`，包括 219 个 `.kt` 与三个 `.gradle.kts`，无语法错误。**此结果在最后三个文件修改之前**，不含类型解析、资源链接或编译。
- `bun -e` 用 `Bun.Transpiler({loader:"js"}).transformSync` 静态解析六个 `plugin-sources/*/src/main.js`（按 `plugin.build.json` 拼接 shared/runtime.js），均通过。PowerShell `System.Management.Automation.Language.Parser.ParseFile` 检查 `.scripts` 的六份 PowerShell 文件，错误数全为 0。Python `xml.etree.ElementTree`、`json`、`tomllib` 解析 27 份 XML、16 份非工具 JSON 和版本目录，成功。扫描了已跟踪文本、符号引用、资源与 Markdown 链接，并重点阅读部分调用链，未逐行审完所有源码。
- `& 'D:\Program Files\Git\bin\bash.exe' -n .scripts/setup-android-env.sh` 通过。独立读取 `read_project_config`，输出 `COMPILE_SDK="37.2"`、`BUILD_TOOLS_VERSION="37.0.0"`、`PLATFORM_PACKAGE="platforms/android-37.2"`。`android sdk list 'platforms/android-37*'` 列出 37.0 和 37.2，**仍返回 `Exit code: 1`**；脚本保留容错。机器仅见已装 Build-Tools 36.0.0、36.1.0，37.0.0 在可用列表，未执行安装。
- `android docs search 'BitmapFactory.Options inJustDecodeBounds'`、`android docs fetch kb://android/topic/performance/graphics/load-bitmap` 及本机 Android 36.1 `BitmapFactory.java` 第 123 行确认只读尺寸返回 null。核对了 Maven 的 OkHttp Android 5.5.1、Okio JVM 3.18.1 源码。
- 已恢复的工具错误：首次 Python 捕获 JShell 输出出现 `UnicodeDecodeError: 'utf-8' codec can't decode byte 0xd2 in position 0: invalid continuation byte`，改抓原始字节并用 gb18030 解码；首次建 PSI 环境 `java.lang.IllegalStateException：Extensions storage is not registered`，创建环境前调用 `org.jetbrains.kotlin.cli.FrontendConfigurationKeysKt.setExtensionsStorage(cfg,new org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar.ExtensionStorage());` 后成功。PowerShell 不支持 Bash 花括号路径，改用 `rg -g`。没有已知的编译报错，也没有编译成功的证据；未执行测试、设备交互、发布或插件联网。
- 最终接续验证：按 `git ls-files` 解析 222 个 Kotlin/Gradle Kotlin 文件，PSI 错误数为 0；`REVIEW.md` 的内部链接及 `#L` 行号片段均可用；`git diff --check a159de8` 无输出。进度修复为 `98e0bce`，收藏身份修复为 `fcf76af`；文档提交待本次收尾完成。仍未执行 Gradle 编译、测试或设备操作。

## 4. 本次接续已完成

1. 已复核 `ReaderProgressWriteQueue` 的两个调用方、取消语义、失败通知、后台排空和退出时最终写入。
2. 已按 Git 跟踪清单重解析最终源码，核对 `REVIEW.md` 链接并运行 `git diff --check a159de8`；进度修复和收藏身份修复已按 Conventional Commits 提交，文档将在收尾时单独提交，未加入图标 HTML。
3. 剩余产品取舍、设备复核和静态审查边界均记录在根目录 [`REVIEW.md`](REVIEW.md)，本次接续无需再次扫描全项目。

## 5. 关键约束与已排雷结论

- 中文回复，工具调用英文；优先 Bun，必须用 Bash 时指定 `D:\Program Files\Git\bin\bash.exe`。遵守根目录 `AGENTS.md`：未明确授权不得跑 Gradle 编译，禁止写或运行单元、仪器及其他测试文件；不擅自开子代理、不推送。新会话由用户明确要求。监控上下文，限制大段输出，接近用户加助手 55 轮或 200k 上下文前完成或及时交接。
- 不修改用户原有 `Inkleaf-icon-preview.html`，不覆盖起点已有两个本地提交，不新增漫画图片算法。不要把旧交接里的算法讨论当成当前任务。审查用户原意为读整个项目、修有把握的问题、其余列给用户；静态解析只能证明语法，不能证明行为。
- 当前保留清单摘要与长度可选、无摘要时不复用旧下载；撤销暂停记录会恢复成检查点历史、不会重占可续槽。图册暂存路径按进程隔离，既有收藏文件无需迁移。不要擅改数据库结构、历史保留策略、发布签名或首次发布版本基线。原始 `UI-ISSUES.md` 中设备待复核项仍未确认。

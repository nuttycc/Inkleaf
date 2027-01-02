# Inkleaf 全项目静态审查交接 · 2027-01-02

## 1. 当前总目标与验收标准

完成 Inkleaf 全项目静态审查，修复能够从源码确认的故障、冗余和低效点，把仍需产品决定或设备实测的事项交给用户；最终源码静态解析无语法错误、文档交接完整、每批改动均有 Conventional Commit、工作区只保留原有 `Inkleaf-icon-preview.html`，且不把静态结果误报成编译或设备验证。

## 2. 已完成改动清单

基线为 `a159de8`。首轮 18 个提交后，`92ca205` 整合交接文档。接续的五批代码改动见第 4 节。所有提交均在本地。

### 下载、更新与构建环境

- `d188da8`：`app/src/main/java/com/exio/inkleaf/plugin/PluginRepoRepository.kt`（`fetchAndParse`）和 `app/src/main/java/com/exio/inkleaf/update/AppUpdateChecker.kt`（`fetchManifest`）先限制响应字节数；`app/src/main/java/com/exio/inkleaf/update/AppUpdateApkDownloader.kt`（`download`、`isExistingFileValid`）改为流式校验、取消清理、独立临时文件和原子替换；`app/src/main/java/com/exio/inkleaf/update/AppUpdateManifest.kt`（`validate`）校验 URL、可选长度和摘要；`app/src/main/java/com/exio/inkleaf/update/AppUpdateInstaller.kt`（`hasInstallPermission`、`createPermissionIntent`）及 Checker 的 `installedVersionCode` 去除 minSdk 以下分支。
- `8c5a954`：`.scripts/setup-android-env.sh`（`read_project_config`、`install_sdk_packages`）识别 `release(37)` 和 `minorApiLevel = 2`，保留环境覆盖并精确匹配已装平台；`.github/workflows/android-check.yml` 对齐 setup-java 版本注释。

### 阅读历史与时间

- `0c8a27a`：`app/src/main/java/com/exio/inkleaf/data/ReadingSessionStateMachine.kt`（`copyForDispatch`、`onPageVisible`、`settle`）保持已达标历史并恢复暂停计时；`ReadingSessionRepository.kt`（`dispatch`、`hydrateLocked`、`deletePermanent`、`clearHistory`）只在写入成功后发布状态；`ReadingSessionMapping.kt`（`historySnapshot`）让撤销删除的可续记录恢复为检查点历史，不重占活动槽。
- `c3c71e0`：`app/src/main/java/com/exio/inkleaf/data/ReadingClock.kt`（`SystemReadingClock`）动态读取时区；`HistoryDateGrouping.kt`（`sessionZone`）回退设备时区；`app/src/main/java/com/exio/inkleaf/ui/HistoryViewModel.kt`（`timeline`、`resolveSession`、`formatTimeRange`）把时间线、PDF 打开、定位和关闭移到后台处理。
- `cc90d89`：`app/src/main/java/com/exio/inkleaf/ui/OnlineReadingSession.kt`（`begin`、`finish`、`FinishedOnlineSession`）保存开始时区；`ReaderSessionRecorder.kt`（`OnlineReaderSessionRecorder.end`）使用开始时区。
- `98e0bce`：`app/src/main/java/com/exio/inkleaf/ui/ReaderProgressWriteQueue.kt`（`writeLatest`）捕获独立 worker 的普通写入异常、保留取消传播、连续失败只通知一次；`ReaderViewModel.kt`、`OnlineReaderViewModel.kt` 的 `progressWriteQueue` 显示进度保存失败提示。

### 图册、PDF、收藏与缓存

- `37a0479`：`app/src/main/java/com/exio/inkleaf/data/AlbumRepository.kt`（`stageUri`、`stageUris`、`stageFolder`、`folderImages`、`cleanupOnColdStart`）修复只读尺寸、无 MIME 文件过滤、批量取消和重复列目录；`LibraryBackup.kt`（`restore`、`mergeAlbum`）核对副本摘要、补齐页面并清除缺失标记。
- `5dc5b6b`：`AlbumRepository.kt`（`stagingBase`、`stagingRoot`、`cleanupOnColdStart`）按当前进程隔离暂存目录；`app/src/main/java/com/exio/inkleaf/data/AlbumExporter.kt`（`cleanupOnColdStart`）复用图册互斥锁。
- `1e36f2e`：`app/src/main/java/com/exio/inkleaf/data/ComicRepository.kt`（`backfillSeriesCover`）用缩略图尺寸渲染 PDF；`app/src/main/java/com/exio/inkleaf/data/PdfComicVolume.kt`（`renderPageToPng`）检查压缩结果。
- `47fe293`：`app/src/main/java/com/exio/inkleaf/data/ReaderCache.kt`（`storeThumbnail`、`enforceOnlineThumbnailBudget`、`cleanupOnColdStart`）统一缩略图原子写和临时文件清理；`OnlinePageCache.kt`（`enforceManifestBudget` 及缩略图预算）仅超额时排序并缓存修改时间。
- `e622d46`：`app/src/main/java/com/exio/inkleaf/data/FavoriteRepository.kt`（`addSnapshot`、`remove`、`exportToGallery`）使用 UUID 隔离文件、失败清理和流式导出；`app/src/main/java/com/exio/inkleaf/data/db/FavoriteDao.kt` 删除多余的 `getById`；`app/src/main/java/com/exio/inkleaf/data/GalleryExport.kt`（`saveImageToGallery`）检查发布结果并保留原错误。
- `fcf76af`：`app/src/main/java/com/exio/inkleaf/data/db/FavoritePageEntity.kt`、`AppDatabase.kt`（v22→v23 迁移）、`FavoriteDao.kt` 新增可空稳定 `pageIdentity`；`FavoriteRepository.kt`（`addSnapshot`）按身份去重；`LibraryBackup.kt`（备份 v3、收藏恢复）按图册页面身份映射；`app/src/main/java/com/exio/inkleaf/ui/ReaderMarks.kt`、`ReaderViewModel.kt` 只显示可由身份解析的收藏；`FavoritesViewModel.kt`、`FavoriteViewerScreen.kt`、`MainActivity.kt` 通过 `ReaderRoute.initialPageIdentity` 跳转。旧收藏保留快照，不按页码猜测原页。

### 插件与应用代码清理

- `ec455d7`：`app/src/main/java/com/exio/inkleaf/plugin/PluginPackageDownloader.kt`（`PluginDownloadSource`、`download`、`copyBounded`）仅在有摘要时复用或续传并检查取消；`PluginRepoRepository.kt`（`isCacheExpired`）识别未来时间；`PluginPackageStore.kt`（`installLocked`）写入前核对 ID 和版本；`PluginManager.kt`（`installFile`、`installUrl`、`invalidateDerivedData`、`uninstall`）传递目录并后台清缓存；`PluginRuntime.kt`（`install`）转交 PackageStore；`PluginStorageModels.kt` 新增 `CATALOG_MISMATCH`；`app/src/main/java/com/exio/inkleaf/ui/PluginRepoState.kt`（`downloadSource`）传递目录项；`SourceInstallReporting.kt`（`installReason`）补充提示。
- `9f9472c`：`app/src/main/java/com/exio/inkleaf/MainActivity.kt` 删除 `CompactBottomBarPlaceholder`；`ComicRepository.kt`（`approveSeriesFolderExpansion`）按 ID 查询；`FavoriteRepository.kt` 清理空行；`app/src/main/java/com/exio/inkleaf/data/ReaderContentIdentity.kt` 删除无调用的本地身份类型和空接口；`app/src/main/java/com/exio/inkleaf/plugin/OnlineContentRepository.kt` 删除 `listPageBookmarks`、`listPageFavorites`、`listReadingSessions`；`PluginHostApi.kt` 清理导入；`app/src/main/java/com/exio/inkleaf/ui/SettingsScreen.kt` 缓存 `installedVersion`；`app/src/main/res/xml/backup_rules.xml`、`data_extraction_rules.xml` 清理模板注释，排除规则未变。
- `f252d60`：`app/build.gradle.kts`、`gradle/libs.versions.toml` 删除三个未使用的 Paging 依赖；`HistoryDateGrouping.kt` 删除 `withDateSeparators` 和 `HistoryTimelineEntry`；`app/src/main/java/com/exio/inkleaf/data/db/ReadingSessionDao.kt` 删除 `countPermanent`；`ReadingSessionEntity.kt` 更新 `HistoryRowProjection` 注释。

### 当前交接文档状态

- `6da360a`、`4adf631`、`fc97f60`：整理过渡交接、收藏身份修复说明和提交统计；本次接续已删除 `REVIEW.md`，所有后续信息集中在本文件；不会触碰 `Inkleaf-icon-preview.html`。

## 3. 已运行验证与真实结果

- `git diff --shortstat a159de8..HEAD`：`53 files changed, 592 insertions(+), 505 deletions(-)`；交接替换前 `git log --oneline a159de8..HEAD`：18 个提交；当前分支未推送。
- 使用 Gradle 缓存中的 `kotlin-compiler-embeddable:2.5.0`、stdlib、coroutines、reflect 和 annotations，通过 `KotlinCoreEnvironment.createForProduction`、`KtPsiFactory.createFile`、`PsiTreeUtil.findChildrenOfType(PsiErrorElement)`，严格按 `git ls-files '*.kt' '*.gradle.kts'` 解析：`Kotlin files parsed: 222, PSI errors: 0`。
- 使用 `bun -e` 的 `Bun.Transpiler({loader:"js"}).transformSync` 静态解析六个 `plugin-sources/*/src/main.js`（按 `plugin.build.json` 拼接 shared/runtime.js）：全部通过。
- 使用 PowerShell `System.Management.Automation.Language.Parser.ParseFile` 检查 `.scripts` 六份 PowerShell 文件：错误数均为 0。
- 使用 Python `xml.etree.ElementTree`、`json`、`tomllib` 解析 27 份 XML、16 份非工具 JSON 和版本目录：全部成功。
- 使用 `& 'D:\Program Files\Git\bin\bash.exe' -n .scripts/setup-android-env.sh`：通过。
- 独立读取脚本配置：`COMPILE_SDK="37.2"`、`BUILD_TOOLS_VERSION="37.0.0"`、`PLATFORM_PACKAGE="platforms/android-37.2"`。
- `android sdk list 'platforms/android-37*'`：列出 37.0 和 37.2，但原样结果仍为 `Exit code: 1`；没有执行安装，脚本保留容错。
- `git diff --check a159de8`：无输出，检查通过。
- `REVIEW.md` 删除前已用 Bun 检查其 21 个内部 Markdown 链接，结果为 `links=21 failures=0`；删除后不再维护独立审查报告。
- 未执行 Gradle 编译、单元测试、仪器测试、其他测试文件、真机/模拟器交互、插件联网、发布或推送。因此没有编译通过证据，也没有设备行为通过证据。
- 已遇到并恢复的工具问题：首次抓取 JShell 输出出现 `UnicodeDecodeError: 'utf-8' codec can't decode byte 0xd2 in position 0: invalid continuation byte`，改抓原始字节并用 gb18030 解码；首次创建 PSI 环境出现 `java.lang.IllegalStateException: Extensions storage is not registered`，创建环境前设置 `FrontendConfigurationKeysKt.setExtensionsStorage(...)` 后通过；首次递归解析把仓库 `.tmp` 外部源码纳入，输出 `Kotlin files parsed: 1603, PSI errors: 134137`，该结果已废弃，严格按 Git 跟踪清单重跑为 222/0；PowerShell 直接处理 Bash 花括号路径失败，改用 `rg -g`。

## 4. 接续结果与设备验证清单

- `95e0c49` 让 [备份与恢复](app/src/main/java/com/exio/inkleaf/data/LibraryBackup.kt) 覆盖所有已达标的本地历史。可续会话按最后持久化检查点导出为已结束快照，临时记录除外。恢复遇到相同 ID 时保留本机可续会话和已有明确结束原因的记录。仅当书籍键、开始时间相同，原记录结束原因是 UNKNOWN，检查点和累计时长均未倒退，且有进展或补齐结束原因时更新快照。UNKNOWN 也可能来自撤销删除。
- `308f578` 让[本地阅读状态机](app/src/main/java/com/exio/inkleaf/data/ReadingSessionStateMachine.kt) 以单调时钟累计前台时长。检查点和结束时间不早于上个检查点。跨进程续读仍使用墙钟，若回拨至检查点之前则按原规则结束旧会话。
- `01ffec5` 让 ZIP、图册和 PDF 的相册导出与收藏直写输出流。原尺寸 PDF 位图预计超过最大堆四分之一时拒绝生成并提示，阅读器指定尺寸的渲染保持原逻辑。`9056dd3` 让 ZIP 补封面走流式缩略图解码，限制长图采样高度。
- `b9df3d3` 修复导出 v3 却仅接受 v1 至 v2 的故障。读写共用版本常量，恢复接受 v1 至 v3。旧收藏按来源、原页码和添加时间去重，不与带页面身份的新收藏混用，图册重排不改写旧快照的页码。
- [更新解析器](app/src/main/java/com/exio/inkleaf/update/AppUpdateManifest.kt) 与[发布工作流](.github/workflows/android-release.yml) 的 schema 2 字段一致。CI 写入摘要和长度，客户端允许省略，提供时严格校验。本地远程跟踪引用 `origin/release-manifest` 的 `9e89eae` 已有版本号 1000749，保留现有递增和读取失败即停的策略。未联网确认最新版本，空仓库仍须先准备基线清单。
- 接续后按 Git 清单重跑 Kotlin PSI，222 个文件、0 个语法错误。`git diff --check a159de8` 通过。未编译、未运行测试、未发布或推送。ADB 无连接设备。

设备可用后优先核对 v22 升级至 v23、旧收藏与同页新收藏共存、图册重排、v3 备份重复导入、进程中断后历史恢复、跨设备连续快照合并和调时。另测长图与大 PDF 导出时的峰值内存、取消清理和相册文件完整性。

## 5. 关键约束与已排雷结论

- 不修改、不暂存、不提交、不删除用户原有的 `Inkleaf-icon-preview.html`；本次接续删除 `REVIEW.md`，最终只保留本文件作为交接记录。
- 未经用户明确要求不运行任何 Gradle compile task，不写或运行单元测试、仪器测试或其他测试文件；静态 PSI 解析只能证明语法，不能证明类型解析、编译、运行时行为、设备表现或发布流程。
- 不推送远程分支，不覆盖基线 `a159de8` 之前的本地提交，不擅自改发布签名、首次发布版本基线、历史保留策略或数据库结构；涉及产品取舍和迁移必须先确认。
- 使用中文回复，工具调用保持英文；优先 Bun。必须运行 Bash 时使用 `D:\Program Files\Git\bin\bash.exe`。遵循 Material 3 Expressive，不开子代理。
- 本轮已经采用并提交的收藏策略是：新收藏保存稳定页面身份；旧收藏或无法解析身份的记录只保留快照，不按页码猜测；数据库 v23 和备份 v3 已完成迁移代码，但仍需设备实测。
- 已排雷：只读尺寸解码会使 `BitmapFactory.decode...` 返回 null，图像导入代码已按尺寸字段处理；无摘要下载不能安全复用旧文件；取消异常必须继续传播；`android sdk list` 即使列出平台仍返回 1，脚本已保留容错；全仓库递归 PSI 会误扫 `.tmp` 外部源码，必须使用 `git ls-files` 清单。

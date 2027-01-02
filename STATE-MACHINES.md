# Inkleaf 状态机索引

从用户动作找界面见 [UI-MAP.md](UI-MAP.md)，阅读术语见 [CONTEXT.md](CONTEXT.md)。这里从**事件顺序影响结果**的地方找代码。例如：点了重试后，谁还持有上次失败的卷？取消导入后，迟到的文件名能否改掉下一批的说明？

范围：`app/src/main` 的界面、生命周期、存储、异步任务与插件宿主；另列 `plugin-sources` 和 `app/src/debug` 的边界。按同一对象的一次生命周期归组，多个入口共用的逻辑只列一次。独立的开关、单个菜单显隐、无记忆的格式转换、第三方库内部状态不单列。静态索引不能证明所有时序都可达或已在设备上验证。

| 形态 | 如何读 |
| --- | --- |
| 隐 | 需要合看字段、任务、文件、回调或执行顺序，才能知道下一步允许做什么。 |
| 混 | 已有状态或结果类型，还要看表内列出的其他条件。 |
| 显 | 核心阶段已有专门的模型。列在这里是为了指明边界，避免在调用方再维护一份。 |

代码名可直接搜索。Kotlin 相对 [应用包](app/src/main/java/com/exio/inkleaf)；`Screen`、`ViewModel` 和阅读器交互在 [ui](app/src/main/java/com/exio/inkleaf/ui)，本地持久化在 [data](app/src/main/java/com/exio/inkleaf/data)，在线内容与源宿主在 [plugin](app/src/main/java/com/exio/inkleaf/plugin)。表中箭头表示事件顺序，斜线表示分支。最后一列是改动时要核对的条件，包含仍需防范的风险。

## 启动、导航和导入

| 形态 | 状态归属 / 搜索入口 | 事件、状态与约束 |
| --- | --- | --- |
| 隐 | `MainActivity.onCreate`、`ThemeNightModeController` | 读取主题，超时或失败用默认值 → 同步夜间模式。需重建时旧 Activity 保留启动画面；否则固定本实例的主题，显示内容。 |
| 隐 | `InkleafApplication.onCreate` | 先安装诊断和异常处理器，再分两路预开 Room 和清理存储。启动画面结束不代表清理完成；书架首次查询由书架数据流触发。 |
| 混 | `MainActivity`、`ShellRoute` | 外层路由入栈/返回；内层底栏切换保存各入口。阅读器返回目标跟随来路；收藏查看器回传消息只消费一次。 |
| 隐 | `queueExternalOpen`、`externalOpenRequests` | 冷启动或新 Intent → 请求内 URI 去重、编号、排队 → 单个预览 / 多个导入。保存后的打开请求优先，导入占用时等待。Activity 保存未消费的队列和序号。 |
| 隐 | `ComicImportViewModel.offer/select` | 空闲 → 选择文件 → 异步读取说明、选择保存方式。只让同一批次更新说明；临时授权不能使用原文件。第二批进入 `waiting`。 |
| 隐 | `ComicImportViewModel.save/retry/opened` | 确认 → 逐个写入，期间禁止关闭 → 单文件成功待导航 / 汇总。原文件授权被拒后改选副本，由用户重试失败项。`pendingOpenId` 导航后清除；导入进度和待打开 ID 只保存在 ViewModel。 |
| 隐 | `ComicPreviewRoute`、`ReaderViewModel.importPreview` | 临时打开 → 放弃 / 确认保存 → 失败可重试 / 携当前页替换为本地阅读。预览不能写入正式书签、收藏和会话。 |

## 书架、本地文件和图册

| 形态 | 状态归属 / 搜索入口 | 事件、状态与约束 |
| --- | --- | --- |
| 混 | `ShelfScreen.back`、`ShelfPhase`、`ShelfUiState` | 书架 ↔ 本地书库；搜索、来源、分组、目录和分区影响列表。页内返回先清查询并退出搜索，再从书库回书架。初次加载、空库、无匹配分开。 |
| 隐 | `ShelfScreen` 的 `requestedFolderId`、`restoringFolder`、`shelveFolder` | 恢复书库筛选 → 等待目录列表 → 选中原目录 / 已解除关联则清掉筛选。整夹上架只使用已匹配的目录 ID。 |
| 隐 | `ShelfScreen` 的 `pendingAction`、`directoryId`、`pendingOnlineAction` | 点击按可读性、章节与进度分流；长按 → 本地/在线操作 → 目录、分组、删除确认或取消。确认对象要与开始操作的漫画一致。 |
| 混 | `ShelfViewModel`、`ComicRepository` 的分组操作 | 筛选 → 管理 → 创建/重命名/删除；单本分配或取消。删除组后保留漫画，同时核对本地和在线归属及已存筛选。 |
| 隐 | `ShelfViewModel.onStart/checkUpdates` | 自动开关、检查间隔、手动触发 → 查在线更新 → 更新数/失败；订阅新增、封面补齐和文件扫描各有任务。 |
| 混 | `ScanState`、`ShelfViewModel.refresh/cancelScan` | 刷新时若在扫或待确认则跳过。手动扫描较久才显示取消对话框，完成后逐项处理确认；自动扫描也可报告问题，但不排队确认。选回 PDF 目录会取消正在进行的扫描。 |
| 混 | `FoldersViewModel`、`FoldersPhase`、`ComicRepository.addFolderAndSync/removeFolder` | 选目录 → 获得长期授权 → 关联并扫描 / 已有关联 / 失败；解除关联保留原文件，检查共享授权是否仍有使用者。 |
| 混 | `LibraryScanner`、`LibrarySyncPolicy`、`syncLibraryFolder` | 发现文件 → 对齐原有、排除、缺失与恢复项。区分扫描中断、无权访问和完整扫描得到空目录。`syncAllFolders` 手动刷新还会核查独立文件，自动刷新只复查其中已失效的项。 |
| 混 | `addSeriesFolderAndSync`、`SeriesScanConfirmation`、`commitSeriesScan` | PDF 目录递归扫描 → 超过软限制或需按旧顺序恢复时等待确认，可放弃。与其他系列重叠则拒绝。确认后核对目录、目标漫画和已批准的限制。 |
| 混 | `ChapterSync.plan`、`syncSeriesChapters` | 匹配原文件、回归文件、移动或变更项 → 新增/更新/标缺失 → 重映射进度。章节身份与排序索引分开。 |
| 隐 | `ComicRepository.saveArchiveLink`、`checkFailedOpen` | 检验授权、文件身份及可读性 → 新建/沿用/重新关联 → 释放不用的授权。读取异常需区分文件不在、授权失效和内容错误。 |
| 隐 | `ArchiveStorage.select`、`commitCopy`、`importArchive` | 选择新副本目的地；暂存 → 校验 → 发布 → 提交记录 / 回滚新文件 → 清理旧副本。改变默认位置不移动存量。 |
| 隐 | `ArchiveStorage.migrate`、`ShelfViewModel.reconnectArchive`、`ComicRepository.restoreCopy` | 迁移逐本跳过、复制或保留。重新选文件时按 `restoreCopy` 参数区分恢复副本和重新关联原文件；恢复副本核对内容身份。目的地和旧文件归属决定清理范围。 |
| 隐 | `setOnShelf`、`deleteComic`、`LibraryExclusionDao` | 从书架移除、从书库删除、删除自有文件是不同操作；按来源处理排除项、原文件、授权和派生文件。 |
| 隐 | `backfillMetadata`、`backfillCovers`、`replaceReaderCover` | 未知页数/缺封面 → 读取或生成 → 更新仍匹配的条目。读者选定的封面、已有文件和失败产生的临时文件要分别处理。 |
| 显 | [AlbumEditorPhase](app/src/main/java/com/exio/inkleaf/ui/AlbumEditorViewModel.kt) | 新建可直接编辑，打开已有册先载入 → 可编辑 / 失败重试或退出。导入允许改标题和撤销；保存、放弃互斥，失败回草稿，完成后由回到前台的编辑页返回。 |
| 隐 | `AlbumEditorScreen`、`AlbumProgress.remap` | 首次空册提示 → 选择器 → 暂存、部分跳过；拖动、移除、撤销、设封面改变草稿。按页 ID 追踪进度，删除当前页优先找后继。 |
| 隐 | [AlbumRepository.saveAlbum](app/src/main/java/com/exio/inkleaf/data/AlbumRepository.kt)、`cleanupOnColdStart` | 暂存 → 草稿行/现有册 → 写新页和封面 → Room 提交。提交前仅回滚新资源；提交后清缓存、废页和暂存。下次冷启动对账草稿、孤立文件和缺页。 |
| 隐 | `AlbumExporter`、`ShelfViewModel.exportAlbum/exportCopies`、`CbzDestination` | 记住导出对象 → 选择目的地 / 分享 → 写入或取消、失败。区分临时分享文件、用户副本和源文件；批量导出可部分成功。 |

## 阅读、进度和缓存

| 形态 | 状态归属 / 搜索入口 | 事件、状态与约束 |
| --- | --- | --- |
| 混 | `ReaderViewModel.openVolume`、`ReaderUiState`、`onPageReady` | 本地 ZIP、PDF、图册和预览 → 打开中 → 内容/整本失败。卷可用、元数据齐全、页面可读和已开始记时是不同条件。 |
| 隐 | `SharedReaderScreen` 的 `exitReader`、`ReaderViewModel.endReadingSession/onCleared` | 显式退出恢复系统栏、结束会话并返回。本地打开失败可移出书架后返回，预览仅返回，在线可重试。本地 ViewModel 意外清除时暂停会话；等读取任务退出再关卷、清预览缓存。 |
| 隐 | `ComicBook.openCached`、`DocumentComicArchive`、`ReaderCache.openPinnedBook` | 查已有工作副本 → 未命中时，完整可定位的原文件和预览直接读 ZIP 目录及目标页，顺序流、文件片段和需核对整本摘要的副本仍复制。预览保存从同一打开的来源读取。正文、缩略图和保存结束后再关卷、释放占用。 |
| 隐 | `PdfComicVolume` 的 `chapterLayout`、`openDocumentLocked` | 未知页数 → 按需探测 → 发布章节布局 → 重新定位；打开文档、复用、淘汰、关闭。不可读章节和全局页变化要核对章节内页。 |
| 混 | `OnlineReaderViewModel.loadActiveChapter`、`ReaderProgressRestorePolicy` | 首次打开优先使用入口记录的原位置。取实际页列表 → 定位或等待确认 → 试读目标页 → 就绪。取消首次定位时返回，不开始会话或写入候选页。在线路由在进度写入成功后才允许重建时跟随持久化进度。 |
| 显 | [AdjacentLoad](app/src/main/java/com/exio/inkleaf/ui/OnlineReaderViewModel.kt)、`ReaderTransitionStatus` | 每个方向独立：无目标为边界；有目标可预取 → 加载中 → 就绪/失败。预取就绪与停在分隔页后展开是两个条件；跨章后反向保留的旧章已展开。 |
| 隐 | `prepareAndCommitChapter`、`discardChapterCandidate`、`retainWindowAfterCommit` | 手选章、书签跳转、跨界停页或版本刷新 → 验证候选页 → 排空旧进度 → 提交新章。取消定位时保留借用的邻章，释放本次新开的卷；读图失败只将仍持有该候选卷的方向标为失败。 |
| 混 | `ReaderChapterWindow`、`ComicPager`、`readerChapterWindowAdoption` | 在线首开和手动跳转用新 `pagerSession` 从已定位页起读。滑动换窗按稳定页键或边界键保留位置，键消失则回退到活动章的 `startPage`。停在分隔页不提交章节；旧窗口退出时核对卷是否仍在使用。 |
| 混 | `OnlineChapterSource.revalidate`、`commitRevalidatedRevision` | 到期重查 → 无变化 / 同版替换描述 / 新版候选。活动卷已变或正在切章时丢弃过期结果；新版无法精确匹配当前页时继续使用原卷。 |
| 隐 | `OnlineChapterVolume.loadPage/refreshTarget` | 页读取 → 缓存或网络 → 有限重试、刷新目标、替换描述 / 失败。刷新受互斥和版本约束，关闭后拒绝新请求并终止在途工作。 |
| 隐 | `schedulePagePrefetch`、`launchPagePrefetch` | 方向、距边界距离、计费网络决定本章/邻章预取。换向、网络变化、切章、退出时停止旧工作，预取不写阅读进度。 |
| 隐 | `ReaderVolumeUseRegistry` | 可取得 → 使用计数增减 → 请求关闭后拒绝新使用者 → 最后一个释放时关闭。按卷实例区分，同一书的新卷不能继承旧计数。 |
| 隐 | `ReaderPageBitmaps`、`ReaderScreen` 的 `PageContent` | 可见需求/预取 → 共享加载、解码、显示 / 页错误。重试解码与失效后重取正文分开；页面离开后停止多余任务。 |
| 隐 | `ReaderThumbnails`、`ReaderThumbnailCache`、`OnlineReaderThumbnails.bind` | 命中/共享请求 → 预热、落盘、淘汰 → 代际退役。旧任务退出后绑定新描述，缓存淘汰不等于在途写入结束。 |
| 隐 | `OnlinePageCache.getOrLoad/releaseWaiter/clear` | 同键请求合并；前台与预取等待者分别计数。末位退出可取消；清理切换代际，保护活跃章节，过期写入不能重新填充已清的缓存。 |
| 隐 | `ReaderCache.scheduleBudgetEnforcement`、`clearOnlineCache` | 请求合并 → 核算预算 → 跳过被占用的文件 → 回收/稍后再算。正文、清单和缩略图的保护与清理范围不同。 |
| 隐 | `readerTaps`、`readerPanZoom`、`ReaderZoomState` | 按下 → 边缘抬起翻页 / 中央单击或双击 / 多指缩放和平移 / 取消。放大与多指手势影响下一次单指动作，阅读方向只影响翻页。 |
| 混 | `ReaderPanel`、`readerBottomControlsMode`、`SharedReaderScreen` | 隐藏 ↔ 控件 → 章、书签、工具或设置。换页/隐藏清面板，系统返回优先关面板，顶栏返回退出阅读；边界控件与当前卷页工具互斥。 |
| 隐 | `ReaderScreen` 的 `draggingValue`、`hasCentered` | 实际页 → 滑杆预览 → 松手跳页；胶片居中和点击定位跟随章节窗口。预览值不能直接记成已读位置。 |
| 隐 | `ReaderProgressWriteQueue` | 合并最新页 → 定时写 / 强制排空 → 关闭后拒绝新提交。最终写入等待旧任务结束，旧卷回调不能覆盖新位置。连续写入失败只提示一次，成功后重置；取消继续向上传播。 |
| 显 | `ReadingSessionStateMachine.onEvent`、`ReadingSessionRules` | 本地打开、可读、可见及交互前台共同决定开始。活动 ↔ 暂停 → 恢复或在切书、离开时结算。单调时钟累计前台时长，检查点和结束时间不倒退。跨进程续读用系统时间判断中断窗口；时间回拨到检查点之前时，旧会话在检查点结算。 |
| 混 | `OfflineReaderSessionRecorder`、`ReadingSessionRepository.dispatch/hydrateLocked` | 首次就绪只报告一次；前台启停检查点。仓库首次处理事件前从 Room 恢复可续会话或结算，后续事件串行写入。终止事件须先于下一次打开入队。 |
| 隐 | `OnlineReaderSessionRecorder`、`OnlineReadingSession`、`finishSession` | 首个可读位置 → 前台计时 ↔ 暂停/换章 → 显式退出或清除时结束一次。墙钟记录时间，单调时钟累计有效时长；`OnlineReadingSessions.record` 决定是否写历史。 |
| 混 | `ReaderMarks`、`PageIdentity`、`ReaderMarkGate` | 页引用 → 同一标记的在途保护 → 添加/移除/失败 → 解锁和反馈。本地、在线分别适配存储，比较需考虑来源版本，不能只比页码。 |
| 隐 | `ReaderBookmarksSheet`、`ReaderViewModel.refreshBookmarkPages`、`ReadingPositionResolver`、`onlineBookmarkItems`、`OnlinePageResolution`、`selectResolvedPage` | 本地书签与历史共用定位规则：版本相同直接按页码定位；版本变化后，PDF 或无法按身份重定位的页面需确认相近位置。在线书签用原 `OnlinePageLocation` 对实际打开的卷解析，稳定 ID 命中或同版无 ID 才精确；旧序号 ID、版本变化需确认相近页，原 ID 消失则不可用。书签移除可撤销，在线跨章目标随本次点击传入。 |
| 隐 | `OnlineChapterVolume.MarkPage`、`OnlineReaderMarks`、`addPageFavorite` | 点击时固定卷、章节标题、页身份、版本、索引、取图目标和已有收藏，排队前占用原卷，结束或取消时释放。图片同步落盘后仅在同页尚无收藏时提交；冲突或提交前失败只清理本次文件。阅读器取消收藏时核对原记录，移除记录后再删图。旧卷和乱序回读不能覆盖当前标记。 |
| 隐 | `saveCurrentPageToGallery`、`setCurrentPageAsCover`、`GalleryExport` | 取当前卷与页 → 防重、读图、写入/失败 → 释放。申请卷失败不能锁死下一次导出；在线章没有本地封面设置。ZIP、图册和 PDF 的相册导出与收藏直写输出流；原尺寸 PDF 位图预计超过最大堆的四分之一时拒绝生成，指定尺寸的阅读渲染不受此限制。 |

## 历史、已保存、发现与在线详情

| 形态 | 状态归属 / 搜索入口 | 事件、状态与约束 |
| --- | --- | --- |
| 混 | `HistoryTimelineState`、`HistoryViewModel` | 本地流和在线快照 → 按日期合并、筛选 → 局部失败可重试。跨日更新分组；删除或清空后的旧读取不得恢复过期条目。 |
| 隐 | `continueReading`、`cancelPendingResolve`、`HistoryScreen` | 点记录 → 定位中 → 打开 / 等待近似位置确认 / 失效；换目标取消旧定位。删除可撤销，清空需确认并分别报告本地和在线结果。 |
| 混 | `SavedViewModel`、`SavedScreen` | 书签/收藏切换；缩略图按需加载或回退。隐藏已移除项 → 仓库对账 / 撤销。页面恢复或重试时订阅在线书签和收藏，首读后按变化更新，暂停时注销；失败不阻断本地流。 |
| 混 | `SavedViewModel.resolve`、`BookmarkRepository.resolve`、`BookmarkResolution`、`OnlineRecordModels.availabilityFor` | 已保存页点本地书签 → 异步定位 → 直达 / 确认近似页 / 不可用提示。留意连续点选和离页后的回调。在线书签、收藏和历史按 `availabilityFor` 核对记录归属与章节，再由阅读器用原位置验证实际页；在线记录刷新独立于本地流。 |
| 隐 | `FavoriteViewerScreen`、`FavoritesViewModel.openSource` | 初始图片定位 → 翻页、原书跳转、分享或导出 → 确认取消收藏 / 目标消失 → 退出并回传一次消息。Room v23 起本地收藏按来源和 `pageIdentity` 定位。旧收藏或无法解析身份的记录保留快照，不按页码猜测原页。 |
| 隐 | `DiscoverViewModel.refreshSources/loadFeeds` | 安装集 → 可用源及版本签名 → 并发读分类 → 选择/恢复内容流。安装集和内容流各有请求代次，部分源失败不抹掉可用源。 |
| 隐 | `moveFeed`、`onCategoryDragFinished` | 记住分类顺序 → 拖动中调整 → 结束时写回并对齐首项。首次读取旧顺序与用户编辑存在先后关系。 |
| 混 | [BrowseSessions](app/src/main/java/com/exio/inkleaf/ui/BrowseSessions.kt)、`BrowseLoad` | 选目标 → 恢复会话、缓存首屏、刷新或追加。只接受当前目标和代次；过期游标重新取首屏。失败记住重试首屏还是下一页。 |
| 隐 | `chooseFilter`、`replaceTargetFilters`、`normalizePageFilters` | 声明筛选与页面追加筛选合并 → 规范化默认值 → 失效项移除并切换请求键。列表、筛选和游标应来自同一会话。 |
| 显 | [DiscoverSearchState](app/src/main/java/com/exio/inkleaf/ui/DiscoverViewModel.kt)、`discoverSearchGridLayout` | 输入中 → 未选源 / 查询中 → 完成或失败。只有完成且所有源都无结果、无错误时显示整体空态。旧请求不能结束新刷新；页面收到系统返回或顶栏退出时清查询并回浏览。 |
| 隐 | `DiscoverScrollAnchorStore`、`PluginDiscoverScreen` | 按查询/源版本/筛选切换锚点 → 等待数据与网格 → 原条目或最近邻 → 恢复后继续记录。渲染的结构行必须与索引计算相同。 |
| 混 | `OnlineComicUiState`、`OnlineComicViewModel.refresh` | 路由摘要/本地快照 → 请求详情和章节 → 新数据 / 保留旧内容并提示 / 首次失败。`onlineComicReadingEntry` 分别处理续读和开读。 |
| 隐 | `OnlineComicViewModel.toggleBookmark` | 书架归属读取 → 待写意图 → 串行提交、版本对账 → 成功联动或失败恢复。这里的 bookmark 是整本上架，与阅读器的页书签分开。 |
| 混 | `OnlineFavoriteSheetState`、`runFavoriteAction` | 用户主动打开 / 上架触发 → 检查账号和偏好 → 读取选项、重选失效收藏夹 → 仅本地 / 网站写入 / 登录或失败重试。关闭时处理未完成任务。 |
| 混 | `WebsiteFavoritesModel`、`refreshIfInvalidated` | 会话切换清除旧列表 → 首屏、选夹、分页、选择和导入。延迟到当前操作结束再检查页面代次；书架读取失败保留上次归属。 |
| 隐 | `WebsiteFavorites.wholeFolder/subscribe/syncLocked` | 整夹遍历防游标循环；订阅先建立基线 → 定期/手动查新增 → 按夹报告失败。取消订阅不移除已上架内容。 |
| 隐 | `OnlineContentStore`、`OnlineContentRepository` | 同一进程内按规范文件路径共享锁和不可变快照。串行读取、合并 → 原子替换整份 JSON → 发布快照并通知受影响的订阅；写入失败保留原快照。下次读到文件替换、删除、读失败或恢复时使所有订阅重新读取。 |
| 混 | `OnlineContentRevision`、`OnlineAvailability` | 先注册再首读，异步结果发布前核对订阅版本。单独保存进度只通知书架和本书详情；网站收藏关注本源上架变化，历史与已保存各自关注记录及跳转信息。恢复按合并结果通知。源不可用、需登录、内容消失、暂时错误各有恢复条件；元数据失效与删除用户数据分开。 |

## 漫画源、运行时与账号

| 形态 | 状态归属 / 搜索入口 | 事件、状态与约束 |
| --- | --- | --- |
| 混 | `PluginRepoState`、`PluginRepoRepository` | 两处列表共享 Activity 状态。先读独立保存的 HTTPS 地址（旧缓存有地址时迁入），仅展示匹配目录；进入仓库无缓存就加载，两处列表进入时缓存满 4 小时则刷新。手动切仓取消旧请求，成功才替换地址，落盘串行；失败保留原目录，草稿错误随修改清除。 |
| 混 | `SourceListScreen`、`SourceLifecycleRows`、`PluginUpdatePlanner` | 已安装集合与目录按 ID 对照，安装状态未知时不显示可安装行。区分同版摘要冲突、不兼容、未激活及更新回退。已在盘的兼容新版只给单项重试；其他严格较新、可更新项才进入批量候选。 |
| 混 | `SourceInstallCoordinator`、`SourceUpdateReportStore` | 列表共享操作占用 → 单项或串行更新 → 重新读取安装状态 → 释放占用并通知发现与账号。运行环境不可用时停止，区分失败与未尝试。私有目录保存一份未解决记录，按仓库、源、原活动版本匹配，有目录条目时再核对目标版本及摘要。单项成功清除对应记录，重启不自动执行。 |
| 隐 | `ImportSourceScreens`、`SourceInstallCoordinator` | 文件或 HTTPS 链接 → 表单内单操作占用 → 复制或下载 → 原地显示结果。离开表单结束其协程作用域；回到管理页重新读取已安装列表。 |
| 混 | `PluginPackageDownloader`、`PluginPackageStore.installLocked`、`PluginPackageValidator` | 仅有预期摘要时允许复用或续传。校验包 → 有目录项时核对 ID 和版本 → 解包暂存 → 发布版本并写状态 / 拒绝或回滚 → 清理旧版本。同版本冲突、重复安装和降级分开处理。 |
| 混 | `PluginManager`、`PluginHealth` | 激活/停用、运行异常、存储损坏、恢复与卸载。检查已安装版本、活动版本、健康度；派生缓存和在线内容可用性也要同步。 |
| 混 | `PluginRuntimeManager.acquire`、`withRuntime` | 每个书源一次只执行 1 个顶层 RPC，排队时取消只移除等待者。最多 3 个活跃实例；满员时淘汰最久未用的空闲实例，全部忙碌则等待释放或超时。预留后在锁外启动和预热。 |
| 隐 | `KiteJsPluginRuntime`、`PluginPipes` | 按连接绑定独立隔离进程 → Binder 交接管道 → 发送引导代码和脚本 → 等待 `ready`。断连或死亡时只回收该连接，后续调用新建实例，不重放原请求。 |
| 隐 | `PluginRuntimeService`、`PluginBootstrap` | 在专用线程创建引擎 → 执行 `main.js`、校验注册 → 分发请求与 Host 回包。每次进入 JS 都清空可运行的微任务；顶层 Promise 已结算且无待答 Host 调用时才能发出完成帧。期限覆盖整次调用。 |
| 混 | `PluginRpcClient`、`PluginRpcMessage` | 请求 ID 配对 → 返回或报错。执行中取消先通知 `AbortSignal` 并取消 Host 任务，保留 `http.close`；等待 JS 完成及 Host 任务退出。500 ms 内无法确认、超时或强制中断均回收实例。 |
| 隐 | `PluginHostSession`、`PluginHostApi` | 主进程按连接确定书源并校验 Host 方法；HTTP 每源 4 路、全局 8 路。跟踪 OkHttp 回调、正文句柄和配额，分块读取、淘汰或关闭；连接关闭后阻止迟到的 Cookie 与 KV 写入。 |
| 隐 | `PluginNetworkPolicy`、`DohFallbackDns` | 路由与域名校验 → 系统解析、后备解析或失败；请求取消和网络变化影响重试。各路径均保留地址访问约束。 |
| 隐 | `PluginDescribeCache`、`PluginBrowseRepository` | 内存/磁盘命中 → 过期刷新、按键串行发布或清除。源代次和首屏修订号制约迟到写入。 |
| 隐 | `SourceDetailViewModel.load/describe/launchOperation` | 载入源 → 读取设置与动作、观察账号 → 部分失败重试；切源取消旧任务。保存、动作、重置、恢复和卸载受忙碌状态约束。 |
| 隐 | `SourceSettingsDraft`、`SourceDetailScreen` | 描述符确定可持久化项 → 编辑、保护值确认或取消 → 返回或执行动作前保存。每次只确认已成功应用的修订，保存期间的新编辑接着写，失败保留草稿供重试。 |
| 隐 | `PluginManager.saveSettings`、`PluginRuntimeManager.commitSettings` | 有待保存的设置时取消详情页的后台会话检查。等待同源调用结束 → 写入设置、回收旧实例、清除描述缓存 → 释放调用许可 → 清除浏览缓存、使详情和章节过期。 |
| 混 | `SourceActionRunner`、`SourceSessionHint`、`PluginSessionStateRepository` | 登录/退出结果改变提示；要求认证使提示失效；会话检查按修订号对账。账号写入绑定当前身份，显示提示不能替代服务端鉴权。 |
| 隐 | `SourceAccountsScreen`、`AccountSheet` | 读取各源 → 空、部分失败或账号列表 → 进入账号、登录、退出、修改联动偏好 → 返回刷新。切换账号时核对收藏夹和订阅归属。 |

## 设置、备份、更新与诊断

| 形态 | 状态归属 / 搜索入口 | 事件、状态与约束 |
| --- | --- | --- |
| 隐 | `ThemeSettingsScreen.requestBack`、`persistTheme` | 基线 → 草稿预览 → 防抖保存；返回时串行写到最新草稿，失败可继续编辑，或明确放弃未保存修改并采用最近成功写入值。`planThemeApplication` 决定是否同步夜间模式、显式重建。 |
| 隐 | `SettingsScreen`、`SettingsViewModel.storageOperation` | 选目标、确认迁移或合并 → 一个存储任务报告进度 → 成功/失败消息 → 消费。系统选择器取消时不开始任务。 |
| 隐 | [LibraryBackup](app/src/main/java/com/exio/inkleaf/data/LibraryBackup.kt) 的 `capture/export/restore` | 写出 v3，接受 v1～v3。读入 → 校验、匹配副本和章节、合并记录及进度 → 发布并清理。检查部分恢复、待重新授权目录及未完成输出。合并规则见下。 |
| 隐 | `setCacheLimit`、`clearOnlineCache` | 修改预算 → 执行回收 → 重算；手动清除另有确认、防重和失败反馈。重算占用失败不能掩盖清理失败。 |
| 显 | [AppUpdateState](app/src/main/java/com/exio/inkleaf/update/AppUpdate.kt) | 行内按钮或新版对话框 → 复核清单 → 变更后重新确认 / 下载 → 待安装 ↔ 等待授权 → 正在安装 ↔ 系统要求确认 → 完成 / 取消 / 失败。拒绝授权后由用户重试，关闭后忽略授权结果。仅在设置页恢复到前台后提交或打开确认界面。 |
| 隐 | `SettingsScreen.inlineOffer`、`AppUpdate.checkSilently`、`AppUpdateApkDownloader` | 进入设置时仅空闲状态可静默检查。行内保留当次清单条目，手动检查或下载使较早的静默结果失效。发布工作流在 schema 2 清单写入摘要和长度；客户端要求 SHA-256，长度提供时必须匹配。临时文件校验后发布，复用和写入安装会话时重新校验。 |
| 隐 | [AppUpdateInstaller](app/src/main/java/com/exio/inkleaf/update/AppUpdateInstaller.kt)、[AppUpdateReceiver](app/src/main/java/com/exio/inkleaf/update/AppUpdateReceiver.kt) | 核对包名、目标版本和版本递增。Android 12+ 正式版按会话 ID 接收结果，单次等候上限 3 分钟；失去原页面后不从后台弹确认，失败或取消时释放会话。进程中断后不自动重试，下一次安装前清理遗留会话。提交前在不备份目录记录目标；收到自身替换广播后消费一次，仅来源为自身、版本匹配、两分钟内且亮屏解锁时尝试重开。旧系统和调试版走原系统安装入口，交接不表示安装成功。 |
| 隐 | `LocalDiagnostics`、`AppErrorReporter`、`DiagnosticsSheet` | 安装收集器 → 记录、脱敏、快照和历史轮换 → 选择报告、附图、复制或导出、确认删除。注意当前预览和所选历史报告的区别。 |
| 隐 | `SnackbarMessageEffect`、`Feedback`、`ErrorStateUi` | 消息产生 → 显示、撤销/复制、超时或替换 → 消费。核对离开页面、重组和新消息到达时哪个操作仍有效。 |

[发布工作流](.github/workflows/android-release.yml)依据 `release-manifest` 分支的清单和已发布版本递增 `versionCode`。首次发布前需准备基线清单，读取失败时停止发布。

### 本地历史与收藏的备份合并规则

- 只导出已达标的历史。可续会话按最后持久化的检查点导出为已结束快照，恢复后不占用本机的可续会话槽。撤销删除也可能产生结束原因 `UNKNOWN` 的快照。
- 同一会话 ID 下，保留本机可续会话和已有明确结束原因的记录。只有本机快照为 `UNKNOWN`、书籍键与开始时间一致、检查点和累计时长均未倒退，且至少一项推进或补齐结束原因，才用导入记录更新。
- 新收藏按来源和页面身份去重，图册重排后按身份重新定位。无身份的旧收藏按来源、原页码和添加时间去重，保留原页码，可与同页新收藏共存。

### 待实机验证（`b9df3d3`）

- [ ] 从 Room v22 升至 v23，保留旧收藏并在同页新增收藏。重排图册后检查两份快照和跳转目标，重复导入 v3 备份应无重复记录。
- [ ] 中断进程后恢复阅读，再分别前调、回拨系统时间。核对前台时长、结算时间和跨设备连续导入新旧检查点的结果。
- [ ] 收藏长图和大 PDF 页面并导出到相册。观察峰值内存，检查超限提示、取消后的临时文件清理和成功导出的图片完整性。

## 插件脚本和调试入口

| 形态 | 状态归属 / 搜索入口 | 事件、状态与约束 |
| --- | --- | --- |
| 隐 | [共用脚本](plugin-sources/shared/runtime.js) `responseText`、`requestText` | 宿主响应 → 分段读取、结束或中止。请求生命周期与宿主 `PluginHostSession` 一起看。 |
| 隐 | [copycomic](plugin-sources/copycomic/src/main.js)、[zaimanhua](plugin-sources/zaimanhua/src/main.js) | 设置在实例内首次读取并复用。页面缓存用 `accessScope` 区分画质，拷贝漫画按原图开关、再漫画按回退后选用的图片列表区分。浏览、搜索或章节请求推进页码/偏移，结束时停止提供下一页。 |
| 隐 | `orderedImageRevision`、`bindLegacyPageOrdinals` | 拷贝漫画、绅士漫画、再漫画无稳定页 ID，按有序图片列表生成版本。目录日期和页数不能验证原页。旧插件返回的序号 ID 在建卷、缓存和刷新前转换成独立的列表版本与页序号；旧记录、收藏快照和移除键保持原样。 |
| 隐 | [jmcomic](plugin-sources/jmcomic/src/main.js) `endpoints`、`apiRequest` | 读取设置和已记住的地址 → 发现、尝试候选、切换或刷新 → 成功或耗尽。 |
| 隐 | [wnacg](plugin-sources/wnacg/src/main.js) `hostQueue`、`autoLogin`、`checkSession` | 主机发现、优先级变化、登录失败记录、自动登录和会话核验相互影响；收藏夹选项与写入需对应同一账号。 |
| 隐 | [picacg](plugin-sources/picacg/src/main.js) `clientFor`、`checkSession`、`setFavorite` | 登录/退出与会话检查改变授权请求；收藏动作先核对当前值。`collectPages` 汇集分页结果。 |
| 隐 | [inkleaf-fixture](plugin-sources/inkleaf-fixture/src/main.js)、`app/src/debug` | 示例源保存搜索计数；诊断入口单独管理运行中、终止与恢复、报告输出及 ADB 安装结果，不属于正式导航。 |

## 改动时如何使用

1. 先定位状态所有者和事件携带的身份：哪一本、哪一页、哪一个账号、哪一次请求。核对同名动作的其他入口，尤其是系统返回、恢复前台和重试。
2. 互斥阶段有不同数据时，优先让阶段持有自己的数据，例如 `AdjacentLoad.Ready` 持有卷。能同时成立的事实分别保留，例如预取已完成和读者已翻到分隔页。
3. 从成功路径反查最后一步能安全撤销的位置。撤销、取消、迟到结果、部分成功和提交后清理各自核对；明确哪些东西跨配置变化、导航或进程重启仍然有效。
4. 改动入口、状态归属或恢复语义时同步更新对应行。界面走查用 [UI-REVIEW.md](UI-REVIEW.md)，已有问题见 [UI-ISSUES.md](UI-ISSUES.md)。

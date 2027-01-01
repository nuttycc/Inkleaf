# Inkleaf 静态审查 · 2027-01-01

基线：`main` 的 `a159de8`。本轮扫描了受版本控制的应用、漫画源、脚本、构建配置和项目文档，对下列路径做了调用链复核。未逐行人工审阅所有文件；未执行 Gradle 编译、测试、真机操作、插件联网或发布。仓库内工具自身的实现、二进制依赖、生成物和未跟踪的图标草稿不在审查范围内。

## 优先决定

| 优先级 | 已确认的行为及影响 | 建议与取舍 |
| --- | --- | --- |
| 高 | [本地收藏](app/src/main/java/com/exio/inkleaf/data/db/FavoritePageEntity.kt#L12) 用书籍键和页序号去重，[阅读器](app/src/main/java/com/exio/inkleaf/ui/ReaderMarks.kt#L142) 也按页序号查询。图册插页、PDF 章节重排后，快照仍在，但星标或跳转可能落到另一页。 | 确定是否将收藏绑定到稳定页面标识。建议有标识的记录跟随原页；旧记录无法核对时只保留快照，避免猜测对应关系。需要 Room 和备份格式迁移。 |
| 高 | [历史列表](app/src/main/java/com/exio/inkleaf/data/db/ReadingSessionDao.kt) 包含所有已达保留条件的状态，[手动备份](app/src/main/java/com/exio/inkleaf/data/LibraryBackup.kt#L189) 只导出已结束的本地会话。进程中断后直接备份，最近一条可见记录可能缺失。 | 确定是否把可续会话按最后检查点导出成已结束记录，以及与另一台设备同一会话的冲突规则。 |
| 高 | [本地计时](app/src/main/java/com/exio/inkleaf/data/ReadingSessionRules.kt#L59) 用墙钟计算时长，回拨时抛异常，[记录器](app/src/main/java/com/exio/inkleaf/ui/ReaderSessionRecorder.kt#L129) 会忽略写入错误。在线会话已使用单调时钟。 | 建议本地也用单调时钟累计前台时长，墙钟只负责日历和跨进程时间；先明确回拨时的恢复窗口与结束时间。 |
| 高 | [ZIP 封面](app/src/main/java/com/exio/inkleaf/data/ComicRepository.kt#L1653) 和[整页导出](app/src/main/java/com/exio/inkleaf/data/ComicBook.kt#L58) 仍一次读完整个解压条目。长图可能造成很高的峰值内存。 | 用实际大文件核对内存，优先让封面走流式采样。整页导出要保留原图，建议流式复制；如需限制大小，先确定用户可接受的上限。 |

## 性能与产品边界

| 优先级 | 位置与现状 | 建议 |
| --- | --- | --- |
| 中 | [本地历史](app/src/main/java/com/exio/inkleaf/data/ReadingSessionRepository.kt#L42) 默认只查最近 250 条；[在线历史](app/src/main/java/com/exio/inkleaf/ui/HistoryViewModel.kt#L150) 汇总全部。旧本地记录仍在数据库中，清空操作也会删除它们。 | 决定保留“最近记录”还是支持向前加载；前者应明确显示范围，后者需要统一两类历史的排序和游标。 |
| 中 | [在线记录](app/src/main/java/com/exio/inkleaf/plugin/OnlineContentRepository.kt#L706) 在锁内读写整份 JSON。阅读进度、书架和历史共享文件；[备份恢复](app/src/main/java/com/exio/inkleaf/data/LibraryBackup.kt#L614) 还可能逐页或逐条查询 Room。 | 先测大书架的写入延迟和恢复查询数，再考虑分书存储、批量查重。迁移时需保证旧记录可恢复。 |
| 中 | [已保存](app/src/main/java/com/exio/inkleaf/ui/SavedViewModel.kt#L55) 持有访问过的书签缩略图，清理依赖书签消失。快速滚动时已离屏的解码任务也可能继续。 | 用大量书签观察堆占用，按字节限制位图缓存；取消离屏任务时保留重新加载能力。 |
| 中 | [本地阅读器](app/src/main/java/com/exio/inkleaf/ui/ReaderViewModel.kt) 在选好初始页后就报告页面可见。慢解码和首图失败可能计入有效阅读。退出时最后一次进度写入仍是尽力保存。 | 确认是否必须等首图真正显示才开始计时，以及退出写入失败时是否需要跨页面提示或持久重试。 |
| 低 | [自然排序](app/src/main/java/com/exio/inkleaf/data/ChapterSort.kt#L34) 沿用旧规则，超过 `Long` 范围的数字段按 0 比较。 | 若要按任意长度排序，先去前导零，再比较长度和数字。既有文件顺序可能改变，需确认旧进度如何定位。 |

## 构建与维护

- **中 · 更新协议**：[发布工作流](.github/workflows/android-release.yml) 提供 APK 摘要和长度，[应用清单模型](app/src/main/java/com/exio/inkleaf/update/AppUpdateManifest.kt#L15) 允许两者缺省。当前保留兼容性；建议确认历史清单后再决定是否要求两者必填。
- **中 · 首次发布**：[工作流](.github/workflows/android-release.yml#L96) 在计算版本号时必须先读到旧清单，后面的首次建分支逻辑无法补救此前的失败。建议明确由维护者初始化基线，保留读取失败即停止的保护。另请确认[本地 release](app/build.gradle.kts#L77) 缺少签名配置时是否仍应使用调试签名。
- **低 · 维护成本**：[阅读器](app/src/main/java/com/exio/inkleaf/ui/ReaderScreen.kt)、[书架](app/src/main/java/com/exio/inkleaf/ui/ShelfScreen.kt)、[发现](app/src/main/java/com/exio/inkleaf/ui/PluginDiscoverScreen.kt) 都超过 1,500 行。建议下次调整对应功能时分别提取手势与页面显示、批量操作、搜索与筛选，避免一次性改变导航状态的生命周期。
- **低 · 文档与依赖**：`exifinterface` 和 `ui-tooling-preview` 未发现直接调用，可能用于固定传递版本或开发工具；确认解析后的依赖图再移除。

## 合并前最有价值的设备复核

1. 短读、翻页、切后台再回到起始页，检查历史保留；进程重建后删除暂停记录再撤销，确认只有一条记录，续读槽可正常使用。
2. 冷启动立即混合导入 JPEG 与需要转码的图片；恢复缺图的图册，检查本机独有页面仍缺失时能否正确提示。用原文件核对导出的收藏图。
3. 切换含空白页或不可用章节的 PDF 系列，检查封面、从历史续读、取消定位和返回。用低存储空间复核进度写入失败提示。
4. 从目录安装和手动链接安装分别复核；核对目录版本不符、传输中断、同地址换包、重装后浏览缓存。复核应用更新下载取消、重新下载与权限返回。

上述设备场景尚未执行。[UI-ISSUES.md](UI-ISSUES.md) 中已有的待复核项仍保持原状态。

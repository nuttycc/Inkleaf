package com.exio.inkleaf.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.data.AddFolderOutcome
import com.exio.inkleaf.data.AddSeriesFolderOutcome
import com.exio.inkleaf.data.AlbumExporter
import com.exio.inkleaf.data.CbzDestination
import com.exio.inkleaf.data.ComicRepository
import com.exio.inkleaf.data.CoverAspect
import com.exio.inkleaf.data.CoverCrop
import com.exio.inkleaf.data.GridColumnsMode
import com.exio.inkleaf.data.GroupWriteOutcome
import com.exio.inkleaf.data.LibraryScanner
import com.exio.inkleaf.data.ScanResult
import com.exio.inkleaf.data.SeriesScanConfirmation
import com.exio.inkleaf.data.ShelfFilter
import com.exio.inkleaf.data.ShelfGroupFilter
import com.exio.inkleaf.data.ShelfLayoutSettings
import com.exio.inkleaf.data.ShelfSettingsRepository
import com.exio.inkleaf.data.ShelfSourceFilter
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.ComicEntity
import com.exio.inkleaf.data.db.FolderWithCount
import com.exio.inkleaf.data.db.GroupWithCount
import com.exio.inkleaf.data.db.OnlineComicGroupEntity
import com.exio.inkleaf.data.fileNameForTitle
import com.exio.inkleaf.plugin.OnlineComicRecord
import com.exio.inkleaf.plugin.OnlineContentRevision
import com.exio.inkleaf.plugin.OnlineUserReference
import com.exio.inkleaf.plugin.PluginChapterRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 扫描状态：进行中（区分用户手动发起）/ 一次性提示消息（展示后清空）。 isManual 决定 UI 表现：手动刷新有下拉指示器和结果反馈，自动扫描全静默 */
data class ScanState(
    val isScanning: Boolean = false,
    val isManual: Boolean = false,
    val message: String? = null,
    val seriesConfirmations: List<SeriesScanConfirmation> = emptyList(),
)

internal fun observeOnlineRecords(
    revisions: Flow<OnlineContentRevision>,
    read: suspend () -> List<OnlineComicRecord>,
): Flow<List<OnlineComicRecord>> =
    revisions.mapNotNull { revision ->
        if (!revision.isCurrent) return@mapNotNull null
        val records =
            try {
                withContext(Dispatchers.IO) { read() }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // A corrupt snapshot should hide online entries, not stop this revision stream.
                emptyList()
            }
        currentCoroutineContext().ensureActive()
        records.takeIf { revision.isCurrent }
    }

class ShelfViewModel(app: Application) : AndroidViewModel(app), DefaultLifecycleObserver {
    private val repo = ComicRepository(app)
    private val albumExporter = AlbumExporter(app)
    private val settingsRepo = ShelfSettingsRepository(app)

    private val onlineRepo = (app as InkleafApplication).onlineContentRepository
    val folders: StateFlow<List<FolderWithCount>?> =
        repo.observeFolders().stateIn(viewModelScope, SharingStarted.Lazily, null)
    private val preferences = app.getSharedPreferences("shelf_updates", Context.MODE_PRIVATE)
    val autoCheck = MutableStateFlow(preferences.getBoolean("enabled", false))
    val checking = MutableStateFlow(false)

    fun enableUpdates(enabled: Boolean) {
        preferences.edit().putBoolean("enabled", enabled).apply()
        autoCheck.value = enabled
        if (enabled) checkUpdates()
    }

    fun checkUpdates(manual: Boolean = true) {
        if (checking.value) return
        checking.value = true
        viewModelScope.launch {
            try {
                val app = getApplication<InkleafApplication>()
                var failed = 0
                var updated = 0
                withContext(Dispatchers.IO) {
                    val plugins = app.pluginManager.installed().associateBy { it.state.pluginId }
                    for (record in onlineRepo.listBookmarked()) {
                        if (
                            record.detail?.status?.lowercase() in
                                setOf("completed", "finished", "已完结", "完结")
                        )
                            continue
                        val id = record.key.pluginId
                        val version = plugins[id]?.state?.activeVersion ?: continue
                        try {
                            val response =
                                app.pluginCatalog.chapters(
                                    id,
                                    PluginChapterRequest(
                                        record.key.sourceId,
                                        record.detail?.opaqueContext,
                                    ),
                                )
                            if (response.chapters.isEmpty() && record.chapters.isNotEmpty()) {
                                failed++
                                continue
                            }
                            if (
                                onlineRepo
                                    .recordChapters(id, response, version)
                                    .newChapterIds
                                    .isNotEmpty()
                            )
                                updated++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed++
                        }
                    }
                }
                preferences.edit().putLong("last", System.currentTimeMillis()).apply()
                if (manual) showMessage("$updated 本有新章节" + if (failed > 0) "，$failed 本检查失败" else "")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (manual) showMessage("无法检查更新，请稍后重试")
            } finally {
                checking.value = false
            }
        }
    }

    /** 阅读页覆盖书架时仍持续刷新在线快照，返回书架直接拿到最新记录。 */
    private val onlineRecords =
        observeOnlineRecords(onlineRepo.shelfChanges()) {
            onlineRepo.list().filter {
                it.position != null || OnlineUserReference.BOOKMARK in it.references
            }
        }

    private val onlineMemberships: Flow<List<OnlineComicGroupEntity>> =
        repo.observeOnlineGroups().catch {
            // Degrade to ungrouped online entries. A failed Room flow cannot recover until this
            // ViewModel is recreated, but online comics must remain visible.
            emit(emptyList())
        }

    private val onlineEntries: SharedFlow<List<ShelfEntry.Online>> =
        combine(onlineRecords, onlineMemberships, ::onlineShelfEntries)
            .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)

    val groups: StateFlow<List<GroupWithCount>?> =
        combine(
                repo.observeGroups(),
                // Local group management stays available while online counts are still loading.
                onlineEntries.onStart { emit(emptyList()) },
                ::withOnlineGroupCounts,
            )
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // Share one DataStore subscription. Only the controls may use a default before it emits.
    val filter: StateFlow<ShelfFilter?> =
        settingsRepo.filter.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val loadedFilter = filter.filterNotNull()

    /** One presentation state gates the first frame on both stores and keeps ordering stable. */
    internal val shelfState: StateFlow<ShelfUiState?> =
        combine(
                repo.observeAll(),
                repo.observeAllChapters(),
                onlineEntries,
                loadedFilter,
                ::buildShelfEntries,
            )
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 排版设置。initial 给默认构造的设置对象：DataStore 首次发射前 网格就有合法参数可用，且默认值与"从未写入"的语义一致，不会闪变 */
    val layoutSettings: StateFlow<ShelfLayoutSettings> =
        settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Lazily, ShelfLayoutSettings())

    val lastPickedFolder: StateFlow<String?> =
        settingsRepo.lastPickedFolder.stateIn(viewModelScope, SharingStarted.Lazily, null)

    private fun rememberLastPickedFolder(uri: Uri) {
        viewModelScope.launch { settingsRepo.rememberLastPickedFolder(uri.toString()) }
    }

    fun setColumns(value: GridColumnsMode) {
        viewModelScope.launch { settingsRepo.setColumns(value) }
    }

    fun setAspect(value: CoverAspect) {
        viewModelScope.launch { settingsRepo.setAspect(value) }
    }

    fun setCrop(value: CoverCrop) {
        viewModelScope.launch { settingsRepo.setCrop(value) }
    }

    private val _scanState = MutableStateFlow(ScanState())
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    private var scanJob: Job? = null
    private var subscriptionJob: Job? = null
    private var coverJob: Job? = null
    private var albumExportJob: Job? = null

    init {
        // 进程级生命周期：ON_START 只在"App 从后台回到前台"时发生——
        // 页面导航、旋转屏幕、弹对话框都不影响进程状态，不会误触发。
        // 注册时 Lifecycle 会把当前状态回放给新观察者（进程此刻已是
        // STARTED），onStart 随注册立即执行一次，冷启动首扫由同一条
        // 路径覆盖——不再需要单独的 init { refresh() }
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        // 如果当前筛选的分组被删除，回到"全部"；否则用户会看到一个
        // 永远为空、也没有入口解释原因的书架。
        viewModelScope.launch {
            combine(groups, loadedFilter) { groups, filter -> groups?.let(filter::missingGroupId) }
                .collect { missingId ->
                    // The groups flow can lag a just-created group, so confirm before resetting.
                    if (missingId != null && !repo.groupExists(missingId)) {
                        settingsRepo.updateFilter { it.withoutGroup(missingId) }
                    }
                }
        }
    }

    /** App 回到前台（含冷启动）：自动同步书架。 不做冷却节流：扫描是每目录一次 IPC 的轻量遍历且全程静默， 而"刚去文件管理器改完文件切回来"恰恰是最该扫的时刻 */
    override fun onStart(owner: LifecycleOwner) {
        refresh()
        if (subscriptionJob?.isActive != true) {
            subscriptionJob =
                viewModelScope.launch(Dispatchers.IO) {
                    val app = getApplication<InkleafApplication>()
                    try {
                        app.websiteFavorites.syncSubscribed(app.pluginManager.installed())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        /* A failed source listing must not interrupt local reading. */
                    }
                }
        }
        if (
            autoCheck.value &&
                System.currentTimeMillis() - preferences.getLong("last", 0L) >= 6 * 60 * 60_000L
        ) {
            checkUpdates(manual = false)
        }
    }

    /** 手动/自动刷新入口；Job.isActive 一行实现"扫描中不重复扫" */
    fun refresh(manual: Boolean = false) {
        if (scanJob?.isActive == true || _scanState.value.seriesConfirmations.isNotEmpty()) return
        scanJob =
            viewModelScope.launch {
                _scanState.value = ScanState(isScanning = true, isManual = manual)
                val result = repo.syncAllFolders(checkStandalone = manual)
                val problems = result.failedFolders + result.warnings
                _scanState.value =
                    ScanState(
                        isScanning = false,
                        isManual = manual,
                        seriesConfirmations =
                            result.seriesConfirmations.takeIf { manual }.orEmpty(),
                        message =
                            when {
                                problems.isNotEmpty() -> problems.joinToString("；")
                                // 只有手动刷新才汇报变化；自动扫描静默，无变化也不打扰
                                manual -> summarize(result)
                                else -> null
                            },
                    )
                // 扫描完在后台补封面（独立 Job：补封面期间不阻塞下一次刷新）
                if (coverJob?.isActive != true) {
                    coverJob = viewModelScope.launch { repo.backfillCovers() }
                }
            }
    }

    /** 手动刷新的结果反馈；书架无变化时返回 null（安静收起） */
    private fun summarize(result: ScanResult): String? {
        val parts = buildList {
            if (result.added > 0) add("本地书库新增 ${result.added} 本，长按可加入书架")
            if (result.markedMissing > 0) add("${result.markedMissing} 本失效")
            if (result.restored > 0) add("恢复 ${result.restored} 本")
        }
        return if (parts.isEmpty()) null else parts.joinToString("，")
    }

    private fun scanLimitLabel(limit: LibraryScanner.ScanLimit): String =
        when (limit) {
            LibraryScanner.ScanLimit.PDFS -> "PDF 数量"
            LibraryScanner.ScanLimit.DIRECTORIES -> "目录数量"
            LibraryScanner.ScanLimit.ENTRIES -> "文件项目数量"
            LibraryScanner.ScanLimit.DEPTH -> "目录深度"
        }

    fun consumeMessage() {
        _scanState.value = _scanState.value.copy(message = null)
    }

    /**
     * 从书架 FAB 菜单添加库目录。编排在 Repository（与设置页共享）， 这里只把结果映射到 Snackbar：用户主动发起的操作必须有反馈，
     * 即使"什么都没扫到"也要说一声，不能毫无动静
     */
    fun addFolder(uri: Uri) {
        rememberLastPickedFolder(uri)
        viewModelScope.launch {
            val msg =
                try {
                    when (val outcome = repo.addFolderAndSync(uri)) {
                        AddFolderOutcome.Duplicate -> "该目录已在漫画库中"
                        is AddFolderOutcome.Rejected -> outcome.message
                        is AddFolderOutcome.Added ->
                            summarize(outcome.scan)
                                ?: if (outcome.scan.alreadyInLibrary > 0) {
                                    "已关联文件夹，漫画已在本地书库"
                                } else {
                                    "已添加目录，未发现漫画文件"
                                }
                    }
                } catch (e: SecurityException) {
                    "无法获得该目录的持久访问权限"
                }
            _scanState.value = _scanState.value.copy(message = msg)
        }
    }

    /** A picker result takes precedence over the foreground refresh started on return. */
    fun addSeriesFolder(
        uri: Uri,
        comicId: Long? = null,
        confirmation: SeriesScanConfirmation? = null,
    ) {
        scanJob?.cancel()
        if (confirmation == null) rememberLastPickedFolder(uri)
        scanJob =
            viewModelScope.launch {
                _scanState.value = ScanState(isScanning = true, isManual = true)
                val msg =
                    try {
                        val outcome =
                            withContext(Dispatchers.IO) {
                                repo.addSeriesFolderAndSync(
                                    treeUri = uri,
                                    comicId = comicId,
                                    approvedLargeScan = confirmation?.allowLargeScan == true,
                                    approvedLegacyLink = confirmation?.legacyComicTitle != null,
                                )
                            }
                        when (outcome) {
                            is AddSeriesFolderOutcome.Duplicate -> "该文件夹已在书库中，请选择其他文件夹"
                            is AddSeriesFolderOutcome.Empty ->
                                buildString {
                                    append("所选目录中没有可导入的 PDF 文件")
                                    if (outcome.inaccessibleDirectoryCount > 0) {
                                        append("；${outcome.inaccessibleDirectoryCount} 个目录无法扫描")
                                    }
                                    if (outcome.skippedVirtualPdfCount > 0) {
                                        append("；跳过 ${outcome.skippedVirtualPdfCount} 个虚拟 PDF")
                                    }
                                }

                            is AddSeriesFolderOutcome.Added ->
                                buildString {
                                    if (outcome.reconnected) {
                                        append("已重新关联《${outcome.comic.title}》")
                                        if (
                                            outcome.chaptersAdded > 0 &&
                                                confirmation?.legacyComicTitle == null
                                        ) {
                                            append("；新增 ${outcome.chaptersAdded} 章")
                                        }
                                    } else {
                                        append(
                                            "本地书库已收录《${outcome.comic.title}》，共 ${outcome.chaptersAdded} 章"
                                        )
                                    }
                                    if (outcome.duplicateNameCount > 0) {
                                        append("；${outcome.duplicateNameCount} 个同名章节已用路径区分")
                                    }
                                    if (outcome.inaccessibleDirectoryCount > 0) {
                                        append("；跳过 ${outcome.inaccessibleDirectoryCount} 个无法扫描的目录")
                                    }
                                    if (outcome.skippedVirtualPdfCount > 0) {
                                        append("；跳过 ${outcome.skippedVirtualPdfCount} 个虚拟 PDF")
                                    }
                                }

                            is AddSeriesFolderOutcome.NeedsConfirmation -> {
                                _scanState.value =
                                    ScanState(seriesConfirmations = listOf(outcome.request))
                                return@launch
                            }

                            is AddSeriesFolderOutcome.HardLimit ->
                                "目录超过安全扫描上限（${scanLimitLabel(outcome.limit)}）"

                            is AddSeriesFolderOutcome.Overlap ->
                                "与《${outcome.comicTitle}》有 ${outcome.fileCount} 个重复 PDF，未关联"

                            is AddSeriesFolderOutcome.Incomplete ->
                                "扫描不完整：已发现 ${outcome.discoveredPdfCount} 个 PDF，但有 " +
                                    "${outcome.inaccessibleDirectoryCount} 个目录无法访问，请稍后重试"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: SecurityException) {
                        "无法获得该目录的持久访问权限"
                    } catch (e: LibraryScanner.FolderAccessException) {
                        "无法访问该目录，可能权限被撤销或目录已被删除"
                    } catch (e: IllegalStateException) {
                        e.message ?: "无法核对 PDF 章节，请重新选择文件夹"
                    } catch (_: Exception) {
                        "关联 PDF 文件夹失败，请稍后重试"
                    }
                _scanState.value = ScanState(message = msg)
            }
    }

    fun confirmSeriesScan() {
        val confirmations = _scanState.value.seriesConfirmations
        val request = confirmations.firstOrNull() ?: return
        val remaining = confirmations.drop(1)
        _scanState.value = ScanState(seriesConfirmations = remaining)
        request.folderId?.let { folderId ->
            if (scanJob?.isActive == true) return
            scanJob =
                viewModelScope.launch {
                    _scanState.value = ScanState(isScanning = true, isManual = true)
                    val result = repo.approveSeriesFolderExpansion(folderId)
                    _scanState.value =
                        ScanState(
                            message =
                                (result.failedFolders + result.warnings).joinToString("；").ifBlank {
                                    "目录同步完成"
                                },
                            seriesConfirmations = remaining,
                        )
                }
        } ?: addSeriesFolder(request.treeUri.toUri(), request.comicId, request)
    }

    fun dismissSeriesScanConfirmation() {
        val confirmations = _scanState.value.seriesConfirmations
        if (confirmations.isEmpty()) return
        _scanState.value = ScanState(seriesConfirmations = confirmations.drop(1))
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        _scanState.value = ScanState(message = "已取消扫描")
    }

    private fun manage(action: suspend () -> String) {
        viewModelScope.launch {
            try {
                showMessage(withContext(Dispatchers.IO) { action() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage(e.message ?: "操作失败，请稍后重试")
            }
        }
    }

    internal suspend fun describeStorage(comic: ComicEntity): String =
        try {
            repo.describeStorage(comic)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "暂时无法读取保存位置和大小"
        }

    fun deleteComic(comic: ComicEntity) = manage {
        repo.deleteComic(comic)
        "已从书库删除《${comic.title}》"
    }

    fun setOnShelf(comic: ComicEntity, value: Boolean) = manage {
        repo.setOnShelf(comic.id, value)
        if (value) "已加入书架" else "已移出书架，可在本地书库找回"
    }

    fun shelveFolder(folderId: Long) = manage { "已将 ${repo.shelveFolder(folderId)} 本漫画加入书架" }

    fun copyArchive(id: Long, uri: Uri) = manage {
        repo.importComic(uri, replaceId = id)
        "已保存独立副本，阅读记录和书签已保留"
    }

    fun reconnectArchive(id: Long, uri: Uri, restoreCopy: Boolean) = manage {
        if (restoreCopy) {
            repo.restoreCopy(id, uri)
            return@manage "已在应用内恢复副本，阅读记录和书签已保留"
        }
        try {
            repo.addOrGetComic(uri, reconnectId = id)
            "已重新关联原文件，阅读记录和书签已保留"
        } catch (_: SecurityException) {
            "无法长期访问所选文件，请先将它保存到可访问的文件夹"
        }
    }

    private suspend fun writeCopy(comic: ComicEntity, destination: CbzDestination) {
        if (comic.sourceType == BookSourceType.CREATED_ALBUM)
            return albumExporter.exportTo(comic.id, destination)
        repo.archives.exportCopy(comic, destination)
    }

    fun exportCopies(tree: Uri) = manage {
        val directory = checkNotNull(DocumentFile.fromTreeUri(getApplication(), tree))
        val list = shelfState.value?.library.orEmpty().map { it.comic }.filter { it.appOwned }
        var count = 0
        var firstFailure: String? = null
        for (comic in list) {
            try {
                writeCopy(comic, CbzDestination.InFolder(directory, fileNameForTitle(comic.title)))
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (firstFailure == null) firstFailure = comic.title
            }
        }
        val summary = "已导出 $count / ${list.size} 本漫画"
        if (firstFailure == null) summary else "$summary，请检查《$firstFailure》的副本和导出位置"
    }

    fun removeOnlineComic(record: OnlineComicRecord) {
        manage {
            // Group membership is kept so refollowing the comic restores its shelf organization.
            onlineRepo.setComicFollow(record.key.pluginId, record.key.sourceId, false)
            "已移出书架，网站收藏不变"
        }
    }

    fun shareAlbum(comic: ComicEntity, onReady: (Intent) -> Unit) {
        if (albumExportJob?.isActive == true) {
            showMessage("已有图册正在导出")
            return
        }
        showMessage("正在生成分享文件…")
        albumExportJob =
            viewModelScope.launch {
                try {
                    onReady(albumExporter.createShareIntent(comic.id))
                } catch (e: Exception) {
                    showMessage(e.message?.let { "生成分享文件失败：$it" } ?: "生成分享文件失败")
                }
            }
    }

    fun prepareAlbumFileName(comic: ComicEntity, onReady: (String) -> Unit) {
        viewModelScope.launch {
            try {
                onReady(albumExporter.suggestedFileName(comic.id))
            } catch (e: Exception) {
                showMessage(e.message?.let { "无法生成文件名：$it" } ?: "无法生成文件名")
            }
        }
    }

    fun exportAlbum(comicId: Long, title: String, uri: Uri) {
        if (albumExportJob?.isActive == true) {
            showMessage("已有图册正在导出")
            return
        }
        showMessage("正在导出漫画…")
        albumExportJob =
            viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        writeCopy(checkNotNull(repo.getComic(comicId)), CbzDestination.Picked(uri))
                    }
                    showMessage("已保存《$title》")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showMessage(e.message?.let { "保存失败：$it" } ?: "保存失败")
                }
            }
    }

    fun selectSource(value: ShelfSourceFilter) {
        viewModelScope.launch { settingsRepo.updateFilter { it.copy(source = value) } }
    }

    fun selectAllGroups() {
        viewModelScope.launch {
            settingsRepo.updateFilter { it.copy(group = ShelfGroupFilter.All) }
        }
    }

    fun toggleUngrouped() {
        viewModelScope.launch { settingsRepo.updateFilter { it.toggleUngrouped() } }
    }

    fun toggleGroup(groupId: Long) {
        viewModelScope.launch { settingsRepo.updateFilter { it.toggleGroup(groupId) } }
    }

    fun createGroup(name: String) {
        viewModelScope.launch {
            when (repo.createGroup(name)) {
                is GroupWriteOutcome.Success -> Unit
                GroupWriteOutcome.BlankName -> showMessage("分组名不能为空")
                GroupWriteOutcome.Duplicate -> showMessage("分组已存在")
                GroupWriteOutcome.Missing -> showMessage("分组不存在")
            }
        }
    }

    fun renameGroup(groupId: Long, name: String) {
        viewModelScope.launch {
            when (repo.renameGroup(groupId, name)) {
                is GroupWriteOutcome.Success -> Unit
                GroupWriteOutcome.BlankName -> showMessage("分组名不能为空")
                GroupWriteOutcome.Duplicate -> showMessage("分组已存在")
                GroupWriteOutcome.Missing -> showMessage("分组不存在")
            }
        }
    }

    /** The filter watcher in init returns a shelf filtered by this group to all groups. */
    fun deleteGroup(groupId: Long) {
        viewModelScope.launch { repo.deleteGroup(groupId) }
    }

    fun setComicGroup(comic: ComicEntity, groupId: Long?) {
        viewModelScope.launch {
            when (repo.setComicGroup(comic.id, groupId)) {
                is GroupWriteOutcome.Success -> showMessage(groupAssignmentMessage(groupId))
                GroupWriteOutcome.BlankName -> Unit
                GroupWriteOutcome.Duplicate -> Unit
                GroupWriteOutcome.Missing -> showMessage("分组不存在")
            }
        }
    }

    fun setOnlineComicGroup(record: OnlineComicRecord, groupId: Long?) {
        viewModelScope.launch {
            when (
                repo.setOnlineComicGroup(
                    pluginId = record.key.pluginId,
                    sourceId = record.key.sourceId,
                    groupId = groupId,
                )
            ) {
                is GroupWriteOutcome.Success -> showMessage(groupAssignmentMessage(groupId))
                GroupWriteOutcome.BlankName -> Unit
                GroupWriteOutcome.Duplicate -> Unit
                GroupWriteOutcome.Missing -> showMessage("分组不存在")
            }
        }
    }

    private fun groupAssignmentMessage(groupId: Long?): String {
        if (groupId == null) return "已设为未分组"
        val name = groups.value?.firstOrNull { it.group.id == groupId }?.group?.name
        return name?.let { "已移动到「$it」" } ?: "已设置分组"
    }

    fun showMessage(message: String) {
        _scanState.value = _scanState.value.copy(message = message)
    }

    /** 观察者持有 this，而 ProcessLifecycleOwner 是进程级单例： 不在这里移除，VM 会被它一直引用——内存泄漏 */
    override fun onCleared() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
    }
}

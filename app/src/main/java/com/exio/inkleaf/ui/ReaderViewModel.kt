package com.exio.inkleaf.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.data.BookmarkRepository
import com.exio.inkleaf.data.ChapterProgress
import com.exio.inkleaf.data.ComicOpenException
import com.exio.inkleaf.data.ComicRepository
import com.exio.inkleaf.data.ComicVolume
import com.exio.inkleaf.data.FavoriteRepository
import com.exio.inkleaf.data.PdfComicVolume
import com.exio.inkleaf.data.ReaderCache
import com.exio.inkleaf.data.ReadingPositionSnapshot
import com.exio.inkleaf.data.ReadingSessionComicRef
import com.exio.inkleaf.data.ReadingSessionEndReason
import com.exio.inkleaf.data.ReadingSessionRepository
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.BookmarkEntity
import com.exio.inkleaf.data.db.ComicEntity
import com.exio.inkleaf.data.db.FavoritePageEntity
import com.exio.inkleaf.data.galleryDisplayName
import com.exio.inkleaf.data.lastReadPdfChapter
import com.exio.inkleaf.data.saveImageBytesToGallery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/** 阅读页状态机：打开中 / 失败 / 就绪（带恢复的起始页码） */
sealed interface ReaderUiState {
    data object Loading : ReaderUiState

    data class Error(val error: ContentLoadError) : ReaderUiState

    data class Ready(
        val volume: ComicVolume,
        val startPage: Int,
        val title: String,
    ) : ReaderUiState
}

/**
 * 阅读页的状态与资源持有者。
 *
 * 为什么引入 ViewModel：它存活于 Activity 重建（旋转屏幕、深色模式切换等 "配置变更"）之外。之前 ComicBook 由 Composable 持有，旋转一次就要
 * 重新复制整个 zip；现在搬进 ViewModel，旋转时 state 原封不动， 界面瞬间恢复。
 */
class ReaderViewModel(
    app: Application,
    private val comicId: Long,
    private val previewUri: Uri? = null,
    private val initialPageOverride: Int? = null,
    private val initialPageIdentity: String? = null,
    private val resumeFromPersistedPosition: Boolean = false,
) : AndroidViewModel(app) {
    private val repo = ComicRepository(app)
    val importHint get() = repo.archives.importHint
    private val bookmarkRepo = BookmarkRepository(app, repo)
    private val favoriteRepo = FavoriteRepository(app)
    private val sessionRepo = ReadingSessionRepository.getInstance(app)
    private val applicationScope = getApplication<InkleafApplication>().applicationScope
    private val readerJob = viewModelScope.coroutineContext.job
    internal val pageBitmaps = ReaderPageBitmaps(viewModelScope)

    var state by mutableStateOf<ReaderUiState>(ReaderUiState.Loading)
        private set

    val isPreview = previewUri != null

    var isImporting by mutableStateOf(false)
        private set

    var importedComicId by mutableStateOf<Long?>(null)
        private set

    /**
     * 胶片条缩略图缓存（页码 → 已解码的迷你位图）。
     *
     * 放在 ViewModel 而不是 UI 层的三个理由：
     * 1. 旋转屏幕缓存不丢（与 book 同生命周期）；
     * 2. 预热协程由 viewModelScope 托管，退出阅读页自动取消；
     * 3. 预热与按需加载在同一处去重，不会重复解码。
     *
     * 预热只补当前页附近的空缺；达到预热上限后，胶片条和书签仍可按需加载任意页。
     */
    private val thumbnailCache = ReaderThumbnailCache<Int>()
    val thumbnails = thumbnailCache.images
    val bookmarkPages = mutableStateMapOf<Int, BookmarkEntity>()
    internal val resolvedBookmarks = mutableStateListOf<ResolvedReaderBookmark>()
    val staleBookmarkIds = mutableStateMapOf<Long, Unit>()
    val favoritePages = mutableStateMapOf<Int, FavoritePageEntity>()

    var readerMessage by mutableStateOf<String?>(null)
        private set

    var currentPage by mutableIntStateOf(0)
        private set

    /** 正在加载中的页码集合，配合 Mutex 实现去重 */
    private val thumbInFlight = mutableSetOf<Int>()
    private val thumbMutex = Mutex()
    private val thumbnailDecodeDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val thumbnailJobs = mutableSetOf<Job>()
    private var thumbnailPrewarmJob: Job? = null
    private var pendingPrewarmPage: Int? = null
    private var metadataBackfillJob: Job? = null
    private val bookmarkMutationMutex = Mutex()
    private var coverInFlight = false
    private var galleryExportInFlight = false

    private val progressWriteQueue =
        ReaderProgressWriteQueue<ChapterProgress>(
            scope = viewModelScope,
            delayMillis = PROGRESS_WRITE_INTERVAL_MS,
        ) { latest ->
            repo.saveProgress(
                comicId,
                comic?.sourceType ?: BookSourceType.EXTERNAL_ARCHIVE,
                latest,
            )
        }

    private var volume: ComicVolume? = null
    private var comic: ComicEntity? = null
    private var readerMarks: ReaderMarks? = null
    private var observedFavoriteSource: String? = null

    /** True after LeaveReader was dispatched; prevents double-complete on dispose. */
    private var sessionEnded = false
    private var sessionRecorder: ReaderSessionRecorder<ReadingPositionSnapshot>? = null
    private var processLifecycleAttached = false

    private val processLifecycleObserver =
        object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                sessionRecorder?.foregroundChanged(true)
            }

            override fun onPause(owner: LifecycleOwner) {
                sessionRecorder?.foregroundChanged(false)
                progressWriteQueue.flushBestEffort()
            }
        }

    init {
        viewModelScope.launch {
            state =
                try {
                    val comic =
                        previewUri?.let { repo.previewComic(it).copy(id = comicId) }
                            ?: repo.getComic(comicId)
                            ?: throw ComicOpenException("书架记录不存在")
                    this@ReaderViewModel.comic = comic
                    // Identify the comic before open; source revision arrives with the first page.
                    if (!isPreview) {
                        val comicRef =
                            ReadingSessionComicRef(
                                fileKey = comic.fileKey,
                                titleSnapshot = comic.title.ifBlank { "未命名漫画" },
                                sourceType = comic.sourceType,
                            )
                        sessionRecorder =
                            OfflineReaderSessionRecorder(
                                    repository = sessionRepo,
                                    comic = comicRef,
                                    openScope = viewModelScope,
                                    terminalScope = applicationScope,
                                )
                                .also { it.begin() }
                    }
                    observeFavorites(comic.fileKey)
                    val opened = openVolume(comic)
                    volume = opened
                    val persistedPage =
                        when {
                            comic.lastReadAt <= 0L -> null
                            opened is PdfComicVolume -> withContext(Dispatchers.IO) {
                                val chapter = comic.lastReadPdfChapter(opened.chapters)
                                if (chapter == null || chapter.isMissing) return@withContext null
                                val index = opened.chapters.indexOf(chapter)
                                if (opened.chapterPageCount(index) <= 0) return@withContext null
                                opened.chapterPageToGlobal(index, comic.lastReadPage)
                            }
                            else -> opened.chapterPageToGlobal(comic.lastReadChapterIndex, comic.lastReadPage)
                        }
                    val explicitPage =
                        if (initialPageIdentity == null ||
                            (resumeFromPersistedPosition && persistedPage != null)
                        ) initialPageOverride
                        else withContext(Dispatchers.IO) {
                            val page = opened.findPageByIdentity(initialPageIdentity)
                                ?: throw ComicOpenException("所选章节已不可用，请返回目录重新选择")
                            if (!opened.isChapterReadable(opened.globalToChapterPage(page).chapterIndex))
                                throw ComicOpenException("无法读取所选章节，请检查文件和访问权限")
                            page
                        }
                    if (comic.lastReadAt > 0L && persistedPage == null && explicitPage == null) {
                        throw ComicOpenException("上次阅读的章节暂不可用，请从书架目录选择其他章节")
                    }
                    val startPage =
                        ReaderProgressRestorePolicy.pageIndex(
                            resumeFromPersistedPosition = resumeFromPersistedPosition,
                            explicitPageIndex = explicitPage,
                            persistedPageIndex = persistedPage,
                            fallbackPageIndex = 0,
                        )
                    val safeStartPage = startPage.coerceIn(0, opened.totalPageCount - 1)
                    currentPage = safeStartPage
                    observeBookmarks(opened)
                    readerMarks =
                        OfflineReaderMarks(
                            bookmarks = bookmarkRepo,
                            favorites = favoriteRepo,
                            comic = comic,
                            volume = opened,
                            favoriteAt = { favoritePages[it] },
                            bookmarkMutationMutex = bookmarkMutationMutex,
                        )
                    sessionRecorder?.pageVisible(positionSnapshot(opened, safeStartPage))
                    attachProcessLifecycle()
                    scheduleThumbnailPrewarm(safeStartPage)
                    ReaderUiState.Ready(
                        volume = opened,
                        // 原文件可能被换成页数更少的版本，夹紧防止越界
                        startPage = safeStartPage,
                        title = comic.title,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val message = when (e) {
                        is ComicOpenException -> e.message ?: "打开失败"
                        is SecurityException -> "没有权限读取该文件，可能已失效"
                        else -> e.message?.let { "打开漫画失败：$it" } ?: "打开漫画失败"
                    }
                    val failed = comic?.takeIf { !isPreview && volume == null }
                    if (failed != null) applicationScope.launch { repo.checkFailedOpen(failed) }
                    val hint = when (failed?.sourceType) {
                        BookSourceType.EXTERNAL_ARCHIVE -> "$message。可在本地书库长按漫画，选择「重新选择原文件」。"
                        BookSourceType.IMPORTED_ARCHIVE -> "$message。可下拉刷新本地书库，长按失效漫画选择「恢复独立副本」。"
                        else -> message
                    }
                    ReaderUiState.Error(plainContentLoadError(hint).recordFailure("Open local comic", e))
                }
        }
    }

    private suspend fun openVolume(comic: ComicEntity): ComicVolume {
        var pending: ComicVolume? = null
        try {
            return withContext(Dispatchers.IO) {
                val opened = repo.openBook(comic).also { pending = it }
                // Resolve unknown PDF chapter sizes here. Both restore and Pager need the full
                // layout on Main, even when the book has no metadata to write back.
                if (opened.totalPageCount <= 0) {
                    throw ComicOpenException("无法打开任何章节，PDF 文件可能已损坏或加密")
                }
                opened
            }
        } catch (e: Throwable) {
            // Keep in-transit cleanup inside readerJob, so preview deletion also waits for it.
            pending?.let { opened ->
                withContext(NonCancellable) { withContext(Dispatchers.IO) { opened.close() } }
            }
            throw e
        }
    }

    /** Only a decoded current page can start maintenance. Keep the completed job across rotation. */
    internal fun onPageReady() {
        if (isPreview || sessionEnded || metadataBackfillJob != null) return
        val source = comic ?: return
        val opened = volume ?: return
        metadataBackfillJob =
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    repo.backfillMetadata(source, opened)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "Could not backfill comic metadata")
                }
            }
    }

    /**
     * 进度写库按 trailing 节流：快速连翻/拖滑杆跳页时不逐页写——每次写库 都会让书架侧仍在订阅的 Room Flow 在后台重查一轮。窗口内只记最新进度，
     * 到期写一次；进入后台或退出阅读页时会立即排空最新进度。
     *
     * UI 仍使用全局页码；内部按 (章节, 页) 落库。
     */
    fun saveProgress(globalPage: Int) {
        val pageChanged = currentPage != globalPage
        currentPage = globalPage
        val opened = volume
        if (opened != null && globalPage in 0 until opened.totalPageCount) {
            if (pageChanged) scheduleThumbnailPrewarm(globalPage)
            sessionRecorder?.pageVisible(positionSnapshot(opened, globalPage))
        }
        val progress = opened?.globalToChapterPage(globalPage) ?: ChapterProgress(0, globalPage)
        if (!isPreview) progressWriteQueue.submit(progress)
    }

    fun importPreview() {
        if (!isPreview || isImporting || importedComicId != null) return
        val source = comic ?: return
        val opened = volume ?: return
        isImporting = true
        viewModelScope.launch {
            try {
                importedComicId = repo.importPreview(source, opened).comic.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                readerMessage = e.message?.let { "导入失败：$it" } ?: "导入失败"
            } finally {
                isImporting = false
            }
        }
    }

    /**
     * Explicit Reader leave (toolbar Back / system Back). Idempotent so BackHandler + dispose
     * cannot complete the same session twice.
     */
    fun endReadingSession(reason: ReadingSessionEndReason = ReadingSessionEndReason.LEFT_READER) {
        if (sessionEnded) return
        sessionEnded = true
        metadataBackfillJob?.cancel()
        thumbnailPrewarmJob?.cancel()
        cancelThumbnailJobs()
        thumbnailCache.clear()
        pageBitmaps.close()
        detachProcessLifecycle()
        persistCurrentProgressInApplicationScope()
        sessionRecorder?.end(reason, null)
    }

    fun toggleFavorite(page: Int) {
        val opened = volume ?: return
        val marks = readerMarks ?: return
        if (isPreview || page !in 0 until opened.totalPageCount) return

        viewModelScope.launch {
            readerMessage = marks.toggleFavorite(PageIdentity.refOf(opened, page)).message()
        }
    }

    fun toggleBookmark(page: Int) {
        val opened = volume ?: return
        val marks = readerMarks ?: return
        if (isPreview || page !in 0 until opened.totalPageCount) return

        viewModelScope.launch {
            val outcome = marks.toggleBookmark(PageIdentity.refOf(opened, page))
            if (outcome is ReaderMarkOutcome.Added) launchThumbnailJob { loadThumbnail(page) }
            readerMessage = outcome.message()
        }
    }

    suspend fun removeBookmark(bookmark: BookmarkEntity) {
        bookmarkMutationMutex.withLock {
            bookmarkRepo.remove(bookmark)
        }
    }

    suspend fun restoreBookmark(bookmark: BookmarkEntity) {
        bookmarkMutationMutex.withLock {
            bookmarkRepo.restore(bookmark)
        }
    }

    fun setCurrentPageAsCover(page: Int) {
        if (isPreview || coverInFlight) return
        val opened = volume ?: return
        if (page !in 0 until opened.totalPageCount) return

        coverInFlight = true
        viewModelScope.launch {
            try {
                repo.setCoverFromPage(comicId, opened, page)
                readerMessage = "已设为封面"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                readerMessage = e.message?.let { "设置封面失败：$it" } ?: "设置封面失败"
            } finally {
                coverInFlight = false
            }
        }
    }

    fun saveCurrentPageToGallery(page: Int) {
        if (galleryExportInFlight) return
        val opened = volume ?: return
        val source = comic ?: return
        if (page !in 0 until opened.totalPageCount) return

        galleryExportInFlight = true
        viewModelScope.launch {
            try {
                val bytes = opened.loadPageBytes(page)
                saveImageBytesToGallery(
                    getApplication(),
                    bytes,
                    galleryDisplayName(source.title, page),
                )
                readerMessage = "已保存到相册"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                readerMessage = e.message?.let { "保存到相册失败：$it" } ?: "保存到相册失败"
            } finally {
                galleryExportInFlight = false
            }
        }
    }

    fun consumeReaderMessage() {
        readerMessage = null
    }

    /** 胶片格子按需请求缩略图：缓存已有或正在加载则直接返回（去重） */
    fun requestThumbnail(page: Int) {
        launchThumbnailJob { loadThumbnail(page) }
    }

    private fun launchThumbnailJob(block: suspend () -> Unit) {
        if (sessionEnded) return
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) { block() }
        synchronized(thumbnailJobs) { thumbnailJobs += job }
        job.invokeOnCompletion { synchronized(thumbnailJobs) { thumbnailJobs -= job } }
        job.start()
    }

    fun acquireThumbnail(page: Int, owner: Any) {
        thumbnailCache.acquire(page, owner)
    }

    fun releaseThumbnail(page: Int, owner: Any) {
        thumbnailCache.release(page, owner)
    }

    /**
     * 只保留最新页码。翻页时丢弃旧窗口剩余的任务，但让正在加载的一张完成，
     * 因为胶片条或书签可能已通过 thumbInFlight 复用了这次加载。
     */
    private fun scheduleThumbnailPrewarm(page: Int) {
        if (sessionEnded || thumbnails.size >= THUMB_PREWARM_CACHE_LIMIT) return
        pendingPrewarmPage = page
        if (thumbnailPrewarmJob?.isActive == true) return

        thumbnailPrewarmJob =
            viewModelScope.launch {
                while (true) {
                    val center = pendingPrewarmPage ?: break
                    pendingPrewarmPage = null
                    delay(THUMB_PREWARM_DELAY_MS)
                    for (offset in THUMB_PREWARM_OFFSETS) {
                        if (pendingPrewarmPage != null) break
                        if (thumbnails.size >= THUMB_PREWARM_CACHE_LIMIT) return@launch
                        loadThumbnail(center + offset, onlyIfIdle = true)
                    }
                }
            }
    }

    private fun observeFavorites(sourceFileKey: String) {
        if (isPreview || observedFavoriteSource == sourceFileKey) return
        observedFavoriteSource = sourceFileKey
        viewModelScope.launch {
            favoriteRepo.observeForSource(sourceFileKey).collect { favorites ->
                favoritePages.clear()
                favorites.forEach { favoritePages[it.pageIndex] = it }
            }
        }
    }

    private fun observeBookmarks(opened: ComicVolume) {
        if (isPreview) return
        viewModelScope.launch {
            bookmarkRepo.observeForComic(comicId).collect { bookmarks ->
                refreshBookmarkPages(opened, bookmarks)
            }
        }
    }

    private suspend fun refreshBookmarkPages(
        opened: ComicVolume,
        bookmarks: List<BookmarkEntity>,
    ) {
        val resolutions =
            withContext(Dispatchers.IO) {
                bookmarks.mapNotNull { bookmark ->
                    resolveBookmarkPage(opened, bookmark)?.let { resolution ->
                        ResolvedReaderBookmark(
                            bookmark = bookmark,
                            globalPage = resolution.globalPage,
                            stale = resolution.stale,
                        )
                    }
                }
            }

        bookmarkPages.clear()
        resolvedBookmarks.clear()
        staleBookmarkIds.clear()
        resolvedBookmarks.addAll(resolutions.sortedBy { it.globalPage })
        resolvedBookmarks.forEach { item ->
            if (item.stale) {
                staleBookmarkIds[item.bookmark.id] = Unit
            } else {
                bookmarkPages[item.globalPage] = item.bookmark
            }
        }
    }

    private fun resolveBookmarkPage(
        opened: ComicVolume,
        bookmark: BookmarkEntity,
    ): ReaderBookmarkResolution? {
        if (opened.totalPageCount <= 0) return null
        val approximatePage = bookmark.globalPageIndex.coerceIn(0, opened.totalPageCount - 1)
        if (bookmark.sourceRevision == opened.sourceRevision) {
            return ReaderBookmarkResolution(approximatePage, stale = false)
        }
        val remappedPage =
            bookmark.pageIdentity
                ?.takeIf { it.isNotBlank() }
                ?.let(opened::findPageByIdentity)
                ?.takeIf { it in 0 until opened.totalPageCount }
        val sourceType = comic?.sourceType
        return ReaderBookmarkResolution(
            globalPage = remappedPage ?: approximatePage,
            stale = sourceType == BookSourceType.PDF_SERIES || remappedPage == null,
        )
    }

    private suspend fun loadThumbnail(page: Int, onlyIfIdle: Boolean = false) {
        val opened = volume ?: return
        if (page !in 0 until opened.totalPageCount) return
        thumbMutex.withLock {
            if (onlyIfIdle && thumbInFlight.isNotEmpty()) return
            if (thumbnailCache.get(page) != null || page in thumbInFlight) return
            thumbInFlight += page
        }
        try {
            val app = getApplication<Application>()
            val pageIdentity = opened.pageIdentity(page)

            val fromDisk = ReaderCache.readThumbnail(app, comicId, page, pageIdentity, THUMB_TARGET_WIDTH)
            if (fromDisk != null) {
                thumbnailCache.put(page, fromDisk)
                return
            }

            val rendered =
                withContext(thumbnailDecodeDispatcher) {
                    opened.renderThumbnail(page, THUMB_TARGET_WIDTH)
                } ?: return
            thumbnailCache.put(page, rendered)
            ReaderCache.writeThumbnail(
                app,
                comicId,
                page,
                pageIdentity,
                rendered.asAndroidBitmap(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            thumbnailCache.clear()
        } catch (_: Exception) {
            // 单页缩略图失败只影响胶片上一个格子，静默跳过；
            // 不缓存失败结果，下次该格子可见时会自动重试
        } finally {
            thumbMutex.withLock { thumbInFlight -= page }
        }
    }

    private fun cancelThumbnailJobs() {
        val jobs =
            synchronized(thumbnailJobs) {
                thumbnailJobs.toList().also { thumbnailJobs.clear() }
            }
        jobs.forEach { it.cancel() }
        viewModelScope.launch {
            thumbnailCache.clear()
            thumbMutex.withLock { thumbInFlight.clear() }
        }
    }

    /** Error 态的出口：从书架移除这条打不开的记录，完成后回调返回书架 */
    fun removeFromShelf(onDone: () -> Unit) {
        viewModelScope.launch {
            repo.setOnShelf(comicId, false)
            onDone()
        }
    }

    /** ViewModel 真正销毁时调用（返回书架弹出导航栈、或 App 退出）。 注意旋转屏幕不会走到这里——这正是资源不被重复释放/创建的关键。 */
    override fun onCleared() {
        cancelThumbnailJobs()
        thumbnailCache.clear()
        pageBitmaps.close()
        detachProcessLifecycle()
        // Unexpected disposal pauses the reading session; explicit Back already completed it.
        if (!sessionEnded) {
            persistCurrentProgressInApplicationScope()
            sessionRecorder?.foregroundChanged(false)
        }
        val closingVolume = volume
        volume = null
        applicationScope.launch {
            // ViewModel cancellation doesn't wait for a blocking decode or thumbnail read. Keep
            // both ZIP handles and the disk-cache pin alive until their IO blocks have unwound.
            readerJob.join()
            closingVolume?.close()
            if (isPreview) ReaderCache.wipeBook(getApplication(), comicId)
        }
    }

    private fun attachProcessLifecycle() {
        if (isPreview || processLifecycleAttached || sessionEnded) return
        processLifecycleAttached = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)
        // ProcessLifecycleOwner replays current state, but default machine
        // foreground is false — still emit enter when already resumed.
        if (
            ProcessLifecycleOwner.get()
                .lifecycle
                .currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        ) {
            sessionRecorder?.foregroundChanged(true)
        }
    }

    private fun detachProcessLifecycle() {
        if (!processLifecycleAttached) return
        processLifecycleAttached = false
        ProcessLifecycleOwner.get().lifecycle.removeObserver(processLifecycleObserver)
    }

    private fun persistCurrentProgressInApplicationScope() {
        if (isPreview || state !is ReaderUiState.Ready) return
        val opened = volume ?: return
        val latest = opened.globalToChapterPage(currentPage)
        val sourceType = comic?.sourceType ?: BookSourceType.EXTERNAL_ARCHIVE
        val queuedJob = progressWriteQueue.close()
        applicationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            queuedJob?.join()
            runCatching {
                repo.saveProgress(comicId, sourceType, latest)
            }
        }
    }

    private fun positionSnapshot(
        opened: ComicVolume,
        globalPage: Int,
    ): ReadingPositionSnapshot {
        val page = globalPage.coerceIn(0, (opened.totalPageCount - 1).coerceAtLeast(0))
        val location = opened.globalToChapterPage(page)
        return ReadingPositionSnapshot(
            pageIdentity = opened.pageIdentity(page),
            globalPageIndex = page,
            chapterIndex = location.chapterIndex,
            pageIndex = location.pageIndex,
            chapterTitle = opened.chapterTitle(location.chapterIndex),
            sourceRevision = opened.sourceRevision,
        )
    }

    companion object {
        /** 缩略图解码目标宽度（px）：56dp 格子在 3x 屏上约 168px */
        private const val THUMB_TARGET_WIDTH = 168

        private const val THUMB_PREWARM_DELAY_MS = 350L
        private val THUMB_PREWARM_OFFSETS = intArrayOf(0, 1, -1)

        /** 限制长时间阅读时预热累积的位图，不淘汰按需加载的缩略图。 */
        private const val THUMB_PREWARM_CACHE_LIMIT = 24

        /** 进度写库的节流窗口 */
        private const val PROGRESS_WRITE_INTERVAL_MS = 500L
    }
}

private data class ReaderBookmarkResolution(
    val globalPage: Int,
    val stale: Boolean,
)

internal data class ResolvedReaderBookmark(
    val bookmark: BookmarkEntity,
    val globalPage: Int,
    val stale: Boolean,
)

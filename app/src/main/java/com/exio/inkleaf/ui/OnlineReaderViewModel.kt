package com.exio.inkleaf.ui

import android.app.Application
import android.net.ConnectivityManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.data.ComicOpenException
import com.exio.inkleaf.data.ComicVolume
import com.exio.inkleaf.data.OnlineChapterIdentity
import com.exio.inkleaf.data.OnlineContentIdentity
import com.exio.inkleaf.data.OnlinePageIdentity
import com.exio.inkleaf.data.OnlinePageLocation
import com.exio.inkleaf.data.ReadingSessionEndReason
import com.exio.inkleaf.data.galleryDisplayName
import com.exio.inkleaf.data.saveImageBytesToGallery
import com.exio.inkleaf.diagnostics.runBestEffort
import com.exio.inkleaf.plugin.ChapterSummary
import com.exio.inkleaf.plugin.OnlineAvailability
import com.exio.inkleaf.plugin.OnlineChapterRevalidation
import com.exio.inkleaf.plugin.OnlineChapterSource
import com.exio.inkleaf.plugin.OnlineChapterVolume
import com.exio.inkleaf.plugin.OnlinePageBookmark
import com.exio.inkleaf.plugin.OnlinePageFavorite
import com.exio.inkleaf.plugin.OnlineReadingPosition
import com.exio.inkleaf.plugin.PluginContentCodec
import com.exio.inkleaf.plugin.VersionedChapterPages
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement

internal class OnlinePageConfirmation(
    val chapterTitle: String,
    val page: Int,
    val restartChapter: Boolean,
) {
    private val decision = CompletableDeferred<Boolean>()

    fun answer(confirmed: Boolean): Boolean = decision.complete(confirmed)

    suspend fun await(): Boolean = decision.await()
}

internal class OnlineReaderViewModel(
    app: Application,
    private val pluginId: String,
    private val sourceId: String,
    chapterId: String,
    requestedRevision: String?,
    opaqueContextJson: String?,
    private val initialPageId: String?,
    private val initialPageIndex: Int?,
    private val resumeFromPersistedPosition: Boolean = false,
) : AndroidViewModel(app) {
    private val application = getApplication<InkleafApplication>()
    private val repository = application.onlineContentRepository
    private val applicationScope = application.applicationScope
    private val contentIdentity = OnlineContentIdentity(pluginId, sourceId)
    private val initialChapterId = chapterId
    private val hasInitialLocation = initialPageId != null || initialPageIndex != null
    private val initialPageRevision = requestedRevision
    private val chapterSource =
        OnlineChapterSource(
            pluginId = pluginId,
            sourceId = sourceId,
            pages =
                VersionedChapterPages(
                    readPages = { request -> application.pluginCatalog.pages(pluginId, request) },
                    activeVersion = ::activePluginVersion,
                ),
            client = application.onlineImageCallFactory,
            cache = application.onlinePageCache,
        )
    private val routeOpaqueContext = opaqueContextJson?.let {
        runCatching { PluginContentCodec.json.parseToJsonElement(it) }.getOrNull()
    }

    private var activeChapterId: String = chapterId
    // Never echo a saved page revision back as evidence of the current chapter version.
    private var activeRequestedRevision: String? = requestedRevision.takeUnless { hasInitialLocation }
    private var activeOpaqueContext: JsonElement? = routeOpaqueContext
    private var contentOpaqueContext: JsonElement? = routeOpaqueContext
    private var chapterSummaries: List<ChapterSummary> = emptyList()
    private val chapterIdentity: OnlineChapterIdentity
        get() = OnlineChapterIdentity(contentIdentity, activeChapterId)

    var state by mutableStateOf<ReaderPresentationState>(ReaderPresentationState.Loading)
        private set

    val bookmarkPages = mutableStateMapOf<Int, Unit>()
    val bookmarkPageKeys = mutableStateMapOf<ReaderPageStateKey, Unit>()
    val bookmarks = mutableStateListOf<ReaderBookmarkItem>()
    val favoritePages = mutableStateMapOf<Int, Unit>()
    val favoritePageKeys = mutableStateMapOf<ReaderPageStateKey, Unit>()
    var readerChapters by mutableStateOf<List<ReaderChapterItem>?>(null)
        private set

    var currentChapterIndex by mutableIntStateOf(-1)
        private set

    var readerMessage by mutableStateOf<String?>(null)
        private set

    var pendingConfirmation by mutableStateOf<OnlinePageConfirmation?>(null)
        private set

    var progressSaved by mutableStateOf(false)
        private set

    private var volume: OnlineChapterVolume? = null
    private val volumeUses = ReaderVolumeUseRegistry<ComicVolume>(ComicVolume::close)
    private var currentRevision: String? = null
    private var currentChapterTitle: String = chapterId
    private var currentTitle: String = "在线漫画"
    private var currentPage by mutableIntStateOf(0)
    private var bookmarkEntriesByKey = emptyMap<String, OnlinePageBookmark>()
    private var favoriteEntries = emptyMap<OnlinePageIdentity, OnlinePageFavorite>()
    private var nextRecordsRefresh = 0L
    private var appliedRecordsRefresh = 0L
    private val chapterThumbnails =
        OnlineReaderThumbnails(viewModelScope, application, volumeUses) { currentPage }
    val thumbnails: ReaderThumbnails? get() = chapterThumbnails.current
    private val bookmarkMutationMutex = Mutex()
    private var galleryExportInFlight = false

    private val readerMarks: ReaderMarks<OnlineReaderMarkTarget> by lazy {
        OnlineReaderMarks(
            repository = repository,
            isActiveVolume = ::isActiveVolume,
            bookmarkAt = { identity ->
                bookmarkEntriesByKey.values.firstOrNull { it.location.identity == identity }
            },
            refreshRecords = { refreshUserRecords() },
            bookmarkMutationMutex = bookmarkMutationMutex,
        )
    }

    private val progressWriteQueue =
        ReaderProgressWriteQueue<OnlinePageLocation>(
            scope = viewModelScope,
            delayMillis = PROGRESS_WRITE_INTERVAL_MS,
            onWriteFailure = { readerMessage = "阅读进度未保存，请检查剩余存储空间" },
        ) { location ->
            withContext(Dispatchers.IO) { persistPositionOnIo(location) }
            progressSaved = true
        }
    private var chapterLoadJob: Job? = null
    private var descriptorRefreshJob: Job? = null
    private val pagePrefetchJobs = mutableSetOf<Job>()
    private var pagePrefetchDirection = 0
    private var pagePrefetchMetered = true
    // Preparation and visibility are independent: prefetch may finish before the boundary settles.
    private val adjacentLoads = mutableMapOf<ReaderTransitionDirection, AdjacentLoad>()
    private val revealedAdjacentChapters = mutableSetOf<ReaderTransitionDirection>()
    private val lastLocationByChapterId = mutableMapOf<String, OnlinePageLocation>()

    private val sessionRecorder =
        OnlineReaderSessionRecorder(
            session = OnlineReadingSession(elapsedMs = SystemClock::elapsedRealtime),
            content = contentIdentity,
            title = { currentTitle },
            pageAt = { locationForOrNull(currentPage) },
            onRecord = { record ->
                applicationScope.launch {
                    runBestEffort("Saving online reading history") {
                        repository.recordReadingSession(record)
                    }
                }
            },
        )
    private var chapterOpened = false
    private var processLifecycleAttached = false

    private val processLifecycleObserver =
        object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                sessionRecorder.foregroundChanged(true)
            }

            override fun onPause(owner: LifecycleOwner) {
                sessionRecorder.foregroundChanged(false)
                progressWriteQueue.flushBestEffort()
            }
        }

    init {
        startChapterLoad()
    }

    fun reload() {
        startChapterLoad()
    }

    fun selectChapter(index: Int) {
        val chapter =
            selectableOnlineChapter(chapterSummaries, currentChapterIndex, index) ?: return
        if (chapterLoadJob?.isActive == true) return
        chapterLoadJob = viewModelScope.launch { prepareAndCommitChapter(chapter, index) }
    }

    /** Opens a bookmark anywhere in the book, switching chapters when necessary. */
    fun openBookmark(item: ReaderBookmarkItem) {
        val location = (item.target as? ReaderBookmarkTarget.Online)?.location ?: return
        val target = location.identity.chapter
        if (target.content != contentIdentity || !item.available) {
            readerMessage = "原位置已不可用，无法定位"
            return
        }
        if (chapterLoadJob?.isActive == true) {
            readerMessage = "正在切换章节，请稍后再试"
            return
        }
        if (target == chapterIdentity) {
            val opened = volume ?: return
            chapterLoadJob = viewModelScope.launch {
                val page =
                    selectResolvedPage(
                        opened.resolveOnlinePageReference(chapterIdentity, location),
                        currentChapterTitle,
                    ) ?: return@launch
                val ready = state as? ReaderPresentationState.Ready ?: return@launch
                if (volume === opened && !sessionRecorder.isEnded) {
                    state = ready.copy(startPage = page, pagerSession = UUID.randomUUID().toString())
                }
            }
            return
        }
        val index = chapterSummaries.indexOfFirst { it.chapterId == target.chapterId }
        val chapter = chapterSummaries.getOrNull(index)
        if (chapter == null || !chapter.available) {
            readerMessage = "该书签所在章节当前不可用，无法跳转"
            return
        }
        val neighbor = adjacentLoads.values.firstNotNullOfOrNull { load ->
            (load as? AdjacentLoad.Ready)?.prepared?.takeIf {
                it.index == index && it.chapter.chapterId == target.chapterId
            }
        }
        chapterLoadJob = viewModelScope.launch {
            prepareAndCommitChapter(chapter, index, prebuilt = neighbor, bookmark = location)
        }
    }

    fun onBoundarySettled(direction: ReaderTransitionDirection) {
        revealedAdjacentChapters += direction
        prepareAdjacentChapter(direction)
    }

    fun retryBoundary(direction: ReaderTransitionDirection) {
        if (adjacentLoads[direction] != AdjacentLoad.Failed) return
        onBoundarySettled(direction)
    }

    private fun prepareAdjacentChapter(direction: ReaderTransitionDirection) {
        val target = adjacentChapter(direction)
        if (
            target != null &&
                adjacentLoads[direction] !is AdjacentLoad.Loading &&
                preloadedChapter(direction)?.index != target.second
        ) {
            loadTransitionChapter(direction, target.first, target.second)
        }
        publishReaderWindow()
    }

    fun onWindowPageSettled(pageKey: ReaderChapterPageKey) {
        val ready = state as? ReaderPresentationState.Ready ?: return
        val windowItem =
            ready.chapterWindow?.items?.firstOrNull {
                it is ReaderChapterWindowItem.Page<*> && it.pageKey == pageKey
            } ?: return
        @Suppress("UNCHECKED_CAST")
        val page = windowItem as ReaderChapterWindowItem.Page<ReaderWindowChapterContent>
        val settledEffect = readerSettledPageEffect(activeChapterId, page)
        if (settledEffect == ReaderSettledPageEffect.None) {
            saveProgress(page.chapter.payload.volume, page.pageIndex)
            return
        }
        val commit = settledEffect as? ReaderSettledPageEffect.CommitChapter ?: return
        if (chapterLoadJob?.isActive == true) return
        val direction =
            if (commit.chapterIndex > currentChapterIndex) {
                ChapterSwitchDirection.NEXT
            } else {
                ChapterSwitchDirection.PREVIOUS
            }
        val prepared =
            preloadedChapter(
                    if (direction == ChapterSwitchDirection.NEXT) {
                        ReaderTransitionDirection.NEXT
                    } else {
                        ReaderTransitionDirection.PREVIOUS
                    }
                )
                ?.takeIf { it.chapter.chapterId == commit.chapterId } ?: return
        chapterLoadJob = viewModelScope.launch {
            prepareAndCommitChapter(
                chapter = prepared.chapter,
                index = prepared.index,
                direction = direction,
                prebuilt = prepared,
                settledPage = commit.pageIndex,
            )
        }
    }

    /**
     * Prepares an adjacent chapter once per direction and publishes its transition readiness.
     * Registers the load before it can finish and schedules prefetch without committing the chapter.
     */
    private fun loadTransitionChapter(
        direction: ReaderTransitionDirection,
        chapter: ChapterSummary,
        index: Int,
    ) {
        preloadedChapter(direction)?.volume?.let(::closeVolumeWhenUnused)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val opened =
                try {
                    chapterSource.open(chapter, contentOpaqueContext)
                } catch (error: Exception) {
                    if (isActive) {
                        adjacentLoads[direction] = AdjacentLoad.Failed
                        publishReaderWindow()
                    }
                    if (error is CancellationException) throw error
                    return@launch
                }
            if (!isActive) {
                closeVolumeWhenUnused(opened.volume)
                return@launch
            }
            try {
                val prepared = PreloadedChapter(opened.volume, index, chapter, opened.revision)
                adjacentLoads[direction] = AdjacentLoad.Ready(prepared)
                scheduleAdjacentPagePrefetch(prepared, direction)
                publishReaderWindow()
            } catch (error: Exception) {
                adjacentLoads[direction] = AdjacentLoad.Failed
                closeVolumeWhenUnused(opened.volume)
                publishReaderWindow()
                if (error is CancellationException) throw error
            }
        }
        adjacentLoads[direction] = AdjacentLoad.Loading(job)
        job.start()
    }

    fun preloadNextChapter() {
        prepareAdjacentChapter(ReaderTransitionDirection.NEXT)
    }

    fun preloadPreviousChapter() {
        prepareAdjacentChapter(ReaderTransitionDirection.PREVIOUS)
    }

    private fun schedulePagePrefetch(
        opened: OnlineChapterVolume,
        page: Int,
        direction: Int,
    ) {
        val normalizedDirection = if (direction < 0) -1 else 1
        val metered = isMeteredNetwork()
        val distanceToBoundary =
            if (normalizedDirection > 0) opened.totalPageCount - 1 - page else page
        if (distanceToBoundary <= ADJACENT_PREFETCH_DISTANCE) {
            cancelPagePrefetch()
            prepareAdjacentChapter(
                if (normalizedDirection > 0) {
                    ReaderTransitionDirection.NEXT
                } else {
                    ReaderTransitionDirection.PREVIOUS
                }
            )
            return
        }
        val count = if (metered) METERED_PREFETCH_PAGES else UNMETERED_PREFETCH_PAGES
        val targets =
            onlinePagePrefetchOrder(
                currentPage = page,
                pageCount = opened.totalPageCount,
                direction = normalizedDirection,
                count = count,
            )
        launchPagePrefetch(opened, targets, normalizedDirection, metered)
    }

    private fun scheduleAdjacentPagePrefetch(
        prepared: PreloadedChapter,
        direction: ReaderTransitionDirection,
    ) {
        val prefetchDirection = if (direction == ReaderTransitionDirection.NEXT) 1 else -1
        val targets =
            adjacentOnlinePagePrefetchOrder(
                pageCount = prepared.volume.totalPageCount,
                direction = prefetchDirection,
            )
        launchPagePrefetch(
            prepared.volume,
            targets,
            prefetchDirection,
            isMeteredNetwork(),
        )
    }

    private fun launchPagePrefetch(
        opened: OnlineChapterVolume,
        targets: List<Int>,
        direction: Int,
        metered: Boolean,
    ) {
        cancelPagePrefetch()
        pagePrefetchDirection = direction
        pagePrefetchMetered = metered
        targets
            .withIndex()
            .groupBy { it.index % SPECULATIVE_DOWNLOADS }
            .values
            .map { lane -> lane.map { it.value } }
            .forEach { lane ->
                val job =
                    viewModelScope.launch(start = CoroutineStart.LAZY) {
                        for (target in lane) {
                            if (
                                pagePrefetchDirection != direction ||
                                    pagePrefetchMetered != isMeteredNetwork()
                            ) {
                                break
                            }
                            try {
                                opened.prefetchPage(target)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                break
                            }
                        }
                    }
                synchronized(pagePrefetchJobs) { pagePrefetchJobs += job }
                job.invokeOnCompletion {
                    synchronized(pagePrefetchJobs) { pagePrefetchJobs -= job }
                }
                job.start()
            }
    }

    private fun cancelPagePrefetch() {
        val jobs =
            synchronized(pagePrefetchJobs) {
                pagePrefetchJobs.toList().also { pagePrefetchJobs.clear() }
            }
        jobs.forEach { it.cancel() }
    }

    private fun isMeteredNetwork(): Boolean =
        application.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered
            ?: true

    fun saveProgress(source: ComicVolume, page: Int) {
        val opened = volume ?: return
        if (source !== opened) return
        if (page !in 0 until opened.totalPageCount) return
        val direction = page.compareTo(currentPage).takeIf { it != 0 } ?: pagePrefetchDirection
        currentPage = page
        schedulePagePrefetch(opened, page, direction)
        val location = locationFor(page)
        lastLocationByChapterId[activeChapterId] = location
        sessionRecorder.pageVisible(location)
        progressWriteQueue.submit(location)
    }

    fun releaseInactiveVolume(disposed: ComicVolume) {
        val retained = disposed === volume || adjacentLoads.values.any {
            it is AdjacentLoad.Ready && it.prepared.volume === disposed
        }
        if (!retained) closeVolumeWhenUnused(disposed)
    }

    fun acquireVolumeTask(candidate: ComicVolume): Boolean = volumeUses.acquire(candidate)

    fun releaseVolumeTask(candidate: ComicVolume) {
        volumeUses.release(candidate)
    }

    private fun closeVolumeWhenUnused(candidate: ComicVolume) {
        volumeUses.closeWhenUnused(candidate)
    }

    fun isActiveVolume(candidate: ComicVolume): Boolean = candidate === volume

    fun toggleBookmark(page: Int) {
        val target = markTarget(page) ?: return
        viewModelScope.launch {
            val outcome = readerMarks.toggleBookmark(target)
            if (target.source.volume === volume) outcome.message()?.let { readerMessage = it }
        }
    }

    suspend fun removeBookmark(item: ReaderBookmarkItem): ReaderBookmarkUndo {
        val removed = requireNotNull(bookmarkEntriesByKey[item.key]) { "Unknown bookmark" }
        bookmarkMutationMutex.withLock {
            withContext(Dispatchers.IO) {
                check(repository.removePageBookmark(removed.location.identity)) {
                    "Bookmark no longer exists"
                }
            }
            refreshUserRecords()
        }
        return ReaderBookmarkUndo {
            bookmarkMutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    repository.restorePageBookmark(removed)
                }
                refreshUserRecords()
            }
        }
    }

    fun toggleFavorite(page: Int) {
        val target = markTarget(page) ?: return
        val opened = target.source.volume
        // Acquire synchronously inside the job, before queuing on the mark mutex or dispatching IO.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!isActive || !acquireVolumeTask(opened)) return@launch
            try {
                val outcome = readerMarks.toggleFavorite(target)
                if (opened === volume) outcome.message()?.let { readerMessage = it }
            } finally {
                releaseVolumeTask(opened)
            }
        }
    }

    fun consumeReaderMessage() {
        readerMessage = null
    }

    fun saveCurrentPageToGallery(page: Int) {
        val opened = volume ?: return
        if (page !in 0 until opened.totalPageCount) return
        if (galleryExportInFlight) return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!acquireVolumeTask(opened)) return@launch
            galleryExportInFlight = true
            try {
                val bytes = opened.loadPageBytes(page)
                saveImageBytesToGallery(
                    application,
                    bytes,
                    galleryDisplayName(currentTitle, currentChapterTitle, page),
                )
                readerMessage = "已保存到相册"
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                readerMessage = error.message?.let { "保存到相册失败：$it" } ?: "保存到相册失败"
            } finally {
                releaseVolumeTask(opened)
                galleryExportInFlight = false
            }
        }
    }

    fun endReadingSession() {
        chapterLoadJob?.cancel()
        finishSession()
    }

    private fun startChapterLoad() {
        if (chapterLoadJob?.isActive == true) return
        cancelPagePrefetch()
        descriptorRefreshJob?.cancel()
        descriptorRefreshJob = null
        discardPreloadedChapters()
        chapterLoadJob = viewModelScope.launch { loadActiveChapter() }
    }

    /**
     * Opens the active or persisted chapter, loads its restored page and publishes reader state.
     * Starts session tracking and background work on success; records availability on failure.
     */
    private suspend fun loadActiveChapter() {
        val previousOpened = volume
        var candidate: OnlineChapterVolume? = null
        state = ReaderPresentationState.Loading
        try {
            val snapshot = withContext(Dispatchers.IO) { repository.get(pluginId, sourceId) }
            val persistedPosition = snapshot?.position
            val persistedChapterId = persistedPosition?.chapterId
            val resolvedChapterId =
                ReaderProgressRestorePolicy.chapterId(
                    resumeFromPersistedPosition = resumeFromPersistedPosition,
                    requestedChapterId = activeChapterId,
                    persistedChapterId = persistedChapterId,
                    availableChapterIds = snapshot?.chapters.orEmpty().map { it.chapterId }.toSet(),
                )
            val restoreChapterMetadata =
                ReaderProgressRestorePolicy.shouldRestoreChapterMetadata(
                    resumeFromPersistedPosition = resumeFromPersistedPosition,
                    resolvedChapterId = resolvedChapterId,
                    persistedChapterId = persistedChapterId,
                )
            if (resolvedChapterId != activeChapterId || restoreChapterMetadata) {
                activeChapterId = resolvedChapterId
                activeRequestedRevision = null
                activeOpaqueContext = null
            }
            updateChapterNavigation(snapshot)
            val lostProgressChapter =
                resumeFromPersistedPosition && persistedChapterId != null && !restoreChapterMetadata
            val unavailableChapter =
                chapterSummaries.isNotEmpty() &&
                    chapterSummaries.getOrNull(currentChapterIndex)?.available != true
            if (lostProgressChapter || unavailableChapter) {
                showUnavailableLocation("原章节已不可用，请返回目录选择其他章节")
                return
            }
            val chapter =
                ChapterSummary(
                    chapterId = activeChapterId,
                    title = currentChapterTitle,
                    revision = activeRequestedRevision,
                    opaqueContext = activeOpaqueContext,
                )
            val openedChapter = chapterSource.open(chapter, contentOpaqueContext)
            val opened = openedChapter.volume
            candidate = opened
            val startPage =
                selectResolvedPage(
                    restorePage(persistedPosition, opened),
                    currentChapterTitle,
                    selectedChapter = !hasInitialLocation && !resumeFromPersistedPosition,
                ) ?: return
            opened.loadPageBytes(startPage)
            if (sessionRecorder.isEnded) return
            currentRevision = openedChapter.revision
            volume = opened
            candidate = null
            previousOpened?.takeIf { it !== opened }?.let(::closeVolumeWhenUnused)
            clearChapterPresentation()
            currentPage = startPage
            withContext(Dispatchers.IO) {
                repository.setAvailability(pluginId, sourceId, OnlineAvailability.AVAILABLE)
            }
            refreshUserRecords()
            chapterThumbnails.bind(opened, startPage)
            if (sessionRecorder.isEnded) return
            val initialLocation = locationFor(startPage)
            lastLocationByChapterId[activeChapterId] = initialLocation
            sessionRecorder.begin()
            chapterOpened = true
            sessionRecorder.pageVisible(initialLocation)
            attachProcessLifecycle()
            state =
                ReaderPresentationState.Ready(
                    volume = opened,
                    startPage = startPage,
                    title = currentTitle,
                    cacheKeyPrefix = opened.cacheKeyPrefix,
                    pagerSession = UUID.randomUUID().toString(),
                )
            publishReaderWindow()
            scheduleDescriptorRevalidation(chapter, opened)
            schedulePagePrefetch(opened, startPage, direction = 1)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            sessionRecorder.pageVisible(null)
            volume?.let(::closeVolumeWhenUnused)
            volume = null
            // A single vanished chapter/page does not invalidate the entire book or its records.
            val availability = error.toOnlineAvailability()
            if (availability != OnlineAvailability.CONTENT_MISSING) {
                withContext(Dispatchers.IO) {
                    runCatching { repository.setAvailability(pluginId, sourceId, availability) }
                }
            }
            state =
                ReaderPresentationState.Error(
                    error.toContentLoadError(isNetworkAvailable = application.isNetworkAvailable())
                        .recordFailure("Open online chapter ($pluginId)", error)
                )
        } finally {
            candidate?.let(::closeVolumeWhenUnused)
        }
    }

    /**
     * Loads the destination page before committing a chapter switch, reusing [prebuilt] when
     * possible. Abandons the candidate if the active chapter or revision changed while it was
     * loading.
     */
    private suspend fun prepareAndCommitChapter(
        chapter: ChapterSummary,
        index: Int,
        direction: ChapterSwitchDirection = ChapterSwitchDirection.MANUAL,
        prebuilt: PreloadedChapter? = null,
        settledPage: Int? = null,
        bookmark: OnlinePageLocation? = null,
    ) {
        val previousChapterId = activeChapterId
        val previousRevision = currentRevision
        val previousIndex = currentChapterIndex
        val previousOpened = volume
        val previousPage = currentPage
        val previousSummary =
            chapterSummaries.getOrNull(previousIndex)
                ?: ChapterSummary(
                    chapterId = activeChapterId,
                    title = currentChapterTitle,
                    revision = activeRequestedRevision,
                    opaqueContext = activeOpaqueContext,
                )
        var prepared: OnlineChapterVolume? = null
        var committed = false
        readerMessage =
            when (direction) {
                ChapterSwitchDirection.MANUAL -> "正在切换章节"
                ChapterSwitchDirection.NEXT,
                ChapterSwitchDirection.PREVIOUS,
                ChapterSwitchDirection.REFRESH -> null
            }
        try {
            val candidate: OnlineChapterVolume
            val revision: String
            if (prebuilt != null && prebuilt.index == index) {
                candidate = prebuilt.volume
                revision = prebuilt.revision
                if (direction != ChapterSwitchDirection.MANUAL) prepared = candidate
            } else {
                val openedChapter = chapterSource.open(chapter, contentOpaqueContext)
                candidate = openedChapter.volume
                revision = openedChapter.revision
                prepared = candidate
            }
            val startPage = if (direction == ChapterSwitchDirection.MANUAL) {
                val target = OnlineChapterIdentity(contentIdentity, chapter.chapterId)
                val location = bookmark ?: lastLocationByChapterId[chapter.chapterId]
                val resolution = if (location != null) {
                    candidate.resolveOnlinePageReference(target, location)
                } else {
                    val saved = withContext(Dispatchers.IO) { repository.get(pluginId, sourceId)?.position }
                    restoreChapterPosition(candidate, target, saved)
                }
                selectResolvedPage(resolution, chapter.title, selectedChapter = bookmark == null)
                    ?: return
            } else {
                requireNotNull(settledPage).also { require(it in candidate.pages.indices) }
            }
            // A declined bookmark only borrowed a ready neighbor. Leave that slot intact.
            prepared = candidate
            candidate.loadPageBytes(startPage)
            if (activeChapterId != previousChapterId || currentRevision != previousRevision) return
            if (direction == ChapterSwitchDirection.REFRESH && currentPage != previousPage) return

            sessionRecorder.pageVisible(null)
            flushCurrentProgress()
            locationForOrNull(currentPage)?.let { lastLocationByChapterId[activeChapterId] = it }
            cancelPagePrefetch()
            descriptorRefreshJob?.cancel()
            descriptorRefreshJob = null
            chapterThumbnails.bind(candidate, startPage)
            if (sessionRecorder.isEnded) return
            if (direction == ChapterSwitchDirection.REFRESH && currentPage != previousPage) {
                sessionRecorder.pageVisible(locationForOrNull(currentPage))
                if (previousOpened != null) chapterThumbnails.bind(previousOpened, currentPage)
                return
            }
            clearChapterPresentation()
            activeChapterId = chapter.chapterId
            activeRequestedRevision = chapter.revision
            activeOpaqueContext = chapter.opaqueContext ?: contentOpaqueContext
            currentChapterTitle = chapter.title.takeIf(String::isNotBlank) ?: chapter.chapterId
            currentChapterIndex = index
            currentRevision = revision
            if (
                direction == ChapterSwitchDirection.NEXT ||
                    direction == ChapterSwitchDirection.PREVIOUS
            ) {
                val oldWindowChapter =
                    if (previousOpened != null && previousRevision != null && previousIndex >= 0) {
                        PreloadedChapter(
                            volume = previousOpened,
                            index = previousIndex,
                            chapter = previousSummary,
                            revision = previousRevision,
                        )
                    } else {
                        null
                    }
                retainWindowAfterCommit(direction, oldWindowChapter, candidate)
            } else {
                discardPreloadedChapters(except = candidate)
            }
            volume = candidate
            currentPage = startPage
            val committedLocation = locationFor(startPage)
            lastLocationByChapterId[activeChapterId] = committedLocation
            sessionRecorder.pageVisible(committedLocation)
            state =
                ReaderPresentationState.Ready(
                    volume = candidate,
                    startPage = startPage,
                    title = currentTitle,
                    cacheKeyPrefix = candidate.cacheKeyPrefix,
                    pagerSession = if (direction == ChapterSwitchDirection.MANUAL) {
                        UUID.randomUUID().toString()
                    } else {
                        (state as? ReaderPresentationState.Ready)?.pagerSession
                    },
                )
            publishReaderWindow()
            committed = true
            val saved =
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { persistPositionOnIo(committedLocation) }.isSuccess
                }
            if (saved) progressSaved = true
            scheduleDescriptorRevalidation(chapter, candidate)
            schedulePagePrefetch(
                candidate,
                startPage,
                direction = if (direction == ChapterSwitchDirection.PREVIOUS) -1 else 1,
            )
            try {
                refreshUserRecords()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // User-record refresh never invalidates an otherwise readable prepared chapter.
            }
            if (direction == ChapterSwitchDirection.MANUAL) readerMessage = null
        } catch (error: Exception) {
            // A shared page request can be cancelled while the reader is still active.
            if (!committed && currentCoroutineContext().isActive && !sessionRecorder.isEnded) {
                sessionRecorder.pageVisible(locationForOrNull(currentPage))
                if (direction == ChapterSwitchDirection.MANUAL) {
                    readerMessage = error.message?.let { "无法切换章节：$it" } ?: "无法切换章节"
                }
            }
            if (error is CancellationException) throw error
        } finally {
            if (!committed) prepared?.let(::discardChapterCandidate)
        }
    }

    private fun discardChapterCandidate(candidate: OnlineChapterVolume) {
        if (candidate === volume) return
        // Only retire the slot that still owns this volume. A retry may already own the direction.
        val direction = adjacentLoads.keys.firstOrNull { preloadedChapter(it)?.volume === candidate }
        if (direction != null) {
            adjacentLoads[direction] = AdjacentLoad.Failed
            revealedAdjacentChapters -= direction
        }
        closeVolumeWhenUnused(candidate)
        if (direction != null && !sessionRecorder.isEnded) publishReaderWindow()
    }

    private suspend fun activePluginVersion(): String =
        withContext(Dispatchers.IO) {
            application.pluginManager
                .installed()
                .firstOrNull { it.state.pluginId == pluginId }
                ?.let { installed ->
                    installed.state.activeVersion ?: installed.manifest?.version
                }
        } ?: throw ComicOpenException("插件版本不可用")

    /**
     * Schedules recurring descriptor checks after [MANIFEST_TTL] while [opened] remains current.
     * Adopts refresh results and preserves readable cached pages if revalidation fails.
     */
    private fun scheduleDescriptorRevalidation(
        chapter: ChapterSummary,
        opened: OnlineChapterVolume,
    ) {
        descriptorRefreshJob?.cancel()
        descriptorRefreshJob = viewModelScope.launch {
            delay(MANIFEST_TTL)
            if (volume !== opened || activeChapterId != chapter.chapterId) return@launch
            try {
                when (
                    val revalidation =
                        chapterSource.revalidate(
                            opened = opened,
                            chapter = chapter,
                            opaqueContext = contentOpaqueContext,
                            isCurrent = {
                                volume === opened && currentRevision == opened.sourceRevision
                            },
                        )
                ) {
                    OnlineChapterRevalidation.None -> Unit
                    OnlineChapterRevalidation.Replaced -> {
                        publishReaderWindow()
                        return@launch
                    }
                    is OnlineChapterRevalidation.NewRevision ->
                        commitRevalidatedRevision(revalidation, opened, chapter)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Stale descriptors and already cached pages remain readable after refresh failure.
            } finally {
                if (
                    coroutineContext[Job]?.isActive == true &&
                        volume === opened &&
                        activeChapterId == chapter.chapterId &&
                        currentRevision == opened.sourceRevision
                ) {
                    descriptorRefreshJob = null
                    scheduleDescriptorRevalidation(chapter, opened)
                }
            }
        }
    }

    /**
     * Commits a volume the source re-resolved to a new revision, if the reader is still on the
     * chapter the re-validation started from.
     */
    private suspend fun commitRevalidatedRevision(
        revalidation: OnlineChapterRevalidation.NewRevision,
        opened: OnlineChapterVolume,
        chapter: ChapterSummary,
    ) {
        val candidate = revalidation.volume
        if (volume !== opened || activeChapterId != chapter.chapterId) {
            closeVolumeWhenUnused(candidate)
            return
        }
        val chapterIndex = currentChapterIndex
        if (chapterIndex < 0) {
            closeVolumeWhenUnused(candidate)
            return
        }
        // A background refresh cannot ask the reader to approve an approximate page.
        val targetPage = candidate.findPageByIdentity(opened.pageIdentity(currentPage))
        if (targetPage == null) {
            closeVolumeWhenUnused(candidate)
            return
        }
        descriptorRefreshJob = null
        // Serialize the commit with chapter switches: while a chapter load is in flight the refresh
        // must not commit on top of it, and the commit itself must claim chapterLoadJob so switches
        // cannot enter prepareAndCommitChapter concurrently. coroutineScope keeps the commit a
        // structured child of this descriptor job: cancelling the revalidation also cancels an
        // in-flight commit, and async/await keeps commit failures in this try/catch.
        if (chapterLoadJob?.isActive == true) {
            closeVolumeWhenUnused(candidate)
            return
        }
        val refreshedChapter = chapter.copy(revision = revalidation.revision)
        coroutineScope {
            val commitJob =
                async(start = CoroutineStart.LAZY) {
                    prepareAndCommitChapter(
                        chapter = refreshedChapter,
                        index = chapterIndex,
                        direction = ChapterSwitchDirection.REFRESH,
                        prebuilt =
                            PreloadedChapter(
                                candidate,
                                chapterIndex,
                                refreshedChapter,
                                revalidation.revision,
                            ),
                        settledPage = targetPage,
                    )
                }
            chapterLoadJob = commitJob
            commitJob.start()
            commitJob.await()
        }
    }

    private fun adjacentChapter(direction: ReaderTransitionDirection): Pair<ChapterSummary, Int>? =
        when (direction) {
            ReaderTransitionDirection.NEXT ->
                nextReadableOnlineChapter(chapterSummaries, currentChapterIndex)
            ReaderTransitionDirection.PREVIOUS ->
                previousReadableOnlineChapter(chapterSummaries, currentChapterIndex)
        }

    private fun preloadedChapter(direction: ReaderTransitionDirection): PreloadedChapter? =
        (adjacentLoads[direction] as? AdjacentLoad.Ready)?.prepared

    private fun publishReaderWindow() {
        val ready = state as? ReaderPresentationState.Ready ?: return
        val opened = volume ?: return
        val revision = currentRevision ?: return
        val active =
            ReaderWindowChapter(
                chapterId = activeChapterId,
                chapterIndex = currentChapterIndex.coerceAtLeast(0),
                chapterRevision = revision,
                pageIdentities = opened.pages.indices.map(opened::pageIdentity),
                payload =
                    ReaderWindowChapterContent(
                        volume = opened,
                        cacheKeyPrefix = opened.cacheKeyPrefix,
                    ),
            )
        state =
            ready.copy(
                volume = opened,
                cacheKeyPrefix = active.payload.cacheKeyPrefix,
                chapterWindow =
                    buildReaderChapterWindow(
                        active = active,
                        previous = readerWindowAdjacent(ReaderTransitionDirection.PREVIOUS),
                        next = readerWindowAdjacent(ReaderTransitionDirection.NEXT),
                    ),
            )
    }

    private fun readerWindowAdjacent(
        direction: ReaderTransitionDirection
    ): ReaderWindowAdjacent<ReaderWindowChapterContent> {
        val target = adjacentChapter(direction)
        val cached = preloadedChapter(direction)?.takeIf { it.index == target?.second }
        val status =
            when {
                target == null -> ReaderTransitionStatus.Boundary
                cached != null -> ReaderTransitionStatus.Ready
                adjacentLoads[direction] == AdjacentLoad.Failed -> ReaderTransitionStatus.Error
                else -> ReaderTransitionStatus.Loading
            }
        val index = target?.second
        return ReaderWindowAdjacent(
            targetChapterId = target?.first?.chapterId,
            transition =
                ReaderChapterTransition(
                    direction = direction,
                    chapterIndex = index,
                    title = target?.first?.title?.takeIf(String::isNotBlank).orEmpty(),
                    status = status,
                ),
            preparedChapter =
                cached?.takeIf { direction in revealedAdjacentChapters }?.toReaderWindowChapter(),
        )
    }

    private fun PreloadedChapter.toReaderWindowChapter():
        ReaderWindowChapter<ReaderWindowChapterContent> =
        ReaderWindowChapter(
            chapterId = chapter.chapterId,
            chapterIndex = index,
            chapterRevision = revision,
            pageIdentities = volume.pages.indices.map(volume::pageIdentity),
            payload =
                ReaderWindowChapterContent(
                    volume = volume,
                    cacheKeyPrefix = volume.cacheKeyPrefix,
                ),
        )

    private fun retainWindowAfterCommit(
        direction: ChapterSwitchDirection,
        previousActive: PreloadedChapter?,
        committed: OnlineChapterVolume,
    ) {
        discardPreloadedChapters(except = committed)
        if (previousActive == null) return
        val reverse =
            when (direction) {
                ChapterSwitchDirection.NEXT -> ReaderTransitionDirection.PREVIOUS
                ChapterSwitchDirection.PREVIOUS -> ReaderTransitionDirection.NEXT
                ChapterSwitchDirection.MANUAL,
                ChapterSwitchDirection.REFRESH -> error("Only adjacent chapter changes retain a window")
            }
        adjacentLoads[reverse] = AdjacentLoad.Ready(previousActive)
        revealedAdjacentChapters += reverse
    }

    /** Drops preload slots while retaining [except] and any volumes still visible in Pager. */
    private fun discardPreloadedChapters(
        except: OnlineChapterVolume? = null,
        deferRevealed: Boolean = true,
    ) {
        for ((direction, load) in adjacentLoads) {
            when (load) {
                is AdjacentLoad.Loading -> load.job.cancel()
                is AdjacentLoad.Ready -> {
                    val candidate = load.prepared.volume
                    if (candidate !== except && (!deferRevealed || direction !in revealedAdjacentChapters)) {
                        closeVolumeWhenUnused(candidate)
                    }
                }
                AdjacentLoad.Failed -> Unit
            }
        }
        adjacentLoads.clear()
        revealedAdjacentChapters.clear()
    }

    private fun updateChapterNavigation(snapshot: com.exio.inkleaf.plugin.OnlineComicRecord?) {
        currentTitle = snapshot?.detail?.title?.takeIf(String::isNotBlank) ?: currentTitle
        contentOpaqueContext = snapshot?.detail?.opaqueContext ?: contentOpaqueContext
        if (snapshot != null && snapshot.chapters.isNotEmpty()) {
            chapterSummaries = snapshot.chapters
            readerChapters = buildOnlineReaderChapterItems(chapterSummaries)
        }
        currentChapterIndex = chapterSummaries.indexOfFirst { it.chapterId == activeChapterId }
        val chapter = chapterSummaries.getOrNull(currentChapterIndex)
        currentChapterTitle = chapter?.title?.takeIf(String::isNotBlank) ?: activeChapterId
        if (activeRequestedRevision == null || hasInitialLocation || resumeFromPersistedPosition) {
            activeRequestedRevision = chapter?.revision
        }
        if (activeOpaqueContext == null) {
            activeOpaqueContext = chapter?.opaqueContext ?: contentOpaqueContext
        }
    }

    private suspend fun flushCurrentProgress() {
        val location = locationForOrNull(currentPage)
        if (location == null) return
        progressWriteQueue.submit(location)
        try {
            progressWriteQueue.flush()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // A position write failure must not prevent the requested chapter from opening.
        }
    }

    private fun clearChapterPresentation() {
        // Invalidate in-flight reads even if a retained volume becomes active again (A → B → A).
        appliedRecordsRefresh = ++nextRecordsRefresh
        bookmarkPages.clear()
        bookmarkPageKeys.clear()
        bookmarks.clear()
        favoritePages.clear()
        favoritePageKeys.clear()
        favoriteEntries = emptyMap()
        bookmarkEntriesByKey = emptyMap()
        // Chapter switching owns readerMessage; clearing it here would erase an in-flight message.
    }

    private fun restorePage(
        saved: OnlineReadingPosition?,
        opened: OnlineChapterVolume,
    ): OnlinePageResolution {
        if (chapterOpened) {
            lastLocationByChapterId[activeChapterId]?.let {
                return opened.resolveOnlinePageReference(chapterIdentity, it)
            }
        }
        // Choose the reference first: a failed explicit jump must never fall through to progress.
        if (hasInitialLocation && activeChapterId == initialChapterId &&
            !(resumeFromPersistedPosition && saved?.chapterId == activeChapterId)
        ) {
            return opened.resolveOnlinePageReference(
                chapterIdentity, initialPageId, initialPageIndex, initialPageRevision,
            )
        }
        return restoreChapterPosition(opened, chapterIdentity, saved)
    }

    private fun restoreChapterPosition(
        opened: OnlineChapterVolume,
        target: OnlineChapterIdentity,
        saved: OnlineReadingPosition?,
    ): OnlinePageResolution {
        // Only a chapter with no requested or remembered position starts at its first page.
        if (saved == null || saved.chapterId != target.chapterId) return OnlinePageResolution.Exact(0)
        return opened.resolveOnlinePageReference(target, saved.pageId, saved.pageIndex, saved.chapterRevision)
    }

    /** The load retains its candidate until the user decides. No second fetch or reusable consent. */
    private suspend fun selectResolvedPage(
        resolution: OnlinePageResolution,
        chapterTitle: String,
        selectedChapter: Boolean = false,
    ): Int? {
        val page = when (resolution) {
            is OnlinePageResolution.Exact -> return resolution.page
            is OnlinePageResolution.Approximate -> resolution.page
            OnlinePageResolution.Unavailable -> {
                if (!selectedChapter) {
                    showUnavailableLocation("原页面已不可用，可从目录重新选择章节")
                    return null
                }
                // The user explicitly chose this chapter but its last page disappeared. Offer a
                // separate restart action; never offer it as a bookmark or history destination.
                0
            }
        }
        readerMessage = null
        val request = OnlinePageConfirmation(
            chapterTitle = chapterTitle.ifBlank { "未命名章节" },
            page = page,
            restartChapter = resolution == OnlinePageResolution.Unavailable,
        )
        pendingConfirmation = request
        return try {
            if (request.await()) page else null
        } finally {
            request.answer(false)
            pendingConfirmation = null
        }
    }

    private fun showUnavailableLocation(message: String) {
        if (state is ReaderPresentationState.Ready) {
            readerMessage = message
        } else {
            state = ReaderPresentationState.Error(plainContentLoadError(message, retryable = false))
        }
    }

    private suspend fun refreshUserRecords() {
        val opened = volume ?: return
        // Bookmark and favorite writes can both refresh the same volume, in either return order.
        val refresh = ++nextRecordsRefresh
        val record = withContext(Dispatchers.IO) { repository.get(pluginId, sourceId) }
        if (opened !== volume || refresh < appliedRecordsRefresh) return
        appliedRecordsRefresh = refresh
        val allBookmarks = record?.pageBookmarks.orEmpty()
        val bookmarkItems =
            onlineBookmarkItems(
                bookmarks = allBookmarks,
                chapters = chapterSummaries,
                currentChapter = chapterIdentity,
                opened = opened,
                keyOf = ::bookmarkKey,
            )
        bookmarkEntriesByKey = allBookmarks.associateBy { bookmarkKey(it.location.identity) }
        bookmarks.clear()
        bookmarks.addAll(sortedReaderBookmarks(bookmarkItems))
        bookmarkPages.clear()
        bookmarkPageKeys.clear()
        bookmarkItems
            .filter { it.available && !it.stale && it.thumbnailPage != null }
            .forEach { item ->
                val page = checkNotNull(item.thumbnailPage)
                bookmarkPages[page] = Unit
                bookmarkPageKeys[opened.readerPageStateKey(page)] = Unit
            }

        val chapterFavorites =
            record?.pageFavorites.orEmpty().filter {
                it.location.identity.chapter == chapterIdentity
            }
        favoriteEntries = chapterFavorites.associateBy { it.location.identity }
        favoritePages.clear()
        favoritePageKeys.clear()
        chapterFavorites.forEach { favorite ->
            val resolution = opened.resolveOnlinePageReference(chapterIdentity, favorite.location)
            if (resolution is OnlinePageResolution.Exact) {
                favoritePages[resolution.page] = Unit
                favoritePageKeys[opened.readerPageStateKey(resolution.page)] = Unit
            }
        }
    }

    private fun locationForOrNull(page: Int): OnlinePageLocation? {
        val opened = volume ?: return null
        if (page !in opened.pages.indices) return null
        return locationFor(page)
    }

    private fun markTarget(page: Int): OnlineReaderMarkTarget? {
        val opened = volume ?: return null
        if (page !in opened.pages.indices) return null
        val source = opened.MarkPage(contentIdentity, page)
        return OnlineReaderMarkTarget(source, favoriteEntries[source.location.identity])
    }

    private fun locationFor(page: Int): OnlinePageLocation =
        requireNotNull(volume) { "Reader is not ready" }.locationFor(contentIdentity, page)

    private fun persistPositionOnIo(location: OnlinePageLocation) {
        repository.recordPosition(
            pluginId = pluginId,
            sourceId = sourceId,
            chapterId = location.identity.chapter.chapterId,
            pageId = location.identity.pageId,
            pageIndex = location.pageIndex,
            chapterRevision = location.chapterRevision,
        )
    }

    private fun attachProcessLifecycle() {
        if (processLifecycleAttached || sessionRecorder.isEnded) return
        processLifecycleAttached = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)
        foregroundIfProcessResumed()
    }

    private fun foregroundIfProcessResumed() {
        if (
            ProcessLifecycleOwner.get()
                .lifecycle
                .currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        ) {
            sessionRecorder.foregroundChanged(true)
        }
    }

    private fun detachProcessLifecycle() {
        if (!processLifecycleAttached) return
        processLifecycleAttached = false
        ProcessLifecycleOwner.get().lifecycle.removeObserver(processLifecycleObserver)
    }

    /**
     * Ends the session once and queues final position and eligible history writes in application
     * scope. Waits for pending progress writes before persisting the final location.
     */
    private fun finishSession() {
        if (sessionRecorder.isEnded) return
        chapterThumbnails.close()
        val finalLocation = if (chapterOpened) locationForOrNull(currentPage) else null
        sessionRecorder.end(ReadingSessionEndReason.LEFT_READER, finalLocation)
        detachProcessLifecycle()
        val queuedJob = progressWriteQueue.close()
        applicationScope.launch {
            queuedJob?.join()
            if (finalLocation != null) {
                runBestEffort("Saving final online reading progress") {
                    persistPositionOnIo(finalLocation)
                }
            }
        }
    }

    private fun OnlineChapterVolume.readerPageStateKey(page: Int): ReaderPageStateKey =
        PageIdentity.stateKey(
            chapterId = activeChapterId,
            chapterRevision = sourceRevision,
            pageIdentity = pageIdentity(page),
        )

    private fun bookmarkKey(identity: OnlinePageIdentity): String =
        "online:${PluginContentCodec.json.encodeToString(identity)}"

    override fun onCleared() {
        descriptorRefreshJob?.cancel()
        descriptorRefreshJob = null
        cancelPagePrefetch()
        finishSession()
        discardPreloadedChapters(deferRevealed = false)
        volume?.let(::closeVolumeWhenUnused)
        volume = null
    }

    private sealed interface AdjacentLoad {
        class Loading(val job: Job) : AdjacentLoad
        class Ready(val prepared: PreloadedChapter) : AdjacentLoad
        data object Failed : AdjacentLoad
    }

    private class PreloadedChapter(
        val volume: OnlineChapterVolume,
        val index: Int,
        val chapter: ChapterSummary,
        val revision: String,
    )

    private companion object {
        val MANIFEST_TTL = 15.minutes
        const val METERED_PREFETCH_PAGES = 2
        const val UNMETERED_PREFETCH_PAGES = 5
        const val ADJACENT_PREFETCH_DISTANCE = 2
        const val SPECULATIVE_DOWNLOADS = 2
        const val PROGRESS_WRITE_INTERVAL_MS = 500L
    }
}

internal fun buildOnlineReaderChapterItems(
    chapters: List<ChapterSummary>
): List<ReaderChapterItem> = chapters.mapIndexed { index, chapter ->
    ReaderChapterItem(
        index = index,
        title = chapter.title.ifBlank { "未命名章节" },
        pageCount = null,
        isReadable = chapter.available,
    )
}

internal fun selectableOnlineChapter(
    chapters: List<ChapterSummary>,
    currentChapterIndex: Int,
    targetChapterIndex: Int,
): ChapterSummary? =
    chapters.getOrNull(targetChapterIndex)?.takeIf {
        targetChapterIndex != currentChapterIndex && it.available
    }

internal fun nextReadableOnlineChapter(
    chapters: List<ChapterSummary>,
    currentChapterIndex: Int,
): Pair<ChapterSummary, Int>? {
    if (currentChapterIndex !in chapters.indices) return null
    val index =
        (currentChapterIndex + 1 until chapters.size).firstOrNull { chapters[it].available }
            ?: return null
    return chapters[index] to index
}

internal fun previousReadableOnlineChapter(
    chapters: List<ChapterSummary>,
    currentChapterIndex: Int,
): Pair<ChapterSummary, Int>? {
    if (currentChapterIndex !in chapters.indices) return null
    val index =
        (currentChapterIndex - 1 downTo 0).firstOrNull { chapters[it].available } ?: return null
    return chapters[index] to index
}

internal enum class ChapterSwitchDirection {
    MANUAL,
    NEXT,
    PREVIOUS,
    REFRESH,
}

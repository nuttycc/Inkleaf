package com.exio.inkleaf.ui

import android.app.Activity
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.composables.icons.materialsymbols.outlined.R as MaterialSymbolsOutlinedR
import com.exio.inkleaf.R
import com.exio.inkleaf.data.ComicOpenException
import com.exio.inkleaf.data.ComicVolume
import com.exio.inkleaf.data.PageProcessing
import com.exio.inkleaf.data.PageRenderRequest
import com.exio.inkleaf.data.ReaderPageCacheKey
import com.exio.inkleaf.data.ReaderPageDirection
import com.exio.inkleaf.data.ReaderSettings
import com.exio.inkleaf.diagnostics.LocalDiagnostics
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber

private enum class ReaderStatePhase {
    LOADING,
    ERROR,
    READY,
}

private fun ReaderPresentationState.phase(): ReaderStatePhase =
    when (this) {
        ReaderPresentationState.Loading -> ReaderStatePhase.LOADING
        is ReaderPresentationState.Error -> ReaderStatePhase.ERROR
        is ReaderPresentationState.Ready -> ReaderStatePhase.READY
    }

@Composable
fun ReaderScreen(
    comicId: Long,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialPage: Int? = null,
    initialPageIdentity: String? = null,
    resumeFromPersistedPosition: Boolean = false,
    previewUri: Uri? = null,
    onImported: (Long, Int) -> Unit = { _, _ -> },
) {
    val viewModel: ReaderViewModel = viewModel {
        val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]!!
        ReaderViewModel(
            app = app,
            comicId = comicId,
            previewUri = previewUri,
            initialPageOverride = initialPage,
            initialPageIdentity = initialPageIdentity,
            resumeFromPersistedPosition = resumeFromPersistedPosition,
        )
    }
    LaunchedEffect(viewModel.importedComicId) {
        viewModel.importedComicId?.let { onImported(it, viewModel.currentPage) }
    }
    val settingsViewModel: ReaderSettingsViewModel = viewModel {
        val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]!!
        ReaderSettingsViewModel(app, if (previewUri == null) "local:$comicId" else null)
    }
    val readerSettings = settingsViewModel.settings.collectAsStateWithLifecycle().value ?: return
    val bookmarksByKey =
        viewModel.resolvedBookmarks.associate { resolved ->
            "local:${resolved.bookmark.id}" to resolved.bookmark
        }
    val presentationState =
        when (val state = viewModel.state) {
            ReaderUiState.Loading -> ReaderPresentationState.Loading
            is ReaderUiState.Error -> ReaderPresentationState.Error(state.error)
            is ReaderUiState.Ready ->
                ReaderPresentationState.Ready(
                    volume = state.volume,
                    startPage = state.startPage,
                    title = state.title,
                    cacheKeyPrefix = PageIdentity.volumeNamespace(state.volume),
                )
        }
    val features =
        ReaderPresentationFeatures(
            pageBitmaps = viewModel.pageBitmaps,
            thumbnails = viewModel.thumbnails,
            bookmarkPages = viewModel.bookmarkPages.keys.toSet(),
            bookmarks =
                viewModel.resolvedBookmarks.map { resolved ->
                    val bookmark = resolved.bookmark
                    ReaderBookmarkItem(
                        key = "local:${bookmark.id}",
                        target = ReaderBookmarkTarget.Local(resolved.globalPage),
                        chapterOrder = bookmark.chapterIndex,
                        pageIndex = bookmark.pageIndex,
                        globalPage = resolved.globalPage,
                        chapterTitle = bookmark.chapterTitle,
                        stale = resolved.stale,
                        available = true,
                        addedAtMs = bookmark.addedAt,
                        thumbnailPage = resolved.globalPage,
                    )
                },
            favoritePages = viewModel.favoritePages.keys.toSet(),
        )
    val isPreview = viewModel.isPreview
    var confirmImport by remember { mutableStateOf(false) }
    if (confirmImport) {
        ConfirmDialog(
            title = "保存到书架",
            text = "保存独立副本，清理原文件后仍可阅读。${viewModel.importHint}",
            confirmLabel = "保存并继续阅读",
            onConfirm = { confirmImport = false; viewModel.importPreview() },
            onDismiss = { confirmImport = false },
        )
    }
    val actions =
        ReaderPresentationActions(
            onToggleBookmark = if (isPreview) null else viewModel::toggleBookmark,
            onRemoveBookmark =
                if (isPreview) {
                    null
                } else {
                    { item ->
                        val bookmark =
                            requireNotNull(bookmarksByKey[item.key]) { "Unknown bookmark" }
                        viewModel.removeBookmark(bookmark)
                        ReaderBookmarkUndo { viewModel.restoreBookmark(bookmark) }
                    }
                },
            onToggleFavorite = if (isPreview) null else viewModel::toggleFavorite,
            onSetCover = if (isPreview) null else viewModel::setCurrentPageAsCover,
            onSaveToGallery = viewModel::saveCurrentPageToGallery,
            onImport = if (isPreview) { { confirmImport = true } } else null,
            isImporting = viewModel.isImporting,
            onPageChanged = { _, page -> viewModel.saveProgress(page) },
            onPageReady = if (isPreview) null else viewModel::onPageReady,
            onPageDirectionChanged = settingsViewModel::setPageDirection,
            onStageBackgroundChanged = settingsViewModel::setStageBackground,
            onPageStatusPositionChanged = settingsViewModel::setPageStatusPosition,
            onPageStatusColorChanged = settingsViewModel::setPageStatusColor,
            onImagesChanged = settingsViewModel::updateImages,
            onBookImageOverrideChanged = settingsViewModel::setBookImageOverride,
            readerMessage = viewModel.readerMessage,
            onReaderMessageConsumed = viewModel::consumeReaderMessage,
        )

    SharedReaderScreen(
        state = presentationState,
        features = features,
        actions = actions,
        settings = readerSettings,
        onExit = {
            viewModel.endReadingSession()
            onBack()
        },
        onErrorAction = if (viewModel.canRemoveFromShelf) viewModel::removeFromShelf else null,
        errorActionLabel = if (viewModel.canRemoveFromShelf) "从书架移除" else null,
        modifier = modifier,
    )
}

@Composable
internal fun SharedReaderScreen(
    state: ReaderPresentationState,
    features: ReaderPresentationFeatures,
    actions: ReaderPresentationActions,
    settings: ReaderSettings,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    chapterNavigation: ReaderChapterNavigation? = null,
    onErrorRetry: (() -> Unit)? = null,
    errorRetryLabel: String? = null,
    onErrorAction: ((() -> Unit) -> Unit)? = null,
    errorActionLabel: String? = null,
) {
    var showControls by remember { mutableStateOf(false) }
    val stagePalette = readerStagePalette(settings.stageBackground)
    val view = LocalView.current
    val window = (view.context as? Activity)?.window
    val exitReader = {
        if (window != null) {
            WindowCompat.getInsetsController(window, view)
                .show(WindowInsetsCompat.Type.systemBars())
        }
        onExit()
    }

    BackHandler(onBack = exitReader)
    if (window != null) {
        DisposableEffect(window, view, showControls) {
            val controller = WindowCompat.getInsetsController(window, view)
            if (showControls) {
                controller.show(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
            onDispose {}
        }
    }

    val readerContent: @Composable (ReaderPresentationState) -> Unit = { current ->
        when (current) {
            ReaderPresentationState.Loading ->
                LoadingView(
                    contentColor = stagePalette.content,
                    modifier = Modifier.fillMaxSize(),
                )
            is ReaderPresentationState.Error ->
                ReaderErrorContent(
                    error = current.error,
                    backgroundColor = stagePalette.background,
                    contentColor = stagePalette.content,
                    onBack = exitReader,
                    onRetry = onErrorRetry,
                    retryLabel = errorRetryLabel,
                    onAction =
                        onErrorAction?.let { action ->
                            { action(exitReader) }
                        },
                    actionLabel = errorActionLabel,
                    modifier = Modifier.fillMaxSize().safeDrawingPadding(),
                )

            is ReaderPresentationState.Ready ->
                ComicPager(
                    volume = current.volume,
                    startPage = current.startPage,
                    title = current.title,
                    cacheKeyPrefix = current.cacheKeyPrefix,
                    chapterWindow = current.chapterWindow,
                    features = features,
                    actions = actions,
                    settings = settings,
                    stagePalette = stagePalette,
                    chapterNavigation = chapterNavigation,
                    onBack = exitReader,
                    showControls = showControls,
                    onToggleControls = { showControls = !showControls },
                    modifier = Modifier.fillMaxSize(),
                )
        }
    }
    Box(modifier = modifier.fillMaxSize().background(stagePalette.background)) {
        if (chapterNavigation == null) {
            Crossfade(targetState = state, label = "reader-state", content = readerContent)
        } else {
            AnimatedContent(
                targetState = state,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                contentKey = ReaderPresentationState::phase,
                label = "online-reader-state",
            ) { current ->
                readerContent(current)
            }
        }
    }
}

@Composable
private fun ComicPager(
    volume: ComicVolume,
    startPage: Int,
    title: String,
    cacheKeyPrefix: String,
    chapterWindow: ReaderChapterWindow<ReaderWindowChapterContent>? = null,
    features: ReaderPresentationFeatures,
    actions: ReaderPresentationActions,
    settings: ReaderSettings,
    stagePalette: ReaderStagePalette,
    chapterNavigation: ReaderChapterNavigation?,
    onBack: () -> Unit,
    showControls: Boolean,
    onToggleControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var visibleChapterWindow by remember { mutableStateOf(chapterWindow) }
    val pagerChapterWindow = visibleChapterWindow
    val retainedVolumes =
        remember(pagerChapterWindow, volume) {
            pagerChapterWindow
                ?.items
                ?.mapNotNull { it as? ReaderChapterWindowItem.Page<ReaderWindowChapterContent> }
                ?.map { it.chapter.payload.volume }
                ?.distinct() ?: listOf(volume)
        }
    DisposableEffect(retainedVolumes) {
        onDispose { retainedVolumes.forEach(actions.onVolumeDisposed) }
    }
    val context = LocalContext.current
    val initialPagerPage =
        remember(pagerChapterWindow, startPage) {
            readerWindowIndexForChapterPage(
                    window = pagerChapterWindow,
                    chapterId = pagerChapterWindow?.activeChapterId,
                    pageIndex = startPage,
                )
                .takeIf { it >= 0 } ?: startPage
        }
    val pagerState =
        rememberPagerState(
            initialPage = initialPagerPage,
            // A touch can force remeasure before ComicPager recomposes. Count, key and
            // content must all read the window paired with requestScrollToPage's index.
            pageCount = {
                visibleChapterWindow?.items?.size ?: volume.totalPageCount
            },
        )
    // A gesture must use one immutable item set so it cannot cross a newly revealed boundary.
    LaunchedEffect(chapterWindow, pagerState) {
        snapshotFlow { pagerState.isScrollInProgress }.first(::canAdoptReaderChapterWindow)
        val oldWindow = visibleChapterWindow
        val nextWindow = chapterWindow
        val adoption =
            if (oldWindow != null && nextWindow != null) {
                readerChapterWindowAdoption(
                    currentWindow = oldWindow,
                    currentIndex = pagerState.settledPage,
                    nextWindow = nextWindow,
                    startPage = startPage,
                )
            } else {
                null
            }
        visibleChapterWindow = nextWindow
        if (adoption?.requiresExplicitScroll == true) {
            pagerState.requestScrollToPage(adoption.targetIndex)
        }
    }
    val scope = rememberCoroutineScope()
    val pageBitmaps = features.pageBitmaps
    if (pageBitmaps != null) {
        LifecycleStartEffect(pageBitmaps) {
            pageBitmaps.setVisible(true)
            onStopOrDispose { pageBitmaps.setVisible(false) }
        }
    }
    val currentWindowItem = pagerChapterWindow?.items?.getOrNull(pagerState.currentPage)
    val currentWindowPage =
        currentWindowItem as? ReaderChapterWindowItem.Page<ReaderWindowChapterContent>
    val currentContextPage = pagerChapterWindow?.contextPageAt(pagerState.currentPage)
    val currentRealPage = currentContextPage?.pageIndex ?: pagerState.currentPage
    val currentVolume = currentContextPage?.chapter?.payload?.volume ?: volume
    LaunchedEffect(currentVolume, currentRealPage) {
        LocalDiagnostics.trail.add("Reader page ${currentRealPage + 1}/${currentVolume.totalPageCount}")
    }
    val isCurrentVolumeActive = actions.isVolumeActive(currentVolume)
    val currentThumbnails = features.thumbnails?.forVolume(currentVolume)
    val currentTransition = (currentWindowItem as? ReaderChapterWindowItem.Boundary)?.transition
    val isTransitionPage = currentTransition != null
    val bottomControlsMode =
        readerBottomControlsMode(
            showControls = showControls,
            isTransitionPage = isTransitionPage,
            isCurrentVolumeActive = isCurrentVolumeActive,
        )
    val currentPageStateKey =
        when {
            pagerChapterWindow != null -> currentWindowPage?.pageKey?.toReaderPageStateKey()
            currentRealPage in 0 until volume.totalPageCount ->
                PageIdentity.stateKey(volume, currentRealPage)
            else -> null
        }
    // Only the current page owns a transform. Returning to a page never replays an old double tap.
    val zoom = remember(currentPageStateKey) { currentPageStateKey?.let { ReaderZoomState() } }
    var activePanel by remember { mutableStateOf<ReaderPanel?>(null) }
    val processing = settings.images.processing.takeIf { currentVolume.supportsImageProcessing }
    var editingImages by remember(activePanel, currentPageStateKey) { mutableStateOf(false) }
    val comparison = if (editingImages && showControls && processing != null) {
        remember(currentPageStateKey) { PageComparison() }
    } else null
    var chapterLayoutVersion by remember(currentVolume) { mutableIntStateOf(0) }
    val volumeChapters by
        produceState<List<ReaderChapterItem>?>(
            initialValue = null,
            key1 = currentVolume,
        ) {
            if (shouldShowChapterMenu(currentVolume.chapterCount)) {
                value = loadReaderChapterItems(currentVolume)
            }
        }
    LaunchedEffect(volumeChapters) {
        if (volumeChapters != null) chapterLayoutVersion++
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val bookmarkRemovalsInFlight = remember { mutableStateSetOf<String>() }
    var bottomControlsHeightPx by remember { mutableIntStateOf(0) }
    LaunchedEffect(currentPageStateKey) {
        activePanel = null
    }

    fun removeBookmark(bookmark: ReaderBookmarkItem) {
        if (!actions.isVolumeActive(currentVolume)) return
        val remove = actions.onRemoveBookmark ?: return
        if (!bookmarkRemovalsInFlight.add(bookmark.key)) return
        scope.launch {
            try {
                val undo = remove(bookmark)
                val result =
                    snackbarHostState.showSnackbar(
                        message = "已移除书签",
                        actionLabel = "撤销",
                        duration = SnackbarDuration.Long,
                    )
                if (result == SnackbarResult.ActionPerformed) {
                    try {
                        undo.restore()
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        snackbarHostState.showSnackbar("恢复书签失败")
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                snackbarHostState.showSnackbar("移除书签失败")
            } finally {
                bookmarkRemovalsInFlight.remove(bookmark.key)
            }
        }
    }

    BackHandler(enabled = showControls && activePanel != null) {
        if (editingImages) editingImages = false else activePanel = null
    }

    // 当前页对应的章节信息，用于多章书籍的界面提示
    val currentPage = currentRealPage
    val chapterProgress =
        remember(currentPage, currentVolume, chapterLayoutVersion) {
            currentVolume.globalToChapterPage(currentPage)
        }
    val chapterTitle =
        remember(chapterProgress, currentVolume, chapterLayoutVersion) {
            currentVolume.chapterTitle(chapterProgress.chapterIndex)
        }
    val readerChapters =
        if (chapterNavigation != null) chapterNavigation.chapters else volumeChapters
    val readerChapterCount =
        if (chapterNavigation != null) {
            chapterNavigation.chapters?.size ?: (chapterNavigation.currentChapterIndex + 1)
        } else {
            currentVolume.chapterCount
        }
    val currentReaderChapterIndex =
        currentWindowPage?.chapter?.chapterIndex
            ?: chapterNavigation?.currentChapterIndex
            ?: chapterProgress.chapterIndex
    val currentReaderChapterTitle =
        readerChapters?.getOrNull(currentReaderChapterIndex)?.title ?: chapterTitle

    // 点击和未来按键都通过同一个逻辑方向入口；Pager 滑动仍由原生 Pager 驱动。
    val turnPage: (ReaderTransitionDirection) -> Unit = turn@{ direction ->
        val delta = readerPageTurnDelta(direction)
        val page = pagerState.currentPage
        if (pagerChapterWindow != null) {
            // A newly adopted window can be smaller until Pager applies its new anchor.
            if (page !in pagerChapterWindow.items.indices) return@turn
            when (
                val result =
                    readerPageTurnResult(
                        pagerChapterWindow.items,
                        page,
                        delta,
                    )
            ) {
                is ReaderPageTurnResult.MoveTo ->
                    scope.launch { pagerState.animateScrollToPage(result.index) }
                ReaderPageTurnResult.NoChange -> Unit
            }
        } else if (actions.isVolumeActive(currentVolume)) {
            val target = page + delta
            if (target in 0 until pagerState.pageCount) {
                scope.launch { pagerState.animateScrollToPage(target) }
            }
        }
    }
    val windowIndexForCurrentChapterPage: (Int) -> Int = { selectedPage ->
        readerWindowIndexForChapterPage(
            window = pagerChapterWindow,
            chapterId = currentWindowPage?.chapter?.chapterId,
            pageIndex = selectedPage,
        )
    }

    val latestChapterNavigation by rememberUpdatedState(chapterNavigation)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage to pagerState.isScrollInProgress }
            .collect { (settledPage, inProgress) ->
                if (inProgress) return@collect
                // requestScrollToPage updates the index before the next recomposition.
                val window = visibleChapterWindow ?: return@collect
                val item = window.items.getOrNull(settledPage) ?: return@collect
                when (item) {
                    is ReaderChapterWindowItem.Page<*> -> {
                        val content = item.chapter.payload as ReaderWindowChapterContent
                        latestChapterNavigation?.onWindowPageSettled?.invoke(item.pageKey)
                        if (actions.isVolumeActive(content.volume)) {
                            if (item.pageIndex == 0) {
                                latestChapterNavigation?.onReachedFirstPage?.invoke()
                            }
                            if (item.pageIndex == item.chapter.pageIdentities.lastIndex) {
                                latestChapterNavigation?.onReachedLastPage?.invoke()
                            }
                        }
                    }
                    is ReaderChapterWindowItem.Boundary -> {
                        latestChapterNavigation
                            ?.onBoundarySettled
                            ?.invoke(item.transition.direction)
                    }
                }
            }
    }

    // Single-volume readers still report their chapter-local page index directly.
    LaunchedEffect(pagerState, volume, pagerChapterWindow) {
        if (pagerChapterWindow != null) return@LaunchedEffect
        snapshotFlow { pagerState.currentPage }
            .collect { page ->
                actions.onPageChanged(volume, page)
            }
    }

    val bottomControlsHeight = with(LocalDensity.current) { bottomControlsHeightPx.toDp() }

    SnackbarMessageEffect(
        message = actions.readerMessage,
        hostState = snackbarHostState,
        onConsumed = actions.onReaderMessageConsumed,
    )

    Box(modifier = modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            // Local readers prefetch decoded pages without retaining off-screen compositions.
            beyondViewportPageCount = if (pageBitmaps == null) 1 else 0,
            reverseLayout = reverseReadingOrder(settings.pageDirection),
            userScrollEnabled = zoom?.blocksPaging != true,
            key = { page ->
                visibleChapterWindow?.items?.getOrNull(page)?.saveablePagerKey() ?: "single:$page"
            },
            modifier =
                Modifier.fillMaxSize().readerTaps(
                    pagerState = pagerState,
                    chapterWindow = pagerChapterWindow,
                    zoom = zoom?.takeUnless { it.pageFailed },
                    pageDirection = settings.pageDirection,
                    onTurnPage = turnPage,
                    onToggleControls = {
                        // Let the outgoing panel slide out intact. A fresh reveal starts on pages.
                        if (!showControls) activePanel = null
                        onToggleControls()
                    },
                ),
        ) { page ->
            val window = visibleChapterWindow
            if (window != null) {
                when (val item = window.items.getOrNull(page) ?: return@HorizontalPager) {
                    is ReaderChapterWindowItem.Page<*> -> {
                        val content = item.chapter.payload as ReaderWindowChapterContent
                        val pageStateKey = item.pageKey.toReaderPageStateKey()
                        ComicPage(
                            volume = content.volume,
                            page = item.pageIndex,
                            stagePalette = stagePalette,
                            pageStateKey = pageStateKey,
                            zoom = zoom.takeIf { pageStateKey == currentPageStateKey },
                            processing = processing,
                            comparison = comparison.takeIf { pageStateKey == currentPageStateKey },
                            cacheKeyPrefix = content.cacheKeyPrefix,
                            thumbnail = features.thumbnails?.forVolume(content.volume)?.cached(item.pageIndex),
                            onVolumeTaskStarted = actions.onVolumeTaskStarted,
                            onVolumeTaskFinished = actions.onVolumeTaskFinished,
                        )
                    }
                    is ReaderChapterWindowItem.Boundary ->
                        ReaderChapterTransitionPage(
                            transition = item.transition,
                            backgroundColor = stagePalette.background,
                            contentColor = stagePalette.content,
                            onRetry = {
                                chapterNavigation
                                    ?.onBoundaryRetry
                                    ?.invoke(item.transition.direction)
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                }
            } else {
                // Pager can also precompose pages in the scroll direction. Don't let those start
                // extra foreground decodes outside the reader's bounded prefetch window.
                val viewport by remember(pagerState, page) {
                    derivedStateOf {
                        val layout = pagerState.layoutInfo
                        val visible = pagerState.currentPage == page ||
                            layout.visiblePagesInfo.any { it.index == page }
                        layout.viewportSize.takeIf { visible }
                    }
                }
                val initialSize =
                    if (pageBitmaps == null) IntSize.Zero else viewport ?: return@HorizontalPager
                val pageStateKey = PageIdentity.stateKey(volume, page)
                ComicPage(
                    volume = volume,
                    page = page,
                    stagePalette = stagePalette,
                    pageStateKey = pageStateKey,
                    zoom = zoom.takeIf { pageStateKey == currentPageStateKey },
                    processing = processing,
                    comparison = comparison.takeIf { pageStateKey == currentPageStateKey },
                    cacheKeyPrefix = cacheKeyPrefix,
                    pageBitmaps = pageBitmaps,
                    onPageReady = actions.onPageReady,
                    initialViewportSize = initialSize,
                    thumbnail = features.thumbnails?.forVolume(volume)?.cached(page),
                    onVolumeTaskStarted = actions.onVolumeTaskStarted,
                    onVolumeTaskFinished = actions.onVolumeTaskFinished,
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .readerBarInsets(WindowInsetsSides.Bottom)
                    .padding(
                        bottom =
                            if (bottomControlsHeightPx > 0) bottomControlsHeight + 12.dp else 16.dp
                    ),
        )

        if (!showControls && !isTransitionPage && snackbarHostState.currentSnackbarData == null) {
            val pageCountLabel = "${currentRealPage + 1} / ${currentVolume.totalPageCount}"
            val pageStatusTone = readerPageStatusTone(settings)
            ReaderPageStatus(
                chapter = currentReaderChapterTitle.takeIf { readerChapterCount > 1 },
                pageLabel = pageCountLabel,
                contentColor = readerPageStatusContentColor(pageStatusTone),
                containerColor = readerPageStatusContainerColor(pageStatusTone),
                modifier =
                    Modifier.align(readerPageStatusAlignment(settings.pageStatusPosition))
                        .displayCutoutPadding()
                        .navigationBarsPadding()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            )
        }

        val isCurrentPageBookmarked =
            !isTransitionPage &&
                currentPageStateKey != null &&
                (currentPageStateKey in features.bookmarkPageKeys ||
                    (pagerChapterWindow == null && currentRealPage in features.bookmarkPages))

        val onToggleBookmarkAction: (() -> Unit)? =
            if (isTransitionPage || currentPageStateKey == null) {
                null
            } else {
                actions.onToggleBookmark?.let { toggle ->
                    {
                        if (actions.isVolumeActive(currentVolume)) {
                            if (isCurrentPageBookmarked && actions.onRemoveBookmark != null) {
                                // A thumbnail page belongs to this volume only. Never match a
                                // same-numbered page in another chapter or an approximate mark.
                                features.bookmarks.firstOrNull {
                                    it.available && !it.stale && it.thumbnailPage == currentRealPage
                                }?.let(::removeBookmark)
                            } else {
                                toggle(currentRealPage)
                            }
                        }
                    }
                }
            }

        ReaderTopBar(
            visible = showControls,
            title = title,
            isZoomed = zoom?.isZoomed == true,
            onBack = onBack,
            onResetZoom = { zoom?.reset() },
            onImport = actions.onImport,
            isImporting = actions.isImporting,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        ReaderBottomControls(
            visible = bottomControlsMode != ReaderBottomControlsMode.HIDDEN,
            transition = currentTransition,
            onTransitionRetry =
                currentTransition?.let { transition ->
                    {
                        chapterNavigation?.onBoundaryRetry?.invoke(transition.direction)
                    }
                },
            currentPage = currentRealPage,
            isCurrentPageBookmarked = isCurrentPageBookmarked,
            pageCount = currentVolume.totalPageCount,
            pageDirection = settings.pageDirection,
            onPageSelected = { selectedPage ->
                val target = windowIndexForCurrentChapterPage(selectedPage)
                if (target >= 0) scope.launch { pagerState.scrollToPage(target) }
            },
            chapterCount = readerChapterCount,
            thumbnails = currentThumbnails,
            bookmarkPages = features.bookmarkPages,
            onPagesSelected = { activePanel = null },
            onHeightChanged = { bottomControlsHeightPx = it },
            activePanel = activePanel,
            onPanelSelected = { panel ->
                activePanel = if (activePanel == panel) null else panel
            },
            attachedContent = { panel ->
                when (panel) {
                    ReaderPanel.Chapters ->
                        ReaderChaptersPanelContent(
                            chapters = readerChapters,
                            currentChapterIndex = currentReaderChapterIndex,
                            onSelect = { chapterIndex ->
                                activePanel = null
                                if (actions.isVolumeActive(currentVolume)) {
                                    val externalNavigation = chapterNavigation
                                    if (externalNavigation != null) {
                                        externalNavigation.onSelectChapter(chapterIndex)
                                    } else {
                                        scope.launch {
                                            pagerState.scrollToPage(
                                                currentVolume.chapterPageToGlobal(chapterIndex, 0)
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    ReaderPanel.Bookmarks ->
                        ReaderBookmarksPanelContent(
                            bookmarks = features.bookmarks,
                            thumbnails = currentThumbnails,
                            isCurrentBookmarked = isCurrentPageBookmarked,
                            isPreview = actions.onImport != null,
                            onToggleBookmark = onToggleBookmarkAction,
                            onSelect = { item ->
                                activePanel = null
                                val target =
                                    when (val bookmarkTarget = item.target) {
                                        is ReaderBookmarkTarget.Local ->
                                            windowIndexForCurrentChapterPage(
                                                bookmarkTarget.globalPage
                                            )
                                        is ReaderBookmarkTarget.Online ->
                                            onlineBookmarkWindowIndex(
                                                target = bookmarkTarget,
                                                chapterOrder = item.chapterOrder,
                                                window = pagerChapterWindow,
                                                currentChapterIndex =
                                                    chapterNavigation?.currentChapterIndex,
                                            )
                                    }
                                val onBookmarkSelected = actions.onBookmarkSelected
                                when {
                                    target >= 0 -> scope.launch { pagerState.scrollToPage(target) }
                                    onBookmarkSelected != null -> onBookmarkSelected(item)
                                    else ->
                                        scope.launch {
                                            snackbarHostState.showSnackbar("无法定位到该书签所在页面")
                                        }
                                }
                            },
                            removalsInFlight = bookmarkRemovalsInFlight,
                            onRemove =
                                if (actions.onRemoveBookmark == null) null else ::removeBookmark,
                        )
                    ReaderPanel.Tools ->
                        ReaderToolsPanelContent(
                            isFavorite =
                                !isTransitionPage &&
                                    currentPageStateKey != null &&
                                    (currentPageStateKey in features.favoritePageKeys ||
                                        (pagerChapterWindow == null &&
                                            currentRealPage in features.favoritePages)),
                            onToggleFavorite =
                                actions.onToggleFavorite?.let { toggleFavorite ->
                                    {
                                        activePanel = null
                                        if (actions.isVolumeActive(currentVolume)) {
                                            toggleFavorite(currentRealPage)
                                        }
                                    }
                                },
                            onSetCover =
                                actions.onSetCover?.let { setCover ->
                                    {
                                        activePanel = null
                                        if (actions.isVolumeActive(currentVolume)) {
                                            setCover(currentRealPage)
                                        }
                                    }
                                },
                            onSaveToGallery =
                                actions.onSaveToGallery?.let { saveToGallery ->
                                    {
                                        activePanel = null
                                        if (actions.isVolumeActive(currentVolume)) {
                                            saveToGallery(currentRealPage)
                                        }
                                    }
                                },
                        )
                    ReaderPanel.Settings -> {
                        if (editingImages) {
                            ReaderImageSettingsPanel(
                                settings = settings,
                                comparison = comparison,
                                onChange = actions.onImagesChanged,
                                onOverride = actions.onBookImageOverrideChanged,
                                onBack = { editingImages = false },
                            )
                        } else {
                            ReaderSettingsPanelContent(
                                settings = settings,
                                onPageDirectionChanged = actions.onPageDirectionChanged,
                                onStageBackgroundChanged = actions.onStageBackgroundChanged,
                                onPageStatusPositionChanged = actions.onPageStatusPositionChanged,
                                onPageStatusColorChanged = actions.onPageStatusColorChanged,
                                onOpenImages = if (currentVolume.supportsImageProcessing) {
                                    { editingImages = true }
                                } else null,
                            )
                        }
                    }
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** Window index of an online bookmark's page; -1 when the pager does not hold that page. */
internal fun onlineBookmarkWindowIndex(
    target: ReaderBookmarkTarget.Online,
    chapterOrder: Int,
    window: ReaderChapterWindow<*>?,
    currentChapterIndex: Int?,
): Int {
    val pageIndex = target.chapterPageIndex ?: return -1
    if (window != null) {
        return readerWindowIndexForChapterPage(window, target.chapterId, pageIndex)
    }
    // A windowless pager holds only the active chapter, so its page index is the target.
    return if (chapterOrder == currentChapterIndex) pageIndex else -1
}

@Composable
private fun ReaderChapterTransitionPage(
    transition: ReaderChapterTransition,
    backgroundColor: Color,
    contentColor: Color,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val directionLabel =
        if (transition.direction == ReaderTransitionDirection.NEXT) "下一章" else "上一章"
    Column(
        modifier = modifier.background(backgroundColor).safeDrawingPadding()
            .wrapContentHeight().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = readerTransitionHeading(transition),
            color = contentColor,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        if (transition.title.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = transition.title,
                color = contentColor,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        when (transition.status) {
            ReaderTransitionStatus.Loading -> {
                CircularProgressIndicator(color = contentColor)
                Spacer(modifier = Modifier.height(12.dp))
                Text("正在加载$directionLabel", color = contentColor)
            }
            ReaderTransitionStatus.Ready -> Text("继续翻页进入", color = contentColor)
            ReaderTransitionStatus.Error -> {
                Text("${directionLabel}加载失败", color = contentColor)
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = { onRetry?.invoke() },
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = contentColor,
                            contentColor = backgroundColor,
                        ),
                ) {
                    Text("重试")
                }
            }
            ReaderTransitionStatus.Boundary -> Text("已经到达内容边界", color = contentColor)
        }
    }
}

// Reserve the final bar space throughout the slide, including landscape cutouts. The page
// itself stays edge-to-edge; only controls and messages use these stable insets.
@Composable
internal fun Modifier.readerBarInsets(edge: WindowInsetsSides): Modifier =
    windowInsetsPadding(
        WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal + edge)
    )

/** 顶部工具栏：返回 + 书名。页码信息只在底栏出现，避免重复 */
@Composable
private fun ReaderTopBar(
    visible: Boolean,
    title: String,
    isZoomed: Boolean,
    onBack: () -> Unit,
    onResetZoom: () -> Unit,
    onImport: (() -> Unit)?,
    isImporting: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
        modifier = modifier,
    ) {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.65f))
                    // Keep gaps between controls out of the pager's hit path.
                    .pointerInput(Unit) {}
                    .readerBarInsets(WindowInsetsSides.Top)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White,
                )
            }
            Text(
                text = title,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            if (onImport != null) {
                TextButton(onClick = onImport, enabled = !isImporting) {
                    Text(text = if (isImporting) "保存中…" else "保存到书架", color = Color.White)
                }
            }
            if (isZoomed) {
                TextButton(onClick = onResetZoom) {
                    Text(text = "100%", color = Color.White)
                }
            }
        }
    }
}

// LazyRow and HorizontalPager already mirror under an RTL system locale. A reading preference
// specifies a physical direction, independent of the language used by the surrounding controls.
@Composable
private fun reverseReadingOrder(direction: ReaderPageDirection): Boolean =
    readerPagerReverseLayout(direction) != (LocalLayoutDirection.current == LayoutDirection.Rtl)

@Composable
private fun ReaderPageSlider(
    pageCount: Int,
    pageDirection: ReaderPageDirection,
    value: Float,
    accent: Color,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    val direction =
        if (readerPagerReverseLayout(pageDirection)) LayoutDirection.Rtl else LayoutDirection.Ltr
    val state = remember(pageCount, pageDirection) {
        SliderState(trackRange = 0f..(pageCount - 1).toFloat())
    }
    state.value = value
    val page = value.roundToInt() + 1
    // Mirror the labels, track, thumb, keyboard and drag together. Keep logical indices unchanged.
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
        ) {
            Text(
                text = "$page",
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 36.dp).clearAndSetSemantics {},
            )
            Slider(
                state = state,
                onValueChange = onValueChange,
                onValueChangeFinished = onFinished,
                colors =
                    SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = accent,
                        inactiveTrackColor = Color.White.copy(alpha = 0.32f),
                    ),
                modifier =
                    Modifier.weight(1f).padding(horizontal = 12.dp)
                        // M3's continuous slider moves 1% per arrow. On a short chapter that
                        // rounds back to the same page. Keep touch continuous and keys discrete.
                        .onPreviewKeyEvent { event ->
                            val step = when (event.key) {
                                Key.DirectionLeft, Key.NumPadDirectionLeft -> -1
                                Key.DirectionRight, Key.NumPadDirectionRight -> 1
                                else -> return@onPreviewKeyEvent false
                            }
                            when (event.type) {
                                KeyEventType.KeyDown -> {
                                    val delta = if (direction == LayoutDirection.Rtl) -step else step
                                    onValueChange((state.value + delta).coerceIn(state.trackRange))
                                }
                                KeyEventType.KeyUp -> onFinished()
                                else -> return@onPreviewKeyEvent false
                            }
                            true
                        }
                        .semantics {
                            contentDescription = "跳转页码"
                            stateDescription = "第 $page 页，共 $pageCount 页"
                            progressBarRangeInfo = ProgressBarRangeInfo(
                                current = page.toFloat(),
                                range = 1f..pageCount.toFloat(),
                                steps = pageCount - 2,
                            )
                            setProgress { target ->
                                // Two pages have zero intermediate steps. TalkBack then sends a
                                // fraction of a page, so use the direction of that increment.
                                val next = when {
                                    pageCount > 2 -> target.roundToInt().coerceIn(1, pageCount)
                                    target > page -> 2
                                    target < page -> 1
                                    else -> page
                                }
                                if (next == page) return@setProgress false
                                onValueChange((next - 1).toFloat())
                                onFinished()
                                true
                            }
                        },
            )
            Text(
                text = "$pageCount",
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 36.dp).clearAndSetSemantics {},
            )
        }
    }
}

/** Shared reader bottom Chrome for page controls and chapter-transition status. */
@Composable
private fun ReaderBottomControls(
    visible: Boolean,
    transition: ReaderChapterTransition?,
    onTransitionRetry: (() -> Unit)?,
    currentPage: Int,
    isCurrentPageBookmarked: Boolean,
    pageCount: Int,
    pageDirection: ReaderPageDirection,
    onPageSelected: (Int) -> Unit,
    chapterCount: Int,
    thumbnails: ReaderThumbnails?,
    bookmarkPages: Set<Int>,
    onPagesSelected: () -> Unit,
    onHeightChanged: (Int) -> Unit,
    activePanel: ReaderPanel?,
    onPanelSelected: (ReaderPanel) -> Unit,
    attachedContent: @Composable ColumnScope.(ReaderPanel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = readerAccentColor()
    // Keep the list state outside the panel that temporarily replaces the filmstrip.
    val filmstripListState = rememberLazyListState(initialFirstVisibleItemIndex = currentPage)

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = modifier,
    ) {
        DisposableEffect(Unit) {
            onDispose { onHeightChanged(0) }
        }

        Column(
            modifier =
                Modifier.fillMaxWidth()
                    // Attached content must remain legible over monochrome artwork.
                    // This is one shared reader-control surface, not a translucent sheet.
                    .background(Color.Black)
                    .pointerInput(Unit) {}
                    .readerBarInsets(WindowInsetsSides.Bottom)
                    .onSizeChanged { onHeightChanged(it.height) }
                    .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (transition != null) {
                ReaderTransitionBottomContent(
                    transition = transition,
                    onRetry = onTransitionRetry,
                    accent = accent,
                )
            } else {
                ReaderAttachedPanel(
                    panel = activePanel,
                    content = attachedContent,
                    modifier =
                        if (activePanel == ReaderPanel.Tools) {
                            Modifier
                        } else {
                            Modifier.fillMaxHeight(0.5f)
                        },
                )

                if (activePanel == null) {
                    // Measure the dock and slider before allocating space to the filmstrip.
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        // 拖动中的临时值；null = 未在拖动，滑杆跟随真实页码。
                        // 松手才真正跳页：拖动中实时翻页会狂触发图片加载
                        var draggingValue by remember(pageCount, pageDirection, currentPage) {
                            mutableStateOf<Float?>(null)
                        }
                        val shownPage = draggingValue?.roundToInt() ?: currentPage

                        // 胶片条与滑杆共享 shownPage：拖滑杆时胶片实时跟随滚动，
                        // 形成"滑杆粗跳 + 胶片看准了再点"的两级定位。
                        FilmstripRow(
                            pageCount = pageCount,
                            pageDirection = pageDirection,
                            listState = filmstripListState,
                            thumbnails = thumbnails,
                            bookmarkPages = bookmarkPages,
                            currentPage = shownPage,
                            accent = accent,
                            isDragging = draggingValue != null,
                            onPageSelected = onPageSelected,
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                        )
                        if (pageCount > 1) {
                            ReaderPageSlider(
                                pageCount = pageCount,
                                pageDirection = pageDirection,
                                value = draggingValue ?: currentPage.toFloat(),
                                accent = accent,
                                onValueChange = { draggingValue = it },
                                onFinished = {
                                    draggingValue?.let { onPageSelected(it.roundToInt()) }
                                    draggingValue = null
                                },
                            )
                        }
                    }
                }

                ReaderDockRow(
                    destinations = readerDockDestinations(chapterCount),
                    activePanel = activePanel,
                    accent = accent,
                    isBookmarked = isCurrentPageBookmarked,
                    onPagesClick = onPagesSelected,
                    onPanelSelected = onPanelSelected,
                )
            }
        }
    }
}

@Composable
private fun ReaderTransitionBottomContent(
    transition: ReaderChapterTransition,
    onRetry: (() -> Unit)?,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val statusLabel =
        when (transition.status) {
            ReaderTransitionStatus.Loading -> "正在加载"
            ReaderTransitionStatus.Ready -> "继续翻页进入"
            ReaderTransitionStatus.Error -> "加载失败"
            ReaderTransitionStatus.Boundary -> "已经到达内容边界"
        }
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = readerTransitionHeading(transition),
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = statusLabel,
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.labelMedium,
            )
        }
        when (transition.status) {
            ReaderTransitionStatus.Loading ->
                CircularProgressIndicator(
                    color = accent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(22.dp),
                )
            ReaderTransitionStatus.Error ->
                if (onRetry != null) {
                    TextButton(onClick = onRetry) { Text("重试", color = accent) }
                }
            ReaderTransitionStatus.Ready,
            ReaderTransitionStatus.Boundary -> Unit
        }
    }
}

internal enum class ReaderDockDestination(
    val label: String,
    @DrawableRes val icon: Int,
    // null 表示"页码"这个默认态：不对应任何附加面板
    val panel: ReaderPanel?,
) {
    Pages(
        label = "页码",
        icon = MaterialSymbolsOutlinedR.drawable.materialsymbols_ic_pages_outlined,
        panel = null,
    ),
    Chapters(
        label = "章节",
        icon = MaterialSymbolsOutlinedR.drawable.materialsymbols_ic_list_alt_outlined,
        panel = ReaderPanel.Chapters,
    ),
    Bookmarks(
        label = "书签",
        icon = MaterialSymbolsOutlinedR.drawable.materialsymbols_ic_bookmarks_outlined,
        panel = ReaderPanel.Bookmarks,
    ),
    Tools(
        label = "工具",
        icon = MaterialSymbolsOutlinedR.drawable.materialsymbols_ic_handyman_outlined,
        panel = ReaderPanel.Tools,
    ),
    Settings(
        label = "设置",
        icon = MaterialSymbolsOutlinedR.drawable.materialsymbols_ic_tune_outlined,
        panel = ReaderPanel.Settings,
    ),
}

internal fun readerDockDestinations(chapterCount: Int): List<ReaderDockDestination> = buildList {
    add(ReaderDockDestination.Pages)
    if (shouldShowChapterMenu(chapterCount)) add(ReaderDockDestination.Chapters)
    add(ReaderDockDestination.Bookmarks)
    add(ReaderDockDestination.Tools)
    add(ReaderDockDestination.Settings)
}

@Composable
private fun ReaderDockRow(
    destinations: List<ReaderDockDestination>,
    activePanel: ReaderPanel?,
    accent: Color,
    isBookmarked: Boolean,
    onPagesClick: () -> Unit,
    onPanelSelected: (ReaderPanel) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color.Black.copy(alpha = 0.95f),
        tonalElevation = 8.dp,
        shadowElevation = 12.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            modifier =
                Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 60.dp)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            destinations.forEach { destination ->
                val panel = destination.panel
                ReaderDockItem(
                    destination = destination,
                    selected = activePanel == panel,
                    accent = accent,
                    isBookmarked = isBookmarked,
                    onClick =
                        if (panel != null) {
                            { onPanelSelected(panel) }
                        } else {
                            onPagesClick
                        },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun ReaderDockItem(
    destination: ReaderDockDestination,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isBookmarked: Boolean = false,
) {
    val isHighlightedBookmark = destination == ReaderDockDestination.Bookmarks && isBookmarked
    val indicatorColor by
        animateColorAsState(
            targetValue =
                when {
                    selected -> accent.copy(alpha = 0.28f)
                    isHighlightedBookmark -> accent.copy(alpha = 0.12f)
                    else -> Color.Transparent
                },
            label = "dock-item-indicator",
        )
    val iconTint by
        animateColorAsState(
            targetValue =
                when {
                    selected || isHighlightedBookmark -> accent
                    else -> Color.White.copy(alpha = 0.75f)
                },
            label = "dock-item-icon",
        )
    val textColor by
        animateColorAsState(
            targetValue =
                when {
                    selected -> Color.White
                    isHighlightedBookmark -> accent.copy(alpha = 0.9f)
                    else -> Color.White.copy(alpha = 0.65f)
                },
            label = "dock-item-text",
        )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier =
            modifier
                .fillMaxHeight()
                .clip(RoundedCornerShape(20.dp))
                .clickable(role = Role.Tab, onClick = onClick)
                .padding(vertical = 2.dp)
                .semantics(mergeDescendants = true) {
                    this.selected = selected
                    if (isHighlightedBookmark) stateDescription = "当前页已标记"
                },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier.size(width = 52.dp, height = 28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(indicatorColor),
        ) {
            Icon(
                painter =
                    painterResource(
                        if (isHighlightedBookmark) {
                            R.drawable.ic_bookmark
                        } else {
                            destination.icon
                        }
                    ),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = destination.label,
            color = textColor,
            style = MaterialTheme.typography.labelSmall,
            fontWeight =
                if (selected || isHighlightedBookmark) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

private val FilmstripItemWidth = 56.dp

/** 胶片式缩略图导航条：横向一行迷你缩略图，当前页高亮并保持居中。 横滑只是浏览，点击缩略图才跳页。 */
@Composable
private fun FilmstripRow(
    pageCount: Int,
    pageDirection: ReaderPageDirection,
    listState: LazyListState,
    thumbnails: ReaderThumbnails?,
    bookmarkPages: Set<Int>,
    currentPage: Int,
    accent: Color,
    isDragging: Boolean,
    onPageSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 当前页变化时让对应缩略图保持居中。
    // 用户手动横滑浏览时 currentPage 不变，不会触发回滚，互不打架
    var hasCentered by remember(pageDirection, pageCount) { mutableStateOf(false) }
    LaunchedEffect(currentPage, isDragging, pageDirection, pageCount) {
        val info = listState.layoutInfo

        // 跳转策略（与正文翻页的 scrollToPage 智慧对齐）：
        // - 首次定位/拖滑杆中：瞬时贴住。跟手场景播动画 = 动画刚起步就被
        //   下一次页码变化掐死重启，表现为抖动
        // - 目标就在屏幕内的近距离移动（如普通翻页）：动画滚动，平滑流动
        // - 目标在屏幕外（远跳）："剪辑式"跳转——先瞬移到目标同方向
        //   Jump to one screen before the target, then animate only the final screenful. Visible
        //   thumbnails load on demand without animateScrollToItem crawling through dozens of cells.
        val visibleItems = info.visibleItemsInfo
        val targetVisible = visibleItems.any { it.index == currentPage }
        when {
            !hasCentered || isDragging -> {
                listState.scrollToItem(currentPage)
                hasCentered = true
            }

            targetVisible -> listState.animateScrollToItem(currentPage)

            else -> {
                val visibleCount = visibleItems.size.coerceAtLeast(1)
                // 目标在当前视野的右侧则从左侧一屏外滑入，反之亦然，
                // 保证动画方向与跳转方向一致
                val jumpForward = currentPage > (visibleItems.firstOrNull()?.index ?: 0)
                val approach =
                    if (jumpForward) currentPage - visibleCount else currentPage + visibleCount
                listState.scrollToItem(approach.coerceIn(0, pageCount - 1))
                listState.animateScrollToItem(currentPage)
            }
        }
    }

    BoxWithConstraints(modifier) {
        // Make zero scroll offset the center for every page, including both ends and a lone page.
        val gutter = ((maxWidth - FilmstripItemWidth) / 2).coerceAtLeast(0.dp)
        LazyRow(
            state = listState,
            reverseLayout = reverseReadingOrder(pageDirection),
            // The selected 80 dp image grows 15% upwards from its bottom edge.
            contentPadding = PaddingValues(start = gutter, end = gutter, top = 12.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(count = pageCount, key = { it }) { page ->
                FilmstripThumb(
                    page = page,
                    thumbnail = thumbnails?.image(page),
                    selected = page == currentPage,
                    bookmarked = page in bookmarkPages,
                    accent = accent,
                    onClick = { onPageSelected(page) },
                )
            }
        }
    }
}

@Composable
private fun FilmstripThumb(
    page: Int,
    thumbnail: ImageBitmap?,
    selected: Boolean,
    bookmarked: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 非当前页的暗化量带动画：翻页时高亮在胶片上"流动"过去，而不是生硬跳格
    val dimAlpha by
        animateFloatAsState(
            targetValue = if (selected) 0f else 0.45f,
            label = "thumb-dim",
        )

    // 选中格放大 15%：左右各探出约 4.2dp，刚好落在 8dp 间距内不压邻居
    val scale by
        animateFloatAsState(
            targetValue = if (selected) 1.15f else 1f,
            label = "thumb-scale",
        )

    Column(
        modifier = modifier.width(FilmstripItemWidth),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val shape = RoundedCornerShape(4.dp)
        Box(
            modifier =
                Modifier
                    // graphicsLayer 放链首：缩放作用于后续的裁剪/背景/描边整体，
                    // 且只发生在绘制阶段——布局尺寸不变，邻居与居中算式都不受影响。
                    // 锚点钉在底边中点：放大只向上和左右生长，底边不动，
                    // 不会压到紧贴下方的页码数字（Dock 式向上弹起）
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                    .size(width = FilmstripItemWidth, height = 80.dp)
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .then(
                        // 描边用主题强调色（经亮度兜底，见 readerAccentColor）：
                        // 白描边在白底漫画页上会隐形
                        if (selected) Modifier.border(1.dp, accent, shape) else Modifier
                    )
                    .semantics {
                        this.selected = selected
                        contentDescription =
                            if (bookmarked) {
                                "第 ${page + 1} 页缩略图，已添加书签"
                            } else {
                                "第 ${page + 1} 页缩略图"
                            }
                    }
                    .clickable(onClick = onClick)
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // 暗化层盖在图片上方；当前页 alpha 为 0 等于不存在
            Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimAlpha)))
            if (bookmarked) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier.align(Alignment.TopEnd)
                            .background(
                                color = Color.Black.copy(alpha = 0.72f),
                                shape = RoundedCornerShape(bottomStart = 4.dp),
                            )
                            .padding(2.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_bookmark),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        Text(
            text = "${page + 1}",
            color = if (selected) Color.White else Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/**
 * 阅读页强调色（胶片高亮描边、滑杆进度填充）：跟随主题种子， 但保证在黑底上够亮。
 *
 * 不能直接用 primary：浅色模式下它是深色调（tone 40，为白底设计）， 压在阅读页的黑色工具栏上对比度不够。inversePrimary 正是 M3 为 "反色表面"准备的亮色调
 * primary（tone 80）。取两者中更亮的一个， 深浅模式下都能落到适合黑底的那档。
 */
@Composable
private fun readerAccentColor(): Color {
    val scheme = MaterialTheme.colorScheme
    return readerColorOnDarkSurface(scheme.primary, scheme.inversePrimary)
}

private fun readerColorOnDarkSurface(first: Color, second: Color): Color =
    if (first.luminance() >= second.luminance()) first else second

@Composable
private fun ComicPage(
    volume: ComicVolume,
    page: Int,
    stagePalette: ReaderStagePalette,
    pageStateKey: ReaderPageStateKey,
    zoom: ReaderZoomState?,
    processing: PageProcessing?,
    comparison: PageComparison?,
    cacheKeyPrefix: String,
    thumbnail: ImageBitmap?,
    onVolumeTaskStarted: (ComicVolume) -> Boolean,
    onVolumeTaskFinished: (ComicVolume) -> Unit,
    pageBitmaps: ReaderPageBitmaps? = null,
    onPageReady: (() -> Unit)? = null,
    initialViewportSize: IntSize = IntSize.Zero,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val contentColor = stagePalette.content
    var viewportSize by remember(pageStateKey) { mutableStateOf(initialViewportSize) }
    var decodeRetryRequest by remember(pageStateKey) { mutableIntStateOf(0) }
    // 网络类失败的手动重试：点击错误页触发 produceState 重跑（滑走再滑回的显式替代）
    var pageRetryRequest by remember(pageStateKey) { mutableIntStateOf(0) }
    var decodeFailure by remember(pageStateKey) { mutableStateOf<ContentLoadError?>(null) }
    val isCurrentPage = zoom != null
    val isZoomed = zoom?.isZoomed == true
    val transformState = rememberTransformableState { centroid, zoomChange, panChange, _ ->
        zoom?.transform(viewportSize, centroid, zoomChange, panChange)
    }

    // PDF retains its existing fixed-resolution zoom policy.
    val useZoomedPdfRender =
        if (volume.supportsZoomedPageBitmap && isZoomed) {
            val ready by produceState(initialValue = false, key1 = zoom) {
                delay(PDF_ZOOM_RENDER_DEBOUNCE_MS.milliseconds)
                value = true
            }
            ready
        } else false

    val processedRequest = processedRenderRequest(viewportSize, zoom, processing)
    val originalRequest =
        targetedPageRenderRequest(
            supportsTargetedPageBitmap = volume.supportsTargetedPageBitmap,
            viewportSize = viewportSize,
            zoomed = useZoomedPdfRender,
        )
    // Online bytes are independent of display parameters. Only restart their Coil decode.
    val pageRenderRequest = if (originalRequest != null) processedRequest ?: originalRequest else null

    val contentKeys =
        readerPageContentKeys(
            volumeToken = volume,
            page = page,
            cacheKeyPrefix = cacheKeyPrefix,
            pageRenderRequest = pageRenderRequest,
        )
    val content by
        key(contentKeys.stateReset, pageStateKey) {
            key(pageRetryRequest) {
                // The pager already measured the previous page at this size. A hit can be drawn
                // immediately, without a placeholder frame while waiting for onSizeChanged.
                val cached = remember(pageBitmaps, pageRenderRequest) {
                    if (pageBitmaps != null && pageRenderRequest != null) {
                        pageBitmaps.cached(volume, page, pageStateKey, pageRenderRequest)?.let {
                            PageContent.Bitmap(it, pageRenderRequest)
                        }
                    } else null
                }
                produceState<PageContent>(
                    initialValue = cached ?: PageContent.Loading,
                    key1 = contentKeys.producerRestart,
                    key2 = decodeRetryRequest,
                ) {
                    if (cached != null) {
                        value = cached
                        return@produceState
                    }
                    if (!onVolumeTaskStarted(volume)) {
                        // 卷已释放时重试必然复现，不提供重试入口
                        value =
                            PageContent.Error(plainContentLoadError("本页资源已释放", retryable = false))
                        return@produceState
                    }
                    value =
                        try {
                            if (volume.supportsTargetedPageBitmap && pageRenderRequest == null) {
                                PageContent.Loading
                            } else {
                                loadOriginalPageContent(
                                    volume, page, pageStateKey, pageRenderRequest, pageBitmaps,
                                )
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            val error = if (e is ComicOpenException) e.toContentLoadError()
                                else plainContentLoadError("本页无法打开")
                            PageContent.Error(error.recordFailure("Load page ${page + 1}", e))
                        } finally {
                            onVolumeTaskFinished(volume)
                        }
                }
            }
        }

    if (
        pageBitmaps != null && isCurrentPage && !isZoomed && comparison == null &&
            pageRenderRequest != null && (content as? PageContent.Bitmap)?.request == pageRenderRequest
    ) {
        LifecycleStartEffect(pageBitmaps, pageStateKey, pageRenderRequest) {
            val job = pageBitmaps.prefetch(volume, page, pageRenderRequest)
            onStopOrDispose { job.cancel() }
        }
    }

    Box(
        modifier =
            modifier.fillMaxSize().clipToBounds().onSizeChanged { size ->
                if (viewportSize != IntSize.Zero && viewportSize != size) zoom?.reset()
                viewportSize = size
            },
        contentAlignment = Alignment.Center,
    ) {
        val failure = (content as? PageContent.Error)?.error ?: decodeFailure
        if (failure != null) {
            DisposableEffect(zoom) {
                zoom?.reset()
                zoom?.pageFailed = true
                onDispose { zoom?.pageFailed = false }
            }
            ReaderPageFailure(
                error = failure,
                stagePalette = stagePalette,
                onRetry = { pageRetryRequest += 1 },
            )
            return@Box
        }

        var imageReady by remember(page, content) { mutableStateOf(content is PageContent.Bitmap) }

        Box(
            modifier =
                Modifier.fillMaxSize()
                    // Keep pointer coordinates in viewport pixels, outside the scaled layer.
                    // Retain Compose's Ctrl+wheel and trackpad support. readerPanZoom owns
                    // pressed-pointer pans and consumes pinches before transformable on Main.
                    .transformable(
                        state = transformState,
                        canPan = { false },
                        enabled = isCurrentPage,
                    )
                    .readerPanZoom(zoom)
                    .graphicsLayer {
                        scaleX = zoom?.scale ?: 1f
                        scaleY = scaleX
                        translationX = zoom?.offset?.x ?: 0f
                        translationY = zoom?.offset?.y ?: 0f
                    },
            contentAlignment = Alignment.Center,
        ) {
            // 垫底层：远跳到未加载页时，原图要经历 zip 解压 + 解码（几十到
            // 几百毫秒），期间这层保证屏幕有内容、消除黑屏闪烁。
            // 关键是重度模糊：直接放大的低清图"看得出是糊图"，很难看；
            // 模糊成只剩色调和明暗的色彩氛围，读作有意的过渡效果。
            // 原图加载完成后移除垫底层，避免在 Fit 留白处形成持久光晕。
            // blur 依赖 RenderEffect（API 31+），更低版本宁可黑屏也不展示糊图
            val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val showBlurPlaceholder = !imageReady && thumbnail != null && canBlur
            if (showBlurPlaceholder) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().blur(24.dp),
                )
            }

            val onlineKey = remember(volume, page, cacheKeyPrefix) {
                ReaderPageCacheKey.forPage(cacheKeyPrefix, page, PageIdentity.pageIdentity(volume, page))
            }
            if (comparison != null && imageReady && viewportSize != IntSize.Zero) {
                LaunchedEffect(comparison, viewportSize, comparison.attempt) {
                    comparison.original = null
                    comparison.failed = false
                    try {
                        comparison.original = when (val pageContent = content) {
                            is PageContent.Bitmap -> originalRequest?.let {
                                pageBitmaps?.load(volume, page, pageStateKey, it)
                            }
                            is PageContent.Bytes -> onlineComparisonBitmap(
                                context, pageContent.bytes, onlineKey, viewportSize,
                            )
                            else -> null
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Timber.w(failure, "Could not prepare original page comparison")
                    }
                    comparison.failed = comparison.original == null
                }
            }
            val pagePainter: Painter? =
                when (val c = content) {
                    is PageContent.Bitmap -> remember(c.bitmap) { BitmapPainter(c.bitmap) }

                    is PageContent.Bytes -> {
                        if (viewportSize == IntSize.Zero) {
                            null
                        } else {
                            rememberOnlinePagePainter(
                                bytes = c.bytes,
                                key = onlineKey,
                                viewport = viewportSize,
                                request = processedRequest,
                                isCurrentPage = isCurrentPage,
                                onSuccess = { imageReady = true },
                                onError = {
                                    if (decodeRetryRequest == 0 && volume.invalidatePage(page)) {
                                        decodeRetryRequest += 1
                                    } else {
                                        decodeFailure =
                                            plainContentLoadError("页面图片无法解码", retryable = false)
                                                .recordFailure("Decode page ${page + 1}", it)
                                    }
                                },
                            )
                        }
                    }

                    else -> null
                }

            if (pagePainter == null) {
                if (!showBlurPlaceholder) {
                    DelayedSpinner(showDelay = 200.milliseconds, color = contentColor)
                }
            } else {
                val original = if (comparison?.pressed == true) comparison.original else null
                Image(
                    painter = if (original != null) remember(original) { BitmapPainter(original) } else pagePainter,
                    contentDescription = "第 ${page + 1} 页",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                if (isCurrentPage && imageReady && onPageReady != null) {
                    // Give the decoded image a frame before maintenance can use the archive or PDF
                    // renderer. Placeholders never qualify.
                    LaunchedEffect(pageStateKey) {
                        withFrameNanos {}
                        onPageReady()
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderPageFailure(
    error: ContentLoadError,
    stagePalette: ReaderStagePalette,
    onRetry: () -> Unit,
) {
    val contentColor = stagePalette.content
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().wrapContentHeight()
            .verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            painter = painterResource(error.kind.errorIconRes()),
            contentDescription = null,
            tint = contentColor.copy(alpha = 0.85f),
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = error.message,
            color = contentColor,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        error.hint?.let { hint ->
            Text(
                text = hint,
                color = contentColor.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
        // Keep the rest of the page available for controls and edge taps.
        if (error.retryable) {
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = contentColor,
                    contentColor = stagePalette.background,
                ),
            ) { Text("重试") }
        }
        CopyErrorButton(error, contentColor)
    }
}

@Composable
private fun ReaderPageStatus(
    chapter: String?,
    pageLabel: String,
    contentColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .clearAndSetSemantics {
                    contentDescription = listOfNotNull(chapter, pageLabel).joinToString(" · ")
                }
                .background(containerColor, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!chapter.isNullOrBlank()) {
            Text(
                text = chapter,
                color = contentColor,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text("·", color = contentColor, style = MaterialTheme.typography.labelLarge)
        }
        Text(
            text = pageLabel,
            color = contentColor,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val PDF_ZOOM_RENDER_DEBOUNCE_MS = 180L
private const val PDF_ZOOM_RENDER_MULTIPLIER = 3
private const val MAX_PAGE_RENDER_PIXELS = 8_000_000L
private const val MAX_PAGE_RENDER_DIMENSION = 4096

internal fun pdfPageRenderRequest(viewportSize: IntSize, zoomed: Boolean): PageRenderRequest =
    pageRenderBounds(viewportSize, multiplier = if (zoomed) PDF_ZOOM_RENDER_MULTIPLIER else 1)

internal fun pageRenderBounds(
    viewportSize: IntSize,
    multiplier: Int = 1,
    processing: PageProcessing? = null,
): PageRenderRequest {
    return PageRenderRequest(
        maxWidthPx =
            (viewportSize.width.toLong() * multiplier)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
                .coerceAtLeast(1),
        maxHeightPx =
            (viewportSize.height.toLong() * multiplier)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
                .coerceAtLeast(1),
        maxPixels = MAX_PAGE_RENDER_PIXELS,
        maxDimensionPx = MAX_PAGE_RENDER_DIMENSION,
        processing = processing,
    )
}

/** Builds the targeted fallback request once the viewport is known. */
internal fun targetedPageRenderRequest(
    supportsTargetedPageBitmap: Boolean,
    viewportSize: IntSize,
    zoomed: Boolean,
): PageRenderRequest? {
    if (!supportsTargetedPageBitmap || viewportSize.width <= 0 || viewportSize.height <= 0) {
        return null
    }
    return pdfPageRenderRequest(viewportSize, zoomed)
}

/**
 * 本地正文直接显示位图；在线页面和不支持直接解码的来源保留字节加载和重试路径。
 */
private sealed interface PageContent {
    data object Loading : PageContent

    data class Bitmap(val bitmap: ImageBitmap, val request: PageRenderRequest?) : PageContent

    class Bytes(val bytes: ByteArray) : PageContent

    data class Error(val error: ContentLoadError) : PageContent
}

private suspend fun loadOriginalPageContent(
    volume: ComicVolume,
    page: Int,
    pageStateKey: ReaderPageStateKey,
    pageRenderRequest: PageRenderRequest?,
    pageBitmaps: ReaderPageBitmaps?,
): PageContent {
    val bitmap =
        if (pageBitmaps != null && pageRenderRequest != null) {
            pageBitmaps.load(volume, page, pageStateKey, pageRenderRequest)
        } else {
            volume.loadPageBitmap(page, pageRenderRequest)
        }
    return if (bitmap != null) {
        PageContent.Bitmap(bitmap, pageRenderRequest)
    } else {
        PageContent.Bytes(volume.loadPageBytes(page))
    }
}

/**
 * 延迟显示的转圈：加载在 delayMillis 内完成就全程不显示。 "出现即消失的转圈"是闪烁感的主要来源——宁可短暂黑屏也不闪转圈， 这是 delayed spinner 的标准模式。
 */
@Composable
private fun DelayedSpinner(
    showDelay: Duration,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(showDelay)
        visible = true
    }
    if (visible) {
        CircularProgressIndicator(modifier = modifier, color = color)
    }
}

@Composable
private fun LoadingView(
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // 400ms 内打开完成（小文件/缓存命中）就只是一段平滑的 Stage 过场
        DelayedSpinner(showDelay = 400.milliseconds, color = contentColor)
    }
}

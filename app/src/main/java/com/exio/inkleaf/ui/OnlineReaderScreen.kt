package com.exio.inkleaf.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun OnlineReaderScreen(
    pluginId: String,
    sourceId: String,
    chapterId: String,
    chapterRevision: String?,
    opaqueContextJson: String?,
    initialPageId: String? = null,
    initialPageIndex: Int? = null,
    resumeFromPersistedPosition: Boolean = false,
    onProgressSaved: () -> Unit = {},
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: OnlineReaderViewModel = viewModel {
        val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]!!
        OnlineReaderViewModel(
            app = app,
            pluginId = pluginId,
            sourceId = sourceId,
            chapterId = chapterId,
            requestedRevision = chapterRevision,
            opaqueContextJson = opaqueContextJson,
            initialPageId = initialPageId,
            initialPageIndex = initialPageIndex,
            resumeFromPersistedPosition = resumeFromPersistedPosition,
        )
    }
    val settingsViewModel: ReaderSettingsViewModel = viewModel {
        val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]!!
        ReaderSettingsViewModel(app, "online:${pluginId.length}:$pluginId$sourceId")
    }
    val readerSettings = settingsViewModel.settings.collectAsStateWithLifecycle().value ?: return
    LaunchedEffect(viewModel.progressSaved) {
        if (viewModel.progressSaved) onProgressSaved()
    }
    val features =
        ReaderPresentationFeatures(
            thumbnails = viewModel.thumbnails,
            bookmarkPages = viewModel.bookmarkPages.keys,
            bookmarks = viewModel.bookmarks,
            favoritePages = viewModel.favoritePages.keys,
            bookmarkPageKeys = viewModel.bookmarkPageKeys.keys,
            favoritePageKeys = viewModel.favoritePageKeys.keys,
        )
    val actions =
        ReaderPresentationActions(
            onToggleBookmark = viewModel::toggleBookmark,
            onRemoveBookmark = viewModel::removeBookmark,
            onBookmarkSelected = viewModel::openBookmark,
            onToggleFavorite = viewModel::toggleFavorite,
            onSetCover = null,
            onSaveToGallery = viewModel::saveCurrentPageToGallery,
            onPageChanged = viewModel::saveProgress,
            settings = settingsViewModel.actions,
            onVolumeDisposed = viewModel::releaseInactiveVolume,
            onVolumeTaskStarted = viewModel::acquireVolumeTask,
            onVolumeTaskFinished = viewModel::releaseVolumeTask,
            isVolumeActive = viewModel::isActiveVolume,
            readerMessage = viewModel.readerMessage,
            onReaderMessageConsumed = viewModel::consumeReaderMessage,
        )

    SharedReaderScreen(
        state = viewModel.state,
        features = features,
        actions = actions,
        settings = readerSettings,
        chapterNavigation =
            ReaderChapterNavigation(
                chapters = viewModel.readerChapters,
                currentChapterIndex = viewModel.currentChapterIndex,
                onSelectChapter = viewModel::selectChapter,
                onReachedLastPage = viewModel::preloadNextChapter,
                onReachedFirstPage = viewModel::preloadPreviousChapter,
                onBoundarySettled = viewModel::onBoundarySettled,
                onBoundaryRetry = viewModel::retryBoundary,
                onWindowPageSettled = viewModel::onWindowPageSettled,
            ),
        onExit = {
            viewModel.endReadingSession()
            onBack()
        },
        onErrorRetry = viewModel::reload,
        errorRetryLabel = "重试",
        modifier = modifier,
    )

    viewModel.pendingConfirmation?.let { request ->
        ConfirmDialog(
            title = if (request.restartChapter) "上次阅读的页面已不可用" else "无法确认原页",
            text = if (request.restartChapter) {
                "要从「${request.chapterTitle}」的第一页重新阅读吗？"
            } else {
                "章节内容可能已变化。要打开「${request.chapterTitle}」第 ${request.page + 1} 页吗？"
            },
            confirmLabel = if (request.restartChapter) "从头阅读" else "打开相近位置",
            onConfirm = { request.answer(true) },
            onDismiss = {
                if (request.answer(false) && viewModel.state == ReaderPresentationState.Loading) {
                    viewModel.endReadingSession()
                    onBack()
                }
            },
        )
    }
}

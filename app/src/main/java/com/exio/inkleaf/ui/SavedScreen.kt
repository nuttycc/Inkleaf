package com.exio.inkleaf.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.exio.inkleaf.R
import com.exio.inkleaf.data.BookmarkResolution
import com.exio.inkleaf.data.db.BookmarkEntity
import com.exio.inkleaf.data.db.BookmarkWithComic

private const val BOOKMARKS_TAB_INDEX = 0
private const val FAVORITES_TAB_INDEX = 1

internal data class SavedBookmarkGroup(
    val comicId: Long,
    val comicTitle: String,
    val latestAddedAt: Long,
    val bookmarks: List<BookmarkWithComic>,
)

internal data class OnlineSavedBookmarkGroup(
    val key: String,
    val title: String,
    val latestAddedAt: Long,
    val bookmarks: List<OnlineSavedBookmarkUi>,
)

private val onlineBookmarkComparator =
    Comparator<OnlineSavedBookmarkUi> { left, right ->
        val chapterOrder =
            when {
                left.chapterIndex != null && right.chapterIndex != null ->
                    left.chapterIndex.compareTo(right.chapterIndex)
                left.chapterIndex != null -> -1
                right.chapterIndex != null -> 1
                else -> right.addedAtMs.compareTo(left.addedAtMs)
            }
        if (chapterOrder != 0) return@Comparator chapterOrder

        val chapterIdOrder = left.target.chapterId.compareTo(right.target.chapterId)
        if (chapterIdOrder != 0) return@Comparator chapterIdOrder

        val pageOrder = left.pageIndex.compareTo(right.pageIndex)
        if (pageOrder != 0) return@Comparator pageOrder
        left.key.compareTo(right.key)
    }

internal fun groupAndSortBookmarks(bookmarks: List<BookmarkWithComic>): List<SavedBookmarkGroup> =
    bookmarks
        .groupBy { it.bookmark.comicId }
        .map { (comicId, comicBookmarks) ->
            val first = comicBookmarks.first()
            SavedBookmarkGroup(
                comicId = comicId,
                comicTitle = first.comicTitle,
                latestAddedAt = comicBookmarks.maxOf { it.bookmark.addedAt },
                bookmarks =
                    comicBookmarks.sortedWith(
                        compareBy<BookmarkWithComic> { it.bookmark.chapterIndex }
                            .thenBy { it.bookmark.pageIndex }
                            .thenBy { it.bookmark.id }
                    ),
            )
        }
        .sortedWith(
            compareByDescending<SavedBookmarkGroup> { it.latestAddedAt }
                .thenByDescending { group -> group.bookmarks.maxOf { it.bookmark.id } }
        )

internal fun groupAndSortOnlineBookmarks(
    bookmarks: List<OnlineSavedBookmarkUi>
): List<OnlineSavedBookmarkGroup> =
    bookmarks
        .groupBy { "${it.target.pluginId}:${it.target.sourceId}" }
        .map { (key, sourceBookmarks) ->
            OnlineSavedBookmarkGroup(
                key = key,
                title = sourceBookmarks.first().title,
                latestAddedAt = sourceBookmarks.maxOf { it.addedAtMs },
                bookmarks = sourceBookmarks.sortedWith(onlineBookmarkComparator),
            )
        }
        .sortedByDescending { it.latestAddedAt }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedScreen(
    onOpenBookmark: (comicId: Long, globalPage: Int) -> Unit,
    onOpenOnlinePage: (OnlineReaderTarget) -> Unit,
    onOpenFavorite: (Long) -> Unit,
    modifier: Modifier = Modifier,
    viewerMessage: String? = null,
    onViewerMessageConsumed: () -> Unit = {},
    savedViewModel: SavedViewModel = viewModel(),
    favoritesViewModel: FavoritesViewModel = viewModel(),
) {
    val bookmarks by savedViewModel.bookmarks.collectAsStateWithLifecycle()
    val favorites by favoritesViewModel.favorites.collectAsStateWithLifecycle()
    val onlineBookmarks = savedViewModel.onlineBookmarks
    val onlineFavorites = savedViewModel.onlineFavorites
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableIntStateOf(BOOKMARKS_TAB_INDEX) }
    val bookmarkList = rememberLazyListState()
    val favoritesGrid = rememberLazyGridState()
    val localEmpty = if (selectedTab == BOOKMARKS_TAB_INDEX) bookmarks.isNullOrEmpty() else favorites.isNullOrEmpty()
    val onlineFailure = if (selectedTab == BOOKMARKS_TAB_INDEX) "在线书签暂时无法读取" else "在线收藏暂时无法读取"
    var sourceChanged by remember { mutableStateOf<BookmarkResolution.SourceChanged?>(null) }

    LifecycleResumeEffect(savedViewModel) {
        savedViewModel.refreshOnlineRecords()
        onPauseOrDispose { savedViewModel.cancelPendingResolve() }
    }

    SnackbarMessageEffect(
        message = favoritesViewModel.message,
        hostState = snackbarHostState,
        onConsumed = favoritesViewModel::consumeMessage,
    )
    SnackbarMessageEffect(viewerMessage, snackbarHostState, onViewerMessageConsumed)
    LaunchedEffect(savedViewModel) {
        savedViewModel.events.collect { event ->
            when (event) {
                is SavedEvent.BookmarkRemoved -> {
                    val result =
                        snackbarHostState.showSnackbar(
                            message = "已移除书签",
                            actionLabel = "撤销",
                            duration = SnackbarDuration.Long,
                        )
                    if (result == SnackbarResult.ActionPerformed) {
                        savedViewModel.restore(event.bookmark)
                    }
                }

                is SavedEvent.OnlineBookmarkRemoved -> {
                    val result =
                        snackbarHostState.showSnackbar(
                            message = "已移除书签",
                            actionLabel = "撤销",
                            duration = SnackbarDuration.Long,
                        )
                    if (result == SnackbarResult.ActionPerformed) {
                        savedViewModel.restoreOnlineBookmark(event.bookmark)
                    }
                }

                is SavedEvent.Message -> snackbarHostState.showSnackbar(event.text)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("已保存") },
                    colors =
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                            scrolledContainerColor = MaterialTheme.colorScheme.background,
                        ),
                )
                PrimaryTabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = MaterialTheme.colorScheme.background,
                ) {
                    Tab(
                        selected = selectedTab == BOOKMARKS_TAB_INDEX,
                        onClick = { selectedTab = BOOKMARKS_TAB_INDEX },
                        text = { Text("书签") },
                    )
                    Tab(
                        selected = selectedTab == FAVORITES_TAB_INDEX,
                        onClick = {
                            savedViewModel.cancelPendingResolve()
                            selectedTab = FAVORITES_TAB_INDEX
                        },
                        text = { Text("收藏") },
                    )
                }
                if (savedViewModel.onlineLoadFailed && !localEmpty) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = onlineFailure,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = savedViewModel::refreshOnlineRecords) { Text("重试") }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        if (savedViewModel.onlineLoadFailed && localEmpty) {
            LibraryEmptyState(
                icon = if (selectedTab == BOOKMARKS_TAB_INDEX) R.drawable.ic_bookmark_border else R.drawable.ic_favorite_border,
                title = onlineFailure,
                error = true,
                modifier = Modifier.fillMaxSize().padding(innerPadding),
            ) {
                TextButton(onClick = savedViewModel::refreshOnlineRecords) { Text("重试") }
            }
            return@Scaffold
        }
        when (selectedTab) {
            BOOKMARKS_TAB_INDEX ->
                BookmarksContent(
                    listState = bookmarkList,
                    bookmarks = bookmarks,
                    onlineBookmarks = onlineBookmarks,
                    thumbnailStates = savedViewModel.thumbnailStates,
                    onLoadThumbnail = savedViewModel::loadThumbnail,
                    onRemove = savedViewModel::remove,
                    onOpen = { bookmark ->
                        savedViewModel.resolve(bookmark) { resolution ->
                            when (resolution) {
                                is BookmarkResolution.Ready ->
                                    onOpenBookmark(
                                        resolution.comicId,
                                        resolution.globalPage,
                                    )

                                is BookmarkResolution.SourceChanged -> sourceChanged = resolution

                                is BookmarkResolution.Unavailable -> {
                                    // Route the transient failure through the ViewModel event
                                    // stream.
                                    savedViewModel.showMessage(resolution.message)
                                }
                            }
                        }
                    },
                    onOpenOnline = { item ->
                        savedViewModel.cancelPendingResolve()
                        if (item.availability.canOpenReader()) {
                            onOpenOnlinePage(item.target)
                        } else {
                            savedViewModel.showMessage(item.availability.displayLabel())
                        }
                    },
                    onRemoveOnline = savedViewModel::removeOnlineBookmark,
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                )

            else ->
                FavoritesContent(
                    gridState = favoritesGrid,
                    favorites = favorites,
                    onlineFavorites = onlineFavorites,
                    onOpenFavorite = onOpenFavorite,
                    onOpenOnlineFavorite = { item ->
                        if (item.availability.canOpenReader()) {
                            onOpenOnlinePage(item.target)
                        } else {
                            savedViewModel.showMessage(item.availability.displayLabel())
                        }
                    },
                    onRemoveOnlineFavorite = savedViewModel::removeOnlineFavorite,
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                )
        }
    }

    sourceChanged?.let { resolution ->
        AlertDialog(
            onDismissRequest = { sourceChanged = null },
            title = { Text("源内容已变化") },
            text = { Text("漫画内容在添加书签后发生了变化。可以尝试打开最接近的页面，但位置可能不完全一致。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        sourceChanged = null
                        onOpenBookmark(resolution.comicId, resolution.approximateGlobalPage)
                    }
                ) {
                    Text("仍打开")
                }
            },
            dismissButton = {
                TextButton(onClick = { sourceChanged = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun BookmarksContent(
    listState: LazyListState,
    bookmarks: List<BookmarkWithComic>?,
    onlineBookmarks: List<OnlineSavedBookmarkUi>?,
    thumbnailStates: Map<Long, BookmarkThumbnailState>,
    onLoadThumbnail: (BookmarkEntity) -> Unit,
    onRemove: (BookmarkEntity) -> Unit,
    onOpen: (BookmarkEntity) -> Unit,
    onOpenOnline: (OnlineSavedBookmarkUi) -> Unit,
    onRemoveOnline: (OnlineSavedBookmarkUi) -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        bookmarks.isNullOrEmpty() && onlineBookmarks.isNullOrEmpty() -> {
            if (bookmarks == null || onlineBookmarks == null) Box(modifier = modifier)
            else LibraryEmptyState(
                icon = R.drawable.ic_bookmark_border,
                title = "还没有书签",
                supporting = "阅读时轻点页面中央，\n选择「书签」→「标记当前页」。",
                modifier = modifier,
            )
        }

        else -> {
            val groups = remember(bookmarks) { groupAndSortBookmarks(bookmarks.orEmpty()) }
            val onlineGroups =
                remember(onlineBookmarks) {
                    groupAndSortOnlineBookmarks(onlineBookmarks.orEmpty())
                }
            LazyColumn(state = listState, modifier = modifier) {
                groups.forEach { group ->
                    stickyHeader(key = "header-${group.comicId}") {
                        BookmarkGroupHeader(
                            title = group.comicTitle,
                            count = group.bookmarks.size,
                            problem = if (group.bookmarks.first().isMissing) "原书不可用" else null,
                        )
                    }
                    items(group.bookmarks, key = { it.bookmark.id }) { bookmarkWithComic ->
                        val bookmark = bookmarkWithComic.bookmark
                        LaunchedEffect(bookmark.id) {
                            onLoadThumbnail(bookmark)
                        }
                        BookmarkRow(
                            bookTitle = bookmarkWithComic.comicTitle,
                            chapter = bookmark.chapterTitle,
                            pageIndex = bookmark.pageIndex,
                            unavailable = bookmarkWithComic.isMissing,
                            thumbnail = { bounds ->
                                BookmarkThumbnail(bookmarkWithComic, thumbnailStates[bookmark.id], bounds)
                            },
                            onClick = { onOpen(bookmark) },
                            onRemove = { onRemove(bookmark) },
                        )
                    }
                }
                onlineGroups.forEach { group ->
                    stickyHeader(key = "online-header-${group.key}") {
                        BookmarkGroupHeader(title = group.title, count = group.bookmarks.size)
                    }
                    items(group.bookmarks, key = { it.key }) { item ->
                        val unavailable = !item.availability.canOpenReader()
                        BookmarkRow(
                            bookTitle = item.title,
                            chapter = item.chapterTitle,
                            pageIndex = item.pageIndex,
                            unavailable = unavailable,
                            issue = if (unavailable) item.availability.displayLabel() else null,
                            thumbnail = { bounds -> ComicCover(item.cover, bounds) },
                            onClick = { onOpenOnline(item) },
                            onRemove = { onRemoveOnline(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BookmarkGroupHeader(title: String, count: Int, problem: String? = null) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .semantics(mergeDescendants = true) { heading() }
                .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = problem ?: "$count 个书签",
            style = MaterialTheme.typography.labelMedium,
            color =
                if (problem != null) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BookmarkRow(
    bookTitle: String,
    chapter: String,
    pageIndex: Int,
    unavailable: Boolean,
    thumbnail: @Composable (Modifier) -> Unit,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    issue: String? = null,
) {
    var showMenu by remember { mutableStateOf(false) }
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        thumbnail(
            Modifier.width(56.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(4.dp))
                .alpha(if (unavailable) 0.55f else 1f)
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.weight(1f),
        ) {
            val showChapter = chapter.isNotBlank() && chapter.trim() != bookTitle.trim()
            if (showChapter) {
                Text(
                    text = chapter,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "第 ${pageIndex + 1} 页",
                style = if (showChapter) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                color = if (showChapter) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (issue != null) {
                Text(
                    text = issue,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        Box {
            IconButton(onClick = { showMenu = true }) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "书签操作",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                DropdownMenuItem(
                    text = { Text("跳转到此页") },
                    enabled = !unavailable,
                    onClick = {
                        showMenu = false
                        onClick()
                    },
                )
                DropdownMenuItem(
                    text = { Text("取消书签") },
                    onClick = {
                        showMenu = false
                        onRemove()
                    },
                )
            }
        }
    }
    HorizontalDivider(modifier = Modifier.padding(start = 84.dp))
}

@Composable
private fun BookmarkThumbnail(
    item: BookmarkWithComic,
    state: BookmarkThumbnailState?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            is BookmarkThumbnailState.Ready ->
                Image(
                    bitmap = state.image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )

            BookmarkThumbnailState.Unavailable -> LocalComicCover(item.coverPath, Modifier.fillMaxSize())
            else -> Unit
        }
    }
}

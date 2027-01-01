package com.exio.inkleaf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.composables.icons.materialsymbols.outlined.R as MaterialSymbolsOutlinedR
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.plugin.ChapterSummary
import com.exio.inkleaf.plugin.ComicDetail
import com.exio.inkleaf.plugin.OnlineReadingPosition
import com.exio.inkleaf.plugin.PluginActionKind
import kotlinx.serialization.json.JsonElement

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnlineComicScreen(
    pluginId: String,
    sourceId: String,
    opaqueContextJson: String?,
    summaryJson: String?,
    onBack: () -> Unit,
    onOpenChapter: (ChapterSummary, JsonElement?) -> Unit,
    onContinueReading: ((OnlineReadingPosition) -> Unit)? = null,
    onOpenSource: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val application = LocalContext.current.applicationContext as InkleafApplication
    val viewModel: OnlineComicViewModel =
        viewModel(key = "online-comic-$pluginId-$sourceId") {
            val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]!!
            OnlineComicViewModel(
                app = app,
                pluginId = pluginId,
                sourceId = sourceId,
                opaqueContextJson = opaqueContextJson,
                summaryJson = summaryJson,
            )
        }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actionFeedback by viewModel.actionFeedback.collectAsStateWithLifecycle()
    val favoriteSheet by viewModel.favoriteSheet.collectAsStateWithLifecycle()
    val detail = state.detail
    val chapters = state.chapters
    val comicActions = state.comicActions
    val favoriteActions =
        remember(comicActions) {
            comicActions.filter { it.kind == PluginActionKind.FAVORITE && it.enabled }
        }
    val otherComicActions =
        remember(comicActions) { comicActions.filterNot { it.kind == PluginActionKind.FAVORITE } }
    val grid = rememberLazyGridState()
    val headerScrolledAway by remember(grid) { derivedStateOf { grid.firstVisibleItemIndex > 0 } }
    var isAscending by rememberSaveable { mutableStateOf(true) }
    var isActionsMenuExpanded by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val displayChapters =
        remember(chapters, isAscending) { if (isAscending) chapters else chapters.reversed() }

    LaunchedEffect(actionFeedback) {
        val feedback = actionFeedback ?: return@LaunchedEffect
        val result =
            snackbarHostState.showSnackbar(
                feedback.message,
                actionLabel =
                    if (feedback.offerFavorite) {
                        if (feedback.isError) "重试" else "网站收藏"
                    } else null,
                duration = SnackbarDuration.Short,
            )
        viewModel.consumeActionFeedback()
        if (result == SnackbarResult.ActionPerformed) viewModel.openFavoriteSheet()
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (headerScrolledAway && detail != null) detail.title else state.sourceName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (favoriteActions.isNotEmpty()) {
                        TextButton(
                            onClick = viewModel::openFavoriteSheet,
                            enabled = !state.isComicActionRunning,
                        ) {
                            Text("网站收藏")
                        }
                    }
                    if (otherComicActions.isNotEmpty()) {
                        Box {
                            IconButton(
                                onClick = { isActionsMenuExpanded = true },
                                enabled = !state.isComicActionRunning,
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "漫画操作")
                            }
                            DropdownMenu(
                                expanded = isActionsMenuExpanded && !state.isComicActionRunning,
                                onDismissRequest = { isActionsMenuExpanded = false },
                            ) {
                                otherComicActions.forEach { action ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = action.title,
                                                color =
                                                    if (action.destructive) {
                                                        MaterialTheme.colorScheme.error
                                                    } else {
                                                        Color.Unspecified
                                                    },
                                            )
                                        },
                                        enabled = action.enabled && !state.isComicActionRunning,
                                        onClick = {
                                            isActionsMenuExpanded = false
                                            viewModel.invokeComicAction(action)
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(100.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)),
                state = grid,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.isInitialLoading && detail == null) {
                    item(span = { GridItemSpan(maxLineSpan) }) { OnlineComicHeaderSkeleton() }
                    onlineChapterSkeleton()
                }

                detail?.let { comic ->
                    item(key = "comic-header", span = { GridItemSpan(maxLineSpan) }) {
                        OnlineComicHeader(comic, state.isBookmarked, viewModel::toggleBookmark)
                    }

                    // 阅读入口：有进度则继续阅读，否则从第一章开始
                    when (val readingEntry = onlineComicReadingEntry(state.position, chapters)) {
                        is OnlineComicReadingEntry.Continue -> {
                            val continueReading = onContinueReading
                            if (continueReading != null) {
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    val position = readingEntry.position
                                    val chapterTitle =
                                        chapters
                                            .firstOrNull { it.chapterId == position.chapterId }
                                            ?.title
                                    Button(
                                        onClick = { continueReading(position) },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                    ) {
                                        Text("继续阅读")
                                        if (!chapterTitle.isNullOrBlank() && chapterTitle != comic.title) {
                                            Text(
                                                " · $chapterTitle",
                                                modifier = Modifier.weight(1f, fill = false),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(" · 第 ${position.pageIndex + 1} 页")
                                    }
                                }
                            }
                        }
                        is OnlineComicReadingEntry.Start ->
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Button(
                                    onClick = {
                                        onOpenChapter(
                                            readingEntry.chapter,
                                            viewModel.chapterContext(readingEntry.chapter),
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text(text = "立即阅读", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        null -> Unit
                    }

                    chapters
                        .nextOnlineUpdate(state.position?.chapterId, state.newChapterIds)
                        ?.let { chapter ->
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                OutlinedButton(
                                    onClick = {
                                        onOpenChapter(chapter, viewModel.chapterContext(chapter))
                                    }
                                ) {
                                    Text("阅读更新 · ${chapter.title}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }

                    val tags = comic.tags.filter(String::isNotBlank).distinct()
                    if (tags.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            ComicExcerpt(tags.joinToString(" · "), "标签", MaterialTheme.typography.labelMedium)
                        }
                    }

                    comic.description?.takeIf(String::isNotBlank)?.let { desc ->
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            ComicExcerpt(desc, "简介", MaterialTheme.typography.bodyMedium)
                        }
                    }
                }

                if (state.isStale && state.errorMessage != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "无法刷新，显示的是上次保存的内容",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = state.errorMessage!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = viewModel::retry) { Text("重试") }
                        }
                    }
                }

                if (!state.isStale && state.errorMessage != null) {
                    val message = requireNotNull(state.errorMessage)
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Card(
                            colors =
                                CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                FilledTonalButton(onClick = viewModel::retry) { Text("重试") }
                            }
                        }
                    }
                }

                if (chapters.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "章节 (${chapters.size})",
                                modifier = Modifier.weight(1f).semantics { heading() },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            if (chapters.size > 1) TextButton(
                                onClick = { isAscending = !isAscending },
                                modifier = Modifier.semantics {
                                    onClick(label = if (isAscending) "改为倒序" else "改为正序", action = null)
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = if (isAscending) "正序" else "倒序",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }

                    items(displayChapters, key = { chapter -> "chapter:${chapter.chapterId}" }) { chapter ->
                        OnlineChapterButton(
                            chapter = chapter,
                            current = chapter.chapterId == state.position?.chapterId,
                            isNew = chapter.chapterId in state.newChapterIds,
                            onClick = { onOpenChapter(chapter, viewModel.chapterContext(chapter)) },
                        )
                    }
                } else if (detail != null && state.isRefreshing) {
                    onlineChapterSkeleton()
                } else if (detail != null && state.hasLoadedChapters && state.errorMessage == null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = "暂无章节",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        )
                    }
                }
            }

            if (state.isRefreshing) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.TopCenter)
                )
            }
        }
    }

    favoriteSheet?.let { sheet ->
        AccountFavoriteSheet(
            state = sheet,
            sourceName = state.sourceName,
            comicTitle = detail?.title,
            onSelectOption = viewModel::selectFavoriteOption,
            onRemember = viewModel::rememberChoice,
            onKeepLocal = viewModel::keepLocal,
            onAdd = viewModel::addAccountFavorite,
            onRemove = viewModel::removeAccountFavorite,
            onRetry = viewModel::retryFavoriteOptions,
            onSignIn = {
                viewModel.dismissFavoriteSheet()
                onOpenSource()
            },
            onDismiss = viewModel::dismissFavoriteSheet,
        )
    }
}

@Composable
private fun OnlineComicHeader(comic: ComicDetail, onShelf: Boolean?, onToggle: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ComicCover(comic.cover, Modifier.size(96.dp, 136.dp).clip(RoundedCornerShape(8.dp)))
        Column(
            modifier = Modifier.weight(1f).heightIn(min = 136.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    comic.title,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                val metadata = listOfNotNull(comic.subtitle, comic.status).filter(String::isNotBlank).distinct()
                if (metadata.isNotEmpty()) {
                    Text(
                        metadata.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedButton(
                onClick = onToggle,
                enabled = onShelf != null,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.semantics {
                    if (onShelf == true) onClick(label = "从书架移除", action = null)
                },
            ) {
                Icon(
                    painterResource(
                        if (onShelf == true) MaterialSymbolsOutlinedR.drawable.materialsymbols_ic_library_add_check_outlined
                        else MaterialSymbolsOutlinedR.drawable.materialsymbols_ic_library_add_outlined
                    ),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(if (onShelf == true) "已在书架" else "加入书架")
            }
        }
    }
}

@Composable
private fun ComicExcerpt(text: String, label: String, style: TextStyle) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var truncated by remember(text) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Text(
            text,
            style = style,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) truncated = it.hasVisualOverflow },
        )
        if (expanded || truncated) {
            TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
                Text(if (expanded) "收起$label" else "展开$label")
            }
        }
    }
}

@Composable
private fun OnlineChapterButton(
    chapter: ChapterSummary,
    current: Boolean,
    isNew: Boolean,
    onClick: () -> Unit,
) {
    val status = when {
        !chapter.available -> "不可用"
        current -> "上次读到"
        isNew -> "新章节"
        else -> null
    }
    OutlinedButton(
        onClick = onClick,
        enabled = chapter.available,
        colors = if (current) {
            ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        } else ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                chapter.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (status == null) 2 else 1,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
            )
            if (status != null) Text(status, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun OnlineComicHeaderSkeleton() {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        SkeletonBlock(Modifier.size(96.dp, 136.dp))
        Column(Modifier.weight(1f).height(136.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SkeletonBlock(Modifier.fillMaxWidth(0.85f).height(24.dp))
            SkeletonBlock(Modifier.fillMaxWidth(0.55f).height(16.dp))
            Spacer(Modifier.weight(1f))
            SkeletonBlock(Modifier.width(112.dp).height(40.dp))
        }
    }
}

private fun LazyGridScope.onlineChapterSkeleton() {
    item(span = { GridItemSpan(maxLineSpan) }) { SkeletonBlock(Modifier.width(96.dp).height(22.dp)) }
    items(count = 6) { SkeletonBlock(Modifier.fillMaxWidth().height(48.dp)) }
}

@Composable
private fun SkeletonBlock(modifier: Modifier) {
    Box(
        modifier =
            modifier
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    )
}

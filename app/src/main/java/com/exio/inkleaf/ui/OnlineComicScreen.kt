package com.exio.inkleaf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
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
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.composables.icons.materialsymbols.outlined.R as MaterialSymbolsOutlinedR
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.R
import com.exio.inkleaf.plugin.ChapterSummary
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
    var isDescriptionExpanded by remember { mutableStateOf(false) }
    var isAscending by remember { mutableStateOf(true) }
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
                        text = detail?.title ?: "在线漫画",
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
                columns = GridCells.Adaptive(minSize = 108.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.isInitialLoading && detail == null) {
                    item(span = { GridItemSpan(maxLineSpan) }) { OnlineComicHeaderSkeleton() }
                    item(span = { GridItemSpan(maxLineSpan) }) { OnlineComicChapterSkeleton() }
                }

                detail?.let { comic ->
                    // Compact Horizontal Header Card
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors =
                                CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                // Left: Compact Thumbnail Cover (90.dp x 120.dp)
                                comic.cover?.let { cover ->
                                    val request =
                                        remember(cover) {
                                            cover.toImageRequest(application, crossfadeMillis = 150)
                                        }
                                    AsyncImage(
                                        model = request,
                                        contentDescription = comic.title,
                                        contentScale = ContentScale.Crop,
                                        modifier =
                                            Modifier.width(90.dp)
                                                .height(120.dp)
                                                .clip(RoundedCornerShape(4.dp)),
                                    )
                                }
                                    ?: Box(
                                        modifier =
                                            Modifier.width(90.dp)
                                                .height(120.dp)
                                                .clip(RoundedCornerShape(4.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_file),
                                            contentDescription = null,
                                            tint =
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                                    alpha = 0.5f
                                                ),
                                            modifier = Modifier.size(36.dp),
                                        )
                                    }

                                // Right: Title, Author, Source & Bookmark Action
                                Column(
                                    modifier = Modifier.weight(1f).height(120.dp),
                                    verticalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = comic.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )

                                        comic.subtitle
                                            ?.takeIf { it.isNotBlank() }
                                            ?.let { author ->
                                                Text(
                                                    text = author,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color =
                                                        MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor =
                                                MaterialTheme.colorScheme.onPrimaryContainer,
                                            shape = RoundedCornerShape(6.dp),
                                        ) {
                                            Text(
                                                text = state.sourceName,
                                                style = MaterialTheme.typography.labelMedium,
                                                modifier =
                                                    Modifier.padding(
                                                        horizontal = 8.dp,
                                                        vertical = 4.dp,
                                                    ),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }

                                        // Quick Bookmark Action
                                        if (state.isBookmarked == true) {
                                            FilledTonalButton(
                                                onClick = viewModel::toggleBookmark,
                                                contentPadding =
                                                    PaddingValues(
                                                        horizontal = 10.dp,
                                                        vertical = 4.dp,
                                                    ),
                                            ) {
                                                Icon(
                                                    painter =
                                                        painterResource(
                                                            MaterialSymbolsOutlinedR.drawable
                                                                .materialsymbols_ic_library_add_check_outlined
                                                        ),
                                                    contentDescription = "已在书架",
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    "已在书架",
                                                    style = MaterialTheme.typography.labelMedium,
                                                )
                                            }
                                        } else {
                                            OutlinedButton(
                                                onClick = viewModel::toggleBookmark,
                                                enabled = state.isBookmarked != null,
                                                contentPadding =
                                                    PaddingValues(
                                                        horizontal = 10.dp,
                                                        vertical = 4.dp,
                                                    ),
                                            ) {
                                                Icon(
                                                    painter =
                                                        painterResource(
                                                            MaterialSymbolsOutlinedR.drawable
                                                                .materialsymbols_ic_library_add_outlined
                                                        ),
                                                    contentDescription = "加入书架",
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    "加入书架",
                                                    style = MaterialTheme.typography.labelMedium,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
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
                                    val label = buildString {
                                        append("继续阅读")
                                        if (chapterTitle != null) append(" · $chapterTitle")
                                        append(" · 第 ${position.pageIndex + 1} 页")
                                    }
                                    Button(
                                        onClick = { continueReading(position) },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelLarge,
                                        )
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
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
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
                                    Text("阅读更新 · ${chapter.title}")
                                }
                            }
                        }

                    // Metadata Tag Chips
                    val validTags = comic.tags.filter { it.isNotBlank() }
                    if (comic.status?.isNotBlank() == true || validTags.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                comic.status
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { status ->
                                        item {
                                            AssistChip(
                                                onClick = {},
                                                label = { Text(status) },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = null,
                                                        modifier =
                                                            Modifier.size(
                                                                AssistChipDefaults.IconSize
                                                            ),
                                                    )
                                                },
                                            )
                                        }
                                    }
                                items(validTags) { tag ->
                                    SuggestionChip(onClick = {}, label = { Text(tag) })
                                }
                            }
                        }
                    }

                    // Description (Clickable expand/collapse, max 2 lines default)
                    comic.description
                        ?.takeIf { it.isNotBlank() }
                        ?.let { desc ->
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Text(
                                    text = desc,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (isDescriptionExpanded) Int.MAX_VALUE else 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .clickable {
                                                isDescriptionExpanded = !isDescriptionExpanded
                                            }
                                            .padding(vertical = 2.dp),
                                )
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
                            Text(
                                text = "显示的是上次保存的内容",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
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

                // 3-4 Column Compact Chapter Grid
                if (chapters.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "章节 (${chapters.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            TextButton(
                                onClick = { isAscending = !isAscending },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = if (isAscending) "正序" else "倒序",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }

                    items(displayChapters, key = { chapter -> chapter.chapterId }) { chapter ->
                        OutlinedButton(
                            onClick = { onOpenChapter(chapter, viewModel.chapterContext(chapter)) },
                            enabled = chapter.available,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                            modifier = Modifier.fillMaxWidth().height(38.dp),
                        ) {
                            Text(
                                text = chapter.title,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else if (detail != null && state.isRefreshing) {
                    item(span = { GridItemSpan(maxLineSpan) }) { OnlineComicChapterSkeleton() }
                } else if (detail != null && state.hasLoadedChapters) {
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
private fun OnlineComicHeaderSkeleton() {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors =
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SkeletonBlock(Modifier.width(90.dp).height(120.dp))
            Column(
                modifier = Modifier.weight(1f).height(120.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SkeletonBlock(Modifier.fillMaxWidth(0.8f).height(20.dp))
                SkeletonBlock(Modifier.fillMaxWidth(0.55f).height(14.dp))
                Spacer(Modifier.weight(1f))
                SkeletonBlock(Modifier.fillMaxWidth().height(34.dp))
            }
        }
    }
}

@Composable
private fun OnlineComicChapterSkeleton() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SkeletonBlock(Modifier.width(96.dp).height(22.dp))
        repeat(3) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) { SkeletonBlock(Modifier.weight(1f).height(38.dp)) }
            }
        }
    }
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

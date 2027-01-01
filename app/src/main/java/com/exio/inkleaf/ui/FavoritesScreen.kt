package com.exio.inkleaf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.exio.inkleaf.R
import com.exio.inkleaf.data.db.FavoritePageEntity

@Composable
internal fun FavoritesContent(
    gridState: LazyGridState,
    favorites: List<FavoritePageEntity>?,
    onlineFavorites: List<OnlineSavedFavoriteUi>?,
    onOpenFavorite: (Long) -> Unit,
    onOpenOnlineFavorite: (OnlineSavedFavoriteUi) -> Unit,
    onRemoveOnlineFavorite: (OnlineSavedFavoriteUi) -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        favorites.isNullOrEmpty() && onlineFavorites.isNullOrEmpty() -> {
            if (favorites == null || onlineFavorites == null) Box(modifier = modifier)
            else LibraryEmptyState(
                icon = R.drawable.ic_favorite_border,
                title = "还没有收藏",
                supporting = "阅读时轻点页面中央，\n选择「工具」→「收藏图片」。",
                modifier = modifier,
            )
        }

        else -> {
            val entries =
                remember(favorites, onlineFavorites) {
                    buildList {
                            favorites.orEmpty().forEach { add(FavoriteGridEntry.Local(it)) }
                            onlineFavorites.orEmpty().forEach { add(FavoriteGridEntry.Online(it)) }
                        }
                        .sortedByDescending(FavoriteGridEntry::addedAt)
                }
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = GridDefaults.AdaptiveMinCellWidth),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = modifier,
            ) {
                items(entries, key = FavoriteGridEntry::stableKey) { entry ->
                    when (entry) {
                        is FavoriteGridEntry.Local ->
                            FavoriteCard(
                                favorite = entry.favorite,
                                onClick = { onOpenFavorite(entry.favorite.id) },
                            )
                        is FavoriteGridEntry.Online ->
                            OnlineFavoriteCard(
                                item = entry.favorite,
                                onClick = { onOpenOnlineFavorite(entry.favorite) },
                                onRemove = { onRemoveOnlineFavorite(entry.favorite) },
                            )
                    }
                }
            }
        }
    }
}

private sealed interface FavoriteGridEntry {
    val stableKey: String
    val addedAt: Long

    data class Local(val favorite: FavoritePageEntity) : FavoriteGridEntry {
        override val stableKey: String = "local:${favorite.id}"
        override val addedAt: Long = favorite.addedAt
    }

    data class Online(val favorite: OnlineSavedFavoriteUi) : FavoriteGridEntry {
        override val stableKey: String = favorite.key
        override val addedAt: Long = favorite.addedAtMs
    }
}

@Composable
private fun FavoriteCard(
    favorite: FavoritePageEntity,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick)) {
        LocalComicCover(
            path = favorite.thumbnailPath,
            fallbackPath = favorite.imagePath,
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)),
        )
        Text(
            text = favorite.sourceTitle,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = "第 ${favorite.pageIndex + 1} 页",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OnlineFavoriteCard(
    item: OnlineSavedFavoriteUi,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var confirmRemoval by remember { mutableStateOf(false) }
    if (confirmRemoval) {
        val location = listOf(item.title, item.chapterTitle, "第 ${item.pageIndex + 1} 页")
            .filter { it.isNotBlank() }.distinct().joinToString(" · ")
        ConfirmDialog(
            title = "取消收藏这张图片？",
            text = "$location\n\n将删除保存在本机的收藏图片，书签和网站收藏不受影响。",
            confirmLabel = "取消收藏",
            onConfirm = {
                confirmRemoval = false
                onRemove()
            },
            onDismiss = { confirmRemoval = false },
        )
    }
    Column(modifier = modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick)) {
        Box(
            modifier =
                Modifier.fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            LocalComicCover(item.snapshotFile?.path, Modifier.fillMaxSize())
            Box(modifier = Modifier.align(Alignment.TopEnd)) {
                FilledTonalIconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "收藏操作")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("取消收藏") },
                        onClick = {
                            menuOpen = false
                            confirmRemoval = true
                        },
                    )
                }
            }
        }
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        Text(
            text = buildString {
                append("第 ${item.pageIndex + 1} 页")
                if (item.chapterTitle.isNotBlank() && item.chapterTitle.trim() != item.title.trim()) {
                    append(" · ${item.chapterTitle}")
                }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!item.availability.canOpenReader()) {
            Text(
                text = item.availability.displayLabel(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

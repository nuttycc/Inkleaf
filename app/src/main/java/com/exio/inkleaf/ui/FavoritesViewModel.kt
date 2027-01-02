package com.exio.inkleaf.ui

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.data.FavoriteRepository
import com.exio.inkleaf.data.db.FavoritePageEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class FavoritesViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = FavoriteRepository(app)

    val favorites: StateFlow<List<FavoritePageEntity>?> =
        repo.observeAll().stateIn(viewModelScope, SharingStarted.Lazily, null)

    var message by mutableStateOf<String?>(null)
        private set

    fun removeFavorite(
        favorite: FavoritePageEntity,
        showSuccessMessage: Boolean = true,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch {
            try {
                repo.remove(favorite)
                if (showSuccessMessage) message = "已取消收藏"
                onDone()
            } catch (e: Exception) {
                message = e.message?.let { "取消收藏失败：$it" } ?: "取消收藏失败"
            }
        }
    }

    fun openSource(favorite: FavoritePageEntity, onOpen: (Long, Int?, String?) -> Unit) {
        viewModelScope.launch {
            val pageIdentity = favorite.pageIdentity?.takeIf(String::isNotBlank)
            if (pageIdentity == null) {
                message = "无法确认原书中的页面，收藏图片仍可查看"
                return@launch
            }
            val comic = repo.findSourceComic(favorite)
            if (comic == null) {
                message = "原书已不在书架"
            } else {
                onOpen(comic.id, favorite.pageIndex, pageIdentity)
            }
        }
    }

    fun exportFavorite(favorite: FavoritePageEntity) {
        viewModelScope.launch {
            try {
                repo.exportToGallery(favorite)
                message = "已导出到相册 Inkleaf"
            } catch (e: Exception) {
                message = e.message?.let { "导出失败：$it" } ?: "导出失败"
            }
        }
    }

    fun shareIntent(favorite: FavoritePageEntity): Intent? = repo.shareIntent(favorite)

    fun showMessage(value: String) {
        message = value
    }

    fun consumeMessage() {
        message = null
    }
}

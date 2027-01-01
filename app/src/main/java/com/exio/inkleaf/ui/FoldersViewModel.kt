package com.exio.inkleaf.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.data.AddFolderOutcome
import com.exio.inkleaf.data.ComicRepository
import com.exio.inkleaf.data.ShelfSettingsRepository
import com.exio.inkleaf.data.db.FolderWithCount
import com.exio.inkleaf.data.db.LibraryFolderEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 目录管理 sheet 的状态持有者（与 SettingsScreen 同生命周期） */
class FoldersViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = ComicRepository(app)
    private val settingsRepo = ShelfSettingsRepository(app)

    /**
     * 目录列表（含每个目录的漫画数）；comics 表一变计数自动更新。 null = 数据库尚未发射首批数据；空列表 = 确实没有目录。 初始值不能用 emptyList()，否则
     * sheet 打开瞬间会闪一帧空状态文案
     *
     * Eagerly：ViewModel 随设置页一创建就订阅，让 Room 查询在用户点开 sheet 之前就跑完。否则（Lazily）首次订阅发生在打开 sheet 那一刻， 数据
     * null→列表 的到达会驱动 Crossfade + animateContentSize 把 sheet 从 0 高度撑到满列表，与入场滑入动画抢帧 → 第一次打开明显卡顿。
     */
    val folders: StateFlow<List<FolderWithCount>?> =
        repo.observeFolders().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val lastPickedFolder: StateFlow<String?> =
        settingsRepo.lastPickedFolder.stateIn(viewModelScope, SharingStarted.Lazily, null)

    /** 一次性提示消息（Snackbar 展示后调 consumeMessage 清空） */
    var message by mutableStateOf<String?>(null)
        private set

    var isWorking by mutableStateOf(false)
        private set

    fun addFolder(uri: Uri) {
        updateFolders("文件夹同步未完成，请检查访问权限后重试") {
            rememberLastPickedFolder(uri)
            when (val outcome = repo.addFolderAndSync(uri)) {
                AddFolderOutcome.Duplicate -> message = "该文件夹已关联"
                is AddFolderOutcome.Rejected -> message = outcome.message
                is AddFolderOutcome.Added -> {
                    // The repository scans all linked folders, not just the newly picked one.
                    if (outcome.scan.failedFolders.isNotEmpty() || outcome.scan.warnings.isNotEmpty()) {
                        message = "部分文件夹未能完整同步，请查看漫画文件夹中的提示"
                    }
                }
            }
        }
    }

    private fun rememberLastPickedFolder(uri: Uri) {
        viewModelScope.launch { settingsRepo.rememberLastPickedFolder(uri.toString()) }
    }

    fun removeFolder(folder: LibraryFolderEntity) {
        updateFolders("解除关联未完成，请检查文件夹列表后重试") { repo.removeFolder(folder) }
    }

    private fun updateFolders(failure: String, action: suspend () -> Unit) {
        if (isWorking) return
        isWorking = true
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                message = failure
            } finally {
                isWorking = false
            }
        }
    }

    fun consumeMessage() {
        message = null
    }
}

package com.exio.inkleaf.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.data.AlbumImportResult
import com.exio.inkleaf.data.AlbumPageDraft
import com.exio.inkleaf.data.AlbumRepository
import com.exio.inkleaf.data.ShelfSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface AlbumEditorPhase {
    data object Loading : AlbumEditorPhase
    data class LoadFailed(val message: String) : AlbumEditorPhase
    data object Editing : AlbumEditorPhase
    data object Importing : AlbumEditorPhase
    data object Saving : AlbumEditorPhase
    data object Discarding : AlbumEditorPhase
    data object Finished : AlbumEditorPhase
}

data class AlbumEditorUiState(
    val title: String = "新建图册",
    val pages: List<AlbumPageDraft> = emptyList(),
    val coverPageId: String? = null,
    val initialTitle: String = "新建图册",
    val initialPageIds: List<String> = emptyList(),
    val initialCoverPageId: String? = null,
    val phase: AlbumEditorPhase = AlbumEditorPhase.Editing,
    val failedNames: List<String> = emptyList(),
    val message: String? = null,
) {
    val canEditPages: Boolean get() = phase == AlbumEditorPhase.Editing
    val canEditTitle: Boolean get() = canEditPages || phase == AlbumEditorPhase.Importing
    val canLeave: Boolean
        get() = canEditPages || phase == AlbumEditorPhase.Loading || phase is AlbumEditorPhase.LoadFailed
    val canSave: Boolean
        get() = canEditPages && title.isNotBlank() && pages.isNotEmpty() && hasUnsavedChanges

    val hasUnsavedChanges: Boolean
        get() =
            title != initialTitle ||
                pages.map { it.id } != initialPageIds ||
                coverPageId != initialCoverPageId
}

class AlbumEditorViewModel(
    app: Application,
    private val comicId: Long?,
) : AndroidViewModel(app) {
    private val repository = AlbumRepository(app)
    private val settingsRepo = ShelfSettingsRepository(app)
    private val sessionId = repository.newSessionId()

    val lastPickedFolder: StateFlow<String?> =
        settingsRepo.lastPickedFolder.stateIn(viewModelScope, SharingStarted.Lazily, null)

    private val _state = MutableStateFlow(AlbumEditorUiState())
    val state: StateFlow<AlbumEditorUiState> = _state.asStateFlow()

    init {
        if (comicId != null) {
            loadAlbum(comicId)
        }
    }

    fun retryLoad() {
        if (_state.value.phase is AlbumEditorPhase.LoadFailed) comicId?.let(::loadAlbum)
    }

    fun updateTitle(value: String) {
        if (!_state.value.canEditTitle) return
        _state.value = _state.value.copy(title = value)
    }

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        importPages("导入图片失败") { repository.stageUris(sessionId, uris) }
    }

    fun importFolder(treeUri: Uri) {
        importPages("读取文件夹失败") {
            rememberLastPickedFolder(treeUri)
            repository.stageFolder(sessionId, treeUri)
        }
    }

    private fun importPages(failure: String, stage: suspend () -> AlbumImportResult) {
        if (!_state.value.canEditPages) return
        _state.value = _state.value.copy(phase = AlbumEditorPhase.Importing)
        viewModelScope.launch {
            runCatchingPreservingCancellation { stage() }
                .onSuccess(::appendImportResult)
                .onFailure { error ->
                    _state.value =
                        _state.value.copy(
                            phase = AlbumEditorPhase.Editing,
                            message = error.userMessage(failure),
                        )
                }
        }
    }

    private fun rememberLastPickedFolder(uri: Uri) {
        viewModelScope.launch { settingsRepo.rememberLastPickedFolder(uri.toString()) }
    }

    fun movePage(movingPageId: String, targetPageId: String) {
        if (movingPageId == targetPageId || !_state.value.canEditPages) return
        val pages = _state.value.pages.toMutableList()
        val fromIndex = pages.indexOfFirst { it.id == movingPageId }
        val targetIndex = pages.indexOfFirst { it.id == targetPageId }
        if (fromIndex == -1 || targetIndex == -1) return

        val movingPage = pages.removeAt(fromIndex)
        pages.add(targetIndex, movingPage)
        _state.value = _state.value.copy(pages = pages)
    }

    fun removePage(pageId: String) {
        if (!_state.value.canEditPages) return
        val oldState = _state.value
        val remainingPages = oldState.pages.filterNot { it.id == pageId }
        val coverPageId =
            if (oldState.coverPageId == pageId) {
                remainingPages.firstOrNull()?.id
            } else {
                oldState.coverPageId
            }
        _state.value =
            oldState.copy(
                pages = remainingPages,
                coverPageId = coverPageId,
            )
    }

    fun restorePage(page: AlbumPageDraft, index: Int, previousCoverPageId: String?) {
        val current = _state.value
        // Undo can still arrive while another batch of images is being staged.
        if (current.phase != AlbumEditorPhase.Importing && !current.canEditPages) return
        if (current.pages.any { it.id == page.id }) return
        val pages =
            current.pages.toMutableList().apply {
                add(index.coerceIn(0, size), page)
            }
        _state.value =
            current.copy(
                pages = pages,
                coverPageId =
                    previousCoverPageId?.takeIf { coverId ->
                        pages.any { it.id == coverId }
                    } ?: current.coverPageId ?: pages.firstOrNull()?.id,
            )
    }

    fun setCover(pageId: String) {
        if (_state.value.canEditPages && _state.value.pages.any { it.id == pageId }) {
            _state.value = _state.value.copy(coverPageId = pageId)
        }
    }

    fun save() {
        val current = _state.value
        if (!current.canSave) return
        _state.value = current.copy(phase = AlbumEditorPhase.Saving)
        viewModelScope.launch {
            runCatchingPreservingCancellation {
                    repository.saveAlbum(
                        comicId = comicId,
                        title = current.title.trim(),
                        orderedPages = current.pages,
                        coverPageId = current.coverPageId,
                    )
                }
                .onSuccess {
                    // The commit is final. A second read cannot make this a retryable draft.
                    _state.value = _state.value.copy(phase = AlbumEditorPhase.Finished)
                }
                .onFailure { error ->
                    _state.value =
                        _state.value.copy(
                            phase = AlbumEditorPhase.Editing,
                            message = error.userMessage("保存图册失败"),
                        )
                }
        }
    }

    fun discard() {
        if (!_state.value.canLeave) return
        if (!_state.value.canEditPages) {
            // Loading and load failure have no staged files to discard.
            _state.value = _state.value.copy(phase = AlbumEditorPhase.Finished)
            return
        }
        _state.value = _state.value.copy(phase = AlbumEditorPhase.Discarding)
        viewModelScope.launch {
            runCatchingPreservingCancellation { repository.discardSession(sessionId) }
                .onSuccess {
                    _state.value = _state.value.copy(phase = AlbumEditorPhase.Finished)
                }
                .onFailure { error ->
                    _state.value =
                        _state.value.copy(
                            phase = AlbumEditorPhase.Editing,
                            message = error.userMessage("清理临时图片失败，请重试"),
                        )
                }
        }
    }

    fun clearFailures() {
        _state.value = _state.value.copy(failedNames = emptyList())
    }

    fun notifyBusy() {
        val current = _state.value
        val message =
            when (current.phase) {
                AlbumEditorPhase.Saving -> "正在保存图册，请稍候"
                AlbumEditorPhase.Importing -> "正在导入图片，请稍候"
                AlbumEditorPhase.Discarding -> "正在清理临时图片，请稍候"
                else -> return
            }
        _state.value = current.copy(message = message)
    }

    fun consumeMessage() {
        _state.value = _state.value.copy(message = null)
    }

    private fun loadAlbum(comicId: Long) {
        _state.value =
            _state.value.copy(
                phase = AlbumEditorPhase.Loading,
                message = null,
            )
        viewModelScope.launch {
            runCatchingPreservingCancellation { repository.loadAlbum(comicId) }
                .onSuccess { snapshot ->
                    if (_state.value.phase != AlbumEditorPhase.Loading) return@onSuccess
                    _state.value =
                        _state.value.copy(
                            title = snapshot.comic.title,
                            pages = snapshot.pages,
                            coverPageId =
                                snapshot.comic.coverPageId ?: snapshot.pages.firstOrNull()?.id,
                            initialTitle = snapshot.comic.title,
                            initialPageIds = snapshot.pages.map { it.id },
                            initialCoverPageId =
                                snapshot.comic.coverPageId ?: snapshot.pages.firstOrNull()?.id,
                            phase = AlbumEditorPhase.Editing,
                        )
                }
                .onFailure { error ->
                    if (_state.value.phase != AlbumEditorPhase.Loading) return@onFailure
                    _state.value =
                        _state.value.copy(
                            phase = AlbumEditorPhase.LoadFailed(error.userMessage("无法打开图册")),
                        )
                }
        }
    }

    private fun appendImportResult(result: AlbumImportResult) {
        val current = _state.value
        val pages = current.pages + result.pages
        val coverPageId = current.coverPageId ?: pages.firstOrNull()?.id
        _state.value =
            current.copy(
                pages = pages,
                coverPageId = coverPageId,
                phase = AlbumEditorPhase.Editing,
                failedNames = (current.failedNames + result.failedNames).distinct(),
                message =
                    when {
                        result.pages.isEmpty() && result.failedNames.isEmpty() -> "没有找到可导入的图片"
                        result.pages.isEmpty() -> "所选图片均无法导入"
                        result.failedNames.isNotEmpty() ->
                            "已导入 ${result.pages.size} 张，跳过 ${result.failedNames.size} 张"

                        else -> null
                    },
            )
    }

    override fun onCleared() {
        // Wait for any in-flight file operation and clean up removed pages off the main thread.
        getApplication<InkleafApplication>().applicationScope.launch {
            runCatchingPreservingCancellation { repository.discardSession(sessionId) }
        }
    }
}

private inline fun <T> runCatchingPreservingCancellation(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

private fun Throwable.userMessage(fallback: String): String {
    return message?.takeIf { it.isNotBlank() } ?: fallback
}

package com.exio.inkleaf.ui

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.data.ArchiveStorage
import com.exio.inkleaf.data.CacheLimit
import com.exio.inkleaf.data.CacheSettingsRepository
import com.exio.inkleaf.data.ComicRepository
import com.exio.inkleaf.data.LibraryBackup
import com.exio.inkleaf.data.ReaderCache
import com.exio.inkleaf.diagnostics.LocalDiagnostics
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the non-theme settings that remain on the general settings screen. */
class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val cacheRepo = CacheSettingsRepository(app)
    private val archives = ArchiveStorage(app)
    private val _archiveFolder = MutableStateFlow(archives.tree)
    val archiveFolder = _archiveFolder.asStateFlow()
    val archiveDestination
        get() = archives.destination

    private var backupJob: Job? = null
    private val _backupStatus = MutableStateFlow<String?>(null)
    val backupStatus = _backupStatus.asStateFlow()
    private val _backupMessage = MutableStateFlow<String?>(null)
    val backupMessage = _backupMessage.asStateFlow()

    fun dismissBackupMessage() {
        _backupMessage.value = null
    }

    fun chooseArchiveFolder(uri: Uri?) =
        storageOperation("正在检查保存位置") {
            archives.select(uri)
            _archiveFolder.value = archives.tree
            "新副本将保存到「${archives.destination}」。已有副本的位置不变，可在存储设置中单独迁移。"
        }

    fun migrateArchives() =
        storageOperation("正在检查独立副本") { archives.migrate { _backupStatus.value = it } }

    private fun storageOperation(
        status: String,
        failure: String = "无法访问保存位置，请重新选择文件夹并授予读写权限。",
        action: suspend () -> String,
    ) {
        if (backupJob?.isActive == true) return
        backupJob =
            viewModelScope.launch {
                _backupStatus.value = status
                try {
                    _backupMessage.value = action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _backupMessage.value = (e as? IllegalStateException)?.message ?: failure
                } finally {
                    _backupStatus.value = null
                }
            }
    }

    fun transferLibrary(uri: Uri, restore: Boolean) =
        storageOperation(
            status = if (restore) "正在读取备份" else "正在整理书库",
            failure =
                if (restore) "恢复失败，请检查文件是否为完整的 Inkleaf 备份，以及设备剩余空间"
                else "备份未完成，请检查存储空间和写入权限，丢弃未完成的文件",
        ) {
            val application = getApplication<InkleafApplication>()
            val backup = LibraryBackup(application)
            if (restore) {
                val result = backup.restore(uri) { _backupStatus.value = it }
                application.applicationScope.launch {
                    ComicRepository(application).backfillCovers()
                }
                result
            } else backup.export(uri) { _backupStatus.value = it }
        }

    val cacheLimit: StateFlow<CacheLimit> =
        cacheRepo.limit.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            CacheLimit.AUTO,
        )

    /**
     * 当前档位对应的缓存预算（字节）。AUTO 档需要查 StatFs，放 IO 线程避免主线程读盘 （StrictMode DiskReadViolation）。初值 0L，UI 用
     * formatBytes 兜底为 "0 B"， 异步算出后立即回流，配置变化（旋转）时 ViewModel 复用，不重算。
     */
    val cacheBudgetBytes: StateFlow<Long> =
        cacheLimit
            .map { withContext(Dispatchers.IO) { it.bytes(getApplication()) } }
            .flowOn(Dispatchers.IO)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    /**
     * AUTO 档预算（字节）。一次计算，整个 ViewModel 生命周期复用； 用于 CacheLimitSheet 内 AUTO 选项的描述文案，与 [cacheBudgetBytes]
     * 解耦 （切到固定档位时 [cacheBudgetBytes] 跟着变，但 AUTO 推荐值仍需稳定展示）。
     */
    val autoCacheBudgetBytes: StateFlow<Long> =
        flowOf(CacheLimit.AUTO)
            .map { withContext(Dispatchers.IO) { it.bytes(getApplication()) } }
            .flowOn(Dispatchers.IO)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    /** Categorized unified reader-cache usage shown by the settings screen. */
    private val _cacheUsage =
        MutableStateFlow(
            ReaderCache.Usage(
                localCopiesBytes = 0L,
                onlinePagesBytes = 0L,
                manifestsBytes = 0L,
                localThumbnailsBytes = 0L,
                onlineThumbnailsBytes = 0L,
            )
        )
    internal val cacheUsage: StateFlow<ReaderCache.Usage> = _cacheUsage.asStateFlow()

    private val _isClearingOnlineCache = MutableStateFlow(false)
    val isClearingOnlineCache: StateFlow<Boolean> = _isClearingOnlineCache.asStateFlow()

    private val _cacheMessage = MutableStateFlow<String?>(null)
    val cacheMessage: StateFlow<String?> = _cacheMessage.asStateFlow()

    init {
        refreshCacheUsage()
    }

    /** 改缓存档位：写入后立即按新预算清理，再刷新占用显示。 懒生效（等下次开书才清）会让"改小了占用却没变"被当成 bug */
    fun setCacheLimit(limit: CacheLimit) {
        viewModelScope.launch {
            try {
                cacheRepo.setLimit(limit)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _cacheMessage.value = "缓存上限未能保存，请重试"
                return@launch
            }
            try {
                ReaderCache.enforceBudget(getApplication())
                updateCacheUsage()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _cacheMessage.value = "缓存上限已保存，暂时无法确认清理后的用量"
            }
        }
    }

    internal fun saveDiagnostics(
        destination: Uri,
        description: String,
        record: File?,
        screenshot: Uri?,
    ) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val message =
                try {
                    LocalDiagnostics.export(
                        app.contentResolver,
                        destination,
                        description,
                        record,
                        screenshot,
                    )
                    "诊断包已保存"
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    "保存失败，请检查可用空间和所选图片后重试"
                }
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        }
    }

    fun clearOnlineCache() {
        if (_isClearingOnlineCache.value) return
        viewModelScope.launch {
            _isClearingOnlineCache.value = true
            try {
                ReaderCache.clearOnlineCache(getApplication())
                updateCacheUsage()
                _cacheMessage.value = "在线漫画缓存已清除"
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                try {
                    updateCacheUsage()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // The clear failure remains actionable even if recounting also fails.
                }
                _cacheMessage.value = "在线漫画缓存清理失败，请重试"
            } finally {
                _isClearingOnlineCache.value = false
            }
        }
    }

    fun consumeCacheMessage() {
        _cacheMessage.value = null
    }

    private fun refreshCacheUsage() {
        viewModelScope.launch { updateCacheUsage() }
    }

    private suspend fun updateCacheUsage() {
        _cacheUsage.value = withContext(Dispatchers.IO) { ReaderCache.usage(getApplication()) }
    }
}

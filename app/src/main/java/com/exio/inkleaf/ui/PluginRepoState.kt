package com.exio.inkleaf.ui

import android.app.Application
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.plugin.PluginDownloadSource
import com.exio.inkleaf.plugin.PluginRepoCacheEntry
import com.exio.inkleaf.plugin.PluginRepoContract
import com.exio.inkleaf.plugin.PluginRepoEntry
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Activity-scoped so both destinations see the same selection, including during a Back transition.
 * Fetches only start on entry to a source list or on an explicit request.
 */
@Stable
internal class PluginRepoState(app: Application) : AndroidViewModel(app) {
    private val repository by lazy { (app as InkleafApplication).pluginRepoRepository }
    var sourceRevision by mutableStateOf(0)
        private set
    val installs by lazy {
        SourceInstallCoordinator(app as InkleafApplication, viewModelScope) { sourceRevision++ }
    }
    private var loadJob: Job? = null
    private var needCatalog = false
    private var cache by mutableStateOf<PluginRepoCacheEntry?>(null)
    val index get() = cache?.index
    val fetchedAtMs get() = cache?.fetchedAtMs
    var url by mutableStateOf(PluginRepoContract.DEFAULT_REPO_URL)
        private set
    var restored by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    var changing by mutableStateOf(false)
        private set
    var draft by mutableStateOf<TextFieldState?>(null)
        private set
    var draftError by mutableStateOf<String?>(null)
        private set
    var failedSelection by mutableStateOf<String?>(null)
        private set

    fun enter(mode: SourceListMode) {
        if (mode == SourceListMode.Repository) needCatalog = true
        if (!loading) request(force = false)
    }

    fun refresh() {
        if (!loading) request(force = true)
    }

    fun edit(value: String?) {
        if (changing && value != null) return
        val current = draft
        when {
            value == null -> draft = null
            current == null -> draft = TextFieldState(value) { draftError = null }
            !current.text.contentEquals(value) -> current.setTextAndPlaceCursorAtEnd(value)
        }
        draftError = null
    }

    fun canSelect(address: String): Boolean =
        !changing && address.isNotBlank() && !(loading && restored && address.trim() == url)

    fun select(address: String) {
        if (!canSelect(address)) return
        val target = address.trim()
        edit(target)
        // A slow automatic fetch must never publish its response after a manual choice.
        loadJob?.cancel()
        request(force = true, selection = target)
    }

    private fun request(force: Boolean, selection: String? = null) {
        loading = true
        changing = selection != null
        loadJob = viewModelScope.launch {
            try {
                if (!restored && selection == null) {
                    val saved = repository.restore()
                    url = saved.url
                    cache = saved.cache
                    restored = true
                }
                val shouldFetch = force || (cache?.let(repository::isCacheExpired) ?: needCatalog)
                if (!shouldFetch) return@launch
                failedSelection = null
                if (selection == null) failure = null
                val target = selection ?: url
                val fetched = repository.fetchIndex(target, select = selection != null)
                cache = fetched
                url = target
                restored = true
                failure = null
                if (selection != null) draft = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val reason = error.message ?: "无法读取源仓库"
                when {
                    selection == null -> failure = if (restored) reason else "无法读取仓库地址"
                    draft != null -> {
                        draftError = reason
                        if (selection == url) failure = reason
                        else if (index == null && failure == null) failure = "仓库目录尚未加载"
                    }
                    else -> {
                        failedSelection = selection
                        failure = "仓库设置未保存：$reason"
                    }
                }
            } finally {
                if (isActive) {
                    loading = false
                    changing = false
                    needCatalog = false
                }
            }
        }
    }
}

internal fun relativeAge(thenMs: Long): String {
    val minutes = Duration.ofMillis(System.currentTimeMillis() - thenMs).toMinutes()
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "$minutes 分钟前"
        minutes < 24 * 60 -> "${minutes / 60} 小时前"
        else -> "${minutes / (24 * 60)} 天前"
    }
}

/** A repository entry is a download source with the integrity claims the index published. */
internal fun PluginRepoEntry.downloadSource(): PluginDownloadSource =
    PluginDownloadSource(
        url = packageUrl,
        expectedSha256 = sha256,
        expectedSizeBytes = sizeBytes,
    )

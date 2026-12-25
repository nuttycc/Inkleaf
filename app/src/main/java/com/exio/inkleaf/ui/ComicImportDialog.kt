package com.exio.inkleaf.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.data.ComicRepository
import com.exio.inkleaf.data.ReaderCache
import com.exio.inkleaf.data.db.BookSourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Activity-scoped so a second share or a configuration change cannot interrupt a running copy. */
internal class ComicImportViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = ComicRepository(app)
    private val prefs = app.getSharedPreferences("comic_import", Context.MODE_PRIVATE)
    private val waiting = ArrayDeque<Pair<List<Uri>, Boolean>>()
    var files by mutableStateOf(emptyList<Uri>())
        private set
    var shared by mutableStateOf(false)
        private set
    var link by mutableStateOf(false)
    var description by mutableStateOf("")
        private set
    var progress by mutableStateOf<Int?>(null)
        private set
    var result by mutableStateOf<String?>(null)
        private set

    fun offer(uris: List<Uri>, shared: Boolean) {
        if (uris.isEmpty()) return
        if (files.isNotEmpty()) {
            waiting.addLast(uris to shared)
            return
        }
        files = uris.distinct()
        this.shared = shared
        link = !shared && prefs.getBoolean("link", false)
        description = "已选择 ${files.size} 个文件"
        val selection = files
        viewModelScope.launch {
            val label = withContext(Dispatchers.IO) {
                selection.take(3).joinToString("\n") { uri ->
                    runCatching {
                        val doc = DocumentFile.fromSingleUri(getApplication(), uri)
                        val size = doc?.length()?.takeIf { it > 0 }
                        (doc?.name ?: "漫画文件") + (size?.let { " · ${Formatter.formatFileSize(getApplication(), it)}" } ?: "")
                    }.getOrDefault("漫画文件")
                }
            }
            if (files === selection) description = label + if (files.size > 3) "\n共 ${files.size} 个文件" else ""
        }
    }

    fun close() {
        if (progress != null) return
        files = emptyList()
        result = null
        waiting.removeFirstOrNull()?.let { offer(it.first, it.second) }
    }

    fun save(onOpen: (Long) -> Unit) {
        if (progress != null) return
        val uris = files
        val useOriginal = link && !shared
        progress = 0
        viewModelScope.launch {
            var succeeded = 0
            var lastId = 0L
            val failures = mutableListOf<String>()
            for ((index, uri) in uris.withIndex()) {
                try {
                    val comic = withContext(Dispatchers.IO) {
                        if (useOriginal) {
                            try {
                                repo.openBook(repo.previewComic(uri).copy(id = Long.MIN_VALUE)).close()
                            } finally {
                                ReaderCache.wipeBook(getApplication(), Long.MIN_VALUE)
                            }
                            repo.addOrGetComic(uri).comic
                        } else repo.importComic(uri).comic
                    }
                    lastId = comic.id
                    if (!useOriginal && comic.sourceType != BookSourceType.IMPORTED_ARCHIVE) error("无法保存独立副本")
                    succeeded++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = if (e is SecurityException) "未获得长期访问权限，请改用独立副本" else e.message ?: "无法读取文件"
                    failures += "第 ${index + 1} 个：$reason"
                }
                progress = index + 1
            }
            if (!shared && succeeded > 0) prefs.edit().putBoolean("link", useOriginal).apply()
            progress = null
            if (succeeded == 1 && uris.size == 1) {
                close()
                onOpen(lastId)
            } else {
                result = buildString {
                    append("$succeeded 个文件已保存在书架")
                    if (failures.isNotEmpty()) append("，${failures.size} 个失败。\n${failures.take(5).joinToString("\n")}")
                }
            }
            if (succeeded > 0) repo.backfillCovers()
        }
    }
}

@Composable
internal fun ComicImportDialog(model: ComicImportViewModel, onOpen: (Long) -> Unit) {
    if (model.files.isEmpty()) return
    val progress = model.progress
    val result = model.result
    AlertDialog(
        onDismissRequest = model::close,
        title = { Text(if (result == null) "保存到书架" else "保存结果") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when {
                    result != null -> Text(result)
                    progress != null -> {
                        Text("正在保存 $progress / ${model.files.size}")
                        LinearProgressIndicator()
                    }
                    else -> {
                        Text(model.description)
                        if (!model.shared) {
                            InkleafChoiceListItem("保存独立副本", !model.link, { model.link = false })
                            InkleafChoiceListItem("使用原文件", model.link, { model.link = true })
                        }
                        Text(if (model.link) "移动或清理原文件会影响阅读。下次选择文件时沿用此方式。"
                            else "删除原文件后仍可阅读。卸载应用会清除副本，请提前导出。")
                    }
                }
            }
        },
        confirmButton = {
            if (result != null) TextButton(onClick = model::close) { Text("完成") }
            else if (progress == null) TextButton(onClick = { model.save(onOpen) }) {
                Text(if (model.files.size == 1) "保存并阅读" else "全部保存")
            }
        },
        dismissButton = {
            if (progress == null && result == null) TextButton(onClick = model::close) { Text("取消") }
        },
    )
}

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
    val importHint get() = repo.archives.importHint
    private val prefs = app.getSharedPreferences("comic_import", Context.MODE_PRIVATE)
    private val waiting = ArrayDeque<Pair<List<Uri>, Boolean>>()
    var files by mutableStateOf(emptyList<Uri>())
        private set

    var shared by mutableStateOf(false)
        private set

    var link by mutableStateOf(false)
        private set

    var choosingMethod by mutableStateOf(false)
        private set

    var linkUnavailable by mutableStateOf(false)
        private set

    var description by mutableStateOf("")
        private set

    var progress by mutableStateOf<Int?>(null)
        private set

    var result by mutableStateOf<String?>(null)
        private set

    var failedFiles by mutableStateOf(emptyList<Uri>())
        private set

    var pendingOpenId by mutableStateOf<Long?>(null)
        private set

    fun offer(uris: List<Uri>, shared: Boolean) {
        if (uris.isEmpty()) return
        if (files.isNotEmpty()) {
            waiting.addLast(uris to shared)
            return
        }
        this.shared = shared
        linkUnavailable = false
        link = !shared && prefs.getBoolean("link", false)
        select(uris.distinct())
    }

    fun changeMethod() {
        choosingMethod = true
    }

    fun chooseMethod(useOriginal: Boolean) {
        link = useOriginal
        choosingMethod = false
    }

    private fun select(uris: List<Uri>) {
        choosingMethod = false
        files = uris
        result = null
        failedFiles = emptyList()
        description = "已选择 ${files.size} 个文件"
        val selection = files
        viewModelScope.launch {
            val label =
                withContext(Dispatchers.IO) {
                    selection.take(3).joinToString("\n") { uri ->
                        runCatching {
                                val doc = DocumentFile.fromSingleUri(getApplication(), uri)
                                val size = doc?.length()?.takeIf { it > 0 }
                                (doc?.name ?: "漫画文件") +
                                    (size?.let {
                                        " · ${Formatter.formatFileSize(getApplication(), it)}"
                                    } ?: "")
                            }
                            .getOrDefault("漫画文件")
                    }
                }
            if (files === selection)
                description = label + if (files.size > 3) "\n共 ${files.size} 个文件" else ""
        }
    }

    fun close() {
        if (progress != null) return
        files = emptyList()
        result = null
        failedFiles = emptyList()
        waiting.removeFirstOrNull()?.let { offer(it.first, it.second) }
    }

    fun retry() {
        if (failedFiles.isNotEmpty()) select(failedFiles)
    }

    fun opened(id: Long) {
        if (pendingOpenId == id) pendingOpenId = null
    }

    fun save() {
        if (progress != null || result != null || files.isEmpty()) return
        val uris = files
        val useOriginal = link && !shared
        progress = 0
        viewModelScope.launch {
            var succeeded = 0
            var lastId = 0L
            var denied = 0
            val failed = mutableListOf<Uri>()
            val failures = mutableListOf<String>()
            for ((index, uri) in uris.withIndex()) {
                try {
                    val comic =
                        withContext(Dispatchers.IO) {
                            if (useOriginal) {
                                try {
                                    repo
                                        .openBook(repo.previewComic(uri).copy(id = Long.MIN_VALUE))
                                        .close()
                                } finally {
                                    ReaderCache.wipeBook(getApplication(), Long.MIN_VALUE)
                                }
                                repo.addOrGetComic(uri).comic
                            } else repo.importComic(uri).comic
                        }
                    lastId = comic.id
                    if (!useOriginal && comic.sourceType != BookSourceType.IMPORTED_ARCHIVE)
                        error("无法保存独立副本")
                    succeeded++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed += uri
                    if (useOriginal && e is SecurityException) denied++
                    val reason =
                        when {
                            e is SecurityException && useOriginal -> "未获得长期访问权限，请改用独立副本"
                            e is SecurityException -> "无法读取文件，请从原应用重新分享"
                            else -> e.message ?: "无法读取文件"
                        }
                    failures += "第 ${index + 1} 个：$reason"
                }
                progress = index + 1
            }
            if (!shared && !linkUnavailable && succeeded > 0)
                prefs.edit().putBoolean("link", useOriginal).apply()
            progress = null
            if (succeeded == 1 && uris.size == 1) {
                pendingOpenId = lastId
                close()
            } else {
                if (denied > 0 && denied == failed.size) {
                    linkUnavailable = true
                    link = false
                }
                failedFiles = failed
                result = buildString {
                    if (succeeded > 0) append("已保存 $succeeded 个文件到书架。")
                    if (failures.isNotEmpty()) {
                        append("${failures.size} 个文件未保存。\n${failures.take(5).joinToString("\n")}")
                    }
                }
            }
            if (succeeded > 0) repo.backfillCovers()
        }
    }
}

@Composable
internal fun ComicImportDialog(model: ComicImportViewModel) {
    if (model.files.isEmpty()) return
    val progress = model.progress
    val result = model.result
    val canRetry = model.failedFiles.isNotEmpty()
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
                        if (!model.shared && !model.linkUnavailable) {
                            if (model.choosingMethod) {
                                InkleafChoiceListItem(
                                    "保存独立副本",
                                    !model.link,
                                    { model.chooseMethod(false) },
                                )
                                InkleafChoiceListItem(
                                    "使用原文件",
                                    model.link,
                                    { model.chooseMethod(true) },
                                )
                            } else {
                                InkleafActionListItem(
                                    if (model.link) "保存方式：使用原文件" else "保存方式：独立副本",
                                    onClick = model::changeMethod,
                                    trailingContent = { ForwardIcon() },
                                )
                            }
                        } else {
                            Text(if (model.linkUnavailable) "无法长期访问原文件，可改存独立副本。" else "将保存独立副本。")
                        }
                        Text(
                            if (model.link) "移动或清理原文件会影响阅读。下次选择文件时沿用此方式。"
                            else "删除原文件后仍可阅读。${model.importHint}"
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (canRetry) TextButton(onClick = model::retry) { Text("重试未保存的文件") }
            else if (result != null) TextButton(onClick = model::close) { Text("完成") }
            else if (progress == null)
                TextButton(onClick = model::save) {
                    Text(if (model.files.size == 1) "保存并阅读" else "全部保存")
                }
        },
        dismissButton = {
            if (progress == null && (result == null || canRetry)) {
                TextButton(onClick = model::close) { Text(if (canRetry) "关闭" else "取消") }
            }
        },
    )
}

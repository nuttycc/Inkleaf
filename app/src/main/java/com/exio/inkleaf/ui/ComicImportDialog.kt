package com.exio.inkleaf.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.data.ComicRepository
import com.exio.inkleaf.data.db.BookSourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Activity-scoped so a second share or a configuration change cannot interrupt a running copy. */
internal class ComicImportViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = ComicRepository(app)
    val importHint
        get() = repo.archives.importHint

    private val prefs = app.getSharedPreferences("comic_import", Context.MODE_PRIVATE)
    private val waiting = ArrayDeque<Pair<List<Uri>, Boolean>>()
    var files by mutableStateOf(emptyList<Uri>())
        private set

    var link by mutableStateOf(false)
        private set

    var linkUnavailable by mutableStateOf(false)
        private set

    var description by mutableStateOf("")
        private set

    var progress by mutableStateOf<Int?>(null)
        private set

    var result by mutableStateOf<String?>(null)
        private set

    data class Failure(val uri: Uri, val name: String, val reason: String)

    var failures by mutableStateOf(emptyList<Failure>())
        private set

    var pendingOpenId by mutableStateOf<Long?>(null)
        private set

    fun offer(uris: List<Uri>, canLink: Boolean) {
        if (uris.isEmpty()) return
        if (files.isNotEmpty()) {
            waiting.addLast(uris to canLink)
            return
        }
        linkUnavailable = !canLink
        link = canLink && prefs.getBoolean("link", false)
        select(uris.distinct())
    }

    fun chooseMethod(useOriginal: Boolean) {
        link = useOriginal && !linkUnavailable
    }

    private fun select(uris: List<Uri>) {
        files = uris
        result = null
        failures = emptyList()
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
        failures = emptyList()
        waiting.removeFirstOrNull()?.let { offer(it.first, it.second) }
    }

    fun retry() {
        if (failures.isNotEmpty()) select(failures.map { it.uri })
    }

    fun opened(id: Long) {
        if (pendingOpenId == id) pendingOpenId = null
    }

    fun save() {
        if (progress != null || result != null || files.isEmpty()) return
        val uris = files
        val useOriginal = link && !linkUnavailable
        progress = 0
        viewModelScope.launch {
            var succeeded = 0
            var lastId = 0L
            var denied = 0
            val failed = mutableListOf<Failure>()
            for ((index, uri) in uris.withIndex()) {
                try {
                    val comic =
                        if (useOriginal) repo.addOrGetComic(uri).comic
                        else repo.importComic(uri).comic
                    lastId = comic.id
                    if (!useOriginal && comic.sourceType != BookSourceType.IMPORTED_ARCHIVE)
                        error("无法保存独立副本")
                    succeeded++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (useOriginal && e is SecurityException) denied++
                    val reason =
                        when {
                            e is SecurityException && useOriginal -> "未获得长期访问权限，请改用独立副本"
                            e is SecurityException || e.cause is SecurityException ->
                                "无法读取文件，请重新选择或从原应用分享"
                            else -> e.message?.takeIf { it.isNotBlank() } ?: "无法读取文件"
                        }
                    val name =
                        withContext(Dispatchers.IO) {
                            runCatching { DocumentFile.fromSingleUri(getApplication(), uri)?.name }
                                .getOrNull()
                                ?.takeIf { it.isNotBlank() }
                        } ?: "第 ${index + 1} 个文件"
                    failed += Failure(uri, name, reason)
                }
                progress = index + 1
            }
            if (!linkUnavailable && succeeded > 0)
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
                failures = failed
                result =
                    if (failed.isEmpty()) "已保存 $succeeded 个文件到书架。"
                    else "已保存 $succeeded 个，${failed.size} 个未保存"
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
    val canRetry = model.failures.isNotEmpty()
    AlertDialog(
        onDismissRequest = model::close,
        title = { Text(if (result == null) "保存到书架" else "保存结果") },
        text = {
            when {
                result != null -> {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Text(result) }
                        items(model.failures) { failure ->
                            Column {
                                Text(failure.name, style = MaterialTheme.typography.titleSmall)
                                Text(failure.reason, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                progress != null -> {
                    val total = model.files.size
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (total == 1) {
                            Text("正在保存…")
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            Text("已处理 $progress / $total")
                            LinearProgressIndicator(
                                progress = { progress.toFloat() / total },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                else -> {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(model.description)
                        if (model.linkUnavailable) {
                            Text("无法长期访问原文件，将保存独立副本。${model.importHint}")
                        } else {
                            Column(Modifier.selectableGroup()) {
                                InkleafChoiceListItem(
                                    "保存独立副本",
                                    !model.link,
                                    { model.chooseMethod(false) },
                                    supportingContent = { Text("删除原文件后仍可阅读。${model.importHint}") },
                                )
                                InkleafChoiceListItem(
                                    "使用原文件",
                                    model.link,
                                    { model.chooseMethod(true) },
                                    supportingContent = { Text("不另存副本，移动或删除原文件会影响阅读。") },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (canRetry) TextButton(onClick = model::retry) { Text("重试未保存项") }
            else if (result != null) TextButton(onClick = model::close) { Text("完成") }
            else if (progress == null)
                TextButton(onClick = model::save) {
                    Text(
                        when {
                            model.files.size == 1 -> if (model.link) "使用原文件并阅读" else "保存副本并阅读"
                            model.link -> "全部使用原文件"
                            else -> "全部保存副本"
                        }
                    )
                }
        },
        dismissButton = {
            if (progress == null && (result == null || canRetry)) {
                TextButton(onClick = model::close) { Text(if (canRetry) "关闭" else "取消") }
            }
        },
    )
}

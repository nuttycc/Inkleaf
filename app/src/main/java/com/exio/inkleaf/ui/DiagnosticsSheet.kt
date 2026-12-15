package com.exio.inkleaf.ui

import android.content.ClipData
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import com.exio.inkleaf.diagnostics.LocalDiagnostics
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DiagnosticsSheetContent(onSave: (Uri, String, File?, Uri?) -> Unit) {
    var selected by rememberSaveable { mutableStateOf<File?>(null) }
    val record = selected
    var description by rememberSaveable(record) { mutableStateOf("") }
    var screenshot by rememberSaveable(record) { mutableStateOf<Uri?>(null) }
    val pickImage = rememberLauncherForActivityResult(PickVisualMedia()) { screenshot = it }
    val save = rememberLauncherForActivityResult(CreateDocument("application/zip")) { uri ->
        if (uri != null) onSave(uri, description, record, screenshot)
    }
    val clipboard = LocalClipboard.current
    val inset = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)

    key(record) {
        val scope = rememberCoroutineScope()
        var message by remember { mutableStateOf<String?>(null) }
        var confirmDelete by remember { mutableStateOf(false) }
        var preview by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(record) {
            if (record != null) {
                preview = try {
                    LocalDiagnostics.report("", record).summary
                } catch (_: IOException) {
                    "记录已过期或无法读取"
                }
            }
        }
        SheetColumn(scrollable = true) {
            if (record != null) {
                TextButton(onClick = { selected = null }, modifier = Modifier.padding(start = 8.dp)) {
                    Text("返回诊断报告")
                }
            }
            StandardSheetTitle(if (record == null) "诊断报告" else "历史错误详情")
            InkleafNameField(
                value = description,
                onValueChange = { description = it.take(2000) },
                label = "问题描述（选填）",
                supporting = "仅在本机生成。可填写复现步骤，请勿填写账号或密码。",
                singleLine = false,
                modifier = inset,
            )
            Button(
                modifier = inset,
                onClick = {
                    scope.launch {
                        message = try {
                            val text = LocalDiagnostics.report(description, record, compact = true).clipboardText()
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Inkleaf", text)))
                            "已复制诊断信息"
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            "复制失败，请重新打开诊断报告后重试"
                        }
                    }
                },
            ) { Text("复制诊断信息") }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = inset) }
            OutlinedButton(
                modifier = inset,
                onClick = { save.launch("Inkleaf-${System.currentTimeMillis()}.zip") },
            ) { Text("保存诊断包（ZIP）") }
            InkleafActionListItem(
                headline = if (screenshot == null) "添加截图（选填）" else "移除已选截图",
                supporting = "截图仅随 ZIP 保存，图片内容不会自动遮挡",
                onClick = {
                    if (screenshot == null) pickImage.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                    else screenshot = null
                },
            )
            if (record == null) {
                HistoryList(onSelect = { selected = it })
            } else {
                TextButton(onClick = { confirmDelete = true }, modifier = inset) {
                    Text("删除这条记录", color = MaterialTheme.colorScheme.error)
                }
                Text(preview ?: "正在读取…", style = MaterialTheme.typography.bodySmall, modifier = inset)
            }
        }
        if (record != null && confirmDelete) {
            ConfirmDialog(
                title = "删除这条错误记录？",
                text = "删除后无法恢复。",
                confirmLabel = "删除",
                onConfirm = {
                    confirmDelete = false
                    scope.launch {
                        if (withContext(Dispatchers.IO) { record.delete() || !record.exists() }) {
                            selected = null
                        } else message = "删除失败，请重试"
                    }
                },
                onDismiss = { confirmDelete = false },
            )
        }
    }
}

@Composable
private fun HistoryList(onSelect: (File) -> Unit) {
    var entries by remember { mutableStateOf<List<Pair<File, String>>?>(null) }
    LaunchedEffect(Unit) {
        entries = withContext(Dispatchers.IO) {
            val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
            LocalDiagnostics.history.records().map { it to format.format(Date(it.lastModified())) }
        }
    }
    InkleafInfoListItem(
        headline = "历史错误",
        supporting = when {
            entries == null -> "正在读取…"
            entries.isNullOrEmpty() -> "最近 7 天没有错误记录"
            else -> "在本机保留 7 天，最多 50 条、20 MB"
        },
    )
    entries.orEmpty().forEach { (file, time) ->
        InkleafActionListItem(
            headline = time,
            onClick = { onSelect(file) },
            trailingContent = { ForwardIcon() },
        )
    }
}

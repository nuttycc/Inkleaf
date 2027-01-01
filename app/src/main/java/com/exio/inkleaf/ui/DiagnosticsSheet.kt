package com.exio.inkleaf.ui

import android.content.ClipData
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
    var selectedTime by rememberSaveable { mutableStateOf("") }
    val record = selected
    BackHandler(enabled = record != null) { selected = null }

    // Keep the loaded rows while inspecting a record. Measuring a temporary empty list on return
    // would clamp the saved scroll position before the I/O finishes.
    var entries by remember { mutableStateOf<List<Pair<File, String>>?>(null) }
    LaunchedEffect(record) {
        if (record == null) {
            entries = withContext(Dispatchers.IO) {
                val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                LocalDiagnostics.history.records().map { it to format.format(Date(it.lastModified())) }
            }
        }
    }

    // Keep the current report separate from any historical report opened to inspect an error.
    val reportDescription = rememberTextFieldState()
    val reportScreenshot = rememberSaveable { mutableStateOf<Uri?>(null) }
    val reportScroll = rememberScrollState()
    val description =
        if (record == null) reportDescription else key(record) { rememberTextFieldState() }
    var screenshot by
        if (record == null) reportScreenshot else rememberSaveable(record) { mutableStateOf<Uri?>(null) }
    val pickImage = rememberLauncherForActivityResult(PickVisualMedia()) { screenshot = it }
    val save = rememberLauncherForActivityResult(CreateDocument("application/zip")) { uri ->
        if (uri != null) onSave(uri, description.text.toString(), record, screenshot)
    }
    val clipboard = LocalClipboard.current
    val inset = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)

    key(record) {
        val scope = rememberCoroutineScope()
        var message by remember { mutableStateOf<String?>(null) }
        var confirmDelete by remember { mutableStateOf(false) }
        var preview by remember { mutableStateOf<String?>(null) }
        var unavailable by remember { mutableStateOf(false) }
        val canExport = record == null || (preview != null && !unavailable)
        val feedback = inset.semantics { liveRegion = LiveRegionMode.Polite }
        LaunchedEffect(record) {
            if (record != null) {
                try {
                    preview = LocalDiagnostics.report("", record).summary
                } catch (_: IOException) {
                    unavailable = true
                }
            }
        }
        SheetColumn(scrollable = true, scrollState = if (record == null) reportScroll else null) {
            if (record != null) {
                TextButton(onClick = { selected = null }, modifier = Modifier.padding(start = 8.dp)) {
                    Text("返回诊断报告")
                }
            }
            StandardSheetTitle(if (record == null) "诊断报告" else "历史错误详情")
            if (record != null) {
                Text(selectedTime, style = MaterialTheme.typography.bodyMedium, modifier = inset)
                if (unavailable) {
                    Text("记录已过期或无法读取", color = MaterialTheme.colorScheme.error, modifier = feedback)
                }
            }
            InkleafNameField(
                state = description,
                inputTransformation = InputTransformation.maxLengthTrim(2000),
                label = "问题描述（选填）",
                enabled = !unavailable,
                supporting = "仅在本机生成。可填写复现步骤，请勿填写账号或密码。",
                lineLimits = TextFieldLineLimits.MultiLine(),
                modifier = inset,
            )
            Button(
                modifier = inset,
                enabled = canExport,
                onClick = {
                    scope.launch {
                        message = try {
                            val text =
                                LocalDiagnostics.report(description.text.toString(), record, compact = true)
                                    .clipboardText()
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
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = feedback) }
            OutlinedButton(
                modifier = inset,
                enabled = canExport,
                onClick = { save.launch("Inkleaf-${System.currentTimeMillis()}.zip") },
            ) { Text("保存诊断包（ZIP）") }
            InkleafActionListItem(
                headline = if (screenshot == null) "添加截图（选填）" else "移除已选截图",
                supporting = "截图仅随 ZIP 保存，图片内容不会自动遮挡",
                enabled = !unavailable || screenshot != null,
                onClick = {
                    if (screenshot == null) pickImage.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                    else screenshot = null
                },
            )
            if (record == null) {
                HistoryList(entries) { file, time ->
                    selectedTime = time
                    selected = file
                }
            } else {
                var deleteError by remember { mutableStateOf(false) }
                TextButton(onClick = { confirmDelete = true }, modifier = inset) {
                    Text("删除这条记录", color = MaterialTheme.colorScheme.error)
                }
                if (deleteError) {
                    Text("删除失败，请重试", color = MaterialTheme.colorScheme.error, modifier = feedback)
                }
                if (!unavailable) {
                    Text(preview ?: "正在读取…", style = MaterialTheme.typography.bodySmall, modifier = inset)
                }
                if (confirmDelete) {
                    ConfirmDialog(
                        title = "删除这条错误记录？",
                        text = "仅删除本机 $selectedTime 的错误记录，无法恢复。已导出的诊断包会保留。",
                        confirmLabel = "删除",
                        onConfirm = {
                            confirmDelete = false
                            scope.launch {
                                val removed = withContext(Dispatchers.IO) {
                                    record.delete() || !record.exists()
                                }
                                if (removed) {
                                    entries = entries?.filterNot { it.first == record }
                                    selected = null
                                } else deleteError = true
                            }
                        },
                        onDismiss = { confirmDelete = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryList(entries: List<Pair<File, String>>?, onSelect: (File, String) -> Unit) {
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
            onClick = { onSelect(file, time) },
            trailingContent = { ForwardIcon() },
        )
    }
}

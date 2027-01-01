package com.exio.inkleaf.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.exio.inkleaf.plugin.PluginRepoIndex

/**
 * Repository configuration, reached from the source list's caption row rather than resident on the
 * resting screen: the URL is a setting for the few people who change it.
 */
@Composable
internal fun SourceRepoSheetContent(
    url: String,
    busy: Boolean,
    error: String?,
    loadedIndex: PluginRepoIndex?,
    onUrlChange: (String) -> Unit,
    onLoad: (String) -> Unit,
    onUseDefault: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    fun load() {
        if (busy || url.isBlank()) return
        focusManager.clearFocus()
        onLoad(url.trim())
    }
    SheetColumn(modifier = Modifier.imePadding(), scrollable = true) {
        StandardSheetTitle("仓库设置")
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {

            InkleafPrecisionField(
                value = url,
                onValueChange = { onUrlChange(it) },
                label = "仓库索引地址（HTTPS）",
                singleLine = true,
                enabled = !busy,
                isError = error != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { load() }),
                modifier = Modifier.fillMaxWidth(),
            )

            error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = ::load, enabled = !busy && url.isNotBlank()) {
                    Text(if (busy) "加载中…" else "加载")
                }
                TextButton(onClick = onUseDefault, enabled = !busy) { Text("恢复默认仓库") }
            }

            loadedIndex?.let { index ->
                Text(
                    text = "当前：${index.repoName ?: "源仓库"} · ${index.plugins.size} 个漫画源",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

package com.exio.inkleaf.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.exio.inkleaf.plugin.PluginRepoContract

@Composable
internal fun SourceRepoSheetContent(
    url: String,
    repo: PluginRepoState,
) {
    val focusManager = LocalFocusManager.current
    val sameAddress = repo.restored && url.trim() == repo.url
    val canLoad = !repo.changing && url.isNotBlank() && !(sameAddress && repo.loading)
    fun load(address: String) {
        focusManager.clearFocus()
        repo.select(address)
    }
    SheetColumn(modifier = Modifier.imePadding(), scrollable = true) {
        StandardSheetTitle("仓库设置")
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {

            InkleafPrecisionField(
                value = url,
                onValueChange = repo::edit,
                label = "仓库索引地址（HTTPS）",
                singleLine = true,
                enabled = !repo.changing,
                isError = repo.draftError != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (canLoad) load(url) }),
                modifier = Modifier.fillMaxWidth(),
            )

            repo.draftError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = { load(url) }, enabled = canLoad) {
                    Text(
                        when {
                            repo.changing || (sameAddress && repo.loading) -> "加载中…"
                            sameAddress && repo.index == null -> "加载目录"
                            sameAddress -> "刷新"
                            else -> "使用此仓库"
                        }
                    )
                }
                if (repo.url != PluginRepoContract.DEFAULT_REPO_URL || url != repo.url) {
                    TextButton(
                        onClick = {
                            if (repo.url == PluginRepoContract.DEFAULT_REPO_URL) repo.edit(repo.url)
                            else load(PluginRepoContract.DEFAULT_REPO_URL)
                        },
                        enabled = !repo.changing,
                    ) { Text("恢复默认") }
                }
            }

            repo.index?.let { index ->
                val age = repo.fetchedAtMs?.let { " · ${relativeAge(it)}更新" }.orEmpty()
                Text(
                    text = "当前：${index.repoName ?: "源仓库"} · ${index.plugins.size} 个漫画源$age",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

package com.exio.inkleaf.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.exio.inkleaf.plugin.InstalledPlugin
import com.exio.inkleaf.plugin.PluginCapabilities
import com.exio.inkleaf.plugin.PluginRepoEntry

/** The row always opens information. Only the named button can change a package. */
@Composable
internal fun SourceLifecycleRowItem(
    row: SourceLifecycleRow,
    busy: Boolean,
    working: String?,
    problem: SourceUpdateProblem?,
    onActivate: () -> Unit,
    onOpen: () -> Unit,
) {
    val action = working ?: when (row.action) {
        SourceRowAction.Install -> "安装"
        SourceRowAction.Reinstall -> "重新安装"
        SourceRowAction.Update -> if (problem?.skipped == false) "重试更新" else "更新"
        SourceRowAction.RetryUpdate -> "重试更新"
        SourceRowAction.Manage, SourceRowAction.Inspect -> null
    }
    val supporting = when {
        problem == null || working != null -> row.statusText
        row.action == SourceRowAction.Manage && row.entry != null ->
            "当前 v${problem.fromVersion} · 目标 v${problem.targetVersion}\n${problem.text}"
        else -> "${row.statusText}\n${problem.text}"
    }
    val button: @Composable () -> Unit = {
        if (action != null) {
            TextButton(
                onClick = onActivate,
                enabled = !busy,
                modifier = Modifier.semantics { contentDescription = "$action ${row.name}" },
            ) { Text(action) }
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Material measures the trailing action before the title. Give the text a full line when tight.
        val stack = action != null && maxWidth < 280.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Column(horizontalAlignment = Alignment.End) {
            InkleafActionListItem(
                headline = row.name,
                supporting = supporting,
                onClick = onOpen,
                enabled = !busy,
                modifier = Modifier.semantics {
                    onClick(label = if (row.installed) "查看详情" else "查看源信息", action = null)
                },
                trailingContent = { if (action == null || stack) ForwardIcon() else button() },
            )
            if (stack) button()
        }
    }
}

@Composable
internal fun UpdateBanner(count: Int, busy: Boolean, onUpdateAll: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(onClick = onUpdateAll, enabled = !busy) { Text("全部更新（$count）") }
    }
}

/** Full, scrollable source information, without an implicit install or a second install button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceInfoSheet(
    entry: PluginRepoEntry?,
    onDismiss: () -> Unit,
    installed: InstalledPlugin? = null,
) {
    val manifest = installed?.manifest
    val id = installed?.state?.pluginId ?: entry?.id ?: return
    val title = manifest?.name ?: entry?.name ?: id
    val capabilities = manifest?.capabilities ?: entry?.capabilities.orEmpty()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberExpandOnlySheetState()) {
        SheetColumn(scrollable = true) {
            StandardSheetTitle(title)
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val version = if (installed == null) entry?.version else manifest?.version ?: installed.state.activeVersion
                val author = if (installed == null) entry?.author else manifest?.author?.name
                val metadata = listOfNotNull(version?.let { "v$it" }, author?.takeIf { it.isNotBlank() })
                if (metadata.isNotEmpty()) Text(metadata.joinToString(" · "), style = MaterialTheme.typography.titleSmall)
                if (id == FIXTURE_SOURCE_ID) Text("用于检查漫画源运行环境，不提供真实漫画。")
                val description = if (installed == null) entry?.description else manifest?.description
                description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                val features = listOfNotNull(
                    "浏览".takeIf { PluginCapabilities.BROWSE in capabilities },
                    "搜索".takeIf { PluginCapabilities.SEARCH in capabilities },
                    "登录".takeIf { PluginCapabilities.LOGIN in capabilities },
                )
                if (features.isNotEmpty()) Text(features.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                val catalogNote = entry?.description?.takeIf { it.isNotBlank() && it != description }
                if (installed != null && entry != null && (version != entry.version || catalogNote != null)) {
                    Text("仓库版本 v${entry.version}", style = MaterialTheme.typography.bodyMedium)
                    if (catalogNote != null) Text(catalogNote, style = MaterialTheme.typography.bodyMedium)
                }
                val api = if (installed == null) entry?.apiVersion else manifest?.apiVersion
                val identifiers = listOfNotNull(id.takeUnless { it == title }, api?.let { "API $it" })
                if (identifiers.isNotEmpty()) {
                    Text(
                        text = identifiers.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

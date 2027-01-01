package com.exio.inkleaf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.outlined.R as MaterialSymbolsOutlinedR
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.R
import com.exio.inkleaf.plugin.InstalledPlugin
import com.exio.inkleaf.plugin.PluginHealth
import com.exio.inkleaf.plugin.PluginState
import com.exio.inkleaf.plugin.PluginUpdatePlanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which list of sources a screen is showing. */
internal enum class SourceListMode {
    /** The sources on this device, annotated with what the repository index says about them. */
    Device,

    /** Everything the repository index advertises, marked with what is already installed. */
    Repository,
}

/**
 * The one source list screen: the device list and the repository list differ only in where their rows
 * come from. Both expose the address that supplies their update information.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceListScreen(
    mode: SourceListMode,
    repo: PluginRepoState,
    onBack: () -> Unit,
    onOpenSource: (String) -> Unit,
    onImportFromFile: () -> Unit = {},
    onImportFromUrl: () -> Unit = {},
    onOpenRepository: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val application = LocalContext.current.applicationContext as InkleafApplication
    val feedback = rememberSourceFeedback()
    val scope = rememberCoroutineScope()

    var plugins by remember { mutableStateOf<List<InstalledPlugin>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var showAddMenu by rememberSaveable { mutableStateOf(false) }

    suspend fun refresh() {
        try {
            plugins = withContext(Dispatchers.IO) { application.pluginManager.installed() }
            loaded = true
            loadFailed = false
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            loaded = false
            loadFailed = true
        }
    }

    val coordinator =
        remember(application.pluginManager, feedback, scope) {
            SourceInstallCoordinator(
                pluginManager = application.pluginManager,
                feedback = feedback,
                scope = scope,
                refresh = { refresh() },
                onOpenSource = onOpenSource,
            )
        }
    val busy = coordinator.busy || repo.changing

    val rows =
        remember(repo.index, plugins) {
            when (mode) {
                SourceListMode.Device -> SourceLifecycleRows.installedRows(repo.index, plugins)
                SourceListMode.Repository -> SourceLifecycleRows.catalogRows(repo.index, plugins)
            }
        }
    val updates =
        remember(repo.index, plugins) {
            repo.index?.let { PluginUpdatePlanner.updates(it.plugins, plugins) }.orEmpty()
        }

    LaunchedEffect(coordinator) { coordinator.runGuarded { refresh() } }
    LaunchedEffect(repo, mode) { repo.enter(mode) }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SourceSnackbarHost(feedback.hostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (mode) {
                            SourceListMode.Device -> "漫画源管理"
                            SourceListMode.Repository -> "源仓库"
                        }
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (mode == SourceListMode.Device) {
                        Box {
                            IconButton(onClick = { showAddMenu = true }, enabled = !busy) {
                                Icon(Icons.Default.Add, contentDescription = "添加漫画源")
                            }
                            DropdownMenu(
                                expanded = showAddMenu,
                                onDismissRequest = { showAddMenu = false },
                            ) {
                                AddSourceItem(
                                    "从本地文件导入",
                                    painterResource(R.drawable.ic_folder),
                                ) {
                                    showAddMenu = false
                                    onImportFromFile()
                                }
                                AddSourceItem(
                                    "从 URL 导入",
                                    painterResource(R.drawable.ic_download),
                                ) {
                                    showAddMenu = false
                                    onImportFromUrl()
                                }
                                AddSourceItem(
                                    "从源仓库安装",
                                    painterResource(
                                        MaterialSymbolsOutlinedR.drawable
                                            .materialsymbols_ic_extension_outlined
                                    ),
                                ) {
                                    showAddMenu = false
                                    onOpenRepository()
                                }
                            }
                        }
                    } else {
                        IconButton(onClick = repo::refresh, enabled = !busy && repo.restored && !repo.loading) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新源仓库")
                        }
                    }
                    IconButton(
                        onClick = { repo.edit(repo.url) },
                        enabled = !busy && (repo.restored || repo.failure != null),
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = "仓库设置")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (busy || (!loaded && !loadFailed) || repo.loading) {
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp)) }
            }

            if (loadFailed) {
                item(key = "sources-retry") {
                    InkleafActionListItem(
                        headline = "重新读取已安装的漫画源",
                        supporting = "暂时无法确认设备上的安装状态。",
                        enabled = !busy,
                        onClick = { coordinator.runGuarded { refresh() } },
                    )
                }
            }

            repo.failure?.let { reason ->
                item(key = "repo-retry") {
                    val failedSelection = repo.failedSelection
                    InkleafActionListItem(
                        headline = when {
                            failedSelection != null -> "修改仓库地址"
                            repo.index == null -> "重试加载源仓库"
                            else -> "重试刷新源仓库"
                        },
                        supporting = repo.fetchedAtMs?.let { "$reason。仍显示${relativeAge(it)}的目录。" } ?: reason,
                        enabled = !busy && !repo.loading,
                        onClick = { if (failedSelection != null) repo.edit(failedSelection) else repo.refresh() },
                    )
                }
            }

            if (loaded && updates.isNotEmpty()) {
                item(key = "batch-update") {
                    UpdateBanner(
                        count = updates.size,
                        busy = busy,
                        onUpdateAll = { coordinator.updateAll(updates) },
                    )
                }
            }

            if (mode == SourceListMode.Device && loaded && rows.isNotEmpty()) {
                item(key = "sources-header") {
                    Text(
                        text = "已安装 ${rows.size} 个 · ${SourceLifecycleRows.usableCount(plugins)} 个可用",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            if (mode == SourceListMode.Device && loaded && rows.isEmpty()) {
                item(key = "sources-empty") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("还没有漫画源", style = MaterialTheme.typography.titleMedium)
                        Button(onClick = onOpenRepository, enabled = !busy) { Text("从源仓库安装") }
                    }
                }
            }

            items(if (loaded) rows else emptyList(), key = { it.pluginId }) { row ->
                SourceLifecycleRowItem(
                    row = row,
                    busy = busy,
                    onActivate = {
                        repo.index
                            ?.plugins
                            ?.firstOrNull { it.id == row.pluginId }
                            ?.let { entry ->
                                if (row.action == SourceRowAction.Update || row.action == SourceRowAction.RetryUpdate) {
                                    coordinator.update(entry, row.name)
                                } else {
                                    coordinator.install(entry)
                                }
                            }
                    },
                    onOpen = { onOpenSource(row.pluginId) },
                )
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    repo.draft?.let { draft ->
        ModalBottomSheet(
            onDismissRequest = { repo.edit(null) },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            SourceRepoSheetContent(
                url = draft,
                repo = repo,
            )
        }
    }
}

/** Failure badge for the source detail screen; a healthy source shows nothing. */
@Composable
internal fun HealthStatusBadge(pluginState: PluginState, modifier: Modifier = Modifier) {
    val label = if (pluginState.health == PluginHealth.STORAGE_CORRUPT) "状态损坏" else "运行异常"
    val contentColor = MaterialTheme.colorScheme.onErrorContainer

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(6.dp).background(contentColor, shape = CircleShape))
            Text(text = label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun AddSourceItem(label: String, icon: Painter, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(painter = icon, contentDescription = null) },
        onClick = onClick,
    )
}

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
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.outlined.R as MaterialSymbolsOutlinedR
import com.exio.inkleaf.R
import com.exio.inkleaf.plugin.PluginHealth
import com.exio.inkleaf.plugin.PluginState
import com.exio.inkleaf.plugin.PluginUpdatePlanner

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
    val coordinator = repo.installs
    val plugins = coordinator.plugins.orEmpty()
    val loaded = coordinator.plugins != null
    val loadFailed = coordinator.loadFailed
    val progress = coordinator.progress
    var showAddMenu by rememberSaveable { mutableStateOf(false) }
    var previewId by rememberSaveable(repo.url) { mutableStateOf<String?>(null) }
    var showDevelopment by rememberSaveable(repo.url) { mutableStateOf(false) }
    val busy = coordinator.busy || repo.changing

    val rows =
        remember(mode, repo.index, plugins) {
            when (mode) {
                SourceListMode.Device -> SourceLifecycleRows.installedRows(repo.index, plugins)
                SourceListMode.Repository -> SourceLifecycleRows.catalogRows(repo.index, plugins)
            }.sortedBy { it.pluginId == FIXTURE_SOURCE_ID }
        }
    val updates =
        remember(repo.index, plugins) {
            repo.index?.let { PluginUpdatePlanner.updates(it.plugins, plugins) }.orEmpty()
        }

    LaunchedEffect(coordinator) { coordinator.refresh() }
    LaunchedEffect(repo, mode) { repo.enter(mode) }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SourceSnackbarHost(coordinator, onOpenSource) },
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
        SourceListContent(
            modifier = Modifier.padding(padding),
            progress = progress,
            loading = busy || (!loaded && !loadFailed) || repo.loading,
        ) {
            if (loadFailed) {
                item(key = "sources-retry") {
                    InkleafActionListItem(
                        headline = "重新读取已安装的漫画源",
                        supporting = "暂时无法确认设备上的安装状态。",
                        enabled = !busy,
                        onClick = coordinator::refresh,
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
                        supporting = repo.fetchedAtMs?.let { "$reason。仍可查看原目录（${relativeAge(it)}更新）。" } ?: reason,
                        enabled = !busy && !repo.loading,
                        onClick = { if (failedSelection != null) repo.edit(failedSelection) else repo.refresh() },
                    )
                }
            }

            if (loaded && updates.size > 1) {
                item(key = "batch-update") {
                    UpdateBanner(
                        count = updates.size,
                        busy = busy,
                        onUpdateAll = { coordinator.updateAll(repo.url, updates) },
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

            items(if (loaded) rows else emptyList(), key = { "source:${it.pluginId}" }) { row ->
                if (row.pluginId == FIXTURE_SOURCE_ID) {
                    // Never fold away an installed source, an update problem or the only catalog entry.
                    if (row.installed || rows.size == 1) {
                        Text(
                            "开发调试",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(start = 16.dp, top = 16.dp).semantics { heading() },
                        )
                    } else {
                        DevelopmentToggle(showDevelopment, enabled = !busy) { showDevelopment = !showDevelopment }
                        if (!showDevelopment) return@items
                    }
                }
                SourceLifecycleRowItem(
                    row = row,
                    busy = busy,
                    working = progress?.takeIf { it.id == row.pluginId }?.verb?.working,
                    problem = coordinator.report?.problemFor(repo.url, row.pluginId, row.activeVersion, row.entry),
                    onActivate = {
                        row.entry?.let { entry ->
                            if (row.activeVersion != null) {
                                coordinator.update(repo.url, entry, row.name, row.activeVersion)
                            } else {
                                coordinator.install(entry, row.name)
                            }
                        }
                    },
                    onOpen = {
                        if (row.installed) onOpenSource(row.pluginId) else previewId = row.pluginId
                    },
                )
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    val preview = rows.firstOrNull { it.pluginId == previewId && !it.installed }?.entry
    if (preview != null && repo.draft == null) {
        SourceInfoSheet(entry = preview, onDismiss = { previewId = null })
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

@Composable
private fun DevelopmentToggle(expanded: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    InkleafActionListItem(
        headline = "开发调试",
        onClick = onToggle,
        enabled = enabled,
        modifier = Modifier.semantics { stateDescription = if (expanded) "已展开" else "已收起" },
        trailingContent = {
            if (expanded) {
                Icon(painterResource(MaterialSymbolsOutlinedR.drawable.materialsymbols_ic_expand_more_outlined), null)
            } else ForwardIcon()
        },
    )
}

/** Keep the operation visible without changing the scroll position or covering a row. */
@Composable
private fun SourceListContent(
    progress: SourceInstallProgress?,
    loading: Boolean,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    Column(modifier.fillMaxSize()) {
        if (progress != null) {
            Text(
                text = progress.text,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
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

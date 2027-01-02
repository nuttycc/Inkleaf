package com.exio.inkleaf.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.exio.inkleaf.BuildConfig
import com.exio.inkleaf.data.CacheLimit
import com.exio.inkleaf.data.ReaderCache
import com.exio.inkleaf.data.ThemeSettings
import com.exio.inkleaf.update.AppUpdateCheckResult
import com.exio.inkleaf.update.AppUpdateEntry
import com.exio.inkleaf.update.AppUpdateInstaller
import com.exio.inkleaf.update.AppUpdateState

/** General settings. Theme editing lives on its own route with an explicit apply boundary. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    themeSettings: ThemeSettings,
    onBack: () -> Unit,
    onOpenThemeSettings: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenAccounts: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = viewModel(),
    foldersViewModel: FoldersViewModel = viewModel(),
    updateViewModel: AppUpdateViewModel = viewModel(),
) {
    val cacheLimit by viewModel.cacheLimit.collectAsStateWithLifecycle()
    val cacheUsage by viewModel.cacheUsage.collectAsStateWithLifecycle()
    val cacheBudgetBytes by viewModel.cacheBudgetBytes.collectAsStateWithLifecycle()
    val autoCacheBudgetBytes by viewModel.autoCacheBudgetBytes.collectAsStateWithLifecycle()
    val isClearingOnlineCache by viewModel.isClearingOnlineCache.collectAsStateWithLifecycle()
    val cacheMessage by viewModel.cacheMessage.collectAsStateWithLifecycle()
    val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val installedVersion = remember(context) { appVersionName(context) }
    var showCacheLimitSheet by rememberSaveable { mutableStateOf(false) }
    var showClearOnlineCacheDialog by rememberSaveable { mutableStateOf(false) }
    var showAboutSheet by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showFoldersSheet by rememberSaveable { mutableStateOf(false) }
    var inlineOffer by remember(updateViewModel) { mutableStateOf<AppUpdateEntry?>(null) }
    val updateAction = if (BuildConfig.DEBUG) "下载正式版" else "下载并更新"
    val lastPickedFolder by foldersViewModel.lastPickedFolder.collectAsStateWithLifecycle()
    val folders by foldersViewModel.folders.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val transfer by viewModel.backupStatus.collectAsStateWithLifecycle()
    val backupMessage by viewModel.backupMessage.collectAsStateWithLifecycle()
    val archiveFolder by viewModel.archiveFolder.collectAsStateWithLifecycle()
    val destination = viewModel.archiveDestination
    var showDestination by rememberSaveable { mutableStateOf(false) }
    var confirmMigration by rememberSaveable { mutableStateOf(false) }
    val chooseDestination =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
            if (it != null) viewModel.chooseArchiveFolder(it)
        }
    if (showDestination) {
        ModalBottomSheet(
            onDismissRequest = { showDestination = false },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            SheetColumn(scrollable = true, selectable = true) {
                StandardSheetTitle("新副本保存位置")
                InkleafChoiceListItem(
                    "应用内存储",
                    archiveFolder == null,
                    {
                        showDestination = false
                        if (archiveFolder != null) viewModel.chooseArchiveFolder(null)
                    },
                    supportingContent = { Text("卸载应用会清除副本，请提前导出。") },
                )
                InkleafChoiceListItem(
                    if (archiveFolder == null) "自选文件夹" else "自选文件夹 · $destination",
                    archiveFolder != null,
                    {
                        showDestination = false
                        chooseDestination.launch(archiveFolder)
                    },
                    supportingContent = { Text("卸载后保留 CBZ 文件。重选同一文件夹可恢复授权。") },
                )
            }
        }
    }
    if (confirmMigration) {
        ConfirmDialog(
            "迁移已有独立副本？",
            "迁入「$destination」，跳过已在该位置的副本。逐本复制并校验后，清理应用内的旧副本。保留自选文件夹中的旧文件、图册和关联的原文件。",
            "开始迁移",
            {
                confirmMigration = false
                viewModel.migrateArchives()
            },
            { confirmMigration = false },
        )
    }
    var restoreUri by rememberSaveable { mutableStateOf<String?>(null) }
    val exportBackup =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/zip")
        ) { uri ->
            if (uri != null) viewModel.transferLibrary(uri, restore = false)
        }
    val chooseBackup =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            restoreUri = it?.toString()
        }
    restoreUri?.let { uri ->
        ConfirmDialog(
            "合并备份到本机？",
            "仅恢复可信备份。保留已有漫画和分组，合并书签和历史，采用较新的进度。新恢复的副本先存入应用内。外部漫画可能需要重选文件或重新关联文件夹。",
            "合并恢复",
            {
                restoreUri = null
                viewModel.transferLibrary(uri.toUri(), restore = true)
            },
            { restoreUri = null },
        )
    }
    transfer?.let { status ->
        AlertDialog(
            onDismissRequest = {},
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        text = status,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    Text("请保持应用开启，直到操作完成。")
                }
            },
            confirmButton = {},
        )
    }
    backupMessage?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::dismissBackupMessage,
            text = { Text(message, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissBackupMessage) { Text("知道了") }
            },
        )
    }

    val installPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult()
        ) {
            updateViewModel.onInstallPermissionResult()
        }

    LifecycleResumeEffect(updateViewModel) {
        updateViewModel.setResumed(true)
        onPauseOrDispose { updateViewModel.setResumed(false) }
    }

    LaunchedEffect(updateViewModel) {
        when (val result = updateViewModel.checkOnSettingsEntry()) {
            is AppUpdateCheckResult.UpdateAvailable -> inlineOffer = result.entry
            is AppUpdateCheckResult.UpToDate -> inlineOffer = null
            is AppUpdateCheckResult.Error, null -> Unit
        }
    }

    LaunchedEffect(updateState) {
        when (val state = updateState) {
            is AppUpdateState.UpdateAvailable -> inlineOffer = state.entry
            is AppUpdateState.UpToDate, is AppUpdateState.Error -> inlineOffer = null
            else -> {}
        }
    }

    SnackbarMessageEffect(
        message = cacheMessage,
        hostState = snackbarHostState,
        onConsumed = viewModel::consumeCacheMessage,
    )
    // Folder synchronization can finish after the user closes its sheet.
    SnackbarMessageEffect(
        message = if (showFoldersSheet) null else foldersViewModel.message,
        hostState = snackbarHostState,
        onConsumed = foldersViewModel::consumeMessage,
    )

    val treePicker =
        rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocumentTree()) {
            uri ->
            if (uri != null) foldersViewModel.addFolder(uri)
        }
    val topAppBarScrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = modifier.nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                scrollBehavior = topAppBarScrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier.fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp)
        ) {
            SectionLabel("个性化")
            InkleafActionListItem(
                headline = "主题",
                supporting = themeSummary(themeSettings),
                onClick = onOpenThemeSettings,
                trailingContent = { ForwardIcon() },
            )

            SectionLabel("在线漫画")
            InkleafActionListItem("漫画源", onOpenSources, trailingContent = { ForwardIcon() })
            InkleafActionListItem(
                "漫画源账号",
                onOpenAccounts,
                supporting = "管理登录、网站收藏与书架联动",
                trailingContent = { ForwardIcon() },
            )

            SectionLabel("存储")
            InkleafActionListItem(
                "新副本保存位置",
                { showDestination = true },
                supporting = destination,
                trailingContent = { ForwardIcon() },
            )
            InkleafActionListItem(
                "迁移已有独立副本",
                { confirmMigration = true },
                supporting = "迁入「$destination」",
            )
            InkleafActionListItem(
                headline = "阅读缓存上限",
                supporting =
                    if (cacheBudgetBytes == 0L) "正在计算上限…"
                    else "已用 ${formatBytes(cacheUsage.totalBytes)} / ${formatBytes(cacheBudgetBytes)}",
                onClick = { showCacheLimitSheet = true },
                trailingContent = { ForwardIcon() },
            )
            InkleafActionListItem(
                headline = "清除在线漫画缓存",
                supporting =
                    when {
                        isClearingOnlineCache -> "正在清除…"
                        cacheUsage.reclaimableOnlineBytes == 0L -> "暂无在线阅读缓存"
                        else -> "预计可释放 ${formatBytes(cacheUsage.reclaimableOnlineBytes)}"
                    },
                enabled = !isClearingOnlineCache && cacheUsage.reclaimableOnlineBytes > 0L,
                onClick = { showClearOnlineCacheDialog = true },
            )
            SectionLabel("本地书库")
            InkleafActionListItem(
                headline = "漫画文件夹",
                supporting = folders?.let { if (it.isEmpty()) "尚未关联" else "已关联 ${it.size} 个" },
                onClick = { showFoldersSheet = true },
                trailingContent = { ForwardIcon() },
            )

            SectionLabel("备份与恢复")
            InkleafActionListItem(
                "导出备份",
                { exportBackup.launch("Inkleaf-${System.currentTimeMillis()}.zip") },
                supporting = "含书架与分组、独立副本、图册、书签、阅读记录和已保存的页面。备份未加密，不含关联的原文件或网站登录凭据。",
            )
            InkleafActionListItem(
                "从备份恢复",
                { chooseBackup.launch(arrayOf("*/*")) },
                supporting = "选择 Inkleaf 备份文件，与本机数据合并",
            )

            SectionLabel("关于")
            InkleafActionListItem(
                headline = "诊断报告",
                supporting = "复制诊断信息、保存诊断包或查看历史错误",
                onClick = { showDiagnostics = true },
                trailingContent = { ForwardIcon() },
            )
            InkleafActionListItem(
                headline = "检查更新",
                supporting =
                    when (updateState) {
                        is AppUpdateState.Checking -> "正在检查…"
                        is AppUpdateState.Downloading -> "正在下载更新…"
                        is AppUpdateState.ReadyToInstall -> "正在启动安装…"
                        is AppUpdateState.AwaitingInstallPermission -> "等待安装权限"
                        AppUpdateState.Installing -> "正在安装…"
                        is AppUpdateState.NeedsConfirmation -> "等待系统确认"
                        is AppUpdateState.UpdateAvailable -> "发现新版本"
                        is AppUpdateState.Error -> "更新失败，点击重试"
                        is AppUpdateState.UpToDate -> "已是最新版本"
                        is AppUpdateState.Idle ->
                            inlineOffer?.let { "发现新版本 ${it.version}" }
                                ?: "当前版本：$installedVersion"
                    },
                enabled = updateState == AppUpdateState.Idle || updateState is AppUpdateState.Error,
                onClick = { updateViewModel.checkForUpdate() },
                trailingContent =
                    inlineOffer?.takeIf { updateState == AppUpdateState.Idle }?.let { offer ->
                        {
                            TextButton(onClick = { updateViewModel.download(offer) }) {
                                Text(updateAction)
                            }
                        }
                    },
            )
            InkleafActionListItem(
                headline = "关于 Inkleaf",
                supporting = "版本、GitHub 与项目信息",
                onClick = { showAboutSheet = true },
                trailingContent = { ForwardIcon() },
            )
        }
    }

    if (showClearOnlineCacheDialog) {
        ConfirmDialog(
            title = "清除在线漫画缓存？",
            text = "清除在线正文和在线缩略图，下次阅读时需重新加载。保留本地漫画及其缓存、已保存的页面、书签、阅读记录和登录状态。",
            confirmLabel = "清除",
            onConfirm = {
                showClearOnlineCacheDialog = false
                viewModel.clearOnlineCache()
            },
            onDismiss = { showClearOnlineCacheDialog = false },
        )
    }

    if (showCacheLimitSheet) {
        ModalBottomSheet(
            onDismissRequest = { showCacheLimitSheet = false },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            CacheLimitSheetContent(
                selected = cacheLimit,
                usage = cacheUsage,
                autoBudgetBytes = autoCacheBudgetBytes,
                onSelect = { limit ->
                    viewModel.setCacheLimit(limit)
                    showCacheLimitSheet = false
                },
            )
        }
    }

    if (showFoldersSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFoldersSheet = false },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            FoldersSheetContent(
                onAddFolder = { treePicker.launch(buildFolderPickerInitialUri(lastPickedFolder)) },
                viewModel = foldersViewModel,
            )
        }
    }

    if (showDiagnostics) {
        ModalBottomSheet(
            onDismissRequest = { showDiagnostics = false },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            DiagnosticsSheetContent(onSave = viewModel::saveDiagnostics)
        }
    }

    if (showAboutSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAboutSheet = false },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            AboutSheetContent(
                versionName = installedVersion,
                onOpenGitHub = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, GITHUB_URL.toUri()))
                },
            )
        }
    }

    when (val state = updateState) {
        is AppUpdateState.UpdateAvailable -> {
            AlertDialog(
                onDismissRequest = { updateViewModel.dismissState() },
                title = { Text("发现新版本") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("版本：${state.entry.version}")
                        state.entry.releaseNotes?.let { notes ->
                            Text(
                                text = notes,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        Text(
                            when {
                                BuildConfig.DEBUG -> "将下载正式版，不会覆盖当前调试版。"
                                Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> "下载完成后，请在系统安装界面确认更新。"
                                else -> "下载后会尝试自动安装，系统可能需要你确认。若应用没有重启，请手动打开 Inkleaf。"
                            },
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { updateViewModel.download(state.entry) }) { Text(updateAction) }
                },
                dismissButton = {
                    TextButton(onClick = { updateViewModel.dismissState() }) { Text("取消") }
                },
            )
        }
        is AppUpdateState.Downloading, AppUpdateState.Installing -> {
            AlertDialog(
                onDismissRequest = {},
                title = { Text(if (state is AppUpdateState.Downloading) "正在下载更新" else "正在安装") },
                text = {
                    if (state is AppUpdateState.Downloading) {
                        LinearProgressIndicator(
                            progress = { state.progress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (!BuildConfig.DEBUG && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                Text("若更新后应用没有重启，请手动打开 Inkleaf。", Modifier.padding(top = 12.dp))
                            }
                        }
                    }
                },
                confirmButton = {},
            )
        }
        is AppUpdateState.ReadyToInstall -> {
            LifecycleResumeEffect(state) {
                updateViewModel.install(state) {
                    installPermissionLauncher.launch(AppUpdateInstaller.createPermissionIntent(context))
                }
                onPauseOrDispose {}
            }
        }

        is AppUpdateState.NeedsConfirmation -> {
            LifecycleResumeEffect(state) {
                updateViewModel.confirm(state) { context.startActivity(it) }
                onPauseOrDispose {}
            }
        }
        is AppUpdateState.AwaitingInstallPermission -> {
            AlertDialog(
                onDismissRequest = { updateViewModel.dismissState() },
                title = { Text("需要安装权限") },
                text = { Text("更新已下载，请允许安装应用后重试。") },
                confirmButton = {
                    TextButton(onClick = { updateViewModel.retryInstall() }) { Text("重试") }
                },
                dismissButton = {
                    TextButton(onClick = { updateViewModel.dismissState() }) { Text("取消") }
                },
            )
        }
        is AppUpdateState.Error -> {
            AlertDialog(
                onDismissRequest = { updateViewModel.dismissState() },
                title = { Text("更新失败") },
                text = { Text(state.message, modifier = Modifier.verticalScroll(rememberScrollState())) },
                confirmButton = {
                    TextButton(onClick = { updateViewModel.checkForUpdate() }) { Text("重试") }
                },
                dismissButton = {
                    TextButton(onClick = { updateViewModel.dismissState() }) { Text("取消") }
                },
            )
        }
        is AppUpdateState.UpToDate -> {
            LaunchedEffect(Unit) {
                snackbarHostState.showSnackbar("已是最新版本")
                updateViewModel.consumeUpToDate()
            }
        }
        else -> {}
    }
}

private fun themeSummary(settings: ThemeSettings): String {
    val source =
        when {
            settings.useWallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> "动态配色"
            settings.useCustom && settings.customArgb != null -> "自定义色"
            else -> settings.seed.label
        }
    return "$source · ${settings.darkMode.label}"
}

@Composable
private fun AboutSheetContent(
    versionName: String,
    onOpenGitHub: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetColumn(modifier = modifier, scrollable = true) {
        StandardSheetTitle("关于 Inkleaf")
        InkleafInfoListItem(headline = "Inkleaf", supporting = "漫画阅读器")
        InkleafInfoListItem(headline = "版本", supporting = versionName)
        InkleafActionListItem(
            headline = "GitHub",
            supporting = GITHUB_URL,
            onClick = onOpenGitHub,
            trailingContent = { ForwardIcon() },
        )
    }
}

@Composable
private fun CacheLimitSheetContent(
    selected: CacheLimit,
    usage: ReaderCache.Usage,
    autoBudgetBytes: Long,
    onSelect: (CacheLimit) -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetColumn(modifier = modifier, scrollable = true, selectable = true) {
        StandardSheetTitle("阅读缓存上限")
        CacheUsageRow("本地临时副本", usage.localCopiesBytes)
        CacheUsageRow("本地缩略图", usage.localThumbnailsBytes)
        CacheUsageRow("在线正文", usage.onlineBodyBytes)
        CacheUsageRow("在线缩略图", usage.onlineThumbnailsBytes)
        Text(
            text = "超出上限时优先清理较早的缓存，保留原文件和独立副本。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        CacheLimit.entries.forEach { limit ->
            InkleafChoiceListItem(
                headline =
                    if (limit == CacheLimit.AUTO && autoBudgetBytes > 0L) {
                        "${limit.label} · ${formatBytes(autoBudgetBytes)}"
                    } else limit.label,
                selected = selected == limit,
                onClick = { onSelect(limit) },
                supportingContent = {
                    Text(if (limit == CacheLimit.AUTO) "随设备剩余空间调整" else limit.description)
                },
            )
        }
    }
}

@Composable
private fun CacheUsageRow(label: String, bytes: Long) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(formatBytes(bytes), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 4.dp).semantics { heading() },
    )
}

private fun formatBytes(bytes: Long): String =
    when {
        bytes <= 0L -> "0 B"
        bytes < 1L shl 10 -> "$bytes B"
        bytes < 1L shl 20 -> {
            val kiB = 1L shl 10
            if (bytes % kiB == 0L) {
                "${bytes / kiB} KiB"
            } else {
                "%.1f KiB".format(bytes / 1024f)
            }
        }
        bytes < 1L shl 30 -> "${bytes shr 20} MB"

        else -> {
            val gb = 1L shl 30
            if (bytes % gb == 0L) {
                "${bytes / gb} GB"
            } else {
                "%.1f GB".format(bytes / (1024f * 1024f * 1024f))
            }
        }
    }.replace(' ', '\u00A0')

private const val GITHUB_URL = "https://github.com/nuttycc/inkleaf"

private fun appVersionName(context: Context): String {
    val packageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, 0)
        }
    return packageInfo.versionName ?: "未知"
}

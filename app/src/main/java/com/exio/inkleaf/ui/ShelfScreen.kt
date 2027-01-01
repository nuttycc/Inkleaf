package com.exio.inkleaf.ui

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.exio.inkleaf.R
import com.exio.inkleaf.data.BookmarkPageIdentity
import com.exio.inkleaf.data.CoverAspect
import com.exio.inkleaf.data.CoverCrop
import com.exio.inkleaf.data.GridColumnsMode
import com.exio.inkleaf.data.LibraryScanner
import com.exio.inkleaf.data.ShelfFilter
import com.exio.inkleaf.data.ShelfGroupFilter
import com.exio.inkleaf.data.ShelfLayoutSettings
import com.exio.inkleaf.data.ShelfSourceFilter
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.ChapterEntity
import com.exio.inkleaf.data.db.ComicEntity
import com.exio.inkleaf.data.db.GroupWithCount
import com.exio.inkleaf.data.fileNameForTitle
import com.exio.inkleaf.data.inUserFolder
import com.exio.inkleaf.plugin.OnlineComicRecord
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay

/** 书架内容区的三态：作为 Crossfade 的 key，列表内容增删不触发整区动画 */
private enum class ShelfPhase {
    LOADING,
    EMPTY,
    CONTENT,
}

internal fun buildFolderPickerInitialUri(lastPickedFolder: String?): Uri? {
    if (lastPickedFolder == null) return null

    return try {
        val treeUri = lastPickedFolder.toUri()
        if (
            treeUri.scheme != ContentResolver.SCHEME_CONTENT ||
                treeUri.authority.isNullOrBlank() ||
                !DocumentsContract.isTreeUri(treeUri)
        ) {
            return null
        }
        val documentId: String? = DocumentsContract.getTreeDocumentId(treeUri)
        if (documentId.isNullOrBlank()) return null
        DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** 首页书架：封面网格 + 目录扫描 + 排版抽屉 + 顶栏添加菜单 + 长按删除 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShelfScreen(
    onPickFiles: (List<Uri>, Boolean) -> Unit,
    onOpenComic: (Long, String?) -> Unit,
    onOpenOnlineComic: (OnlineComicRecord) -> Unit,
    onReadOnline: (OnlineReaderTarget) -> Unit,
    onCreateAlbum: () -> Unit,
    onEditAlbum: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ShelfViewModel = viewModel(),
) {
    val context = LocalContext.current
    val shelfState by viewModel.shelfState.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val filter = viewModel.filter.collectAsStateWithLifecycle().value ?: ShelfFilter()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val layout by viewModel.layoutSettings.collectAsStateWithLifecycle()
    val lastPickedFolder by viewModel.lastPickedFolder.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val autoCheck by viewModel.autoCheck.collectAsStateWithLifecycle()
    val checking by viewModel.checking.collectAsStateWithLifecycle()
    var library by rememberSaveable { mutableStateOf(false) }
    var section by rememberSaveable(library) { mutableStateOf(ShelfSection.ALL) }
    var requestedFolderId by rememberSaveable(library) { mutableStateOf<Long?>(null) }
    val selectedFolder = requestedFolderId?.let { id -> folders?.find { it.folder.id == id }?.folder }
    val folderId = selectedFolder?.id
    val restoringFolder = requestedFolderId != null && folders == null
    // Settings can unlink a folder while this screen is on the back stack.
    if (requestedFolderId != null && folders != null && selectedFolder == null) {
        LaunchedEffect(requestedFolderId) { requestedFolderId = null }
    }
    var query by rememberSaveable(library) { mutableStateOf("") }
    var searching by rememberSaveable(library) { mutableStateOf(false) }
    val shelfGrid = rememberLazyGridState()
    val libraryGrid = rememberLazyGridState()
    val grid = if (searching) rememberLazyGridState() else if (library) libraryGrid else shelfGrid
    var showLibraryOptions by remember { mutableStateOf(false) }
    var replaceId by rememberSaveable { mutableStateOf<Long?>(null) }
    var restoreCopy by rememberSaveable { mutableStateOf(false) }
    var reconnectId by rememberSaveable { mutableStateOf<Long?>(null) }
    val replacement =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            replaceId?.let { if (uri != null) viewModel.reconnectArchive(it, uri, restoreCopy) }
            replaceId = null
        }
    val exportTree =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) viewModel.exportCopies(uri)
        }
    fun back() {
        if (searching) {
            searching = false
            query = ""
        } else library = false
    }
    BackHandler(library || searching) { back() }
    val hasProgress = !library && !shelfState?.resume.isNullOrEmpty()
    val all =
        shelfState?.let {
            when {
                restoringFolder -> null
                library -> it.library
                section == ShelfSection.RESUME -> it.resume
                else -> it.entries
            }
        }
    val entries =
        remember(all, section, folderId, query) { all?.let { section.select(it, folderId, query) } }

    var pendingDelete by remember { mutableStateOf<ComicEntity?>(null) }
    var pendingOnlineAction by remember { mutableStateOf<ShelfEntry.Online?>(null) }
    var pendingOnlineGroupAssignment by remember { mutableStateOf<ShelfEntry.Online?>(null) }
    var pendingOnlineDelete by remember { mutableStateOf<OnlineComicRecord?>(null) }
    var pendingAction by remember { mutableStateOf<ComicEntity?>(null) }
    var directoryId by rememberSaveable { mutableStateOf<Long?>(null) }
    fun openChapter(chapter: ChapterEntity) {
        directoryId = null
        pendingAction = null
        onOpenComic(chapter.comicId, BookmarkPageIdentity.pdf(chapter, 0))
    }
    var pendingGroupAssignment by remember { mutableStateOf<ComicEntity?>(null) }
    var pendingGroupDelete by remember { mutableStateOf<GroupWithCount?>(null) }
    var pendingGroupRename by remember { mutableStateOf<GroupWithCount?>(null) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var showGroupSheet by remember { mutableStateOf(false) }
    var showLayoutSheet by remember { mutableStateOf(false) }
    var pendingSaveAlbumId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingSaveAlbumTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var showScanProgress by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(scanState.isScanning, scanState.isManual) {
        showScanProgress = false
        if (scanState.isScanning && scanState.isManual) {
            delay(2_000.milliseconds)
            showScanProgress = true
        }
    }

    // Keep the grant flags alongside the URIs. Temporary access cannot support a lasting link.
    val documents = remember { ActivityResultContracts.OpenMultipleDocuments() }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result
            ->
            val uris = documents.parseResult(result.resultCode, result.data)
            val required =
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            if (uris.isNotEmpty())
                onPickFiles(uris, ((result.data?.flags ?: 0) and required) == required)
        }

    // OpenDocumentTree：系统目录选择器。launcher 挂屏幕层级而非菜单内容里：
    // 选目录期间本进程可能被杀，结果只会投递给重建后立即重新注册的接收器
    val treePicker =
        rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocumentTree()) {
            uri ->
            if (uri != null) {
                library = true
                requestedFolderId = null
                section = ShelfSection.ALL
                viewModel.addFolder(uri)
            }
        }

    val seriesTreePicker =
        rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocumentTree()) {
            uri ->
            val comicId = reconnectId
            reconnectId = null
            if (uri != null) {
                if (comicId == null) {
                    library = true
                    requestedFolderId = null
                    section = ShelfSection.ALL
                }
                viewModel.addSeriesFolder(uri, comicId)
            }
        }

    val albumFileCreator =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/vnd.comicbook+zip")
        ) { uri ->
            val comicId = pendingSaveAlbumId
            val title = pendingSaveAlbumTitle
            pendingSaveAlbumId = null
            pendingSaveAlbumTitle = null
            if (uri != null && comicId != null) {
                viewModel.exportAlbum(comicId, title ?: "图册", uri)
            }
        }

    var showAddSheet by remember { mutableStateOf(false) }

    SnackbarMessageEffect(
        message = scanState.message,
        hostState = snackbarHostState,
        onConsumed = viewModel::consumeMessage,
    )

    scanState.seriesConfirmations.firstOrNull()?.let { request ->
        val legacyTitle = request.legacyComicTitle
        ConfirmDialog(
            title = if (legacyTitle == null) "继续扫描大型 PDF 目录？" else "按章节顺序恢复进度？",
            text =
                if (legacyTitle != null) {
                    "《$legacyTitle》没有章节清单，无法逐章核对。\n\n" +
                        "「${request.displayName}」中有 ${request.metrics.pdfCount} 个 PDF。请确认它们属于这本漫画，且顺序与原来一致。顺序变化可能导致进度或书签错位。"
                } else
                    buildString {
                        append("「${request.displayName}」已扫描到至少 ")
                        append("${request.metrics.pdfCount} 个 PDF、")
                        append("${request.metrics.directoryCount} 个目录和 ")
                        append("${request.metrics.entryCount} 个项目。\n\n")
                        append("继续后会重新扫描，并允许达到绝对安全上限。")
                    },
            confirmLabel = if (legacyTitle == null) "继续扫描" else "确认关联",
            onConfirm = viewModel::confirmSeriesScan,
            onDismiss = viewModel::dismissSeriesScanConfirmation,
        )
    }

    if (showScanProgress && scanState.isScanning && scanState.isManual) {
        AlertDialog(
            onDismissRequest = viewModel::cancelScan,
            icon = { CircularProgressIndicator() },
            title = { Text("正在扫描 PDF 目录") },
            text = { Text("正在读取目录结构。大型或云端目录可能需要一些时间。") },
            confirmButton = { TextButton(onClick = viewModel::cancelScan) { Text("取消扫描") } },
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column {
                if (searching) {
                    ComicSearchTopBar(
                        query = query,
                        placeholder = if (library) "搜索本地书库" else "搜索书架",
                        onQueryChange = {
                            query = it
                            grid.requestScrollToItem(0)
                        },
                        onExit = ::back,
                    )
                } else {
                    TopAppBar(
                        title = {
                            Text(
                                if (library) "本地书库" else "书架",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        navigationIcon = {
                            if (library) {
                                IconButton(onClick = ::back) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回书架")
                                }
                            }
                        },
                        actions = {
                            IconButton(onClick = { searching = true }) {
                                Icon(Icons.Filled.Search, "搜索漫画")
                            }
                            IconButton(onClick = { showAddSheet = true }) {
                                Icon(Icons.Filled.Add, contentDescription = "添加漫画")
                            }
                            IconButton(onClick = { showLayoutSheet = true }) {
                                Icon(painterResource(R.drawable.ic_tune), contentDescription = "书架排版")
                            }
                            IconButton(onClick = onOpenSettings) {
                                Icon(Icons.Filled.Settings, contentDescription = "设置")
                            }
                        },
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    ShelfFilterBar(
                        label =
                            when {
                                !library && filter.isDefault -> "来源与分组"
                                !library -> shelfFilterTitle(filter, groups)
                                restoringFolder -> "正在加载文件夹…"
                                else -> selectedFolder?.displayName ?: "全部文件夹"
                            },
                        onClick = {
                            if (library) showLibraryOptions = true else showGroupSheet = true
                        },
                        modifier = Modifier.weight(1f),
                    )
                    if (!searching) {
                        if (!library) {
                            TextButton(onClick = { library = true }) { Text("本地书库") }
                        } else if (folderId != null) {
                            TextButton(onClick = { viewModel.shelveFolder(folderId) }) {
                                Text("整夹加入书架")
                            }
                        } else if (section == ShelfSection.OWNED) {
                            TextButton(onClick = { exportTree.launch(null) }) { Text("导出全部副本") }
                        }
                    }
                }
                if (!all.isNullOrEmpty() || hasProgress || section != ShelfSection.ALL) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val options =
                            if (library)
                                listOf(ShelfSection.ALL, ShelfSection.OWNED, ShelfSection.LINKED)
                            else
                                buildList {
                                    add(ShelfSection.ALL)
                                    if (section == ShelfSection.RESUME || hasProgress)
                                        add(ShelfSection.RESUME)
                                    add(ShelfSection.UNREAD)
                                    if (
                                        section == ShelfSection.UPDATES ||
                                            shelfState?.entries.orEmpty().any { it.updateTime > 0 }
                                    )
                                        add(ShelfSection.UPDATES)
                                }
                        options.forEach { name ->
                            ShelfFilterChip(
                                label = name.label,
                                selected = section == name,
                                onClick = {
                                    section = name
                                    grid.requestScrollToItem(0)
                                },
                            )
                        }
                    }
                }
            }
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp),
                snackbar = { data ->
                    Snackbar(snackbarData = data, modifier = Modifier.widthIn(max = 360.dp))
                },
            )
        },
    ) { innerPadding ->
        // 下拉刷新指示器只跟随"手动"刷新：自动扫描保持完全静默，
        // 结果通过网格的 item 级增删自然呈现
        PullToRefreshBox(
            isRefreshing = scanState.isScanning && scanState.isManual,
            onRefresh = { viewModel.refresh(manual = true) },
            modifier = Modifier.fillMaxSize().padding(innerPadding),
        ) {
            // Crossfade 的 key 用三态枚举而不是列表本身：扫描中增删条目
            // 不触发动画（LazyGrid 自己按 item key 处理），只有
            // 加载中/空/有内容 之间的切换才淡入淡出
            val phase =
                when {
                    entries == null -> ShelfPhase.LOADING
                    entries.isEmpty() -> ShelfPhase.EMPTY
                    else -> ShelfPhase.CONTENT
                }
            Crossfade(targetState = phase, animationSpec = tween(200), label = "shelfPhase") {
                current ->
                when (current) {
                    // 本地、在线记录和筛选条件到齐前保持留白，避免误显示空书架。
                    ShelfPhase.LOADING -> Box(modifier = Modifier.fillMaxSize())
                    ShelfPhase.EMPTY ->
                        Box(
                            // 空状态本身不需要滚动，但下拉刷新手势靠嵌套滚动
                            // 传递——没有可滚动子项时空书架就拉不动了
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (query.isNotBlank()) {
                                ShelfNoMatches("当前范围内没有匹配的漫画", "退出搜索", ::back)
                            } else if (section != ShelfSection.ALL) {
                                ShelfNoMatches("「${section.label}」中没有漫画", "查看全部") {
                                    section = ShelfSection.ALL
                                }
                            } else if (folderId != null) {
                                ShelfNoMatches("这个文件夹里还没有漫画", "查看全部文件夹") {
                                    requestedFolderId = null
                                }
                            } else if (library) {
                                Button(onClick = { showAddSheet = true }) { Text("添加漫画") }
                            } else if (hasProgress) {
                                Button(onClick = { section = ShelfSection.RESUME }) { Text("继续阅读") }
                            } else if (filter.isDefault && !shelfState?.library.isNullOrEmpty()) {
                                Button(onClick = { library = true }) { Text("从本地书库挑选漫画") }
                            } else
                                ShelfEmptyState(
                                    filter = filter,
                                    onChangeFilter = { showGroupSheet = true },
                                    onAddContent = { showAddSheet = true },
                                    modifier = Modifier.padding(32.dp),
                                )
                        }

                    ShelfPhase.CONTENT ->
                        LazyVerticalGrid(
                            state = grid,
                            // 固定列数或按最小宽度自适应，由排版设置驱动
                            columns =
                                layout.columns.fixedCount?.let { GridCells.Fixed(it) }
                                    ?: GridCells.Adaptive(
                                        minSize = GridDefaults.AdaptiveMinCellWidth
                                    ),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(entries.orEmpty(), key = ShelfEntry::key) { entry ->
                                when (entry) {
                                    is ShelfEntry.Local ->
                                        ComicCard(
                                            comic = entry.comic,
                                            progress = entry.progress,
                                            missingPosition = entry.missingPosition,
                                            newChapterCount = entry.newChapterCount,
                                            nextUpdate = entry.nextUpdate,
                                            aspect = layout.aspect.ratio,
                                            crop = layout.crop,
                                            library = library,
                                            onClick = {
                                                when {
                                                    entry.comic.isMissing ->
                                                        pendingAction = entry.comic
                                                    entry.missingPosition ||
                                                        (entry.readAt == 0L && entry.chapters.size > 1) ->
                                                        directoryId = entry.comic.id
                                                    else -> onOpenComic(entry.comic.id, null)
                                                }
                                            },
                                            onLongClick = { pendingAction = entry.comic },
                                        )
                                    is ShelfEntry.Online ->
                                        OnlineBookmarkedCard(
                                            record = entry.record,
                                            aspect = layout.aspect.ratio,
                                            onClick = {
                                                val target = entry.record.resumeTarget()
                                                if (target == null) onOpenOnlineComic(entry.record)
                                                else onReadOnline(target)
                                            },
                                            onLongClick = {
                                                if (entry.onShelf) pendingOnlineAction = entry
                                                else onOpenOnlineComic(entry.record)
                                            },
                                        )
                                }
                            }
                        }
                }
            }
        }
    }

    // 排版抽屉：抽屉只遮住屏幕下部，上方网格仍可见——点选即生效，
    // 网格当场变化就是"实时预览"
    if (showLayoutSheet) {
        ModalBottomSheet(
            onDismissRequest = { showLayoutSheet = false },
            sheetState = rememberExpandOnlySheetState(),
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        ) {
            LayoutSheetContent(
                settings = layout,
                onColumnsChange = viewModel::setColumns,
                onAspectChange = viewModel::setAspect,
                onCropChange = viewModel::setCrop,
            )
        }
    }

    // 添加入口的 sheet：与排版抽屉、目录管理共用同一套底部 sheet 语言
    if (showAddSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAddSheet = false },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            AddSheetContent(
                onCreateAlbum = {
                    showAddSheet = false
                    onCreateAlbum()
                },
                onAddFolder = {
                    showAddSheet = false
                    treePicker.launch(buildFolderPickerInitialUri(lastPickedFolder))
                },
                onAddSeriesFolder = {
                    showAddSheet = false
                    reconnectId = null
                    seriesTreePicker.launch(buildFolderPickerInitialUri(lastPickedFolder))
                },
                onAddFile = {
                    showAddSheet = false
                    picker.launch(
                        documents.createIntent(context, LibraryScanner.COMIC_PICKER_MIME_TYPES)
                    )
                },
            )
        }
    }

    if (showLibraryOptions) {
        ModalBottomSheet(onDismissRequest = { showLibraryOptions = false }) {
            SheetColumn(scrollable = true) {
                StandardSheetTitle("本地书库")
                InkleafInfoListItem(
                    "长按封面可加入书架",
                    supporting = "关联文件夹中的漫画直接读取原文件。卸载应用前，请导出应用内保存的副本和图册。",
                )
                InkleafChoiceListItem(
                    "全部文件夹",
                    folderId == null,
                    {
                        requestedFolderId = null
                        section = ShelfSection.ALL
                        showLibraryOptions = false
                    },
                )
                folders.orEmpty().forEach { item ->
                    InkleafChoiceListItem(
                        "${item.folder.displayName} · ${item.comicCount} 本",
                        folderId == item.folder.id,
                        {
                            requestedFolderId = item.folder.id
                            section = ShelfSection.ALL
                            showLibraryOptions = false
                        },
                    )
                }
                InkleafActionListItem(
                    "导出全部副本和图册",
                    {
                        showLibraryOptions = false
                        exportTree.launch(null)
                    },
                    supporting = "选择长期保存的文件夹，逐本导出为 CBZ",
                )
            }
        }
    }
    if (showGroupSheet) {
        ModalBottomSheet(
            onDismissRequest = { showGroupSheet = false },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            ShelfFilterSheetContent(
                checking = checking,
                autoCheck = autoCheck,
                onAutoCheck = viewModel::enableUpdates,
                onCheck = {
                    showGroupSheet = false
                    viewModel.checkUpdates()
                },
                groups = groups,
                selected = filter,
                onSourceSelect = viewModel::selectSource,
                onAllGroups = viewModel::selectAllGroups,
                onUngroupedToggle = viewModel::toggleUngrouped,
                onGroupToggle = viewModel::toggleGroup,
                onCreate = { showCreateGroupDialog = true },
                onRename = { pendingGroupRename = it },
                onDelete = { pendingGroupDelete = it },
            )
        }
    }

    directoryId?.let { id ->
        shelfState
            ?.library
            ?.find { it.comic.id == id }
            ?.let { entry ->
                ModalBottomSheet(
                    onDismissRequest = { directoryId = null },
                    sheetState = rememberExpandOnlySheetState(),
                ) {
                    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                        item { StandardSheetTitle(entry.title) }
                        lazyItems(entry.chapters, key = ChapterEntity::id) { chapter ->
                            if (chapter.isMissing || entry.comic.isMissing) {
                                InkleafInfoListItem(chapter.title, supporting = "文件暂不可用")
                            } else {
                                InkleafActionListItem(
                                    chapter.title,
                                    { openChapter(chapter) },
                                    supporting =
                                        when {
                                            chapter == entry.currentChapter ->
                                                "上次读到第 ${entry.comic.lastReadPage + 1} 页"
                                            chapter.isNew -> "新章节"
                                            chapter.pageCount > 0 -> "${chapter.pageCount} 页"
                                            else -> null
                                        },
                                )
                            }
                        }
                    }
                }
            }
    }

    pendingAction?.let { comic ->
        val entry = shelfState?.library?.find { it.comic.id == comic.id }
        var storage by remember(comic) { mutableStateOf("正在读取保存位置…") }
        LaunchedEffect(comic) { storage = viewModel.describeStorage(comic) }
        ModalBottomSheet(
            onDismissRequest = { pendingAction = null },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            ComicActionSheetContent(
                comic = comic,
                storage = storage,
                chapters = entry?.chapters.orEmpty().size,
                onDirectory = {
                    pendingAction = null
                    directoryId = comic.id
                },
                nextUpdate = entry?.nextUpdate,
                onReadChapter = ::openChapter,
                library = library,
                onShelf = {
                    pendingAction = null
                    viewModel.setOnShelf(comic, !comic.onShelf)
                },
                onCopy = {
                    pendingAction = null
                    viewModel.copyArchive(comic.id, comic.uri.toUri())
                },
                onReplace = {
                    pendingAction = null
                    replaceId = comic.id
                    restoreCopy = comic.sourceType == BookSourceType.IMPORTED_ARCHIVE
                    replacement.launch(LibraryScanner.COMIC_PICKER_MIME_TYPES)
                },
                onReconnect = {
                    pendingAction = null
                    reconnectId = comic.id
                    seriesTreePicker.launch(buildFolderPickerInitialUri(lastPickedFolder))
                },
                isAlbum = comic.sourceType == BookSourceType.CREATED_ALBUM,
                onEditAlbum = {
                    pendingAction = null
                    onEditAlbum(comic.id)
                },
                onShareAlbum = {
                    pendingAction = null
                    viewModel.shareAlbum(comic) { intent ->
                        try {
                            context.startActivity(intent)
                        } catch (_: ActivityNotFoundException) {
                            viewModel.showMessage("没有可用的分享应用")
                        }
                    }
                },
                onSaveAlbum = {
                    pendingAction = null
                    if (comic.sourceType == BookSourceType.IMPORTED_ARCHIVE) {
                        pendingSaveAlbumId = comic.id
                        pendingSaveAlbumTitle = comic.title
                        albumFileCreator.launch(fileNameForTitle(comic.title))
                    } else
                        viewModel.prepareAlbumFileName(comic) { fileName ->
                            pendingSaveAlbumId = comic.id
                            pendingSaveAlbumTitle = comic.title
                            albumFileCreator.launch(fileName)
                        }
                },
                onAssignGroup = {
                    pendingAction = null
                    pendingGroupAssignment = comic
                },
                onDelete = {
                    pendingAction = null
                    pendingDelete = comic
                },
            )
        }
    }

    pendingGroupAssignment?.let { comic ->
        ModalBottomSheet(
            onDismissRequest = { pendingGroupAssignment = null },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            AssignGroupSheetContent(
                selectedGroupId = comic.groupId,
                groups = groups,
                onSelect = { groupId ->
                    viewModel.setComicGroup(comic, groupId)
                    pendingGroupAssignment = null
                },
            )
        }
    }

    pendingOnlineAction?.let { entry ->
        ModalBottomSheet(
            onDismissRequest = { pendingOnlineAction = null },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            OnlineActionSheetContent(
                title = entry.title,
                onDetails = {
                    pendingOnlineAction = null
                    onOpenOnlineComic(entry.record)
                },
                onAssignGroup = {
                    pendingOnlineAction = null
                    pendingOnlineGroupAssignment = entry
                },
                onRemove = {
                    pendingOnlineAction = null
                    pendingOnlineDelete = entry.record
                },
            )
        }
    }

    pendingOnlineGroupAssignment?.let { entry ->
        ModalBottomSheet(
            onDismissRequest = { pendingOnlineGroupAssignment = null },
            sheetState = rememberExpandOnlySheetState(),
        ) {
            AssignGroupSheetContent(
                selectedGroupId = entry.groupId,
                groups = groups,
                onSelect = { groupId ->
                    viewModel.setOnlineComicGroup(entry.record, groupId)
                    pendingOnlineGroupAssignment = null
                },
            )
        }
    }

    if (showCreateGroupDialog) {
        GroupNameDialog(
            title = "新建分组",
            confirmLabel = "创建",
            existingNames = groups.orEmpty().map { it.group.name }.toSet(),
            onDismiss = { showCreateGroupDialog = false },
            onConfirm = {
                viewModel.createGroup(it)
                showCreateGroupDialog = false
            },
        )
    }

    pendingGroupRename?.let { item ->
        GroupNameDialog(
            title = "重命名分组",
            initialName = item.group.name,
            confirmLabel = "保存",
            existingNames =
                groups
                    .orEmpty()
                    .filter { it.group.id != item.group.id }
                    .map { it.group.name }
                    .toSet(),
            onDismiss = { pendingGroupRename = null },
            onConfirm = {
                viewModel.renameGroup(item.group.id, it)
                pendingGroupRename = null
            },
        )
    }

    pendingGroupDelete?.let { item ->
        ConfirmDialog(
            title = "删除分组",
            text = "删除「${item.group.name}」？\n\n" + "该分组内的 ${item.comicCount} 本漫画会变为未分组，漫画不会被移除。",
            confirmLabel = "删除",
            onConfirm = {
                viewModel.deleteGroup(item.group.id)
                pendingGroupDelete = null
            },
            onDismiss = { pendingGroupDelete = null },
        )
    }

    pendingDelete?.let { comic ->
        val isAlbum = comic.sourceType == BookSourceType.CREATED_ALBUM
        val isImported = comic.sourceType == BookSourceType.IMPORTED_ARCHIVE
        val rescanHint =
            when {
                isAlbum || isImported -> ""
                comic.sourceType == BookSourceType.PDF_SERIES -> "\n注意：移除后将停止同步该 PDF 章节目录。"
                else -> "\n移除后目录扫描不会自动恢复；再次手动添加可恢复。"
            }
        ConfirmDialog(
            title =
                when {
                    isAlbum -> "删除图册"
                    comic.inUserFolder -> "删除书库记录"
                    isImported -> "删除导入副本"
                    else -> "删除书库记录"
                },
            text =
                when {
                    isAlbum -> "删除《${comic.title}》？\n应用内复制的图片会被彻底删除，已导出的 CBZ 不受影响。"
                    comic.inUserFolder -> "移除《${comic.title}》？\n自选文件夹中的副本会保留。"
                    isImported -> "删除《${comic.title}》？\n应用内的漫画副本会被彻底删除，原分享文件不受影响。"
                    else -> "移除《${comic.title}》？\n原文件不会被删除。$rescanHint"
                } + "\n此操作也会删除该书的阅读进度和书签，无法撤销。",
            confirmLabel = "永久删除",
            onConfirm = {
                viewModel.deleteComic(comic)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    pendingOnlineDelete?.let { record ->
        val title = record.detail?.title ?: record.key.sourceId
        ConfirmDialog(
            title = "从书架移除",
            text = "移除《$title》？\n网站收藏、阅读进度、书签和历史记录仍会保留。",
            confirmLabel = "移除",
            onConfirm = {
                viewModel.removeOnlineComic(record)
                pendingOnlineDelete = null
            },
            onDismiss = { pendingOnlineDelete = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShelfFilterSheetContent(
    checking: Boolean,
    autoCheck: Boolean,
    onCheck: () -> Unit,
    onAutoCheck: (Boolean) -> Unit,
    groups: List<GroupWithCount>?,
    selected: ShelfFilter,
    onSourceSelect: (ShelfSourceFilter) -> Unit,
    onAllGroups: () -> Unit,
    onUngroupedToggle: () -> Unit,
    onGroupToggle: (Long) -> Unit,
    onCreate: () -> Unit,
    onRename: (GroupWithCount) -> Unit,
    onDelete: (GroupWithCount) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showGroupManagement by remember { mutableStateOf(false) }
    // 后注册的返回回调先执行：管理页先回到筛选，再交给抽屉自身的返回处理
    BackHandler(enabled = showGroupManagement) { showGroupManagement = false }

    if (showGroupManagement) {
        GroupManagementSheetContent(
            groups = groups.orEmpty(),
            onBack = { showGroupManagement = false },
            onCreate = onCreate,
            onRename = onRename,
            onDelete = onDelete,
            modifier = modifier,
        )
        return
    }

    SheetColumn(modifier = modifier, scrollable = true) {
        StandardSheetTitle("筛选书架")
        InkleafActionListItem(if (checking) "正在检查更新…" else "检查在线漫画更新", onCheck)
        InkleafInfoListItem(
            "自动检查更新",
            supporting = "打开应用时检查，间隔至少 6 小时",
            trailingContent = { Switch(checked = autoCheck, onCheckedChange = onAutoCheck) },
        )
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            SheetSectionLabel("来源")
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                ShelfSourceFilter.entries.forEachIndexed { index, source ->
                    SegmentedButton(
                        selected = selected.source == source,
                        onClick = { onSourceSelect(source) },
                        shape =
                            SegmentedButtonDefaults.itemShape(index, ShelfSourceFilter.entries.size),
                    ) {
                        Text(shelfSourceLabel(source))
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "分组",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { showGroupManagement = true },
                    modifier = Modifier.semantics { contentDescription = "管理分组" },
                ) {
                    Text("管理")
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ShelfFilterChip(
                    label = "全部分组",
                    selected = selected.group == ShelfGroupFilter.All,
                    onClick = onAllGroups,
                )
                ShelfFilterChip(
                    label = "未分组",
                    selected = selected.group == ShelfGroupFilter.Ungrouped,
                    onClick = onUngroupedToggle,
                )
                groups.orEmpty().forEach { item ->
                    ShelfFilterChip(
                        label = item.group.name,
                        selected = (selected.group as? ShelfGroupFilter.Group)?.id == item.group.id,
                        onClick = { onGroupToggle(item.group.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupManagementSheetContent(
    groups: List<GroupWithCount>,
    onBack: () -> Unit,
    onCreate: () -> Unit,
    onRename: (GroupWithCount) -> Unit,
    onDelete: (GroupWithCount) -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetColumn(modifier = modifier, scrollable = false) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回筛选")
            }
            Text(
                text = "管理分组",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        if (groups.isEmpty()) {
            Text(
                text = "还没有自定义分组。新建一个，把本地和在线漫画归到一起。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        } else {
            Text(
                text = "${groups.size} 个分组 · 点行尾 ⋮ 重命名或删除",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                lazyItems(groups, key = { it.group.id }) { item ->
                    GroupManagementRow(
                        item = item,
                        onRename = { onRename(item) },
                        onDelete = { onDelete(item) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
        InkleafActionListItem(
            headline = "新建分组",
            onClick = onCreate,
            leadingContent = {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
        )
    }
}

@Composable
private fun GroupManagementRow(
    item: GroupWithCount,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    InkleafInfoListItem(
        headline = item.group.name,
        supporting = if (item.comicCount == 0) "空分组" else "${item.comicCount} 本漫画",
        modifier = modifier,
        leadingContent = {
            Icon(
                painterResource(R.drawable.ic_folder),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "分组「${item.group.name}」的更多操作")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("删除分组", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        },
    )
}

@Composable
private fun ShelfFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon =
            if (selected) {
                {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                    )
                }
            } else {
                null
            },
        modifier = modifier.widthIn(max = 240.dp),
    )
}

@Composable
private fun OnlineActionSheetContent(
    title: String,
    onDetails: () -> Unit,
    onAssignGroup: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetColumn(modifier = modifier, scrollable = true) {
        StandardSheetTitle(title)
        InkleafActionListItem("详情与章节", onDetails)
        InkleafActionListItem(
            headline = "设置分组",
            onClick = onAssignGroup,
            leadingContent = {
                Icon(
                    painterResource(R.drawable.ic_folder),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
        )
        InkleafActionListItem(
            headline = "从书架移除",
            onClick = onRemove,
            leadingContent = {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
        )
    }
}

@Composable
private fun GroupFilterRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    InkleafChoiceListItem(
        headline = title,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
private fun ComicActionSheetContent(
    comic: ComicEntity,
    storage: String,
    chapters: Int,
    onDirectory: () -> Unit,
    nextUpdate: ChapterEntity?,
    onReadChapter: (ChapterEntity) -> Unit,
    library: Boolean,
    onShelf: () -> Unit,
    onCopy: () -> Unit,
    onReplace: () -> Unit,
    onReconnect: () -> Unit,
    isAlbum: Boolean,
    onEditAlbum: () -> Unit,
    onShareAlbum: () -> Unit,
    onSaveAlbum: () -> Unit,
    onAssignGroup: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetColumn(modifier = modifier, scrollable = true) {
        StandardSheetTitle(comic.title)
        Text(
            storage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (nextUpdate != null) {
            InkleafActionListItem(
                "阅读新章节",
                { onReadChapter(nextUpdate) },
                supporting = nextUpdate.title,
            )
        }
        if (chapters > 0 && !comic.isMissing) {
            InkleafActionListItem("章节目录 · $chapters 章", onDirectory)
        }
        InkleafActionListItem(
            if (comic.onShelf) "从书架移除" else "加入书架",
            onShelf,
            supporting =
                if (comic.onShelf) "保留文件、书库记录、进度和书签"
                else if (comic.appOwned) "使用已保存的漫画" else "使用原文件，不额外复制",
        )
        if (comic.sourceType == BookSourceType.EXTERNAL_ARCHIVE) {
            if (!comic.isMissing)
                InkleafActionListItem("转为独立副本", onCopy, supporting = "保存到设置中指定的位置，停止跟随原文件更新")
            InkleafActionListItem("重新选择原文件", onReplace, supporting = "选择同一本漫画，继续使用原文件，保留进度和书签")
        } else if (comic.sourceType == BookSourceType.PDF_SERIES) {
            InkleafActionListItem(
                "重新关联 PDF 文件夹",
                onReconnect,
                supporting = "选择原文件夹或搬移后的完整目录，保留进度和书签",
            )
        } else if (comic.sourceType == BookSourceType.IMPORTED_ARCHIVE) {
            if (comic.isMissing) {
                InkleafActionListItem(
                    "恢复独立副本",
                    onReplace,
                    supporting = "选择同一份 ZIP 或 CBZ，恢复到应用内。原位置的文件会保留。",
                )
                if (comic.inUserFolder) InkleafInfoListItem("也可以在设置中重新授权原文件夹，再下拉刷新书库。")
            } else InkleafActionListItem("导出独立副本", onSaveAlbum, supporting = "选择保存位置，卸载应用后仍可保留")
        }
        if (isAlbum) {
            InkleafActionListItem(
                headline = "编辑图册",
                onClick = onEditAlbum,
                leadingContent = {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
            )
            InkleafActionListItem(
                headline = "分享 CBZ",
                onClick = onShareAlbum,
                leadingContent = {
                    Icon(
                        painterResource(R.drawable.ic_share),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
            )
            InkleafActionListItem(
                headline = "保存为 CBZ 文件",
                onClick = onSaveAlbum,
                leadingContent = {
                    Icon(
                        painterResource(R.drawable.ic_download),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
            )
        }
        InkleafActionListItem(
            headline = "设置分组",
            onClick = onAssignGroup,
            leadingContent = {
                Icon(
                    painterResource(R.drawable.ic_folder),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
        )
        if (library)
            InkleafActionListItem(
                headline =
                    when {
                        isAlbum -> "永久删除图册"
                        comic.appOwned && !comic.inUserFolder -> "永久删除应用内副本"
                        else -> "删除书库记录"
                    },
                onClick = onDelete,
                leadingContent = {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                    )
                },
            )
    }
}

@Composable
private fun AssignGroupSheetContent(
    selectedGroupId: Long?,
    groups: List<GroupWithCount>?,
    onSelect: (Long?) -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetColumn(modifier = modifier, scrollable = true, selectable = true) {
        StandardSheetTitle("设置分组")
        GroupFilterRow(
            title = "未分组",
            selected = selectedGroupId == null,
            onClick = { onSelect(null) },
        )
        groups.orEmpty().forEach { item ->
            GroupFilterRow(
                title = item.group.name,
                selected = selectedGroupId == item.group.id,
                onClick = { onSelect(item.group.id) },
            )
        }
    }
}

@Composable
private fun GroupNameDialog(
    title: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    modifier: Modifier = Modifier,
    initialName: String = "",
    existingNames: Set<String> = emptySet(),
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    val trimmedName = name.trim()
    val error =
        when {
            trimmedName.isEmpty() -> "分组名不能为空"
            trimmedName in existingNames -> "分组已存在"
            else -> null
        }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            InkleafNameField(
                value = name,
                onValueChange = { name = it },
                label = "分组名",
                supporting = error?.takeIf { name.isNotEmpty() },
                isError = error != null && name.isNotEmpty(),
                singleLine = true,
                modifier = modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(trimmedName) }, enabled = error == null) {
                Text(confirmLabel)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * Empty shelf body. Library-empty (filter = all) offers one primary CTA into the shared add sheet;
 * filtered-empty only explains how to switch filters — imports stay on the top bar.
 */
@Composable
private fun ShelfNoMatches(title: String, action: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier.padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        TextButton(onClick = onClick) { Text(action) }
    }
}

@Composable
private fun ShelfEmptyState(
    filter: ShelfFilter,
    onChangeFilter: () -> Unit,
    onAddContent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLibraryEmpty = filter.isDefault
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // Same glyph as the bottom-nav shelf tab so empty state matches destination identity
        // (history / bookmark / favorite empties do the same with their tab icons).
        Icon(
            imageVector = Icons.Filled.Home,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(16.dp))
        if (isLibraryEmpty) {
            Text(
                text = "还没有漫画",
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "打开漫画文件，或从本地书库和发现中挑选想读的漫画。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(16.dp))
            // Progressive disclosure: empty state elevates add; later it lives as a top-bar icon.
            Button(onClick = onAddContent) { Text("添加漫画") }
        } else {
            Text(
                text = shelfEmptyTitle(filter),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onChangeFilter) { Text("调整筛选") }
        }
    }
}

/** Pinned under the top app bar: shows the active filter and opens the filter sheet. */
@Composable
private fun ShelfFilterBar(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            Icons.Filled.ArrowDropDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 添加入口的 sheet 内容：三个动作行。sheet 行的宽度优势用来放说明文字—— 把"目录 = 长期同步的库 / PDF 目录 = 单本多章 / 单本 = 一次性导入"的本质差异讲清楚
 */
@Composable
private fun AddSheetContent(
    onCreateAlbum: () -> Unit,
    onAddFolder: () -> Unit,
    onAddSeriesFolder: () -> Unit,
    onAddFile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetColumn(modifier = modifier, scrollable = true) {
        var choosingFolder by rememberSaveable { mutableStateOf(false) }
        StandardSheetTitle(if (choosingFolder) "关联漫画文件夹" else "添加漫画")
        if (choosingFolder) {
            InkleafActionListItem("每个压缩包是一本漫画", onAddFolder, supporting = "同步 ZIP 和 CBZ 文件到本地书库")
            InkleafActionListItem("每个 PDF 是一章", onAddSeriesFolder, supporting = "合并为一本漫画，包含子文件夹")
            return@SheetColumn
        }
        InkleafActionListItem(
            headline = "打开漫画文件",
            supporting = "从最近使用、下载内容或其他应用中选择 ZIP、CBZ，可多选",
            onClick = onAddFile,
            leadingContent = {
                Icon(
                    painterResource(R.drawable.ic_file),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
        )
        InkleafActionListItem(
            headline = "关联漫画文件夹",
            supporting = "在本地书库中同步原文件，不额外保存副本",
            onClick = { choosingFolder = true },
            leadingContent = {
                Icon(
                    painterResource(R.drawable.ic_folder),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
        )
        InkleafActionListItem(
            headline = "制作图册",
            supporting = "选择图片、调整顺序并制作成可分享的 CBZ",
            onClick = onCreateAlbum,
            leadingContent = {
                Icon(
                    painterResource(R.drawable.ic_image),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
        )
        InkleafInfoListItem(
            headline = "找不到刚下载的漫画？",
            supporting = "回到下载它的应用，点「分享」或「打开方式」，再选 Inkleaf。",
        )
    }
}

/** 排版抽屉内容：三组单选（列数 / 封面比例 / 封面填充） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LayoutSheetContent(
    settings: ShelfLayoutSettings,
    onColumnsChange: (GridColumnsMode) -> Unit,
    onAspectChange: (CoverAspect) -> Unit,
    onCropChange: (CoverCrop) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
    ) {
        Text(text = "书架排版", style = MaterialTheme.typography.titleLarge)

        SheetSectionLabel("列数")
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            GridColumnsMode.entries.forEachIndexed { index, mode ->
                SegmentedButton(
                    selected = settings.columns == mode,
                    onClick = { onColumnsChange(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index, GridColumnsMode.entries.size),
                ) {
                    Text(mode.fixedCount?.toString() ?: "自适应")
                }
            }
        }

        SheetSectionLabel("封面比例")
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            CoverAspect.entries.forEachIndexed { index, aspect ->
                SegmentedButton(
                    selected = settings.aspect == aspect,
                    onClick = { onAspectChange(aspect) },
                    shape = SegmentedButtonDefaults.itemShape(index, CoverAspect.entries.size),
                ) {
                    Text(
                        when (aspect) {
                            CoverAspect.STANDARD -> "2:3 标准"
                            CoverAspect.BOOK -> "3:4 图书"
                            CoverAspect.SQUARE -> "1:1 方形"
                        }
                    )
                }
            }
        }

        SheetSectionLabel("封面填充")
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            CoverCrop.entries.forEachIndexed { index, crop ->
                SegmentedButton(
                    selected = settings.crop == crop,
                    onClick = { onCropChange(crop) },
                    shape = SegmentedButtonDefaults.itemShape(index, CoverCrop.entries.size),
                ) {
                    Text(
                        when (crop) {
                            CoverCrop.CROP -> "裁剪填充"
                            CoverCrop.TOP_CROP -> "顶部裁剪"
                            CoverCrop.CONTAIN -> "完整显示"
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ComicCard(
    library: Boolean,
    comic: ComicEntity,
    progress: ShelfProgress?,
    missingPosition: Boolean,
    newChapterCount: Int,
    nextUpdate: ChapterEntity?,
    aspect: Float,
    crop: CoverCrop,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentAlpha = if (comic.isMissing) 0.45f else 1f

    Column(
        modifier =
            modifier
                .clip(RoundedCornerShape(8.dp))
                .combinedClickable(
                    onClick = onClick,
                    onLongClickLabel =
                        if (comic.sourceType == BookSourceType.CREATED_ALBUM) {
                            "打开图册操作"
                        } else {
                            "打开漫画操作"
                        },
                    onLongClick = onLongClick,
                )
    ) {
        Box(
            modifier =
                Modifier.fillMaxWidth()
                    .aspectRatio(aspect)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(
                modifier = Modifier.fillMaxSize().alpha(contentAlpha),
                contentAlignment = Alignment.Center,
            ) {
                // exists() 是磁盘 IO，不能在每次重组都跑——以 comic 行为 key
                // 缓存判定结果：该行任何字段变化（进度更新、封面回填）都会
                // 触发重查，封面"长出来"的刷新链路不受影响
                val coverFile =
                    remember(comic) { comic.coverPath?.let(::File)?.takeIf { it.exists() } }
                if (coverFile != null) {
                    AsyncImage(
                        model = coverFile,
                        contentDescription = comic.title,
                        // 填充方式是纯显示期行为：换设置不需要重新生成封面文件
                        contentScale =
                            when (crop) {
                                CoverCrop.CONTAIN -> ContentScale.Fit
                                else -> ContentScale.Crop
                            },
                        alignment =
                            when (crop) {
                                CoverCrop.TOP_CROP -> Alignment.TopCenter
                                else -> Alignment.Center
                            },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = comic.title.take(1),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (comic.isMissing) {
                Text(
                    text = "已失效",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier =
                        Modifier.align(Alignment.TopEnd)
                            .padding(4.dp)
                            .background(
                                MaterialTheme.colorScheme.errorContainer,
                                RoundedCornerShape(4.dp),
                            )
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = comic.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.alpha(contentAlpha),
        )
        Text(
            text =
                if (library) {
                    (if (comic.onShelf) "已在书架 · " else "") +
                        when {
                            comic.inUserFolder -> "自选文件夹"
                            comic.appOwned -> "应用内保存"
                            else -> "原文件"
                        }
                } else if (missingPosition) {
                    "上次阅读的章节暂不可用"
                } else if (comic.sourceType == BookSourceType.PDF_SERIES && comic.lastReadAt > 0) {
                    "第 ${comic.lastReadChapterIndex + 1} 章 · 第 ${comic.lastReadPage + 1} 页"
                } else if (progress != null) {
                    "${progress.currentPage} / ${progress.totalPages}"
                } else if (comic.lastReadAt > 0) {
                    "第 ${comic.lastReadChapterIndex + 1} 章 · 第 ${comic.lastReadPage + 1} 页"
                } else {
                    "未读"
                },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alpha(contentAlpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (newChapterCount > 0 && !comic.isMissing) UpdateLabel(newChapterCount, nextUpdate?.title)
    }
}

@Composable
private fun UpdateLabel(count: Int, title: String?) {
    Text(
        listOfNotNull("新增 $count 章", title?.takeIf { it.isNotBlank() }).joinToString(" · "),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 在线追读卡片的视觉与本地 ComicCard 保持一致：封面 + 标题 + 来源名 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OnlineBookmarkedCard(
    record: OnlineComicRecord,
    aspect: Float,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = record.detail?.title ?: record.key.sourceId
    val coverUrl = record.detail?.cover?.url

    Column(
        modifier =
            modifier
                .clip(RoundedCornerShape(8.dp))
                .combinedClickable(
                    onClick = onClick,
                    onLongClickLabel = "打开在线漫画操作",
                    onLongClick = onLongClick,
                )
    ) {
        Box(
            modifier =
                Modifier.fillMaxWidth()
                    .aspectRatio(aspect)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (coverUrl != null) {
                AsyncImage(
                    model = coverUrl,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = title.take(1),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = onlineProgressLabel(record) ?: "未读",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!record.availability.canOpenReader()) {
            Text(
                record.availability.displayLabel(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (record.newChapterIds.isNotEmpty()) {
            val next =
                record.chapters.nextOnlineUpdate(record.position?.chapterId, record.newChapterIds)
            UpdateLabel(record.newChapterIds.size, next?.title)
        }
    }
}

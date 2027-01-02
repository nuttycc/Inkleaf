package com.exio.inkleaf.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.plugin.ComicSummary
import com.exio.inkleaf.plugin.FavoritePreferences
import com.exio.inkleaf.plugin.OnlineContentRevision
import com.exio.inkleaf.plugin.PluginActionKind
import com.exio.inkleaf.plugin.PluginErrorCode
import com.exio.inkleaf.plugin.PluginFilterOption
import com.exio.inkleaf.plugin.PluginRpcException
import com.exio.inkleaf.plugin.PluginSessionState
import com.exio.inkleaf.plugin.folders
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val allFavorites = PluginFilterOption("", "全部")

private class WebsiteFavoritesModel(private val app: InkleafApplication, private val id: String) :
    ViewModel() {
    private val repository = app.websiteFavorites
    private val shelfRetries = MutableStateFlow(0)
    private var job: Job? = null
    private var pageGeneration: Long? = null
    private var cursor by mutableStateOf<String?>(null)
    var account by mutableStateOf<PluginSessionState?>(null)
    var preferences by mutableStateOf(FavoritePreferences())
    var folders by mutableStateOf(emptyList<PluginFilterOption>())
    var folder by mutableStateOf(allFavorites)
    var folderReady by mutableStateOf(false)
    var comics by mutableStateOf(emptyList<ComicSummary>())
    var onShelf by mutableStateOf(emptySet<String>())
    var shelfReadFailed by mutableStateOf(false)
    var selection by mutableStateOf(emptySet<String>())
    var busy by mutableStateOf(false)
    var canChooseDefault by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var syncWarning by mutableStateOf<String?>(null)
    var pageError by mutableStateOf(false)
    var authRequired by mutableStateOf(false)
    val hasMore
        get() = cursor != null

    init {
        viewModelScope.launch {
            app.sourceSessionHint.observe(id).distinctUntilChanged().collect { next ->
                job?.cancel()
                account = next
                preferences = FavoritePreferences()
                folders = emptyList()
                folder = allFavorites
                pageGeneration = null
                folderReady = false
                canChooseDefault = false
                comics = emptyList()
                selection = emptySet()
                message = null
                error = null
                syncWarning = null
                pageError = false
                authRequired = false
                busy = false
                cursor = null
                if (next.signedIn) load(allFavorites)
            }
        }
        viewModelScope.launch {
            val revisions = app.onlineContentRepository.followChanges(id)
            combine(revisions, shelfRetries) { revision, _ -> revision }
                .collectLatest { readShelf(it) }
        }
    }

    fun retryShelfRead() {
        shelfRetries.value++
    }

    private suspend fun readShelf(revision: OnlineContentRevision) {
        if (!revision.isCurrent) return
        val shelf = app.onlineContentRepository
        val bookmarks =
            try {
                withContext(Dispatchers.IO) {
                    shelf.listBookmarked()
                        .filter { it.key.pluginId == id }
                        .mapTo(mutableSetOf()) { it.key.sourceId }
                }
            } catch (_: IOException) {
                // Keep the last known membership until a retry or the next shelf change.
                currentCoroutineContext().ensureActive()
                if (revision.isCurrent) shelfReadFailed = true
                return
            }
        currentCoroutineContext().ensureActive()
        if (!revision.isCurrent) return
        onShelf = bookmarks
        shelfReadFailed = false
        selection -= onShelf
    }

    private fun perform(
        appending: Boolean = false,
        block: suspend (PluginSessionState) -> Unit,
    ) {
        val session = account ?: return
        if (busy || !session.signedIn) return
        busy = true
        error = null
        pageError = false
        authRequired = false
        val operation =
            viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    block(session)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A failed IO operation can still resume after the account collector cancels it.
                    ensureActive()
                    if (session != account) return@launch
                    authRequired =
                        (e as? PluginRpcException)?.error?.code == PluginErrorCode.AUTH_REQUIRED
                    pageError = appending && !authRequired
                    if (authRequired) {
                        folderReady = false
                        comics = emptyList()
                        selection = emptySet()
                        cursor = null
                    }
                    error =
                        if (authRequired) "网站登录已失效，请重新登录"
                        else if (e is IllegalStateException) e.message ?: "收藏夹已变更"
                        else e.toContentLoadError().message
                } finally {
                    if (session == account) {
                        busy = false
                        // A resume during a page load, import or sync must not lose the refresh.
                        if (isActive) refreshIfInvalidated()
                    }
                }
            }
        // Finishing inline may start a replacement load. Register this operation first.
        job = operation
        operation.start()
    }

    fun refreshIfInvalidated() {
        // A favorite action in details invalidates the source's pages, including our cursor.
        val generation = pageGeneration ?: return
        if (!busy && generation != app.pluginBrowseRepository.cacheGeneration(id)) load(folder)
    }

    fun load(target: PluginFilterOption, append: Boolean = false) =
        perform(
            appending = append,
            block = { session ->
                val generation = app.pluginBrowseRepository.cacheGeneration(id)
                if (append && generation != pageGeneration) return@perform
                if (!append) {
                    // Only keep a snapshot while refreshing the same, still-valid folder.
                    if (folder.id != target.id || pageGeneration != generation) {
                        comics = emptyList()
                        selection = emptySet()
                    }
                    folder = target
                    pageGeneration = generation
                    folderReady = false
                    cursor = null
                    preferences = repository.preferences(id, session)
                    canChooseDefault =
                        app.pluginCatalog.describe(id).actions.any {
                            it.enabled &&
                                it.kind == PluginActionKind.FAVORITE &&
                                !it.destructive &&
                                it.optionTitle != null
                        }
                }
                // The cursor and the response both belong to the generation that started the request.
                val page = repository.page(id, session, target.id, cursor)
                currentCoroutineContext().ensureActive()
                if (generation != app.pluginBrowseRepository.cacheGeneration(id)) return@perform
                if (!append) {
                    // The source's aggregate folder is a browse filter, never a write target.
                    folders =
                        listOf(allFavorites) +
                            page.folders.filterNot { it.id == "0" || it.id.isEmpty() }
                    val current = folders.firstOrNull { it.id == target.id }
                    if (current == null) {
                        folder = allFavorites
                        comics = emptyList()
                        selection = emptySet()
                        error("收藏夹已失效，请刷新全部收藏或选择其他收藏夹")
                    }
                    folder = current
                    folderReady = true
                } else if (target.id.isNotEmpty() && page.folders.isNotEmpty()) {
                    check(page.folders.any { it.id == target.id }) { "收藏夹已变更，请刷新" }
                }
                check(cursor == null || page.nextCursor != cursor) { "网站没有返回下一页" }
                cursor = page.nextCursor
                comics = (if (append) comics + page.items else page.items).distinctBy { it.sourceId }
                if (!append) selection = selection.intersect(comics.map { it.sourceId }.toSet())
            },
        )

    fun chooseDefault() = perform { session ->
        repository.edit(id, session) { it.copy(defaultFolder = folder) }
        preferences = repository.preferences(id, session)
        message = "已设为默认收藏夹"
    }

    fun subscribe(folderId: String, enabled: Boolean) = perform { session ->
        repository.subscribe(id, session, folderId, enabled)
        preferences = repository.preferences(id, session)
        syncWarning = null
        message = if (enabled) "已记录现有收藏，仅自动加入之后新增的漫画" else "已停止自动导入，书架不变"
    }

    fun sync() = perform { session ->
        syncWarning = null
        val result = repository.sync(id, session, manual = true)
        preferences = repository.preferences(id, session)
        if (result.failedFolders.isEmpty()) {
            message = "已检查订阅，新增 ${result.added} 本"
        } else {
            val failed = result.failedFolders
            val first = folders.firstOrNull { it.id == failed.first() }
            val label =
                if (failed.size == 1 && first != null) "「${first.title}」" else "${failed.size} 个收藏夹"
            syncWarning = "已新增 ${result.added} 本，${label}未能检查。可重试或停止订阅失效的收藏夹。"
        }
    }

    fun add(all: Boolean) = perform { session ->
        val requested =
            if (all) repository.wholeFolder(id, session, folder.id)
            else comics.filter { it.sourceId in selection }
        val added = repository.addToShelf(id, session, requested)
        selection = emptySet()
        message = "已加入 $added 本，跳过 ${requested.size - added} 本已有漫画"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WebsiteFavoritesScreen(
    pluginId: String,
    onBack: () -> Unit,
    onAccount: () -> Unit,
    onOpen: (ComicSummary) -> Unit,
) {
    val app = LocalContext.current.applicationContext as InkleafApplication
    val model: WebsiteFavoritesModel =
        viewModel(key = pluginId) { WebsiteFavoritesModel(app, pluginId) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refreshIfInvalidated() }
    val messages = remember { SnackbarHostState() }
    val session = model.account
    var confirmAll by remember(session, model.folder) { mutableStateOf(false) }
    SnackbarMessageEffect(model.message, messages) { model.message = null }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("网站收藏") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                },
                actions = {
                    if (session?.signedIn == true) {
                        if (model.folderReady && model.selection.isNotEmpty())
                            TextButton(onClick = { model.add(false) }, enabled = !model.busy) {
                                Text("加入书架 (${model.selection.size})")
                            }
                        else
                            TextButton(
                                onClick = { model.load(model.folder) },
                                enabled = !model.busy,
                            ) {
                                Text("刷新")
                            }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(messages) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            if (model.busy || session == null)
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (session == null) return@LazyColumn
            if (!session.signedIn) {
                item {
                    InkleafActionListItem(
                        accountStatusText(session),
                        onAccount,
                        supporting = "登录后查看网站收藏，本机书架不受影响。",
                        trailingContent = { ForwardIcon() },
                    )
                }
                return@LazyColumn
            }
            item { SheetSectionLabel(session.account ?: pluginId) }
            if (model.shelfReadFailed)
                item {
                    InkleafActionListItem(
                        "重新读取书架",
                        model::retryShelfRead,
                        supporting = "暂时无法读取书架，漫画的书架状态可能不准确。",
                    )
                }
            if (model.folders.size > 1)
                item {
                    LazyRow(
                        Modifier.padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(model.folders, key = { it.id }) { folder ->
                            FilterChip(
                                selected = folder.id == model.folder.id,
                                enabled = !model.busy,
                                onClick = { model.load(folder) },
                                label = { Text(folder.title) },
                            )
                        }
                    }
                }
            if (session.account != null) {
                if (model.folderReady && model.folder.id.isNotEmpty() && model.canChooseDefault)
                    item {
                        val chosen = model.preferences.defaultFolder?.id == model.folder.id
                        TextButton(
                            enabled = !model.busy && !chosen,
                            onClick = model::chooseDefault,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Text(if (chosen) "默认收藏夹" else "设为默认收藏夹")
                        }
                    }
                if (model.folderReady)
                    item {
                        InkleafInfoListItem(
                            "自动加入「${model.folder.title}」的新增漫画",
                            supporting = "回到应用时检查，间隔 6 小时。已有收藏和网站删除操作不会影响书架。",
                            trailingContent = {
                                Switch(
                                    checked = model.folder.id in model.preferences.subscriptions,
                                    enabled = !model.busy,
                                    onCheckedChange = { model.subscribe(model.folder.id, it) },
                                )
                            },
                        )
                    }
                model.syncWarning?.let { warning -> item { InkleafInfoListItem(warning) } }
                if (model.preferences.subscriptions.isNotEmpty())
                    item {
                        TextButton(
                            onClick = model::sync,
                            enabled = !model.busy,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Text(if (model.syncWarning == null) "立即检查新增收藏" else "重新检查订阅")
                        }
                    }
                if (model.folders.isNotEmpty())
                    model.preferences.subscriptions.keys
                        .filterNot { id -> model.folders.any { it.id == id } }
                        .forEach { id ->
                            item {
                                TextButton(
                                    onClick = { model.subscribe(id, false) },
                                    enabled = !model.busy,
                                ) {
                                    Text("停止订阅失效的收藏夹 $id")
                                }
                            }
                        }
            }
            if (model.authRequired) {
                item {
                    InkleafActionListItem(
                        "重新登录",
                        onAccount,
                        supporting = model.error ?: "网站登录已失效，请重新登录。",
                        trailingContent = { ForwardIcon() },
                    )
                }
            } else if (!model.pageError) {
                model.error?.let { error ->
                    item {
                        InkleafActionListItem(
                            "刷新网站收藏",
                            { model.load(model.folder) },
                            supporting = error,
                            enabled = !model.busy,
                        )
                    }
                }
            }
            if (model.comics.isEmpty() && !model.busy && model.error == null)
                item { InkleafInfoListItem("这个收藏夹还没有漫画") }
            if (model.folderReady && model.comics.isNotEmpty())
                item {
                    TextButton(
                        onClick = { confirmAll = true },
                        enabled = !model.busy,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    ) {
                        Text("将「${model.folder.title}」全部加入书架")
                    }
                }
            items(model.comics, key = { it.sourceId }) { comic ->
                val id = comic.sourceId
                InkleafActionListItem(
                    comic.title,
                    { onOpen(comic) },
                    supporting = comic.subtitle,
                    enabled = !model.busy,
                    leadingContent = { ComicCover(comic.cover, Modifier.size(46.dp, 64.dp)) },
                    trailingContent = {
                        if (id in model.onShelf) Text("已在书架")
                        else
                            Checkbox(
                                checked = id in model.selection,
                                enabled = model.folderReady && !model.busy,
                                onCheckedChange = { checked ->
                                    model.selection =
                                        if (checked) model.selection + id else model.selection - id
                                },
                            )
                    },
                )
            }
            if (model.pageError) {
                item {
                    InkleafActionListItem(
                        "重试加载更多",
                        { model.load(model.folder, append = true) },
                        supporting = model.error,
                        enabled = !model.busy,
                    )
                }
            } else if (model.hasMore)
                item {
                    Button(
                        onClick = { model.load(model.folder, append = true) },
                        enabled = !model.busy,
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    ) {
                        Text("加载更多")
                    }
                }
        }
    }
    if (confirmAll && model.folderReady && !model.busy)
        ConfirmDialog(
            "全部加入书架",
            "将读取「${model.folder.title}」的所有分页，跳过已有漫画。不会更改网站收藏。",
            "加入书架",
            {
                confirmAll = false
                model.add(true)
            },
            { confirmAll = false },
        )
}

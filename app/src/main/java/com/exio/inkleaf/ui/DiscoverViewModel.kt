package com.exio.inkleaf.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.data.DiscoverLayoutMode
import com.exio.inkleaf.data.DiscoverLayoutSettings
import com.exio.inkleaf.data.DiscoverSettingsRepository
import com.exio.inkleaf.data.GridColumnsMode
import com.exio.inkleaf.plugin.ComicSummary
import com.exio.inkleaf.plugin.InstalledPlugin
import com.exio.inkleaf.plugin.PluginBrowseCacheKey
import com.exio.inkleaf.plugin.PluginBrowseRequest
import com.exio.inkleaf.plugin.PluginFeedDescriptor
import com.exio.inkleaf.plugin.PluginSearchRequest
import com.exio.inkleaf.plugin.PluginSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Navigation-scoped state holder for the comic discovery surface. Retains browse and search state
 * across the discover surface and bottom-tab navigation.
 */
class DiscoverViewModel(app: Application) : AndroidViewModel(app) {
    /** 浏览与搜索共用这一屏：搜索是覆盖在浏览之上的临时态，退出即回到原来的内容流。 */
    enum class Mode {
        BROWSE,
        SEARCH,
    }
    data class Feed(
        val pluginId: String,
        val pluginName: String,
        val pluginVersion: String,
        val descriptor: PluginFeedDescriptor,
    ) {
        val key: String = "$pluginId:${descriptor.id}"
    }

    private data class FeedLoadResult(
        val feeds: List<Feed>,
        val error: String? = null,
    )

    private val settingsRepo = DiscoverSettingsRepository(app)
    private val application = getApplication<InkleafApplication>()
    private val pluginManager = application.pluginManager
    private val catalog = application.pluginCatalog
    private val browse =
        BrowseSessions(
            scope = viewModelScope,
            source =
                object : BrowseSource {
                    override fun cacheGeneration(pluginId: String) =
                        application.pluginBrowseRepository.cacheGeneration(pluginId)

                    override fun isFresh(fetchedAtMs: Long) =
                        application.pluginBrowseRepository.isFresh(fetchedAtMs)

                    override suspend fun readFirstPage(key: PluginBrowseCacheKey) =
                        application.pluginBrowseRepository.readFirstPage(key)

                    override suspend fun refreshFirstPage(
                        key: PluginBrowseCacheKey,
                        request: PluginBrowseRequest,
                        expectedRevision: String?,
                        force: Boolean,
                    ) =
                        application.pluginBrowseRepository.refreshFirstPage(
                            key = key,
                            request = request,
                            expectedRevision = expectedRevision,
                            force = force,
                        )

                    override suspend fun loadPage(
                        pluginId: String,
                        request: PluginBrowseRequest,
                    ) = application.pluginBrowseRepository.loadPage(pluginId, request)
                },
        )

    private val _mode = MutableStateFlow(Mode.BROWSE)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    /** 排版设置。initial 给默认构造对象：DataStore 首次发射前网格就有合法参数，不会闪变 */
    val layoutSettings: StateFlow<DiscoverLayoutSettings> =
        settingsRepo.settings.stateIn(
            viewModelScope,
            SharingStarted.Lazily,
            DiscoverLayoutSettings(),
        )

    /** 下拉刷新指示器专用，与 isBrowsing 刻意分开：isBrowsing 在翻下一页时同样为 true， 共用一个标志会让触底加载把顶部的刷新圈也转起来。 */
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _installedPlugins = MutableStateFlow<List<InstalledPlugin>>(emptyList())
    val installedPlugins: StateFlow<List<InstalledPlugin>> = _installedPlugins.asStateFlow()

    private val _feeds = MutableStateFlow<List<Feed>>(emptyList())
    val feeds: StateFlow<List<Feed>> = _feeds.asStateFlow()

    /** 各源分类 chips 的自定义顺序：pluginId -> 有序 feed key 列表。初始值来自 DataStore。 */
    private val _feedOrder = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val feedOrder: StateFlow<Map<String, List<String>>> = _feedOrder.asStateFlow()

    init {
        // 只读一次：此后顺序的变更都经由 moveFeed 同步写入内存并异步落盘，
        // 持续订阅反而会在用户拖动与 DataStore 发射之间产生覆盖竞态
        viewModelScope.launch {
            _feedOrder.value = settingsRepo.feedOrder.first()
        }
    }

    private val _isLoadingFeeds = MutableStateFlow(false)
    val isLoadingFeeds: StateFlow<Boolean> = _isLoadingFeeds.asStateFlow()

    private val _feedLoadError = MutableStateFlow<String?>(null)
    val feedLoadError: StateFlow<String?> = _feedLoadError.asStateFlow()

    private val _selectedFeedKey = MutableStateFlow<String?>(null)
    val selectedFeedKey: StateFlow<String?> = _selectedFeedKey.asStateFlow()

    private val _browseFilters = MutableStateFlow<Map<String, String>>(emptyMap())
    val browseFilters: StateFlow<Map<String, String>> = _browseFilters.asStateFlow()

    /** Filters the loaded page introduced, such as an account's favorite folders. */
    private val _pageFilters = MutableStateFlow<List<BrowsePageFilter>>(emptyList())
    internal val pageFilters: StateFlow<List<BrowsePageFilter>> = _pageFilters.asStateFlow()

    private val _browseItems = MutableStateFlow<List<ComicSummary>>(emptyList())
    val browseItems: StateFlow<List<ComicSummary>> = _browseItems.asStateFlow()

    private val _browseNextCursor = MutableStateFlow<String?>(null)
    val browseNextCursor: StateFlow<String?> = _browseNextCursor.asStateFlow()

    private val _isBrowsing = MutableStateFlow(false)
    val isBrowsing: StateFlow<Boolean> = _isBrowsing.asStateFlow()

    private val _browseError = MutableStateFlow<String?>(null)
    val browseError: StateFlow<String?> = _browseError.asStateFlow()

    private val _browseErrorCode = MutableStateFlow<String?>(null)
    val browseErrorCode: StateFlow<String?> = _browseErrorCode.asStateFlow()

    private val _browseReady = MutableStateFlow(false)
    val browseReady: StateFlow<Boolean> = _browseReady.asStateFlow()

    private val _browseFirstPageCommitRevision = MutableStateFlow(0L)
    val browseFirstPageCommitRevision: StateFlow<Long> =
        _browseFirstPageCommitRevision.asStateFlow()

    init {
        viewModelScope.launch {
            browse.state.collect { state ->
                _browseFilters.value = state.filters
                _pageFilters.value = state.pageFilters
                _browseItems.value = state.items
                _browseNextCursor.value = state.nextCursor
                _isBrowsing.value = state.isBrowsing
                _browseError.value = state.error
                _browseErrorCode.value = state.errorCode
                _browseReady.value = state.ready
                _browseFirstPageCommitRevision.value = state.firstPageCommitRevision
            }
        }
    }

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _selectedPluginIds = MutableStateFlow<Set<String>?>(null)
    val selectedPluginIds: StateFlow<Set<String>?> = _selectedPluginIds.asStateFlow()

    private val _results = MutableStateFlow<List<PluginSearchResult>>(emptyList())
    val results: StateFlow<List<PluginSearchResult>> = _results.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _searchReady = MutableStateFlow(true)
    val searchReady: StateFlow<Boolean> = _searchReady.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private var loadedFeedSignature: List<String>? = null
    private var installedLoadJob: Job? = null
    private var feedLoadJob: Job? = null
    private var searchJob: Job? = null
    private var installedLoadGeneration = 0L
    private var feedLoadGeneration = 0L
    private var loadedSearchSignature: List<String>? = null
    private val searchRequestGate = DiscoverSearchRequestGate()

    fun scrollAnchor(contextKey: DiscoverScrollContextKey): DiscoverScrollAnchor? =
        browse.scrollAnchor(contextKey)

    fun updateScrollAnchor(
        contextKey: DiscoverScrollContextKey,
        anchor: DiscoverScrollAnchor,
    ) {
        browse.updateScrollAnchor(contextKey, anchor)
    }

    fun enterSearch() {
        _mode.value = Mode.SEARCH
    }

    /** 退出搜索一并清空查询词与结果：顶栏变回源名后，搜索态在界面上再无任何可见承载， 留着它就成了用户看不见却仍会影响下一次搜索的隐藏状态。 */
    fun exitSearch() {
        _mode.value = Mode.BROWSE
        updateQuery("")
        browse.ensureFresh()
    }

    /** 切换当前源：落到该源自定义排序后的第一个内容流上 */
    fun selectSource(pluginId: String) {
        val target =
            applyUserOrderToFeeds(
                feeds = _feeds.value.filter { it.pluginId == pluginId },
                userOrder = _feedOrder.value,
            ).firstOrNull() ?: return
        selectFeed(target.key)
    }

    fun setLayout(value: DiscoverLayoutMode) {
        viewModelScope.launch { settingsRepo.setLayout(value) }
    }

    fun setColumns(value: GridColumnsMode) {
        viewModelScope.launch { settingsRepo.setColumns(value) }
    }

    /** 下拉刷新的统一入口：刷新用户此刻真正在看的东西 */
    fun refresh() {
        when (_mode.value) {
            Mode.BROWSE -> {
                if (!browse.hasTarget) return
                _isRefreshing.value = true
                val job = browse.refresh(force = true)
                if (job == null) {
                    _isRefreshing.value = false
                } else {
                    job.invokeOnCompletion { _isRefreshing.value = false }
                }
            }
            Mode.SEARCH -> {
                if (_query.value.isBlank()) return
                _isRefreshing.value = true
                performSearch()
            }
        }
    }

    /** 重新发现各源的内容流（例如插件版本变化后）：忽略内容流签名缓存强制重载。 */
    fun reloadFeeds() {
        loadFeeds(force = true)
    }

    /**
     * Reloads the installed source set and reconciles everything derived from it: the pending
     * search selection, the browse feeds, and — when usable sources or versions change during a
     * search — the results. Safe to call on every entry; unchanged sources cost one metadata read.
     */
    fun refreshSources() {
        val generation = ++installedLoadGeneration
        installedLoadJob?.cancel()
        installedLoadJob = viewModelScope.launch {
            val plugins =
                try {
                    withContext(Dispatchers.IO) { pluginManager.installed() }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    // Preserve the last usable list during a transient metadata read failure.
                    null
                }
            if (generation != installedLoadGeneration) return@launch
            if (plugins != null) {
                _installedPlugins.value = plugins
                retainAvailablePluginSelections(
                    DiscoverSources.usable(plugins).mapTo(linkedSetOf()) { it.state.pluginId }
                )
                val signature = DiscoverSources.searchSignature(plugins)
                if (
                    loadedSearchSignature != null &&
                        loadedSearchSignature != signature &&
                        _mode.value == Mode.SEARCH &&
                        _query.value.isNotBlank()
                ) {
                    performSearch()
                }
                loadedSearchSignature = signature
            }
            loadFeeds()
        }
    }

    /**
     * Loads feed descriptors from browsable sources and selects the first feed in user order.
     * Reuses an unchanged source signature unless [force] is true; superseded loads cannot publish.
     */
    fun loadFeeds(
        force: Boolean = false,
    ) {
        val browsable = DiscoverSources.browsable(_installedPlugins.value)
        val signature = DiscoverSources.browseSignature(_installedPlugins.value)
        if (!force && loadedFeedSignature == signature) {
            if (_mode.value == Mode.BROWSE) browse.ensureFresh()
            return
        }

        val generation = ++feedLoadGeneration
        feedLoadJob?.cancel()
        feedLoadJob = viewModelScope.launch {
            _isLoadingFeeds.value = true
            _feedLoadError.value = null
            try {
                val previousSelected = selectedFeed()
                val loadResults = coroutineScope {
                    browsable
                        .map { plugin ->
                            async {
                                try {
                                    FeedLoadResult(
                                        feeds =
                                            catalog
                                                .describeCached(
                                                    plugin.state.pluginId,
                                                    plugin.state.activeVersion.orEmpty(),
                                                    forceRefresh = force,
                                                )
                                                .feeds
                                                .map { descriptor ->
                                                Feed(
                                                    pluginId = plugin.state.pluginId,
                                                    pluginName =
                                                        plugin.manifest?.name
                                                            ?: plugin.state.pluginId,
                                                    pluginVersion =
                                                        plugin.state.activeVersion.orEmpty(),
                                                    descriptor = descriptor,
                                                )
                                            }
                                    )
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Throwable) {
                                    FeedLoadResult(
                                        feeds = emptyList(),
                                        error =
                                            "${plugin.manifest?.name ?: plugin.state.pluginId}: " +
                                                (error.message ?: "无法读取内容流"),
                                    )
                                }
                            }
                        }
                        .awaitAll()
                }
                if (generation == feedLoadGeneration) {
                    val discoveredFeeds = loadResults.flatMap { it.feeds }
                    loadedFeedSignature = signature
                    _feedLoadError.value =
                        loadResults
                            .mapNotNull { it.error }
                            .takeIf { it.isNotEmpty() }
                            ?.joinToString("\n")
                    _feeds.value = discoveredFeeds
                    // 默认选中 = 用户自定义排序后的第一个：重排后进入或刷新，落点总是第一位
                    val selected =
                        applyUserOrderToFeeds(discoveredFeeds, _feedOrder.value).firstOrNull()
                    if (
                        selected?.key != _selectedFeedKey.value ||
                            selected?.pluginVersion != previousSelected?.pluginVersion ||
                            selected?.descriptor != previousSelected?.descriptor
                    ) {
                        selectFeed(selected?.key)
                    }
                }
            } finally {
                if (generation == feedLoadGeneration) _isLoadingFeeds.value = false
            }
        }
    }

    /**
     * 拖拽落位：把 fromKey 移到 toKey 的槽位（与 reorderable 的 onMove 语义一致）。
     * 只重排同一源内的分类，跨源拖动由调用方保证不会发生。
     */
    fun moveFeed(fromKey: String, toKey: String) {
        val feeds = _feeds.value
        val from = feeds.firstOrNull { it.key == fromKey } ?: return
        val to = feeds.firstOrNull { it.key == toKey } ?: return
        if (from.pluginId != to.pluginId) return
        val pluginId = from.pluginId
        val pluginFeedKeys = feeds.filter { it.pluginId == pluginId }.map { it.key }
        val currentOrder = applyUserOrder(pluginFeedKeys, _feedOrder.value[pluginId].orEmpty())
        val nextOrder = moveFeedKey(currentOrder, fromKey, toKey)
        if (nextOrder === currentOrder) return
        // 本拖动手势内顺序真的变过：落位收尾时才允许把选中切到第一位。
        // 拖出去又拖回原位这种"变了又变回去"的收尾不算重排，不应动选中。
        feedOrderMutatedThisGesture = true
        _feedOrder.value = _feedOrder.value + (pluginId to nextOrder)
        viewModelScope.launch {
            settingsRepo.setFeedOrder(pluginId, nextOrder)
        }
    }

    /**
     * 拖拽落位后的收尾：当前源的自定义排序可能已变化，把选中同步到该源排序后的第一个，
     * 这样"重排后默认选中总是第一位"。拖动过程中不切选中，避免每拖过一个分类就重载一次内容。
     */
    fun onCategoryDragFinished() {
        val mutated = feedOrderMutatedThisGesture
        feedOrderMutatedThisGesture = false
        if (!mutated) return
        val current = selectedFeed() ?: return
        val first =
            applyUserOrderToFeeds(
                feeds = _feeds.value.filter { it.pluginId == current.pluginId },
                userOrder = _feedOrder.value,
            ).firstOrNull() ?: return
        if (first.key != _selectedFeedKey.value) {
            selectFeed(first.key)
        }
    }

    /** Activates a feed with its remembered filters, or refreshes the current target if it is stale. */
    fun selectFeed(feedKey: String?) {
        val feed = _feeds.value.firstOrNull { it.key == feedKey }
        val filters =
            feed?.let { browse.selectedFilters(it.sessionKey, it.descriptor.filters) }.orEmpty()
        val key = feed?.cacheKey(filters)
        if (key != null && key == browse.currentKey) {
            browse.ensureFresh()
            return
        }

        _selectedFeedKey.value = feedKey
        browse.select(
            BrowseTarget(
                key = key,
                feedId = feed?.descriptor?.id,
                filters = filters,
                loadNow = _mode.value == Mode.BROWSE,
                sessionKey = feed?.sessionKey,
                declaredFilterIds = feed?.declaredFilterIds.orEmpty(),
            )
        )
    }

    /** Applies a filter choice to the selected feed and activates its browse cache entry. */
    fun selectBrowseFilter(filterId: String, optionId: String) {
        val feed = selectedFeed() ?: return
        val filters = browse.chooseFilter(filterId, optionId) ?: return
        browse.select(
            BrowseTarget(
                key = feed.cacheKey(filters),
                feedId = feed.descriptor.id,
                filters = filters,
                loadNow = _mode.value == Mode.BROWSE,
                sessionKey = feed.sessionKey,
                declaredFilterIds = feed.declaredFilterIds,
            )
        )
    }

    /**
     * 触底预取会在滚动中被反复调用；模块内部挡住重入，避免反复取消上一次尚未完成的请求。
     */
    fun loadMore() {
        browse.loadMore()
    }

    /** Retries the failed next page, or forces a first-page refresh for other browse failures. */
    fun retryBrowse() {
        browse.retry()
    }

    fun updateQuery(newQuery: String) {
        if (newQuery == _query.value) return
        finishSearchWithoutRequest()
        _searchReady.value = newQuery.isBlank()
        _query.value = newQuery
    }

    fun togglePluginSelection(pluginId: String, availablePluginIds: List<String>) {
        val available = availablePluginIds.toSet()
        val current = (_selectedPluginIds.value ?: available).intersect(available)
        _selectedPluginIds.value =
            if (pluginId in current) current - pluginId else current + pluginId
    }

    fun selectAllPlugins(availablePluginIds: List<String>) {
        _selectedPluginIds.value = availablePluginIds.toSet()
    }

    /**
     * Removes unavailable IDs from an explicit search selection, preserving null as the all-sources
     * default.
     */
    fun retainAvailablePluginSelections(availablePluginIds: Set<String>) {
        val current = _selectedPluginIds.value ?: return
        val retained = DiscoverSources.retainSelection(current, availablePluginIds)
        if (retained != current) _selectedPluginIds.value = retained
    }

    private fun finishSearchWithoutRequest() {
        searchRequestGate.invalidate()
        searchJob?.cancel()
        searchJob = null
        _isSearching.value = false
        _searchReady.value = true
        _results.value = emptyList()
        _errorMessage.value = null
        _isRefreshing.value = false
    }

    /**
     * Searches the trimmed query across selected usable sources and publishes only current results.
     * Clears search state without a request when the query or eligible source set is empty.
     */
    fun performSearch() {
        val currentQuery = _query.value.trim()
        if (currentQuery.isBlank()) {
            finishSearchWithoutRequest()
            return
        }

        val usableIds = DiscoverSources.usable(_installedPlugins.value).map { it.state.pluginId }
        if (usableIds.isEmpty()) {
            finishSearchWithoutRequest()
            return
        }

        val targetIds = DiscoverSources.searchTargets(_selectedPluginIds.value, usableIds)
        if (targetIds.isEmpty()) {
            finishSearchWithoutRequest()
            return
        }

        val generation = searchRequestGate.next()
        searchJob?.cancel()
        _isSearching.value = true
        _searchReady.value = false
        _errorMessage.value = null
        searchJob = viewModelScope.launch {
            try {
                val result =
                    catalog.search(
                        PluginSearchRequest(query = currentQuery),
                        pluginIds = targetIds,
                    )
                if (
                    searchRequestGate.accepts(generation) &&
                        _query.value.trim() == currentQuery
                ) {
                    _results.value = result
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (searchRequestGate.accepts(generation)) {
                    _errorMessage.value = error.message ?: "搜索失败"
                }
            } finally {
                if (searchRequestGate.accepts(generation)) {
                    searchJob = null
                    _isRefreshing.value = false
                    _isSearching.value = false
                    _searchReady.value = true
                }
            }
        }
    }

    /** Clears the displayed search error and retries the current query and source selection. */
    fun retrySearch() {
        _errorMessage.value = null
        performSearch()
    }

    private fun selectedFeed(): Feed? =
        _feeds.value.firstOrNull { it.key == _selectedFeedKey.value }

    private fun Feed.cacheKey(filters: Map<String, String>) =
        PluginBrowseCacheKey(
            pluginId = pluginId,
            pluginVersion = pluginVersion,
            feedId = descriptor.id,
            filters = filters,
        )

    private val Feed.sessionKey: String
        get() = "$pluginId\n$pluginVersion\n${descriptor.id}"

    private val Feed.declaredFilterIds: Set<String>
        get() = descriptor.filters.mapTo(HashSet()) { it.id }

    /** 本拖动手势内自定义顺序是否真的变化过（由 moveFeed 置位、落位收尾清零）。 */
    private var feedOrderMutatedThisGesture = false
}

/**
 * 把用户自定义顺序应用到 key 列表：已记录的 key 按用户顺序排列，未记录的
 * （插件新增分类）保持发现时的相对顺序追加到末尾。sortedBy 是稳定排序。
 */
internal fun applyUserOrder(keys: List<String>, userOrder: List<String>): List<String> {
    if (userOrder.isEmpty()) return keys
    val rank = userOrder.withIndex().associate { it.value to it.index }
    return keys.sortedBy { rank[it] ?: Int.MAX_VALUE }
}

/**
 * 拖拽落位：fromKey 占据 toKey 的位置，其余相对顺序不变。
 * 任一 key 缺失或两者相同（或顺序已经如此）时原样返回。
 */
internal fun moveFeedKey(order: List<String>, fromKey: String, toKey: String): List<String> {
    val fromIndex = order.indexOf(fromKey)
    val toIndex = order.indexOf(toKey)
    if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return order
    return order.toMutableList().apply {
        removeAt(fromIndex)
        add(toIndex, fromKey)
    }
}

/**
 * 把各源分类按用户自定义顺序重排后拍平，保持插件顺序；
 * 未记录自定义顺序的分类按发现顺序追加到所在源的末尾。
 */
internal fun applyUserOrderToFeeds(
    feeds: List<DiscoverViewModel.Feed>,
    userOrder: Map<String, List<String>>,
): List<DiscoverViewModel.Feed> {
    if (feeds.isEmpty() || userOrder.isEmpty()) return feeds
    return feeds
        .groupBy { it.pluginId }
        .flatMap { (pluginId, pluginFeeds) ->
            val byKey = pluginFeeds.associateBy { it.key }
            applyUserOrder(pluginFeeds.map { it.key }, userOrder[pluginId].orEmpty())
                .mapNotNull { byKey[it] }
        }
}

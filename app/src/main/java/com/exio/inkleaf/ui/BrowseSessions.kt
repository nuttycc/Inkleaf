package com.exio.inkleaf.ui

import com.exio.inkleaf.plugin.ComicSummary
import com.exio.inkleaf.plugin.PluginBrowseCacheKey
import com.exio.inkleaf.plugin.PluginBrowseCacheSnapshot
import com.exio.inkleaf.plugin.PluginBrowseRequest
import com.exio.inkleaf.plugin.PluginFilterDescriptor
import com.exio.inkleaf.plugin.PluginRpcException
import com.exio.inkleaf.plugin.PluginSearchPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class BrowseLoad { IDLE, FIRST_PAGE, PULL_REFRESH, NEXT_PAGE }

/** The grid state one browse target publishes to the discover surface. */
internal data class BrowseState(
    val items: List<ComicSummary> = emptyList(),
    val nextCursor: String? = null,
    val filters: Map<String, String> = emptyMap(),
    /** Filters the loaded page introduced, such as an account's folders, ready to render. */
    val pageFilters: List<BrowsePageFilter> = emptyList(),
    val ready: Boolean = false,
    val load: BrowseLoad = BrowseLoad.IDLE,
    val error: String? = null,
    val errorCode: String? = null,
    val firstPageCommitRevision: Long = 0L,
) {
    val isBrowsing: Boolean get() = load != BrowseLoad.IDLE
}

/** The source data behind [BrowseSessions]. */
internal interface BrowseSource {
    fun cacheGeneration(pluginId: String): Long

    fun isFresh(fetchedAtMs: Long): Boolean

    suspend fun readFirstPage(key: PluginBrowseCacheKey): PluginBrowseCacheSnapshot?

    suspend fun refreshFirstPage(
        key: PluginBrowseCacheKey,
        request: PluginBrowseRequest,
        expectedRevision: String?,
        force: Boolean = false,
    ): PluginBrowseCacheSnapshot

    suspend fun loadPage(pluginId: String, request: PluginBrowseRequest): PluginSearchPage
}

/** A page-supplied filter row and the option it shows as selected. */
internal data class BrowsePageFilter(val filter: PluginFilterDescriptor, val selectedOptionId: String)

/**
 * What the view model asks the module to show. A null key means no feed is selected. Filter
 * choices are remembered under [sessionKey]; [declaredFilterIds] are the feed's own filters, which
 * a page cannot re-declare.
 */
internal data class BrowseTarget(
    val key: PluginBrowseCacheKey?,
    val feedId: String?,
    val filters: Map<String, String>,
    val loadNow: Boolean,
    val sessionKey: String? = null,
    val declaredFilterIds: Set<String> = emptySet(),
)

/**
 * Owns discovery's browse sessions for the current navigation entry: the active target, each
 * target's loaded items and cursor, remembered filters, scroll anchors, and the generation guards
 * that stop a superseded first or next page from publishing.
 *
 * The view model keeps feed discovery, search and layout; it hands the module a [BrowseTarget] and
 * projects [state] into the screen's flows.
 */
internal class BrowseSessions(
    private val scope: CoroutineScope,
    private val source: BrowseSource,
) {
    private data class Session(
        val items: List<ComicSummary>,
        val nextCursor: String?,
        val pageFilters: List<PluginFilterDescriptor>,
        val firstPageFetchedAtMs: Long,
        val firstPageRevision: String,
        val cacheGeneration: Long,
    )

    private enum class Failure {
        FIRST_PAGE,
        NEXT_PAGE,
    }

    private val _state = MutableStateFlow(BrowseState())
    val state: StateFlow<BrowseState> = _state.asStateFlow()

    private val sessions =
        object : LinkedHashMap<PluginBrowseCacheKey, Session>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<PluginBrowseCacheKey, Session>?
            ): Boolean = size > MAX_BROWSE_SESSIONS
        }
    private val filtersByFeed =
        object : LinkedHashMap<String, Map<String, String>>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Map<String, String>>?
            ): Boolean = size > MAX_BROWSE_SESSIONS
        }
    private val scrollAnchors = DiscoverScrollAnchorStore(MAX_SCROLL_CONTEXTS)

    private var target: BrowseTarget? = null
    private var pageFilters: List<PluginFilterDescriptor> = emptyList()
    private var browseJob: Job? = null
    private var generation = 0L
    private var failure: Failure? = null

    val currentKey: PluginBrowseCacheKey?
        get() = target?.key

    fun scrollAnchor(contextKey: DiscoverScrollContextKey): DiscoverScrollAnchor? =
        scrollAnchors.get(contextKey)

    fun updateScrollAnchor(contextKey: DiscoverScrollContextKey, anchor: DiscoverScrollAnchor) {
        scrollAnchors.put(contextKey, anchor)
    }

    /** The filters a feed should activate with, remembering the choice that produced them. */
    fun selectedFilters(
        sessionKey: String,
        filters: List<PluginFilterDescriptor>,
    ): Map<String, String> {
        val remembered = filtersByFeed[sessionKey].orEmpty()
        val declaredIds = filters.mapTo(HashSet(filters.size)) { it.id }
        val declared =
            filters
                .mapNotNull { filter ->
                    val optionId =
                        remembered[filter.id]?.takeIf { candidate ->
                            filter.options.any { it.id == candidate }
                        } ?: filter.options.firstOrNull()?.id
                    optionId?.let { filter.id to it }
                }
                .toMap()
        // Dynamic filters (an account's folders, for example) are only known after a page loads,
        // so their remembered selections have no declared filter to resolve against.
        return (declared + remembered.filterKeys { it !in declaredIds })
            .also { filtersByFeed[sessionKey] = it }
    }

    /**
     * The active target's filters after choosing [optionId] for [filterId], remembered for its feed,
     * or null when nothing changes. A page filter's first option is its default, which the page
     * already shows without being asked, so choosing it drops the key instead of sending it.
     */
    fun chooseFilter(filterId: String, optionId: String): Map<String, String>? {
        val current = target ?: return null
        val pageDefault =
            pageFilters
                .firstOrNull { it.id == filterId && it.id !in current.declaredFilterIds }
                ?.options
                ?.firstOrNull()
                ?.id
        val next =
            if (optionId == pageDefault) current.filters - filterId
            else current.filters + (filterId to optionId)
        if (next == current.filters) return null
        current.sessionKey?.let { filtersByFeed[it] = next }
        return next
    }

    /**
     * Activates [next]. A session from the current cache generation is restored immediately; a
     * stale or missing one loads the first page when [BrowseTarget.loadNow] is set.
     */
    fun select(next: BrowseTarget): Job? {
        generation += 1
        browseJob?.cancel()
        target = next
        failure = null
        val key = next.key
        val session =
            key?.let { candidate ->
                sessions[candidate]?.takeIf {
                    it.cacheGeneration == source.cacheGeneration(candidate.pluginId)
                }
            }
        if (key != null && session == null) sessions.remove(key)
        pageFilters = session?.pageFilters.orEmpty()
        _state.value =
            _state.value.copy(
                filters = next.filters,
                pageFilters = pageFilterRows(),
                error = null,
                errorCode = null,
                load = BrowseLoad.IDLE,
                ready = key == null || session != null,
                items = session?.items.orEmpty(),
                nextCursor = session?.nextCursor,
            )
        if (
            next.loadNow &&
                key != null &&
                (session == null || !source.isFresh(session.firstPageFetchedAtMs))
        ) {
            return loadFirstPage(force = false)
        }
        return null
    }

    /** Refreshes a missing, invalidated or expired session unless a browse request is running. */
    fun ensureFresh(): Job? {
        if (_state.value.isBrowsing) return null
        val key = target?.key ?: return null
        val session = sessions[key]
        if (
            session == null ||
                session.cacheGeneration != source.cacheGeneration(key.pluginId) ||
                !source.isFresh(session.firstPageFetchedAtMs)
        ) {
            return loadFirstPage(force = false)
        }
        return null
    }

    fun pullToRefresh(): Job? = loadFirstPage(force = true, pullRefresh = true)

    /**
     * Loads the current cursor and appends comics without duplicate source IDs. Discards results if
     * the target or plugin cache generation changes during the request.
     */
    fun loadMore(): Job? {
        if (_state.value.isBrowsing) return null
        val next = target ?: return null
        val key = next.key ?: return null
        val feedId = next.feedId ?: return null
        val cursor = _state.value.nextCursor ?: return null
        val filters = _state.value.filters
        val cacheGeneration = source.cacheGeneration(key.pluginId)
        // A cursor from before a source invalidation cannot extend the new session.
        if (sessions[key]?.cacheGeneration != cacheGeneration) return loadFirstPage(force = false)
        val loadGeneration = ++generation
        browseJob?.cancel()
        val job = scope.launch {
            _state.value = _state.value.copy(load = BrowseLoad.NEXT_PAGE, error = null, errorCode = null)
            failure = null
            try {
                val page =
                    source.loadPage(
                        key.pluginId,
                        PluginBrowseRequest(feedId = feedId, cursor = cursor, filters = filters),
                    )
                if (
                    loadGeneration == generation &&
                        key == target?.key &&
                        cacheGeneration == source.cacheGeneration(key.pluginId)
                ) {
                    val items = (_state.value.items + page.items).distinctBy { it.sourceId }
                    pageFilters = page.filters.ifEmpty { pageFilters }
                    _state.value =
                        _state.value.copy(
                            items = items,
                            nextCursor = page.nextCursor,
                            pageFilters = pageFilterRows(),
                            errorCode = null,
                        )
                    val firstPageFetchedAt = sessions[key]?.firstPageFetchedAtMs ?: 0L
                    val firstPageRevision = sessions[key]?.firstPageRevision.orEmpty()
                    sessions[key] =
                        Session(
                            items = items,
                            nextCursor = page.nextCursor,
                            pageFilters = pageFilters,
                            firstPageFetchedAtMs = firstPageFetchedAt,
                            firstPageRevision = firstPageRevision,
                            cacheGeneration = cacheGeneration,
                        )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (loadGeneration == generation && key == target?.key) {
                    _state.value =
                        _state.value.copy(
                            error = error.message ?: "加载失败",
                            errorCode = (error as? PluginRpcException)?.error?.code,
                        )
                    failure = Failure.NEXT_PAGE
                }
            } finally {
                if (loadGeneration == generation && key == target?.key) {
                    _state.value = _state.value.copy(load = BrowseLoad.IDLE)
                }
            }
        }
        browseJob = job
        return job
    }

    /** Retries the failed next page, or refreshes the first page for other failures. */
    fun retry(): Job? =
        if (failure == Failure.NEXT_PAGE) loadMore() else loadFirstPage(force = true)

    /**
     * Publishes a valid cached first page, then refreshes it if stale or [force] is true. Guards
     * publication against target changes.
     */
    private fun loadFirstPage(force: Boolean, pullRefresh: Boolean = false): Job? {
        val next = target ?: return null
        var key = next.key ?: return null
        val feedId = next.feedId ?: return null
        var filters = next.filters
        val loadGeneration = ++generation
        browseJob?.cancel()
        val job = scope.launch {
            _state.value =
                _state.value.copy(
                    load = if (pullRefresh) BrowseLoad.PULL_REFRESH else BrowseLoad.FIRST_PAGE,
                    error = null,
                    errorCode = null,
                )
            failure = null
            try {
                while (true) {
                    val cached =
                        source.readFirstPage(key)?.takeIf {
                            it.cacheGeneration == source.cacheGeneration(key.pluginId)
                        }
                    if (loadGeneration != generation || key != target?.key) return@launch

                    val cachedFilters =
                        cached?.let { normalizePageFilters(filters, it.page.filters) }
                    if (cachedFilters != null && cachedFilters != filters) {
                        filters = cachedFilters
                        key = replaceTargetFilters(filters) ?: return@launch
                        continue
                    }

                    val session = sessions[key]
                    if (
                        cached != null &&
                            (!_state.value.ready ||
                                cached.revision != session?.firstPageRevision ||
                                cached.cacheGeneration != session.cacheGeneration)
                    ) {
                        publishFirstPage(key, cached)
                    }
                    if (!force && cached != null && source.isFresh(cached.fetchedAtMs)) {
                        return@launch
                    }

                    val refreshed =
                        source.refreshFirstPage(
                            key = key,
                            request = PluginBrowseRequest(feedId = feedId, filters = filters),
                            expectedRevision = cached?.revision,
                            force = force,
                        )
                    if (loadGeneration != generation || key != target?.key) return@launch
                    if (refreshed.cacheGeneration != source.cacheGeneration(key.pluginId)) {
                        _state.value =
                            _state.value.copy(
                                error = "内容源版本已更新，请重试",
                                ready = true,
                            )
                        failure = Failure.FIRST_PAGE
                        return@launch
                    }

                    val refreshedFilters = normalizePageFilters(filters, refreshed.page.filters)
                    if (refreshedFilters != filters) {
                        filters = refreshedFilters
                        key = replaceTargetFilters(filters) ?: return@launch
                        continue
                    }

                    publishFirstPage(key, refreshed)
                    return@launch
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (loadGeneration == generation && key == target?.key) {
                    _state.value =
                        _state.value.copy(
                            error = error.message ?: "加载失败",
                            errorCode = (error as? PluginRpcException)?.error?.code,
                            ready = true,
                        )
                    failure = Failure.FIRST_PAGE
                }
            } finally {
                if (loadGeneration == generation && key == target?.key) {
                    _state.value = _state.value.copy(load = BrowseLoad.IDLE)
                }
            }
        }
        browseJob = job
        return job
    }

    /** Repoints the active session to normalized filters without publishing the stale page. */
    private fun replaceTargetFilters(filters: Map<String, String>): PluginBrowseCacheKey? {
        val current = target ?: return null
        val oldKey = current.key ?: return null
        val nextKey = oldKey.copy(filters = filters)
        target = current.copy(key = nextKey, filters = filters)
        current.sessionKey?.let { filtersByFeed[it] = filters }
        sessions.remove(oldKey)
        pageFilters = emptyList()
        _state.value =
            _state.value.copy(
                items = emptyList(),
                nextCursor = null,
                filters = filters,
                pageFilters = emptyList(),
                ready = false,
            )
        return nextKey
    }

    /** Drops stale page choices and the page's implicit first option before a request is reused. */
    private fun normalizePageFilters(
        filters: Map<String, String>,
        offered: List<PluginFilterDescriptor>,
    ): Map<String, String> {
        val current = target ?: return filters
        val offeredById = offered.associateBy { it.id }
        return filters.filter { (id, optionId) ->
            if (id in current.declaredFilterIds) {
                true
            } else {
                val pageFilter = offeredById[id] ?: return@filter false
                optionId != pageFilter.options.firstOrNull()?.id &&
                    pageFilter.options.any { it.id == optionId }
            }
        }
    }

    private fun publishFirstPage(key: PluginBrowseCacheKey, snapshot: PluginBrowseCacheSnapshot) {
        val previous = sessions[key]
        val changed =
            previous == null ||
                previous.firstPageRevision != snapshot.revision ||
                previous.cacheGeneration != snapshot.cacheGeneration
        pageFilters = snapshot.page.filters
        forgetStalePageChoices()
        _state.value =
            _state.value.copy(
                items = snapshot.page.items,
                nextCursor = snapshot.page.nextCursor,
                pageFilters = pageFilterRows(),
                error = null,
                errorCode = null,
                ready = true,
                firstPageCommitRevision =
                    if (changed) _state.value.firstPageCommitRevision + 1
                    else _state.value.firstPageCommitRevision,
            )
        sessions[key] =
            Session(
                items = snapshot.page.items,
                nextCursor = snapshot.page.nextCursor,
                pageFilters = snapshot.page.filters,
                firstPageFetchedAtMs = snapshot.fetchedAtMs,
                firstPageRevision = snapshot.revision,
                cacheGeneration = snapshot.cacheGeneration,
            )
    }

    /** Page filters the target's feed does not declare itself, with more than one choice. */
    private fun pageFilterRows(): List<BrowsePageFilter> {
        val current = target ?: return emptyList()
        return pageFilters
            .filter { it.id !in current.declaredFilterIds && it.options.size > 1 }
            .map { filter ->
                val chosen = current.filters[filter.id]
                BrowsePageFilter(
                    filter = filter,
                    selectedOptionId =
                        chosen?.takeIf { id -> filter.options.any { it.id == id } }
                            ?: filter.options.first().id,
                )
            }
    }

    /**
     * Forgets remembered page-filter choices the first page no longer offers (a deleted folder, or
     * every folder after signing out), so the feed stops sending them next time.
     */
    private fun forgetStalePageChoices() {
        val current = target ?: return
        val sessionKey = current.sessionKey ?: return
        val remembered = filtersByFeed[sessionKey] ?: return
        val kept = normalizePageFilters(remembered, pageFilters)
        if (kept != remembered) filtersByFeed[sessionKey] = kept
    }

    private companion object {
        const val MAX_BROWSE_SESSIONS = 32
        const val MAX_SCROLL_CONTEXTS = 32
    }
}

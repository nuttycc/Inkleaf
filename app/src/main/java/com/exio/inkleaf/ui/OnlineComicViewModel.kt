package com.exio.inkleaf.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.plugin.ChapterSummary
import com.exio.inkleaf.plugin.ComicDetail
import com.exio.inkleaf.plugin.ComicSummary
import com.exio.inkleaf.plugin.FavoritePreferences
import com.exio.inkleaf.plugin.OnlineAvailability
import com.exio.inkleaf.plugin.OnlineComicRecord
import com.exio.inkleaf.plugin.OnlineContentRevision
import com.exio.inkleaf.plugin.OnlineReadingPosition
import com.exio.inkleaf.plugin.OnlineUserReference
import com.exio.inkleaf.plugin.PluginActionDescriptor
import com.exio.inkleaf.plugin.PluginActionKind
import com.exio.inkleaf.plugin.PluginActionOptions
import com.exio.inkleaf.plugin.PluginActionScope
import com.exio.inkleaf.plugin.PluginChapterRequest
import com.exio.inkleaf.plugin.PluginContentCodec
import com.exio.inkleaf.plugin.PluginDetailRequest
import com.exio.inkleaf.plugin.PluginErrorCode
import com.exio.inkleaf.plugin.PluginFilterOption
import com.exio.inkleaf.plugin.PluginRpcException
import com.exio.inkleaf.plugin.PluginSessionState
import com.exio.inkleaf.plugin.actionsInScope
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonElement

internal data class OnlineComicUiState(
    val sourceName: String,
    val detail: ComicDetail? = null,
    val chapters: List<ChapterSummary> = emptyList(),
    val newChapterIds: Set<String> = emptySet(),
    val hasLoadedChapters: Boolean = false,
    val isInitialLoading: Boolean = detail == null,
    val isRefreshing: Boolean = false,
    val isStale: Boolean = false,
    val isBookmarked: Boolean? = null,
    val comicActions: List<PluginActionDescriptor> = emptyList(),
    val isComicActionRunning: Boolean = false,
    val position: OnlineReadingPosition? = null,
    val operationError: String? = null,
    val userRecordError: String? = null,
) {
    val errorMessage: String?
        get() = operationError ?: userRecordError
}

/**
 * The reading entry an online comic detail screen offers: resume a stored position, or start at the
 * first available chapter in the source's declared order.
 */
internal sealed interface OnlineComicReadingEntry {
    data class Continue(val position: OnlineReadingPosition) : OnlineComicReadingEntry

    data class Start(val chapter: ChapterSummary) : OnlineComicReadingEntry
}

/** Returns null while no chapter can be opened, so the screen shows no reading entry. */
internal fun onlineComicReadingEntry(
    position: OnlineReadingPosition?,
    chapters: List<ChapterSummary>,
): OnlineComicReadingEntry? =
    position?.let(OnlineComicReadingEntry::Continue)
        ?: chapters.firstOrNull { it.available }?.let(OnlineComicReadingEntry::Start)

/** Transient result of a comic action, shown once and then consumed by the screen. */
internal data class OnlineComicActionFeedback(
    val message: String,
    val isError: Boolean,
    val offerFavorite: Boolean = false,
    val fromShelf: Boolean = false,
)

internal enum class FavoriteSheetAction {
    ADD,
    REMOVE,
}

/** The account-favorite sheet: the add action's folder choices and the remove action. */
internal data class OnlineFavoriteSheetState(
    val session: PluginSessionState,
    val fromShelf: Boolean,
    val rememberChoice: Boolean = false,
    val preferred: PluginFilterOption? = null,
    val addAction: PluginActionDescriptor? = null,
    val removeAction: PluginActionDescriptor? = null,
    val options: List<PluginFilterOption> = emptyList(),
    val selectedOptionId: String? = null,
    /**
     * Whether the comic already sits in the account, so the sheet offers removal instead of add.
     */
    val favorited: Boolean = false,
    val isLoading: Boolean = false,
    val runningAction: FavoriteSheetAction? = null,
    val userConfirmed: Boolean = false,
    val errorMessage: String? = null,
    val authRequired: Boolean = false,
    val missingFolder: Boolean = false,
) {
    val needsOptions: Boolean
        get() = addAction?.optionTitle != null

    val isRunning: Boolean
        get() = runningAction != null
}

internal class OnlineComicViewModel(
    app: Application,
    private val pluginId: String,
    private val sourceId: String,
    opaqueContextJson: String?,
    summaryJson: String?,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) : AndroidViewModel(app) {
    private val application = getApplication<InkleafApplication>()
    private val session =
        application.sourceSessionHint
            .observe(pluginId)
            .stateIn(viewModelScope, SharingStarted.Eagerly, PluginSessionState())
    private val routeOpaqueContext = opaqueContextJson?.parseJsonElementOrNull()
    private val seed = summaryJson?.parseRouteSeedOrNull()
    private val userRecordRetries = MutableStateFlow(0)
    private val bookmarkMutationMutex = Mutex()
    private var bookmarkMutationVersion = 0
    private var pendingBookmark: Boolean? = null
    private var persistedBookmarkState = false
    private var observedBookmarkRevision: OnlineContentRevision? = null
    private var refreshJob: Job? = null
    private var comicActionJob: Job? = null
    private var favoriteJob: Job? = null
    private var actionDiscovery: Job? = null
    private var refreshGeneration = 0

    private val _state =
        MutableStateFlow(
            OnlineComicUiState(
                sourceName = pluginId,
                detail = seed?.toDetail(sourceId),
                isInitialLoading = seed == null,
                isRefreshing = seed != null,
            )
        )
    val state: StateFlow<OnlineComicUiState> = _state.asStateFlow()

    private val _actionFeedback = MutableStateFlow<OnlineComicActionFeedback?>(null)
    val actionFeedback: StateFlow<OnlineComicActionFeedback?> = _actionFeedback.asStateFlow()

    private val _favoriteSheet = MutableStateFlow<OnlineFavoriteSheetState?>(null)
    val favoriteSheet: StateFlow<OnlineFavoriteSheetState?> = _favoriteSheet.asStateFlow()

    init {
        viewModelScope.launch {
            session.collect { current ->
                val sheet = _favoriteSheet.value ?: return@collect
                if (sheet.session == current) return@collect
                favoriteJob?.cancel()
                favoriteJob = null
                // Never carry the previous account's folder choices or removal action across login.
                if (current.signedIn) {
                    _favoriteSheet.value = null
                    _actionFeedback.value = OnlineComicActionFeedback("账号已变更，请重新打开网站收藏", false)
                } else {
                    _favoriteSheet.value =
                        OnlineFavoriteSheetState(
                            session = current,
                            fromShelf = sheet.fromShelf,
                            authRequired = true,
                            errorMessage = if (current.expired) "登录已过期，请重新登录。本机书架不受影响。" else null,
                        )
                }
            }
        }
        viewModelScope.launch {
            // A retry can target the same revision as a pending read. Give both a single owner.
            val revisions = application.onlineContentRepository.userRecordChanges(pluginId, sourceId)
            combine(revisions, userRecordRetries) { revision, _ -> revision }
                .collectLatest { readUserRecord(it) }
        }
        refresh(force = false)
        loadComicActions()
    }

    fun retry() {
        userRecordRetries.value++
        if (_state.value.operationError != null) refresh(force = true)
    }

    // Subscriptions, restore and the shelf can all change this record while details stay open.
    // Publish only a current revision, after any local write, preserving a newer pending tap.
    private suspend fun readUserRecord(revision: OnlineContentRevision) {
        if (!revision.isCurrent) return
        val repository = application.onlineContentRepository
        val record =
            try {
                withContext(Dispatchers.IO) { repository.get(pluginId, sourceId) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                if (revision.isCurrent)
                    _state.value = _state.value.copy(userRecordError = "暂时无法读取书架和阅读进度")
                return
            }
        bookmarkMutationMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (!revision.isCurrent) return
            val bookmarked = record?.references?.contains(OnlineUserReference.BOOKMARK) == true
            if (pendingBookmark == null && persistedBookmarkState && !bookmarked) {
                // An external removal also supersedes any pending automatic website favorite.
                bookmarkMutationVersion++
                if (_actionFeedback.value?.fromShelf == true) _actionFeedback.value = null
                val sheet = _favoriteSheet.value
                if (sheet?.fromShelf == true) {
                    // The explicit request or its failure can arrive before this shelf read.
                    if (sheet.userConfirmed) {
                        _favoriteSheet.value = sheet.copy(fromShelf = false, rememberChoice = false)
                    } else dismissFavoriteSheet()
                }
            }
            persistedBookmarkState = bookmarked
            observedBookmarkRevision = revision
            _state.value =
                _state.value.copy(
                    isBookmarked = pendingBookmark ?: bookmarked,
                    userRecordError = null,
                    position = record?.position,
                    newChapterIds = record?.newChapterIds.orEmpty(),
                )
        }
    }

    fun consumeActionFeedback() {
        _actionFeedback.value = null
    }

    /**
     * Runs a comic-scoped source action against this comic. The action decides what to do with the
     * id; the host only supplies it and reports the outcome the plugin returned.
     */
    fun invokeComicAction(action: PluginActionDescriptor) {
        if (comicActionJob?.isActive == true) return
        comicActionJob =
            viewModelScope.launch {
                _state.value = _state.value.copy(isComicActionRunning = true)
                try {
                    _actionFeedback.value =
                        OnlineComicActionFeedback(
                            message =
                                application.sourceActionRunner.run(pluginId, action, sourceId),
                            isError = false,
                        )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    _actionFeedback.value =
                        OnlineComicActionFeedback(
                            message = error.toContentLoadError().message,
                            isError = true,
                        )
                } finally {
                    _state.value = _state.value.copy(isComicActionRunning = false)
                }
            }
    }

    /**
     * Opens the account-favorite sheet. The add action may need runtime choices (folder lists),
     * which are fetched before the sheet can offer a primary action.
     */
    fun openFavoriteSheet() {
        val expected = session.value
        viewModelScope.launch { showFavoriteSheet(expected, false, readPreferences(expected)) }
    }

    private suspend fun readPreferences(expected: PluginSessionState): FavoritePreferences =
        try {
            application.websiteFavorites.preferences(pluginId, expected)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FavoritePreferences()
        }

    private fun showFavoriteSheet(
        expected: PluginSessionState,
        fromShelf: Boolean,
        prefs: FavoritePreferences,
        options: PluginActionOptions? = null,
    ) {
        if (_favoriteSheet.value != null || session.value != expected) return
        val favoriteActions =
            _state.value.comicActions.filter { it.kind == PluginActionKind.FAVORITE && it.enabled }
        val addAction = favoriteActions.firstOrNull { !it.destructive }
        val removeAction = favoriteActions.firstOrNull { it.destructive }
        if (addAction == null && removeAction == null) return

        _favoriteSheet.value =
            OnlineFavoriteSheetState(
                session = expected,
                fromShelf = fromShelf,
                preferred = prefs.defaultFolder,
                authRequired = !expected.signedIn,
                addAction = addAction,
                removeAction = removeAction,
                favorited = addAction == null,
                isLoading = expected.signedIn && addAction?.optionTitle != null,
            )
        if (options != null) publishFavoriteOptions(options)
        else if (expected.signedIn && addAction?.optionTitle != null) loadFavoriteOptions(addAction)
    }

    fun rememberChoice(value: Boolean) {
        _favoriteSheet.value = _favoriteSheet.value?.copy(rememberChoice = value)
    }

    fun keepLocal() {
        val sheet = _favoriteSheet.value ?: return
        dismissFavoriteSheet()
        if (sheet.rememberChoice) viewModelScope.launch { saveChoice(sheet, false) }
    }

    private suspend fun saveChoice(sheet: OnlineFavoriteSheetState, linked: Boolean) {
        try {
            application.websiteFavorites.edit(pluginId, sheet.session) {
                it.copy(
                    linked = linked,
                    defaultFolder =
                        if (linked)
                            sheet.options.find { option -> option.id == sheet.selectedOptionId }
                        else it.defaultFolder,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (sheet.session != session.value) return
            _actionFeedback.value = OnlineComicActionFeedback("漫画已保存，但未能记住收藏偏好", true)
        }
    }

    private suspend fun afterShelved(expected: PluginSessionState, version: Int) {
        actionDiscovery?.join()
        if (version != bookmarkMutationVersion) return
        val add =
            state.value.comicActions.firstOrNull {
                it.enabled && it.kind == PluginActionKind.FAVORITE && !it.destructive
            }
        shelfFeedback("已加入书架", offerFavorite = add != null && !expected.signedIn)
        if (add == null || !expected.signedIn) return
        val prefs = readPreferences(expected)
        if (
            version != bookmarkMutationVersion || session.value != expected || prefs.linked == false
        )
            return
        if (prefs.linked != true) {
            if (!confirmShelfForFavorite(version)) return
            showFavoriteSheet(expected, true, prefs)
            return
        }
        try {
            val folder =
                if (add.optionTitle != null) {
                    val options =
                        application.sourceActionRunner.options(pluginId, add, sourceId, expected)
                    if (!confirmShelfForFavorite(version) || expected != session.value) return
                    if (options.applied) {
                        shelfFeedback("已加入书架，网站已收藏")
                        return
                    }
                    // Never silently substitute a different folder after the original disappears.
                    options.options.firstOrNull { it.id == prefs.defaultFolder?.id }
                        ?: return showFavoriteSheet(expected, true, prefs, options)
                } else null
            if (version != bookmarkMutationVersion || expected != session.value) return
            application.sourceActionRunner.run(pluginId, add, sourceId, folder?.id, expected) {
                confirmShelfForFavorite(version) && expected == session.value
            }
            if (!confirmShelfForFavorite(version) || expected != session.value) return
            shelfFeedback("已加入书架并收藏到网站")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (!confirmShelfForFavorite(version)) return
            val current = session.value
            when {
                current.expired -> shelfFeedback("已加入书架，网站登录已过期", true, offerFavorite = true)
                current != expected -> shelfFeedback("已加入书架，网站账号已变更")
                else -> shelfFeedback("已加入书架，网站收藏失败", true, offerFavorite = true)
            }
        }
    }

    private fun shelfFeedback(
        message: String,
        isError: Boolean = false,
        offerFavorite: Boolean = false,
    ) {
        _actionFeedback.value =
            OnlineComicActionFeedback(message, isError, offerFavorite, fromShelf = true)
    }

    // A removal can already be on disk while the revision collector is still reading it.
    private suspend fun confirmShelfForFavorite(version: Int): Boolean {
        currentCoroutineContext().ensureActive()
        if (version != bookmarkMutationVersion) return false
        val shelf = application.onlineContentRepository
        val observed = observedBookmarkRevision ?: return false
        if (observed.isCurrent) return persistedBookmarkState
        val revision = observed.latest()
        val bookmarked =
            runCatchingStorage {
                val record = shelf.get(pluginId, sourceId)
                record?.references?.contains(OnlineUserReference.BOOKMARK) == true
            }
        currentCoroutineContext().ensureActive()
        if (version != bookmarkMutationVersion) return false
        if (observedBookmarkRevision?.isCurrent == true) return persistedBookmarkState
        if (revision.isCurrent && bookmarked != null) return bookmarked
        // Offer a retry instead of repeatedly reading storage under the source action lock.
        shelfFeedback("暂时无法确认书架状态，请检查网站收藏", true, offerFavorite = true)
        return false
    }

    fun dismissFavoriteSheet() {
        if (_favoriteSheet.value?.isRunning == true) return
        favoriteJob?.cancel()
        favoriteJob = null
        _favoriteSheet.value = null
    }

    fun selectFavoriteOption(optionId: String) {
        val sheet = _favoriteSheet.value ?: return
        if (sheet.isRunning || sheet.options.none { it.id == optionId }) return
        _favoriteSheet.value = sheet.copy(selectedOptionId = optionId, missingFolder = false)
    }

    fun retryFavoriteOptions() {
        val sheet = _favoriteSheet.value ?: return
        if (
            sheet.isLoading ||
                sheet.isRunning ||
                sheet.authRequired ||
                session.value != sheet.session
        )
            return
        val action = sheet.addAction ?: return
        if (action.optionTitle == null) return
        loadFavoriteOptions(action)
    }

    fun addAccountFavorite() = runFavoriteAction(FavoriteSheetAction.ADD)

    fun removeAccountFavorite() = runFavoriteAction(FavoriteSheetAction.REMOVE)

    private fun runFavoriteAction(operation: FavoriteSheetAction) {
        val sheet = _favoriteSheet.value ?: return
        if (
            sheet.isRunning ||
                sheet.isLoading ||
                sheet.authRequired ||
                session.value != sheet.session
        )
            return
        val adding = operation == FavoriteSheetAction.ADD
        if (adding == sheet.favorited) return
        val action = (if (adding) sheet.addAction else sheet.removeAction) ?: return
        val folder =
            if (adding && sheet.needsOptions) {
                sheet.options.firstOrNull { it.id == sheet.selectedOptionId } ?: return
            } else null
        favoriteJob?.cancel()
        _favoriteSheet.value =
            sheet.copy(runningAction = operation, userConfirmed = true, errorMessage = null)
        favoriteJob =
            viewModelScope.launch {
                try {
                    val message =
                        application.sourceActionRunner.run(
                            pluginId,
                            action,
                            sourceId,
                            folder?.id,
                            sheet.session,
                        )
                    ensureActive()
                    if (sheet.session != session.value) return@launch
                    _favoriteSheet.value = null
                    val feedback =
                        if (adding) {
                            folder?.let { "网站已收藏到「${it.title}」" } ?: message
                        } else "$message，书架不变"
                    _actionFeedback.value = OnlineComicActionFeedback(feedback, isError = false)
                    if (adding && sheet.rememberChoice) saveChoice(sheet, true)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    ensureActive()
                    if (sheet.session == session.value) publishFavoriteFailure(error)
                }
            }
    }

    private fun loadFavoriteOptions(action: PluginActionDescriptor) {
        val sheet = _favoriteSheet.value ?: return
        favoriteJob?.cancel()
        _favoriteSheet.value =
            sheet.copy(
                isLoading = true,
                errorMessage = null,
                options = emptyList(),
                selectedOptionId = null,
            )
        favoriteJob =
            viewModelScope.launch {
                try {
                    val result =
                        application.sourceActionRunner.options(
                            pluginId,
                            action,
                            sourceId,
                            sheet.session,
                        )
                    ensureActive()
                    if (sheet.session == session.value) publishFavoriteOptions(result)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    ensureActive()
                    if (sheet.session == session.value) publishFavoriteFailure(error)
                }
            }
    }

    private fun publishFavoriteOptions(result: PluginActionOptions) {
        val sheet = _favoriteSheet.value ?: return
        if (sheet.fromShelf && result.applied) {
            _favoriteSheet.value = null
            shelfFeedback("已加入书架，网站已收藏")
            return
        }
        val preferred = sheet.preferred
        val selected =
            if (preferred != null) {
                result.options.find { it.id == preferred.id }?.id
            } else result.selected ?: result.options.firstOrNull()?.id
        _favoriteSheet.value =
            sheet.copy(
                options = result.options,
                selectedOptionId = selected,
                missingFolder = preferred != null && selected == null,
                favorited = result.applied,
                isLoading = false,
                errorMessage =
                    if (!result.applied && result.options.isEmpty()) "网站没有返回可用的收藏夹，请稍后重试。" else null,
            )
    }

    private fun publishFavoriteFailure(error: Exception) {
        val sheet = _favoriteSheet.value ?: return
        val authRequired =
            (error as? PluginRpcException)?.error?.code == PluginErrorCode.AUTH_REQUIRED
        _favoriteSheet.value =
            sheet.copy(
                runningAction = null,
                isLoading = false,
                errorMessage = favoriteErrorMessage(error, authRequired),
                authRequired = authRequired,
                preferred =
                    sheet.options.find { it.id == sheet.selectedOptionId } ?: sheet.preferred,
                options = emptyList(),
                selectedOptionId = null,
            )
    }

    private fun favoriteErrorMessage(error: Exception, authRequired: Boolean): String =
        if (authRequired) {
            error.message?.takeIf { it.isNotBlank() } ?: error.toContentLoadError().message
        } else {
            error.toContentLoadError().message
        }

    private fun loadComicActions() {
        actionDiscovery =
            viewModelScope.launch {
                val actions =
                    try {
                        application.pluginCatalog
                            .describe(pluginId)
                            .actionsInScope(PluginActionScope.COMIC)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // A source that cannot describe itself simply offers no comic actions.
                        emptyList()
                    }
                _state.value = _state.value.copy(comicActions = actions)
            }
    }

    fun chapterContext(chapter: ChapterSummary): JsonElement? =
        chapter.opaqueContext ?: _state.value.detail?.opaqueContext ?: routeOpaqueContext

    fun toggleBookmark() {
        val expected = session.value
        val previousState = _state.value.isBookmarked ?: return
        val nextState = !previousState
        val mutationVersion = ++bookmarkMutationVersion
        pendingBookmark = nextState
        _state.value = _state.value.copy(isBookmarked = nextState)
        viewModelScope.launch {
            try {
                bookmarkMutationMutex.withLock {
                    if (mutationVersion != bookmarkMutationVersion) return@withLock
                    withContext(Dispatchers.IO) {
                        application.onlineContentRepository.setReference(
                            pluginId = pluginId,
                            sourceId = sourceId,
                            reference = OnlineUserReference.BOOKMARK,
                            present = nextState,
                        )
                    }
                    persistedBookmarkState = nextState
                    if (mutationVersion == bookmarkMutationVersion) pendingBookmark = null
                }
                if (mutationVersion == bookmarkMutationVersion) {
                    if (nextState) afterShelved(expected, mutationVersion)
                    else
                        _actionFeedback.value =
                            OnlineComicActionFeedback("已移出书架，阅读记录和网站收藏不变", false)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (mutationVersion == bookmarkMutationVersion) {
                    pendingBookmark = null
                    _state.value =
                        _state.value.copy(
                            isBookmarked = persistedBookmarkState,
                            operationError = error.message?.let { "书架状态保存失败：$it" } ?: "书架状态保存失败",
                        )
                }
            }
        }
    }

    private fun refresh(force: Boolean) {
        val generation = ++refreshGeneration
        refreshJob?.cancel()
        refreshJob =
            viewModelScope.launch {
                _state.value = _state.value.copy(operationError = null)
                val repository = application.onlineContentRepository
                val startup =
                    withContext(Dispatchers.IO) {
                        val installed = application.pluginManager.installed()
                        val plugin = installed.firstOrNull { it.state.pluginId == pluginId }
                        StartupSnapshot(
                            sourceName = plugin?.manifest?.name ?: pluginId,
                            pluginVersion = plugin?.state?.activeVersion,
                            record = runCatchingStorage { repository.get(pluginId, sourceId) },
                        )
                    }
                publishSnapshot(startup)

                val cached = startup.record
                if (!force && cached.isFresh(startup.pluginVersion, clockMs(), ttlMs)) {
                    _state.value =
                        _state.value.copy(
                            isInitialLoading = false,
                            isRefreshing = false,
                            isStale = false,
                        )
                    return@launch
                }

                _state.value =
                    _state.value.copy(
                        isInitialLoading = _state.value.detail == null,
                        isRefreshing = _state.value.detail != null,
                        isStale =
                            cached?.detail != null ||
                                cached?.chapters?.isNotEmpty() == true ||
                                cached?.chaptersFetchedAtMs?.let { it > 0L } == true,
                    )
                try {
                    val loadedDetail =
                        application.pluginCatalog.detail(
                            pluginId,
                            PluginDetailRequest(sourceId, routeOpaqueContext),
                        )
                    _state.value =
                        _state.value.copy(
                            detail = loadedDetail,
                            isInitialLoading = false,
                            isRefreshing = true,
                        )
                    persistDetail(loadedDetail, startup.pluginVersion)

                    val loadedChapters =
                        application.pluginCatalog.chapters(
                            pluginId,
                            PluginChapterRequest(
                                sourceId,
                                loadedDetail.opaqueContext ?: routeOpaqueContext,
                            ),
                        )
                    _state.value =
                        _state.value.copy(
                            chapters = loadedChapters.chapters,
                            hasLoadedChapters = true,
                            isStale = false,
                        )
                    persistChapters(loadedChapters, startup.pluginVersion)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    markUnavailable(error)
                    _state.value =
                        _state.value.copy(
                            // 分类器对未知类别保留原始文案（插件自带的往往更具体）
                            operationError = error.toContentLoadError().message
                        )
                } finally {
                    if (generation == refreshGeneration) {
                        _state.value =
                            _state.value.copy(isInitialLoading = false, isRefreshing = false)
                    }
                }
            }
    }

    private fun publishSnapshot(startup: StartupSnapshot) {
        val record = startup.record
        _state.value =
            _state.value.copy(
                sourceName = startup.sourceName,
                detail = record?.detail ?: _state.value.detail,
                chapters = record?.chapters ?: _state.value.chapters,
                hasLoadedChapters = record?.chaptersFetchedAtMs?.let { it > 0L } == true,
                isInitialLoading = record?.detail == null && _state.value.detail == null,
            )
    }

    private suspend fun persistDetail(detail: ComicDetail, pluginVersion: String?) {
        runCatchingStorage {
            application.onlineContentRepository.recordDetail(pluginId, detail, pluginVersion)
        }
    }

    private suspend fun persistChapters(
        response: com.exio.inkleaf.plugin.PluginChaptersResponse,
        pluginVersion: String?,
    ) {
        runCatchingStorage {
            application.onlineContentRepository.recordChapters(pluginId, response, pluginVersion)
        }
    }

    private suspend fun markUnavailable(error: Exception) {
        runCatchingStorage {
            application.onlineContentRepository.setAvailability(
                pluginId,
                sourceId,
                error.toOnlineAvailability(),
            )
        }
    }

    private suspend fun <T> runCatchingStorage(block: () -> T): T? =
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }

    private data class StartupSnapshot(
        val sourceName: String,
        val pluginVersion: String?,
        val record: OnlineComicRecord?,
    )

    private companion object {
        const val DEFAULT_TTL_MS = 15L * 60L * 1000L
    }
}

internal fun OnlineComicRecord?.isFresh(pluginVersion: String?, nowMs: Long, ttlMs: Long): Boolean {
    val record = this ?: return false
    if (record.availability != OnlineAvailability.AVAILABLE) return false
    if (
        record.detail == null || record.detailFetchedAtMs <= 0L || record.chaptersFetchedAtMs <= 0L
    ) {
        return false
    }
    return record.detailPluginVersion == pluginVersion &&
        record.chaptersPluginVersion == pluginVersion &&
        nowMs - record.detailFetchedAtMs in 0 until ttlMs &&
        nowMs - record.chaptersFetchedAtMs in 0 until ttlMs
}

private fun String.parseJsonElementOrNull(): JsonElement? =
    runCatching { PluginContentCodec.json.parseToJsonElement(this) }.getOrNull()

private fun String.parseRouteSeedOrNull(): OnlineComicRouteSeed? =
    runCatching { PluginContentCodec.json.decodeFromString<OnlineComicRouteSeed>(this) }.getOrNull()

@Serializable
internal data class OnlineComicRouteSeed(
    val title: String,
    val subtitle: String? = null,
    val coverUrl: String? = null,
    val coverReferer: String? = null,
    val tags: List<String> = emptyList(),
) {
    fun toDetail(sourceId: String) =
        ComicDetail(
            sourceId = sourceId,
            title = title,
            subtitle = subtitle,
            cover = coverUrl?.let { com.exio.inkleaf.plugin.PageImage(it, referer = coverReferer) },
            tags = tags,
        )
}

internal fun ComicSummary.toRouteSeed() =
    OnlineComicRouteSeed(
        title = title.takeUtf8(MAX_ROUTE_TITLE_BYTES),
        subtitle = subtitle?.takeUtf8(MAX_ROUTE_SUBTITLE_BYTES),
        coverUrl = cover?.takeIf { it.headers.isEmpty() }?.url?.takeUtf8(MAX_ROUTE_URL_BYTES),
        coverReferer =
            cover?.takeIf { it.headers.isEmpty() }?.referer?.takeUtf8(MAX_ROUTE_REFERER_BYTES),
        tags =
            tags
                .take(MAX_ROUTE_SEED_TAGS)
                .map { it.takeUtf8(MAX_ROUTE_TAG_BYTES) }
                .filter { it.isNotBlank() },
    )

private fun String.takeUtf8(maxBytes: Int): String {
    if (toByteArray(StandardCharsets.UTF_8).size <= maxBytes) return this
    val result = StringBuilder()
    var index = 0
    var bytes = 0
    while (index < length) {
        val codePoint = codePointAt(index)
        val chars = String(Character.toChars(codePoint))
        val nextBytes = chars.toByteArray(StandardCharsets.UTF_8).size
        if (bytes + nextBytes > maxBytes) break
        result.append(chars)
        bytes += nextBytes
        index += Character.charCount(codePoint)
    }
    return result.toString()
}

private const val MAX_ROUTE_SEED_TAGS = 8
private const val MAX_ROUTE_TITLE_BYTES = 1024
private const val MAX_ROUTE_SUBTITLE_BYTES = 1024
private const val MAX_ROUTE_URL_BYTES = 4096
private const val MAX_ROUTE_REFERER_BYTES = 2048
private const val MAX_ROUTE_TAG_BYTES = 256

internal fun Throwable.toOnlineAvailability(): OnlineAvailability {
    val code = (this as? PluginRpcException)?.error?.code
    return when (code) {
        com.exio.inkleaf.plugin.PluginErrorCode.AUTH_REQUIRED -> OnlineAvailability.AUTH_REQUIRED
        com.exio.inkleaf.plugin.PluginErrorCode.NOT_FOUND -> OnlineAvailability.CONTENT_MISSING
        else -> OnlineAvailability.TEMPORARY_ERROR
    }
}

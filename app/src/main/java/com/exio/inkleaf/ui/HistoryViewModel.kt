package com.exio.inkleaf.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.data.ComicRepository
import com.exio.inkleaf.data.HistoryDateGrouping
import com.exio.inkleaf.data.ReadingPositionResolution
import com.exio.inkleaf.data.ReadingPositionResolver
import com.exio.inkleaf.data.ReadingSessionRepository
import com.exio.inkleaf.data.SystemReadingClock
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.HistoryRowProjection
import com.exio.inkleaf.data.db.ReadingSessionEntity
import com.exio.inkleaf.plugin.OnlineComicRecord
import com.exio.inkleaf.plugin.OnlineReadingSessionRecord
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface HistoryListItem {
    val stableKey: String

    data class DateHeader(val localDate: LocalDate, val label: String, val anchorKey: String = "") :
        HistoryListItem {
        override val stableKey: String = "date:${HistoryDateGrouping.dateKey(localDate)}:$anchorKey"
    }

    data class Session(val row: HistorySessionUi) : HistoryListItem {
        override val stableKey: String = "local:${row.id}"
    }

    data class OnlineSession(val row: OnlineHistorySessionUi) : HistoryListItem {
        override val stableKey: String = row.key
    }
}

enum class HistorySourceFilter {
    ALL,
    LOCAL,
    ONLINE,
}

internal sealed interface OnlineHistoryLoadState {
    val sessions: List<OnlineHistorySessionUi>

    data class Loading(override val sessions: List<OnlineHistorySessionUi> = emptyList()) :
        OnlineHistoryLoadState

    data class Ready(override val sessions: List<OnlineHistorySessionUi>) : OnlineHistoryLoadState

    data class Failed(override val sessions: List<OnlineHistorySessionUi>) :
        OnlineHistoryLoadState
}

internal data class HistoryTimelineState(
    val filter: HistorySourceFilter,
    val items: List<HistoryListItem>,
    val onlineState: OnlineHistoryLoadState,
)

data class HistorySessionUi(
    val id: String,
    val title: String,
    val coverPath: String?,
    val endLocationLabel: String,
    val timeRangeLabel: String,
    val durationLabel: String,
    val comicId: Long?,
    val contentAvailable: Boolean,
    val startedAt: Long,
    val timeZoneId: String,
    val endGlobalPageIndex: Int,
    val endPageIdentity: String?,
    val endSourceRevision: String,
    val sourceType: BookSourceType,
)

sealed interface HistoryEvent {
    data class SessionDeleted(val snapshot: ReadingSessionEntity, val generation: Long) : HistoryEvent

    data class OnlineSessionDeleted(val snapshot: OnlineReadingSessionRecord, val generation: Long) : HistoryEvent

    data class Message(val text: String) : HistoryEvent

    data class NavigateToReader(val comicId: Long, val page: Int) : HistoryEvent

    data class ConfirmSourceChanged(
        val comicId: Long,
        val approximatePage: Int,
        val locationLabel: String?,
    ) : HistoryEvent
}

class HistoryViewModel(app: Application) : AndroidViewModel(app) {
    private val sessionRepo = ReadingSessionRepository.getInstance(app)
    private val comicRepo = ComicRepository(app)
    private val onlineRepository = (app as InkleafApplication).onlineContentRepository
    private val clock = SystemReadingClock()
    private val eventChannel = Channel<HistoryEvent>(Channel.BUFFERED)
    private val todayRefresh = MutableStateFlow(0)
    private val sourceFilter = MutableStateFlow(HistorySourceFilter.ALL)
    private val onlineHistory =
        MutableStateFlow<OnlineHistoryLoadState>(OnlineHistoryLoadState.Loading())
    private val onlineReload = MutableStateFlow(0)
    private var onlineMutationGeneration = 0L
    private var clearGeneration = 0L
    var clearingHistory by mutableStateOf(false)
        private set
    private var lastRefreshDate: LocalDate? = null

    /** Session id currently resolving for continue-reading; null when idle. */
    var resolvingSessionId by mutableStateOf<String?>(null)
        private set

    private var resolveGeneration = 0L
    private var resolveJob: Job? = null
    // 清空时界面会取消正在显示的撤销；尚未被界面接收的旧事件也要失效。
    val events = eventChannel.receiveAsFlow().filter { event ->
        when (event) {
            is HistoryEvent.SessionDeleted -> event.generation == clearGeneration
            is HistoryEvent.OnlineSessionDeleted -> event.generation == clearGeneration
            else -> true
        }
    }

    init {
        viewModelScope.launch {
            onlineRepository.revision.combine(onlineReload) { _, _ -> Unit }.collectLatest {
                val loadGeneration = onlineMutationGeneration
                val previous = onlineHistory.value.sessions
                onlineHistory.value = OnlineHistoryLoadState.Loading(previous)
                try {
                    val sessions =
                        withContext(Dispatchers.IO) {
                            onlineRepository.list().flatMap(OnlineComicRecord::toOnlineHistorySessions)
                        }
                    if (loadGeneration != onlineMutationGeneration) return@collectLatest
                    onlineHistory.value = OnlineHistoryLoadState.Ready(sessions)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    if (loadGeneration != onlineMutationGeneration) return@collectLatest
                    // Keep the last readable snapshot. A malformed or temporarily unavailable
                    // online store must not turn local history into a loading or empty state.
                    onlineHistory.value = OnlineHistoryLoadState.Failed(previous)
                }
            }
        }
    }

    internal val timeline: StateFlow<HistoryTimelineState> =
        combine(sessionRepo.recentHistory(), onlineHistory, sourceFilter, todayRefresh) {
                local,
                onlineState,
                filter,
                _ ->
                val today =
                    Instant.ofEpochMilli(clock.nowMillis())
                        .atZone(ZoneId.systemDefault())
                        .toLocalDate()
                HistoryTimelineState(
                    filter = filter,
                    items =
                        buildHistoryTimeline(
                            local,
                            onlineState.sessions,
                            filter,
                            today,
                            Locale.getDefault(),
                        ),
                    onlineState = onlineState,
                )
            }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                HistoryTimelineState(
                    filter = HistorySourceFilter.ALL,
                    items = emptyList(),
                    onlineState = OnlineHistoryLoadState.Loading(),
                ),
            )

    fun selectSource(filter: HistorySourceFilter) {
        if (filter != sourceFilter.value) cancelPendingResolve()
        sourceFilter.value = filter
    }

    fun retryOnlineHistory() {
        onlineReload.value += 1
    }

    fun refreshDateLabels() {
        val today =
            Instant.ofEpochMilli(clock.nowMillis()).atZone(ZoneId.systemDefault()).toLocalDate()
        if (today == lastRefreshDate) return
        lastRefreshDate = today
        todayRefresh.value += 1
    }

    fun continueReading(session: HistorySessionUi) {
        if (!session.contentAvailable || session.comicId == null) return
        if (resolvingSessionId == session.id) return
        resolveJob?.cancel()
        val generation = ++resolveGeneration
        resolvingSessionId = session.id
        val job =
            viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val comic =
                        comicRepo.getComic(session.comicId)?.takeUnless {
                            it.isMissing || it.isDraft
                        }
                    if (comic == null) {
                        if (generation == resolveGeneration) {
                            eventChannel.send(HistoryEvent.Message("漫画内容当前不可用"))
                        }
                        return@launch
                    }
                    val volume =
                        try {
                            comicRepo.openBook(comic)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            if (generation == resolveGeneration) {
                                eventChannel.send(HistoryEvent.Message("漫画内容当前不可用"))
                            }
                            return@launch
                        }
                    try {
                        val resolution =
                            ReadingPositionResolver.resolve(
                                sourceType = session.sourceType,
                                storedSourceRevision = session.endSourceRevision,
                                storedGlobalPage = session.endGlobalPageIndex,
                                pageIdentity = session.endPageIdentity,
                                currentSourceRevision = volume.sourceRevision,
                                currentPageCount = volume.totalPageCount,
                                findPageByIdentity = volume::findPageByIdentity,
                            )
                        if (generation != resolveGeneration) return@launch
                        when (resolution) {
                            is ReadingPositionResolution.Ready -> {
                                eventChannel.send(
                                    HistoryEvent.NavigateToReader(comic.id, resolution.globalPage)
                                )
                            }
                            is ReadingPositionResolution.SourceChanged -> {
                                val loc =
                                    volume.globalToChapterPage(resolution.approximateGlobalPage)
                                val label =
                                    formatEndLocation(
                                        chapterTitle = volume.chapterTitle(loc.chapterIndex),
                                        pageIndex = loc.pageIndex,
                                    )
                                eventChannel.send(
                                    HistoryEvent.ConfirmSourceChanged(
                                        comicId = comic.id,
                                        approximatePage = resolution.approximateGlobalPage,
                                        locationLabel = label,
                                    )
                                )
                            }
                            is ReadingPositionResolution.Unavailable -> {
                                eventChannel.send(HistoryEvent.Message(resolution.message))
                            }
                        }
                    } finally {
                        volume.close()
                    }
                } finally {
                    if (generation == resolveGeneration) {
                        resolvingSessionId = null
                        resolveJob = null
                    }
                }
            }
        resolveJob = job
        job.start()
    }

    fun deleteSession(sessionId: String) {
        if (clearingHistory) return
        val generation = clearGeneration
        viewModelScope.launch {
            try {
                val snapshot = sessionRepo.deletePermanent(sessionId)
                if (snapshot != null && generation == clearGeneration) {
                    eventChannel.send(HistoryEvent.SessionDeleted(snapshot, generation))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                eventChannel.send(HistoryEvent.Message("删除阅读记录失败"))
            }
        }
    }

    fun restoreSession(snapshot: ReadingSessionEntity) {
        viewModelScope.launch {
            try {
                sessionRepo.restorePermanent(snapshot)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                eventChannel.send(HistoryEvent.Message("恢复阅读记录失败"))
            }
        }
    }

    internal fun deleteOnlineSession(session: OnlineHistorySessionUi) {
        if (clearingHistory) return
        val generation = clearGeneration
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(
                        onlineRepository.removeReadingSession(
                            session.stored.content,
                            session.stored.sessionId,
                        )
                    )
                }
                updateOnlineHistorySnapshot { sessions ->
                    sessions.filterNot { it.key == session.key }
                }
                if (generation == clearGeneration) {
                    eventChannel.send(HistoryEvent.OnlineSessionDeleted(session.stored, generation))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                eventChannel.send(HistoryEvent.Message("删除在线阅读记录失败"))
            }
        }
    }

    fun restoreOnlineSession(snapshot: OnlineReadingSessionRecord) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { onlineRepository.recordReadingSession(snapshot) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                eventChannel.send(HistoryEvent.Message("恢复在线阅读记录失败"))
            }
        }
    }

    fun clearHistory() {
        if (clearingHistory) return
        clearingHistory = true
        clearGeneration++
        cancelPendingResolve()
        viewModelScope.launch {
            try {
                clearAllSessions()
            } finally {
                clearingHistory = false
            }
        }
    }

    private suspend fun clearAllSessions() {
        var localFailed = false
        var onlineFailed = false
        try {
            sessionRepo.clearHistory()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            localFailed = true
        }
        try {
            withContext(Dispatchers.IO) { onlineRepository.clearReadingSessions() }
            updateOnlineHistorySnapshot { emptyList() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            onlineFailed = true
        }
        eventChannel.send(
            HistoryEvent.Message(
                when {
                    !localFailed && !onlineFailed -> "已清空阅读历史"
                    localFailed && onlineFailed -> "清空阅读历史失败"
                    localFailed -> "已清空在线历史，本地历史清空失败"
                    else -> "已清空本地历史，在线历史清空失败"
                }
            )
        )
    }

    internal fun openOnlineSession(
        session: OnlineHistorySessionUi,
        onOpen: (OnlineReaderTarget) -> Unit,
    ) {
        cancelPendingResolve()
        if (session.availability.canOpenReader()) {
            onOpen(session.target)
        } else {
            viewModelScope.launch {
                eventChannel.send(HistoryEvent.Message(session.availability.displayLabel()))
            }
        }
    }

    fun cancelPendingResolve() {
        resolveGeneration += 1
        resolveJob?.cancel()
        resolveJob = null
        resolvingSessionId = null
    }

    private fun updateOnlineHistorySnapshot(
        transform: (List<OnlineHistorySessionUi>) -> List<OnlineHistorySessionUi>
    ) {
        onlineMutationGeneration += 1
        val current = onlineHistory.value
        val sessions = transform(current.sessions)
        onlineHistory.value =
            when (current) {
                is OnlineHistoryLoadState.Loading -> current.copy(sessions = sessions)
                is OnlineHistoryLoadState.Ready -> current.copy(sessions = sessions)
                is OnlineHistoryLoadState.Failed -> current.copy(sessions = sessions)
            }
        // 写入通知可能比 IO 返回更早触发读取。该读取已经失效，必须有下一次读取结束加载。
        if (current is OnlineHistoryLoadState.Loading) retryOnlineHistory()
    }
}

private fun OnlineComicRecord.toOnlineHistorySessions(): List<OnlineHistorySessionUi> =
    readingSessions.map { session ->
        val end = session.end
        val title = session.titleSnapshot.ifBlank { titleSnapshot() }
        OnlineHistorySessionUi(
            key = "online:${key.pluginId}:${key.sourceId}:${session.sessionId}",
            title = title,
            endLocationLabel = formatEndLocation(chapterTitle(end), end.pageIndex, title),
            timeRangeLabel =
                formatTimeRange(session.startedAtMs, session.endedAtMs, session.timeZoneId),
            durationLabel = formatDuration(session.activeReadingMillis),
            cover = detail?.cover,
            availability = availability,
            target = readerTarget(end),
            stored = session,
        )
    }

internal fun buildHistoryTimeline(
    local: List<HistoryRowProjection>,
    online: List<OnlineHistorySessionUi>,
    filter: HistorySourceFilter,
    today: LocalDate,
    locale: Locale,
): List<HistoryListItem> {
    data class TimedItem(
        val startedAt: Long,
        val zoneId: String,
        val stableKey: String,
        val item: HistoryListItem,
    )

    val localItems =
        if (filter != HistorySourceFilter.ONLINE) {
            local.map { row ->
                val item = row.toHistoryListItem()
                TimedItem(row.startedAt, row.timeZoneId, item.stableKey, item)
            }
        } else {
            emptyList()
        }
    val onlineItems =
        if (filter != HistorySourceFilter.LOCAL) {
            online.map { row ->
                val item = HistoryListItem.OnlineSession(row)
                TimedItem(row.stored.startedAtMs, row.stored.timeZoneId, item.stableKey, item)
            }
        } else {
            emptyList()
        }
    val result = mutableListOf<HistoryListItem>()
    var previousDate: LocalDate? = null
    (localItems + onlineItems)
        .sortedWith(
            compareByDescending<TimedItem>(TimedItem::startedAt)
                .thenByDescending(TimedItem::stableKey)
        )
        .forEach { timed ->
            val date = HistoryDateGrouping.sessionLocalDate(timed.startedAt, timed.zoneId)
            if (date != previousDate) {
                result +=
                    HistoryListItem.DateHeader(
                        localDate = date,
                        label = HistoryDateGrouping.labelFor(date, today, locale),
                        anchorKey = timed.stableKey,
                    )
                previousDate = date
            }
            result += timed.item
        }
    return result
}

private fun HistoryRowProjection.toHistoryListItem(): HistoryListItem =
    HistoryListItem.Session(toUi())

private fun HistoryRowProjection.toUi(): HistorySessionUi {
    val available = comicId != null && isMissing != true && isDraft != true
    val title =
        when {
            available && !currentTitle.isNullOrBlank() -> currentTitle
            else -> titleSnapshot
        }
    return HistorySessionUi(
        id = id,
        title = title,
        coverPath = coverPath.takeIf { available },
        endLocationLabel = formatEndLocation(endChapterTitle, endPageIndex, title),
        timeRangeLabel = formatTimeRange(startedAt, endedAt, timeZoneId),
        durationLabel = formatDuration(activeReadingMillis),
        comicId = comicId.takeIf { available },
        contentAvailable = available,
        startedAt = startedAt,
        timeZoneId = timeZoneId,
        endGlobalPageIndex = endGlobalPageIndex,
        endPageIdentity = endPageIdentity,
        endSourceRevision = endSourceRevision,
        sourceType = sourceType,
    )
}

private fun formatEndLocation(chapterTitle: String, pageIndex: Int, bookTitle: String? = null): String {
    val page = "第 ${pageIndex + 1} 页"
    val chapter = chapterTitle.trim()
    return if (chapter.isEmpty() || chapter == bookTitle?.trim()) page else "$chapter · $page"
}

private fun formatTimeRange(startedAt: Long, endedAt: Long, zoneId: String): String {
    val zone = runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneId.systemDefault())
    val start = Instant.ofEpochMilli(startedAt).atZone(zone).toLocalTime()
    val end = Instant.ofEpochMilli(endedAt).atZone(zone).toLocalTime()
    val fmt = DateTimeFormatter.ofPattern("HH:mm")
    return "${start.format(fmt)}-${end.format(fmt)}"
}

private fun formatDuration(activeMillis: Long): String {
    val totalMinutes = (activeMillis / 60_000L).coerceAtLeast(0L)
    return if (totalMinutes < 1L) {
        "阅读不足 1 分钟"
    } else {
        "阅读 $totalMinutes 分钟"
    }
}

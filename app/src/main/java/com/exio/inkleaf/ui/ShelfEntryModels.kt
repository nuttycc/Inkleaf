package com.exio.inkleaf.ui

import com.exio.inkleaf.data.ShelfFilter
import com.exio.inkleaf.data.ShelfGroupFilter
import com.exio.inkleaf.data.ShelfSourceFilter
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.ChapterEntity
import com.exio.inkleaf.data.db.ComicEntity
import com.exio.inkleaf.data.db.GroupWithCount
import com.exio.inkleaf.data.db.OnlineComicGroupEntity
import com.exio.inkleaf.data.lastReadPdfChapter
import com.exio.inkleaf.plugin.ChapterSummary
import com.exio.inkleaf.plugin.OnlineComicRecord
import com.exio.inkleaf.plugin.OnlineUserReference

internal data class ShelfProgress(val currentPage: Int, val totalPages: Int)

internal val ComicEntity.appOwned
    get() =
        sourceType == BookSourceType.IMPORTED_ARCHIVE || sourceType == BookSourceType.CREATED_ALBUM

internal sealed interface ShelfEntry {
    val key: String
    val title: String
    val sortTimeMs: Long
    val onShelf: Boolean

    data class Local(val comic: ComicEntity, val chapters: List<ChapterEntity>) : ShelfEntry {
        override val key = "local:${comic.id}"
        override val title = comic.title
        override val sortTimeMs = maxOf(comic.lastReadAt, comic.addedAt)
        override val onShelf = comic.onShelf
        val currentChapter = comic.lastReadPdfChapter(chapters)?.takeUnless { it.isMissing }
        val missingPosition =
            comic.sourceType == BookSourceType.PDF_SERIES &&
                comic.lastReadAt > 0 && currentChapter == null
        val progress =
            if (comic.lastReadAt == 0L || missingPosition) null
            else wholeComicProgress(comic, chapters, currentChapter)
        val newChapterCount = chapters.count { it.isNew && !it.isMissing }
        val nextUpdate =
            if (comic.isMissing) null
            else chapters.nextUpdate(currentChapter) { it.isNew && !it.isMissing }
    }

    data class Online(val record: OnlineComicRecord, val groupId: Long?) : ShelfEntry {
        override val key = "online:${record.key.pluginId}:${record.key.sourceId}"
        override val title = record.detail?.title ?: record.key.sourceId
        override val sortTimeMs = record.lastSeenAtMs
        override val onShelf = OnlineUserReference.BOOKMARK in record.references
    }
}

internal data class ShelfUiState(
    val entries: List<ShelfEntry>,
    val library: List<ShelfEntry.Local>,
    val resume: List<ShelfEntry>,
)

internal enum class ShelfSection(val label: String) {
    ALL("全部"),
    RESUME("继续阅读"),
    UNREAD("未读"),
    UPDATES("有更新"),
    OWNED("副本和图册"),
    LINKED("使用原文件");

    fun select(entries: List<ShelfEntry>, folderId: Long?, query: String): List<ShelfEntry> {
        val title = query.trim()
        val matches =
            entries.filter { entry ->
                val local = (entry as? ShelfEntry.Local)?.comic
                entry.title.contains(title, ignoreCase = true) &&
                    (folderId == null || local?.folderId == folderId) &&
                    when (this) {
                        OWNED -> local?.appOwned == true
                        LINKED -> local?.appOwned == false
                        RESUME -> entry.readAt > 0
                        UNREAD -> entry.readAt == 0L
                        UPDATES -> entry.updateTime > 0
                        ALL -> true
                    }
            }
        return when (this) {
            RESUME -> matches.sortedByDescending { it.readAt }
            UPDATES -> matches.sortedByDescending { it.updateTime }
            else -> matches
        }
    }
}

internal val ShelfEntry.readAt: Long
    get() =
        when (this) {
            is ShelfEntry.Local -> comic.lastReadAt
            is ShelfEntry.Online -> record.position?.updatedAtMs ?: 0L
        }

internal val ShelfEntry.updateTime: Long
    get() =
        when (this) {
            is ShelfEntry.Local -> if (nextUpdate != null) comic.updatedAt else 0L
            is ShelfEntry.Online ->
                record.updatedAtMs.takeIf { record.newChapterIds.isNotEmpty() } ?: 0L
        }

/** Prefer the next unread addition in reading order. A late insertion may be behind the reader. */
private inline fun <T> List<T>.nextUpdate(current: T?, isUpdate: (T) -> Boolean): T? {
    var first: T? = null
    var afterCurrent = current == null
    for (chapter in this) {
        if (chapter == current) afterCurrent = true
        else if (isUpdate(chapter)) {
            if (afterCurrent) return chapter
            if (first == null) first = chapter
        }
    }
    return first
}

internal fun List<ChapterSummary>.nextOnlineUpdate(
    currentId: String?,
    newIds: Set<String>,
): ChapterSummary? {
    if (newIds.isEmpty()) return null
    return nextUpdate(firstOrNull { it.chapterId == currentId }) {
        it.available && it.chapterId in newIds
    }
}

internal fun OnlineComicRecord.resumeTarget(): OnlineReaderTarget? {
    if (!availability.canOpenReader()) return null
    val last = position
    val chapter =
        if (last == null) chapters.singleOrNull()
        else chapters.find { it.chapterId == last.chapterId }
    if (chapter?.available == false || (chapter == null && chapters.isNotEmpty())) return null
    return OnlineReaderTarget(
        key.pluginId,
        key.sourceId,
        chapter?.chapterId ?: last?.chapterId ?: return null,
        if (last == null) chapter?.revision else last.chapterRevision,
        (chapter?.opaqueContext ?: detail?.opaqueContext)?.toString(),
        last?.pageId,
        last?.pageIndex,
    )
}

/** 在线书架条目 + 它的自定义分组；分组关系来自 Room，与在线 JSON 记录分开存储，在这里合并。 */
internal fun onlineShelfEntries(
    records: List<OnlineComicRecord>,
    memberships: List<OnlineComicGroupEntity>,
): List<ShelfEntry.Online> {
    val groupIds = memberships.associate { (it.pluginId to it.sourceId) to it.groupId }
    return records.map { record ->
        ShelfEntry.Online(record, groupIds[record.key.pluginId to record.key.sourceId])
    }
}

internal fun buildShelfEntries(
    comics: List<ComicEntity>,
    chapters: List<ChapterEntity>,
    online: List<ShelfEntry.Online>,
    filter: ShelfFilter,
): ShelfUiState {
    val chaptersByComic = chapters.groupBy(ChapterEntity::comicId)
    val library =
        comics.map { comic -> ShelfEntry.Local(comic, chaptersByComic[comic.id].orEmpty()) }
    // Reading and shelving are independent. Both views still respect source and group filters.
    val candidates =
        buildList<ShelfEntry> {
            if (filter.source != ShelfSourceFilter.ONLINE) {
                library.filterTo(this) {
                    (it.onShelf || it.readAt > 0) && filter.matchesGroup(it.comic.groupId)
                }
            }
            if (filter.source != ShelfSourceFilter.LOCAL) {
                online.filterTo(this) { filter.matchesGroup(it.groupId) }
            }
        }
    val entries =
        candidates
            .filter { it.onShelf }
            .sortedWith(
                compareByDescending<ShelfEntry>(ShelfEntry::sortTimeMs)
                    .thenBy(String.CASE_INSENSITIVE_ORDER, ShelfEntry::title)
                    .thenBy(ShelfEntry::key)
            )
    val resume = candidates.filter { it.readAt > 0 }
    return ShelfUiState(entries, library, resume)
}

private fun ShelfFilter.matchesGroup(groupId: Long?): Boolean =
    when (val target = group) {
        ShelfGroupFilter.All -> true
        ShelfGroupFilter.Ungrouped -> groupId == null
        is ShelfGroupFilter.Group -> groupId == target.id
    }

internal fun ShelfFilter.withoutGroup(groupId: Long): ShelfFilter =
    if ((group as? ShelfGroupFilter.Group)?.id == groupId) {
        copy(group = ShelfGroupFilter.All)
    } else {
        this
    }

/** Selecting the active group chip again returns to all groups. */
internal fun ShelfFilter.toggleGroup(groupId: Long): ShelfFilter =
    copy(
        group =
            if ((group as? ShelfGroupFilter.Group)?.id == groupId) ShelfGroupFilter.All
            else ShelfGroupFilter.Group(groupId)
    )

internal fun ShelfFilter.toggleUngrouped(): ShelfFilter =
    copy(
        group =
            if (group == ShelfGroupFilter.Ungrouped) ShelfGroupFilter.All
            else ShelfGroupFilter.Ungrouped
    )

/**
 * The selected group when [groups] no longer lists it. Such a filter would show a shelf that stays
 * empty with nothing explaining why.
 */
internal fun ShelfFilter.missingGroupId(groups: List<GroupWithCount>): Long? =
    (group as? ShelfGroupFilter.Group)?.id?.takeIf { id -> groups.none { it.group.id == id } }

internal fun shelfSourceLabel(source: ShelfSourceFilter): String =
    when (source) {
        ShelfSourceFilter.ALL -> "全部"
        ShelfSourceFilter.LOCAL -> "本地"
        ShelfSourceFilter.ONLINE -> "在线"
    }

internal fun shelfFilterTitle(filter: ShelfFilter, groups: List<GroupWithCount>?): String {
    val sourcePart =
        filter.source.takeUnless { it == ShelfSourceFilter.ALL }?.let(::shelfSourceLabel)
    val groupPart =
        when (val group = filter.group) {
            ShelfGroupFilter.All -> null
            ShelfGroupFilter.Ungrouped -> "未分组"
            is ShelfGroupFilter.Group ->
                groups?.firstOrNull { it.group.id == group.id }?.group?.name ?: "分组"
        }
    return listOfNotNull(sourcePart, groupPart).joinToString(" · ").ifEmpty { "全部" }
}

internal fun shelfEmptyTitle(filter: ShelfFilter): String {
    val source = filter.source.takeUnless { it == ShelfSourceFilter.ALL }?.let(::shelfSourceLabel)
    return when (filter.group) {
        is ShelfGroupFilter.Group -> source?.let { "这个分组里还没有${it}漫画" } ?: "这个分组里还没有漫画"

        ShelfGroupFilter.Ungrouped -> source?.let { "没有未分组的${it}漫画" } ?: "没有未分组的漫画"

        ShelfGroupFilter.All ->
            when (filter.source) {
                ShelfSourceFilter.ALL -> "还没有漫画"
                ShelfSourceFilter.LOCAL -> "还没有本地漫画"
                ShelfSourceFilter.ONLINE -> "还没有在线追读"
            }
    }
}

/** 分组数量 = 本地漫画数 + 当前书架上的在线漫画数；在线记录不在 Room 中，所以在这里合并。 */
internal fun withOnlineGroupCounts(
    groups: List<GroupWithCount>,
    online: List<ShelfEntry.Online>,
): List<GroupWithCount> {
    if (online.isEmpty()) return groups
    val countsByGroup =
        online
            .filter { it.onShelf }
            .mapNotNull(ShelfEntry.Online::groupId)
            .groupingBy { it }
            .eachCount()
    return groups.map { item ->
        val onlineCount = countsByGroup[item.group.id] ?: 0
        if (onlineCount == 0) item else item.copy(comicCount = item.comicCount + onlineCount)
    }
}

private fun wholeComicProgress(
    comic: ComicEntity,
    chapters: List<ChapterEntity>,
    currentChapter: ChapterEntity?,
): ShelfProgress? {
    if (comic.pageCount <= 0) return null
    if (chapters.isEmpty()) {
        return ShelfProgress(
            currentPage = (comic.lastReadPage + 1).coerceIn(1, comic.pageCount),
            totalPages = comic.pageCount,
        )
    }
    if (currentChapter == null) return null
    val currentOffset = chapters.indexOf(currentChapter)
    if (currentOffset < 0) return null
    val preceding = chapters.take(currentOffset)
    if (preceding.any { !it.isMissing && it.pageCount <= 0 }) return null
    val currentChapterPages = currentChapter.pageCount
    if (currentChapterPages <= 0) return null
    val current =
        preceding.sumOf { chapter -> if (chapter.isMissing) 0 else chapter.pageCount } +
            comic.lastReadPage +
            1
    return ShelfProgress(
        currentPage = current.coerceIn(1, comic.pageCount),
        totalPages = comic.pageCount,
    )
}

/** 在线追读卡片的阅读进度文案。使用章节标题；章节缺失时只显示页码。 无阅读位置时返回 null，由调用方显示来源名。 */
internal fun onlineProgressLabel(record: OnlineComicRecord): String? {
    val position = record.position ?: return null
    val page = position.pageIndex + 1
    val chapter = record.chapters.firstOrNull { it.chapterId == position.chapterId }
    val chapterLabel = chapter?.title?.takeIf(String::isNotBlank)
    return chapterLabel?.let { "$it · 第 $page 页" } ?: "第 $page 页"
}

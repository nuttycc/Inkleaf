package com.exio.inkleaf.data.backup

import com.exio.inkleaf.data.OnlineChapterIdentity
import com.exio.inkleaf.data.OnlineContentIdentity
import com.exio.inkleaf.data.OnlinePageLocation
import com.exio.inkleaf.plugin.ComicDetail
import com.exio.inkleaf.plugin.OnlineComicRecord
import com.exio.inkleaf.plugin.OnlinePageBookmark
import com.exio.inkleaf.plugin.OnlinePageFavorite
import com.exio.inkleaf.plugin.OnlinePageSnapshotMetadata
import com.exio.inkleaf.plugin.OnlineReadingPosition
import com.exio.inkleaf.plugin.OnlineReadingSessionRecord
import com.exio.inkleaf.plugin.OnlineUserReference
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** The portable user fields written since v1. Repository caches and plugin state stay local. */
@Serializable
internal class OnlineComicSnapshot private constructor(
    private val key: ContentKey,
    private val detail: Detail? = null,
    private val position: Position? = null,
    private val references: Set<Reference> = emptySet(),
    private val lastSeenAtMs: Long = 0L,
    private val pageBookmarks: List<PageBookmark> = emptyList(),
    private val pageFavorites: List<PageFavorite> = emptyList(),
    private val readingSessions: List<Session> = emptyList(),
) {
    // Older decoders also accepted explicit cache defaults. Keep these keys readable without
    // making them arguments of the portable writer or passing them to the repository.
    private val detailFetchedAtMs: Long = 0L
    private val detailPluginVersion: String? = null
    private val chapters: List<CachedChapter> = emptyList()
    private val chaptersRevision: String? = null
    private val chaptersFetchedAtMs: Long = 0L
    private val chaptersPluginVersion: String? = null
    private val availability: Availability = Availability.AVAILABLE
    private val newChapterIds: Set<String> = emptySet()
    private val updatedAtMs: Long = 0L

    companion object {
        fun from(record: OnlineComicRecord) =
            OnlineComicSnapshot(
                key = record.key.snapshot(),
                detail = record.detail?.let { Detail(it.sourceId, it.title, it.subtitle) },
                position = record.position?.snapshot(),
                references = record.references.mapTo(linkedSetOf()) { Reference.from(it) },
                lastSeenAtMs = record.lastSeenAtMs,
                pageBookmarks = record.pageBookmarks.map { it.snapshot() },
                pageFavorites = record.pageFavorites.map { it.snapshotForBackup() },
                readingSessions = record.readingSessions.map { it.snapshot() },
            )
    }

    // Rebuild validated identities, sessions and image metadata during manifest decode, before
    // any local rows or files are published. The online repository still owns its separate merge.
    fun toRecord() =
        OnlineComicRecord(
            key = key.toIdentity(),
            detail = detail?.let { ComicDetail(it.sourceId, it.title, it.subtitle) },
            position = position?.toPosition(),
            references = references.mapTo(linkedSetOf()) { it.local },
            lastSeenAtMs = lastSeenAtMs,
            pageBookmarks = pageBookmarks.map { it.toBookmark() },
            pageFavorites = pageFavorites.map { it.toFavorite() },
            readingSessions = readingSessions.map { it.toSession() },
        )
}

@Serializable
private enum class Reference(val local: OnlineUserReference) {
    FAVORITE(OnlineUserReference.FAVORITE),
    HISTORY(OnlineUserReference.HISTORY),
    BOOKMARK(OnlineUserReference.BOOKMARK),
    PAGE_FAVORITE(OnlineUserReference.PAGE_FAVORITE);

    companion object {
        fun from(reference: OnlineUserReference) = entries.single { it.local == reference }
    }
}

@Serializable
private class Detail(val sourceId: String, val title: String, val subtitle: String? = null) {
    private val description: String? = null
    private val cover: CachedCover? = null
    private val tags: List<String> = emptyList()
    private val status: String? = null
    private val opaqueContext: JsonElement? = null
}

@Serializable
private class CachedCover(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val referer: String? = null,
)

@Serializable
private class CachedChapter(
    val chapterId: String,
    val title: String,
    val number: Double? = null,
    val publishedAt: String? = null,
    val revision: String? = null,
    val available: Boolean = true,
    val opaqueContext: JsonElement? = null,
)

@Serializable
private enum class Availability {
    AVAILABLE,
    PLUGIN_UNINSTALLED,
    PLUGIN_INCOMPATIBLE,
    AUTH_REQUIRED,
    CONTENT_MISSING,
    TEMPORARY_ERROR,
}

@Serializable
private class ContentKey(val pluginId: String, val sourceId: String) {
    fun toIdentity() = OnlineContentIdentity(pluginId, sourceId)
}

private fun OnlineContentIdentity.snapshot() = ContentKey(pluginId, sourceId)

@Serializable
private class Position(
    val chapterId: String,
    val pageId: String? = null,
    val pageIndex: Int,
    val chapterRevision: String? = null,
    val updatedAtMs: Long,
) {
    fun toPosition() =
        OnlineReadingPosition(
            chapterId = chapterId,
            pageId = pageId,
            pageIndex = pageIndex,
            chapterRevision = chapterRevision,
            updatedAtMs = updatedAtMs,
        )
}

private fun OnlineReadingPosition.snapshot() =
    Position(
        chapterId = chapterId,
        pageId = pageId,
        pageIndex = pageIndex,
        chapterRevision = chapterRevision,
        updatedAtMs = updatedAtMs,
    )

@Serializable private class ChapterKey(val content: ContentKey, val chapterId: String)

@Serializable private class Fallback(val chapterRevision: String, val pageIndex: Int)

@Serializable
private class PageKey(
    val chapter: ChapterKey,
    val pageId: String? = null,
    val fallback: Fallback? = null,
)

@Serializable
private class Location(
    val identity: PageKey,
    val pageIndex: Int,
    val chapterRevision: String? = null,
) {
    fun toLocation(): OnlinePageLocation {
        val chapter = identity.chapter
        val fallback = identity.fallback
        require((identity.pageId != null) != (fallback != null))
        if (fallback != null) {
            require(fallback.pageIndex == pageIndex && fallback.chapterRevision == chapterRevision)
        }
        return OnlinePageLocation.create(
            chapter = OnlineChapterIdentity(chapter.content.toIdentity(), chapter.chapterId),
            pageId = identity.pageId,
            pageIndex = pageIndex,
            chapterRevision = chapterRevision,
        )
    }
}

private fun OnlinePageLocation.snapshot() =
    Location(
        identity =
            PageKey(
                chapter = ChapterKey(identity.chapter.content.snapshot(), identity.chapter.chapterId),
                pageId = identity.pageId,
                fallback = identity.fallback?.let { Fallback(it.chapterRevision, it.pageIndex) },
            ),
        pageIndex = pageIndex,
        chapterRevision = chapterRevision,
    )

@Serializable
private class PageBookmark(
    val location: Location,
    val chapterTitleSnapshot: String? = null,
    val addedAtMs: Long,
) {
    fun toBookmark() = OnlinePageBookmark(location.toLocation(), chapterTitleSnapshot, addedAtMs)
}

private fun OnlinePageBookmark.snapshot() =
    PageBookmark(location.snapshot(), chapterTitleSnapshot, addedAtMs)

@Serializable
private class ImageMetadata(
    val relativePath: String,
    val mimeType: String,
    val byteCount: Long,
    val width: Int,
    val height: Int,
    val writtenAtMs: Long,
) {
    fun toMetadata() =
        OnlinePageSnapshotMetadata(
            relativePath = relativePath,
            mimeType = mimeType,
            byteCount = byteCount,
            width = width,
            height = height,
            writtenAtMs = writtenAtMs,
        )
}

@Serializable
private class PageFavorite(
    val location: Location,
    val chapterTitleSnapshot: String? = null,
    val snapshot: ImageMetadata,
    val addedAtMs: Long,
) {
    fun toFavorite() =
        OnlinePageFavorite(
            location = location.toLocation(),
            chapterTitleSnapshot = chapterTitleSnapshot,
            snapshot = snapshot.toMetadata(),
            addedAtMs = addedAtMs,
        )
}

private fun OnlinePageFavorite.snapshotForBackup(): PageFavorite {
    val extension = File(snapshot.relativePath).extension
    require(extension.isNotBlank()) { "relativePath must not be blank" }
    return PageFavorite(
        location = location.snapshot(),
        chapterTitleSnapshot = chapterTitleSnapshot,
        snapshot =
            ImageMetadata(
                relativePath = extension,
                mimeType = snapshot.mimeType,
                byteCount = snapshot.byteCount,
                width = snapshot.width,
                height = snapshot.height,
                writtenAtMs = snapshot.writtenAtMs,
            ),
        addedAtMs = addedAtMs,
    )
}

@Serializable
private class Session(
    val sessionId: String,
    val content: ContentKey,
    val titleSnapshot: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val activeReadingMillis: Long,
    val timeZoneId: String,
    val start: Location,
    val end: Location,
) {
    fun toSession() =
        OnlineReadingSessionRecord(
            sessionId = sessionId,
            content = content.toIdentity(),
            titleSnapshot = titleSnapshot,
            startedAtMs = startedAtMs,
            endedAtMs = endedAtMs,
            activeReadingMillis = activeReadingMillis,
            timeZoneId = timeZoneId,
            start = start.toLocation(),
            end = end.toLocation(),
        )
}

private fun OnlineReadingSessionRecord.snapshot() =
    Session(
        sessionId = sessionId,
        content = content.snapshot(),
        titleSnapshot = titleSnapshot,
        startedAtMs = startedAtMs,
        endedAtMs = endedAtMs,
        activeReadingMillis = activeReadingMillis,
        timeZoneId = timeZoneId,
        start = start.snapshot(),
        end = end.snapshot(),
    )

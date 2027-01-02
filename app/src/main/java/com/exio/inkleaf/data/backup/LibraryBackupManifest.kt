package com.exio.inkleaf.data.backup

import com.exio.inkleaf.data.RESTORED_MISSING_PDF_PREFIX
import com.exio.inkleaf.data.RESTORED_PDF_PREFIX
import com.exio.inkleaf.data.ReadingSessionMapping
import com.exio.inkleaf.data.db.AlbumPageEntity
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.BookmarkEntity
import com.exio.inkleaf.data.db.ChapterEntity
import com.exio.inkleaf.data.db.ComicEntity
import com.exio.inkleaf.data.db.ComicGroupEntity
import com.exio.inkleaf.data.db.FavoritePageEntity
import com.exio.inkleaf.data.db.OnlineComicGroupEntity
import com.exio.inkleaf.data.db.ReadingSessionEntity
import com.exio.inkleaf.plugin.OnlineComicRecord
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Working rows for capture and merge. Only the explicit v1–v3 manifest below crosses the wire. */
internal class BackupContents(
    val version: Int,
    val groups: List<ComicGroupEntity>,
    val comics: List<ComicEntity>,
    val pages: List<AlbumPageEntity>,
    val bookmarks: List<BookmarkEntity>,
    val favorites: List<FavoritePageEntity>,
    val history: List<ReadingSessionEntity>,
    val online: List<OnlineComicRecord>,
    val onlineGroups: List<OnlineComicGroupEntity>,
    val archiveTimes: Map<Long, Long>,
    val chapters: List<PdfChapterSnapshot>,
) {
    val archives = comics.filter { it.sourceType == BookSourceType.IMPORTED_ARCHIVE }

    val fileCount = archives.size + pages.size + favorites.size + online.sumOf { it.pageFavorites.size }

    fun encodeManifest(): ByteArray {
        val manifest =
            LibrarySnapshot(
                version = version,
                groups = groups.map { GroupSnapshot(it.id, it.name, it.createdAt) },
                comics = comics.map { it.snapshot() },
                pages = pages.map { it.snapshot() },
                bookmarks = bookmarks.map { it.snapshot() },
                favorites = favorites.map { it.snapshot() },
                history = history.map { ReadingSessionMapping.historySnapshot(it).snapshot() },
                online = online.map { OnlineComicSnapshot.from(it) },
                onlineGroups =
                    onlineGroups.map { OnlineGroupSnapshot(it.pluginId, it.sourceId, it.groupId) },
                archiveTimes = archiveTimes,
                chapters = chapters,
            )
        return Json.encodeToString(manifest).encodeToByteArray()
    }

    companion object {
        fun decodeManifest(text: String): BackupContents {
            val data = Json.decodeFromString<LibrarySnapshot>(text)
            return BackupContents(
                version = data.version,
                groups = data.groups.map { ComicGroupEntity(it.id, it.name, it.createdAt) },
                comics = data.comics.map { it.toEntity() },
                pages = data.pages.map { it.toEntity() },
                bookmarks = data.bookmarks.map { it.toEntity() },
                favorites = data.favorites.map { it.toEntity() },
                history = data.history.map { it.toEntity() },
                online = data.online.map { it.toRecord() },
                onlineGroups =
                    data.onlineGroups.map {
                        OnlineComicGroupEntity(it.pluginId, it.sourceId, it.groupId)
                    },
                archiveTimes = data.archiveTimes,
                chapters = data.chapters,
            )
        }
    }
}

// Default Json omits default values, but writes null for required nullable fields. Both the
// presence of a default and its value are part of the format, independent of Room defaults.
@Serializable
private class LibrarySnapshot(
    val version: Int,
    val groups: List<GroupSnapshot>,
    val comics: List<ComicSnapshot>,
    val pages: List<AlbumPageSnapshot>,
    val bookmarks: List<BookmarkSnapshot>,
    val favorites: List<FavoritePageSnapshot>,
    val history: List<ReadingSessionSnapshot>,
    val online: List<OnlineComicSnapshot>,
    val onlineGroups: List<OnlineGroupSnapshot>,
    val archiveTimes: Map<Long, Long>,
    val chapters: List<PdfChapterSnapshot> = emptyList(),
)

@Serializable
private class GroupSnapshot(val id: Long = 0, val name: String, val createdAt: Long)

@Serializable
private class OnlineGroupSnapshot(val pluginId: String, val sourceId: String, val groupId: Long)

@Serializable
private enum class SnapshotSource(val local: BookSourceType) {
    EXTERNAL_ARCHIVE(BookSourceType.EXTERNAL_ARCHIVE),
    IMPORTED_ARCHIVE(BookSourceType.IMPORTED_ARCHIVE),
    PDF_SERIES(BookSourceType.PDF_SERIES),
    CREATED_ALBUM(BookSourceType.CREATED_ALBUM);

    companion object {
        fun from(source: BookSourceType) = entries.single { it.local == source }
    }
}

@Serializable
private class ComicSnapshot(
    val id: Long = 0,
    val uri: String,
    val fileKey: String,
    val title: String,
    val pageCount: Int = 0,
    val lastReadChapterIndex: Int = 0,
    val lastReadPage: Int = 0,
    val coverPath: String? = null,
    val addedAt: Long,
    val lastReadAt: Long = 0,
    val folderId: Long? = null,
    val groupId: Long? = null,
    val isMissing: Boolean = false,
    val sourceType: SnapshotSource = SnapshotSource.EXTERNAL_ARCHIVE,
    val lastReadPageId: String? = null,
    val coverPageId: String? = null,
    val isDraft: Boolean = false,
    val onShelf: Boolean = true,
    val updatedAt: Long = 0,
) {
    // Paths and folder grants are device-local. The archive digest comes from the staged bytes.
    fun toEntity() =
        ComicEntity(
            id = id,
            uri = "",
            fileKey = fileKey,
            title = title,
            pageCount = pageCount,
            lastReadChapterIndex = lastReadChapterIndex,
            lastReadPage = lastReadPage,
            addedAt = addedAt,
            lastReadAt = lastReadAt,
            groupId = groupId,
            isMissing = isMissing,
            sourceType = sourceType.local,
            lastReadPageId = lastReadPageId,
            coverPageId = coverPageId,
            isDraft = isDraft,
            onShelf = onShelf,
            updatedAt = updatedAt,
        )
}

private fun ComicEntity.snapshot() =
    ComicSnapshot(
        id = id,
        uri = "",
        fileKey = fileKey,
        title = title,
        pageCount = pageCount,
        lastReadChapterIndex = lastReadChapterIndex,
        lastReadPage = lastReadPage,
        addedAt = addedAt,
        lastReadAt = lastReadAt,
        groupId = groupId,
        isMissing = isMissing,
        sourceType = SnapshotSource.from(sourceType),
        lastReadPageId = lastReadPageId,
        coverPageId = coverPageId,
        isDraft = isDraft,
        onShelf = onShelf,
        updatedAt = updatedAt,
    )

@Serializable
private class AlbumPageSnapshot(
    val id: String,
    val comicId: Long,
    val position: Int,
    val relativePath: String,
    val displayName: String,
    val extension: String,
) {
    fun toEntity() =
        AlbumPageEntity(
            id = id,
            comicId = comicId,
            position = position,
            relativePath = "",
            displayName = displayName,
            extension = extension,
        )
}

private fun AlbumPageEntity.snapshot() =
    AlbumPageSnapshot(
        id = id,
        comicId = comicId,
        position = position,
        relativePath = "",
        displayName = displayName,
        extension = extension,
    )

@Serializable
private class BookmarkSnapshot(
    val id: Long = 0,
    val comicId: Long,
    val targetKey: String,
    val pageIdentity: String?,
    val sourceRevision: String,
    val globalPageIndex: Int,
    val chapterIndex: Int,
    val pageIndex: Int,
    val chapterTitle: String,
    val addedAt: Long,
) {
    fun toEntity() =
        BookmarkEntity(
            id = id,
            comicId = comicId,
            targetKey = targetKey,
            pageIdentity = pageIdentity,
            sourceRevision = sourceRevision,
            globalPageIndex = globalPageIndex,
            chapterIndex = chapterIndex,
            pageIndex = pageIndex,
            chapterTitle = chapterTitle,
            addedAt = addedAt,
        )
}

private fun BookmarkEntity.snapshot() =
    BookmarkSnapshot(
        id = id,
        comicId = comicId,
        targetKey = targetKey,
        pageIdentity = pageIdentity,
        sourceRevision = sourceRevision,
        globalPageIndex = globalPageIndex,
        chapterIndex = chapterIndex,
        pageIndex = pageIndex,
        chapterTitle = chapterTitle,
        addedAt = addedAt,
    )

@Serializable
private class FavoritePageSnapshot(
    val id: Long = 0,
    val sourceComicId: Long,
    val sourceFileKey: String,
    val sourceTitle: String,
    val pageIndex: Int,
    val pageIdentity: String? = null, // Absent in v1/v2: keep the original page index.
    val pageCount: Int,
    val imagePath: String,
    val thumbnailPath: String?,
    val addedAt: Long,
) {
    fun toEntity() =
        FavoritePageEntity(
            id = id,
            sourceComicId = sourceComicId,
            sourceFileKey = sourceFileKey,
            sourceTitle = sourceTitle,
            pageIndex = pageIndex,
            pageIdentity = pageIdentity,
            pageCount = pageCount,
            imagePath = imagePath,
            thumbnailPath = null,
            addedAt = addedAt,
        )
}

private fun FavoritePageEntity.snapshot() =
    FavoritePageSnapshot(
        id = id,
        sourceComicId = sourceComicId,
        sourceFileKey = sourceFileKey,
        sourceTitle = sourceTitle,
        pageIndex = pageIndex,
        pageIdentity = pageIdentity,
        pageCount = pageCount,
        imagePath = File(imagePath).extension,
        thumbnailPath = null,
        addedAt = addedAt,
    )

@Serializable
private class ReadingSessionSnapshot(
    val id: String,
    val comicFileKey: String,
    val titleSnapshot: String,
    val sourceType: SnapshotSource,
    val status: String,
    val startedAt: Long,
    val lastCheckpointAt: Long,
    val endedAt: Long?,
    val activeReadingMillis: Long,
    val endReason: String?,
    val timeZoneId: String,
    val isPermanent: Boolean,
    val resumableSlot: Int?,
    val startPageIdentity: String?,
    val startGlobalPageIndex: Int,
    val startChapterIndex: Int,
    val startPageIndex: Int,
    val startChapterTitle: String,
    val startSourceRevision: String,
    val checkpointPageIdentity: String?,
    val checkpointGlobalPageIndex: Int,
    val checkpointChapterIndex: Int,
    val checkpointPageIndex: Int,
    val checkpointChapterTitle: String,
    val checkpointSourceRevision: String,
    val endPageIdentity: String?,
    val endGlobalPageIndex: Int?,
    val endChapterIndex: Int?,
    val endPageIndex: Int?,
    val endChapterTitle: String?,
    val endSourceRevision: String?,
) {
    fun toEntity() =
        ReadingSessionEntity(
            id = id,
            comicFileKey = comicFileKey,
            titleSnapshot = titleSnapshot,
            sourceType = sourceType.local,
            status = status,
            startedAt = startedAt,
            lastCheckpointAt = lastCheckpointAt,
            endedAt = endedAt,
            activeReadingMillis = activeReadingMillis,
            endReason = endReason,
            timeZoneId = timeZoneId,
            isPermanent = isPermanent,
            resumableSlot = resumableSlot,
            startPageIdentity = startPageIdentity,
            startGlobalPageIndex = startGlobalPageIndex,
            startChapterIndex = startChapterIndex,
            startPageIndex = startPageIndex,
            startChapterTitle = startChapterTitle,
            startSourceRevision = startSourceRevision,
            checkpointPageIdentity = checkpointPageIdentity,
            checkpointGlobalPageIndex = checkpointGlobalPageIndex,
            checkpointChapterIndex = checkpointChapterIndex,
            checkpointPageIndex = checkpointPageIndex,
            checkpointChapterTitle = checkpointChapterTitle,
            checkpointSourceRevision = checkpointSourceRevision,
            endPageIdentity = endPageIdentity,
            endGlobalPageIndex = endGlobalPageIndex,
            endChapterIndex = endChapterIndex,
            endPageIndex = endPageIndex,
            endChapterTitle = endChapterTitle,
            endSourceRevision = endSourceRevision,
        )
}

private fun ReadingSessionEntity.snapshot() =
    ReadingSessionSnapshot(
        id = id,
        comicFileKey = comicFileKey,
        titleSnapshot = titleSnapshot,
        sourceType = SnapshotSource.from(sourceType),
        status = status,
        startedAt = startedAt,
        lastCheckpointAt = lastCheckpointAt,
        endedAt = endedAt,
        activeReadingMillis = activeReadingMillis,
        endReason = endReason,
        timeZoneId = timeZoneId,
        isPermanent = isPermanent,
        resumableSlot = resumableSlot,
        startPageIdentity = startPageIdentity,
        startGlobalPageIndex = startGlobalPageIndex,
        startChapterIndex = startChapterIndex,
        startPageIndex = startPageIndex,
        startChapterTitle = startChapterTitle,
        startSourceRevision = startSourceRevision,
        checkpointPageIdentity = checkpointPageIdentity,
        checkpointGlobalPageIndex = checkpointGlobalPageIndex,
        checkpointChapterIndex = checkpointChapterIndex,
        checkpointPageIndex = checkpointPageIndex,
        checkpointChapterTitle = checkpointChapterTitle,
        checkpointSourceRevision = checkpointSourceRevision,
        endPageIdentity = endPageIdentity,
        endGlobalPageIndex = endGlobalPageIndex,
        endChapterIndex = endChapterIndex,
        endPageIndex = endPageIndex,
        endChapterTitle = endChapterTitle,
        endSourceRevision = endSourceRevision,
    )

/** PDF files are intentionally not payloads; this is the reconnectable chapter manifest. */
@Serializable
internal class PdfChapterSnapshot(
    val comicId: Long,
    val chapterIndex: Int,
    val pageToken: String,
    val title: String,
    val relativePath: String,
    val mimeType: String? = null,
    val size: Long? = null,
    val lastModified: Long? = null,
    val pageCount: Int,
    val isMissing: Boolean,
    val isNew: Boolean,
) {
    fun pendingChapter(localId: Long): ChapterEntity {
        val prefix = if (isMissing) RESTORED_MISSING_PDF_PREFIX else RESTORED_PDF_PREFIX
        return ChapterEntity(
            comicId = localId,
            chapterIndex = chapterIndex,
            uri = "inkleaf://restore/pdf/$localId/$pageToken",
            fileKey = "$prefix$localId:$pageToken",
            title = title,
            relativePath = relativePath,
            mimeType = mimeType,
            size = size,
            lastModified = lastModified,
            pageCount = pageCount,
            isMissing = true,
            isNew = isNew,
            pageToken = pageToken,
        )
    }
}

package com.exio.inkleaf.data

import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.data.db.AlbumPageEntity
import com.exio.inkleaf.data.db.AppDatabase
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.BookmarkEntity
import com.exio.inkleaf.data.db.ChapterEntity
import com.exio.inkleaf.data.db.ComicEntity
import com.exio.inkleaf.data.db.ComicGroupEntity
import com.exio.inkleaf.data.db.FavoritePageEntity
import com.exio.inkleaf.data.db.OnlineComicGroupEntity
import com.exio.inkleaf.data.db.ReadingSessionEntity
import com.exio.inkleaf.plugin.ComicDetail
import com.exio.inkleaf.plugin.OnlineComicRecord
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class PdfChapterSnapshot(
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

@Serializable
private data class LibrarySnapshot(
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
    /** PDF files are intentionally not payloads; this is the reconnectable chapter manifest. */
    val chapters: List<PdfChapterSnapshot> = emptyList(),
) {
    val archives
        get() = comics.filter { it.sourceType == BookSourceType.IMPORTED_ARCHIVE }

    val fileCount
        get() = archives.size + pages.size + favorites.size + online.sumOf { it.pageFavorites.size }
}

/**
 * A portable snapshot, not a database image: restore allocates all paths and local row IDs anew.
 */
internal class LibraryBackup(private val app: InkleafApplication) {
    private val db = AppDatabase.getInstance(app)
    private val online = app.onlineContentRepository
    private val resolver = app.contentResolver

    private val storage = ArchiveStorage(app)

    private data class Payload(
        val length: Long?,
        val archive: ComicEntity?,
        val open: () -> InputStream,
    )

    private suspend fun capture(): Pair<LibrarySnapshot, List<Payload>> {
        val comics = db.comicDao().observeAll().first()
        val albumIds =
            comics
                .filter { it.sourceType == BookSourceType.CREATED_ALBUM }
                .mapTo(mutableSetOf()) { it.id }
        val pages = db.albumPageDao().getAll().filter { it.comicId in albumIds }
        check(pages.map { it.comicId }.toSet() == albumIds) { "部分图册缺少页面，无法创建完整备份" }
        val seriesIds =
            comics
                .filter { it.sourceType == BookSourceType.PDF_SERIES }
                .mapTo(mutableSetOf()) { it.id }
        val chapters =
            db.chapterDao()
                .observeAll()
                .first()
                .filter { it.comicId in seriesIds }
                .map { chapter ->
                    PdfChapterSnapshot(
                        comicId = chapter.comicId,
                        chapterIndex = chapter.chapterIndex,
                        pageToken = BookmarkPageIdentity.pdfToken(chapter),
                        title = chapter.title,
                        relativePath = chapter.relativePath,
                        mimeType = chapter.mimeType,
                        size = chapter.size,
                        lastModified = chapter.lastModified,
                        pageCount = chapter.pageCount,
                        isMissing = chapter.wasMissingBeforeRestore,
                        isNew = chapter.isNew,
                    )
                }
        check(chapters.distinctBy { it.comicId to it.pageToken }.size == chapters.size) {
            "存在重复的 PDF 章节标识，无法创建可恢复的备份"
        }
        val favorites = db.favoriteDao().observeAll().first()
        val records =
            online.list().filter {
                it.references.isNotEmpty() ||
                    it.position != null ||
                    it.pageFavorites.isNotEmpty() ||
                    it.pageBookmarks.isNotEmpty() ||
                    it.readingSessions.isNotEmpty()
            }
        val archives = comics.filter { it.sourceType == BookSourceType.IMPORTED_ARCHIVE }
        val times = mutableMapOf<Long, Long>()
        val copies =
            archives.map { comic ->
                val length =
                    if (comic.inUserFolder) {
                        val document = DocumentFile.fromSingleUri(app, comic.uri.toUri())
                        times[comic.id] = document?.lastModified() ?: 0L
                        document?.length()?.takeIf { it > 0 }
                    } else {
                        val file = storage.privateFile(comic.fileKey)
                        times[comic.id] = file.lastModified()
                        file.length()
                    }
                Payload(length, comic) { storage.read(comic) }
            }
        val files =
            pages.map { resolveAlbumPageFile(app.filesDir, it.relativePath) } +
                favorites.map { File(it.imagePath) } +
                records.flatMap { record ->
                    record.pageFavorites.map(online::resolvePageFavoriteSnapshot)
                }
        val snapshot =
            LibrarySnapshot(
                version = 3,
                groups = db.comicGroupDao().observeGroupsWithCount().first().map { it.group },
                comics = comics.map { it.copy(uri = "", coverPath = null, folderId = null) },
                pages = pages.map { it.copy(relativePath = "") },
                bookmarks = db.bookmarkDao().observeAll().first().map { it.bookmark },
                favorites =
                    favorites.map {
                        it.copy(imagePath = File(it.imagePath).extension, thumbnailPath = null)
                    },
                history = db.readingSessionDao().permanentSessions().map(ReadingSessionMapping::historySnapshot),
                // Never include plugin settings, HTTP headers, image URLs or opaque plugin state.
                online =
                    records.map { record ->
                        OnlineComicRecord(
                            key = record.key,
                            detail =
                                record.detail?.let {
                                    ComicDetail(it.sourceId, it.title, it.subtitle)
                                },
                            position = record.position,
                            references = record.references,
                            lastSeenAtMs = record.lastSeenAtMs,
                            pageBookmarks = record.pageBookmarks,
                            pageFavorites =
                                record.pageFavorites.map {
                                    it.copy(
                                        snapshot =
                                            it.snapshot.copy(
                                                relativePath =
                                                    File(it.snapshot.relativePath).extension
                                            )
                                    )
                                },
                            readingSessions = record.readingSessions,
                        )
                    },
                onlineGroups = db.onlineComicGroupDao().getAll(),
                archiveTimes = times,
                chapters = chapters,
            )
        return snapshot to
            (copies + files.map { file -> Payload(file.length(), null) { file.inputStream() } })
    }

    suspend fun export(uri: Uri, progress: (String) -> Unit) =
        withContext(Dispatchers.IO) {
            ComicRepository.syncMutex.withLock {
                albumFileMutex.withLock {
                    val (snapshot, files) = capture()
                    val metadata = Json.encodeToString(snapshot).encodeToByteArray()
                    check(
                        metadata.size <= MAX_METADATA &&
                            files.size <= MAX_FILES &&
                            files.sumOf { it.length ?: 0 } <= MAX_PAYLOAD
                    ) {
                        "备份过大，请先单独导出部分副本"
                    }
                    check(files.none { it.length == 0L }) { "有副本或收藏图片缺失，未能创建完整备份" }
                    val destinationKey = ComicIdentity.safKey(uri)
                    val sources = files.asSequence().mapNotNull { it.archive }.filter { it.inUserFolder }
                    check(sources.none { ComicIdentity.safKey(it.uri.toUri()) == destinationKey }) {
                        "备份位置与原副本相同，请选择其他位置"
                    }
                    resolver.checkPickedExport(uri)
                    val output = checkNotNull(resolver.openOutputStream(uri, "wt")) { "无法写入所选位置" }
                    ZipOutputStream(output.buffered()).use { zip ->
                        currentCoroutineContext().ensureActive()
                        zip.putNextEntry(ZipEntry(MANIFEST))
                        zip.write(metadata)
                        zip.closeEntry()
                        zip.setLevel(0)
                        var remaining = MAX_PAYLOAD
                        files.forEachIndexed { index, file ->
                            progress("正在备份文件 ${index + 1} / ${files.size}")
                            zip.putNextEntry(ZipEntry("data/$index"))
                            val archive = file.archive
                            val digest = archive?.let { MessageDigest.getInstance("SHA-256") }
                            val bytes = file.open().use { copyBounded(it, zip, remaining, digest) }
                            check(bytes > 0 && (file.length == null || bytes == file.length)) {
                                "备份时文件发生变化，请丢弃未完成的备份并重试"
                            }
                            if (archive != null && digest != null) {
                                val key = "archive:${ReaderPageCacheKey.hex(digest.digest())}"
                                check(
                                    archive.archiveContentKey == null ||
                                        archive.archiveContentKey == key
                                ) {
                                    "独立副本的内容已变化，请检查文件并丢弃未完成的备份"
                                }
                                if (archive.archiveContentKey == null)
                                    db.comicDao()
                                        .rememberArchiveContentKey(archive.id, archive.uri, key)
                            }
                            remaining -= bytes
                            zip.closeEntry()
                        }
                        currentCoroutineContext().ensureActive()
                        zip.putNextEntry(ZipEntry("complete"))
                        zip.closeEntry()
                    }
                }
            }
            "已导出备份，请妥善保管该文件"
        }

    suspend fun restore(uri: Uri, progress: (String) -> Unit) =
        withContext(Dispatchers.IO) {
            val stage = File(app.cacheDir, "restore-${UUID.randomUUID()}")
            check(stage.mkdirs()) { "无法创建恢复目录" }
            try {
                val files = mutableListOf<File>()
                val archiveKeys = mutableMapOf<Long, String>()
                val input = checkNotNull(resolver.openInputStream(uri)) { "无法读取所选文件" }
                val snapshot =
                    ZipInputStream(input.buffered()).use { zip ->
                        require(zip.nextEntry?.name == MANIFEST)
                        val metadata = ByteArrayOutputStream()
                        copyBounded(zip, metadata, MAX_METADATA.toLong())
                        val data =
                            Json.decodeFromString<LibrarySnapshot>(metadata.toString("UTF-8"))
                        require(data.version in 1..2 && data.fileCount in 0..MAX_FILES)
                        require(data.comics.distinctBy { it.id }.size == data.comics.size)
                        require(data.comics.distinctBy { it.fileKey }.size == data.comics.size)
                        var left =
                            minOf(
                                MAX_PAYLOAD,
                                (stage.usableSpace - 32L * 1024 * 1024).coerceAtLeast(0),
                            )
                        val count = data.fileCount
                        val archives = data.archives
                        repeat(count) { index ->
                            progress("正在检查文件 ${index + 1} / $count")
                            // ZIP entry names and paths in the manifest never become filesystem
                            // paths.
                            require(zip.nextEntry?.name == "data/$index")
                            val file = File(stage, index.toString())
                            val comic = archives.getOrNull(index)
                            val digest = comic?.let { MessageDigest.getInstance("SHA-256") }
                            left -=
                                file.outputStream().buffered().use {
                                    copyBounded(zip, it, left, digest)
                                }
                            if (comic != null && digest != null) {
                                val key = "archive:${ReaderPageCacheKey.hex(digest.digest())}"
                                require(
                                    comic.archiveContentKey == null || comic.archiveContentKey == key
                                ) { "备份中的独立副本与记录的内容不符" }
                                require(
                                    !comic.fileKey.startsWith("archive:") || comic.fileKey == key
                                )
                                archiveKeys[comic.id] = key
                            }
                            require(file.length() > 0)
                            files += file
                        }
                        require(
                            zip.nextEntry?.name == "complete" &&
                                zip.read() == -1 &&
                                zip.nextEntry == null
                        )
                        data
                    }
                snapshot.archives.forEachIndexed { i, comic ->
                    snapshot.archiveTimes[comic.id]
                        ?.takeIf { it > 0 }
                        ?.let { files[i].setLastModified(it) }
                    ComicBook.openOwned(files[i]).close()
                }
                progress("正在合并书架和阅读数据")
                ComicRepository.syncMutex.withLock {
                    albumFileMutex.withLock {
                        val resolved = resolveArchives(snapshot, archiveKeys)
                        currentCoroutineContext().ensureActive()
                        withContext(NonCancellable) { merge(snapshot, files, resolved) }
                    }
                }
            } finally {
                stage.deleteRecursively()
            }
        }

    private data class ArchiveTarget(
        val key: String,
        val contentKey: String,
        val recoverPrivately: Boolean = false,
    )

    // A conversion keeps its own identity even if this backup contains no other copy of the bytes.
    private fun portableCopyKey(original: String, content: String): String =
        if (original == content || original.startsWith("restore:copy:")) original
        else "restore:copy:${ReaderPageCacheKey.sourceRevision(listOf(content, original))}"

    // A library can hold both a restored copy and a fresh conversion of the same document.
    // The former owns its portable key; the latter needs a second, deterministic key.
    private fun separateConversionKey(original: String, content: String): String =
        portableCopyKey("conversion:$original", content)

    /** Recognize a copy backed up on a second device when it returns to the original library. */
    private suspend fun conversionsByPortableKey(incoming: Set<String>): Map<String, ComicEntity> {
        if (incoming.none { it.startsWith("restore:copy:") }) return emptyMap()
        val originals = mutableMapOf<String, ComicEntity>()
        for (comic in db.comicDao().getBySourceType(BookSourceType.IMPORTED_ARCHIVE)) {
            if (comic.fileKey in incoming) continue
            val content = comic.archiveContentKey ?: continue
            val portable = portableCopyKey(comic.fileKey, content)
            if (portable == comic.fileKey) continue
            val separate = separateConversionKey(comic.fileKey, content)
            if (separate in incoming) originals[separate] = comic
            else if (portable in incoming) originals[portable] = comic
        }
        return originals
    }

    // Older restores sometimes gave a converted link the plain digest as its fileKey. A shared
    // completed session identifies such a restore; equal bytes alone could belong to another book.
    private suspend fun legacyRestoredCopy(
        content: String,
        history: List<ReadingSessionEntity>,
    ): ComicEntity? {
        if (history.isEmpty()) return null
        val local = db.comicDao().getByFileKey(content) ?: return null
        val sessions = db.readingSessionDao()
        return local.takeIf {
            history.any { row -> sessions.getById(row.id) == row.copy(comicFileKey = content) }
        }
    }

    /** Resolve all files before the transaction, without borrowing another book's history. */
    private suspend fun resolveArchives(
        snapshot: LibrarySnapshot,
        keys: Map<Long, String>,
    ): Map<Long, ArchiveTarget> {
        val incomingKeys = snapshot.comics.mapTo(mutableSetOf()) { it.fileKey }
        val conversions = conversionsByPortableKey(incomingKeys)
        val history = snapshot.history.groupBy { it.comicFileKey }
        val reserved =
            snapshot.comics.filterNot { it.id in keys }.mapTo(mutableSetOf()) { it.fileKey }
        val dao = db.comicDao()

        suspend fun matchCopy(
            original: String,
            portable: String,
            content: String,
        ): ArchiveStorage.CopyMatch? {
            // A device-local document ID may have been reused. Only keep it for a verified copy.
            if (original != portable) {
                storage
                    .findCopy(content, dao.getByFileKey(original), allowContentMatch = false)
                    ?.let {
                        return it
                    }
            }
            val candidate =
                dao.getByFileKey(portable)
                    ?: conversions[portable]
                    ?: if (content !in incomingKeys && content !in reserved)
                        legacyRestoredCopy(content, history[original].orEmpty())
                    else null
            if (candidate == null) return null
            return checkNotNull(storage.findCopy(content, candidate, allowContentMatch = false)) {
                "备份与本机的副本内容冲突，已保留原文件"
            }
        }

        return snapshot.archives.associate { comic ->
            val content = keys.getValue(comic.id)
            val original = comic.fileKey
            val canonical = portableCopyKey(original, content)
            val portable =
                if (canonical != original && canonical in incomingKeys)
                    separateConversionKey(original, content)
                else canonical
            val match = matchCopy(original, portable, content)
            val key = match?.comic?.fileKey ?: portable
            check(reserved.add(key)) { "备份中的多本漫画指向了同一条记录，已停止恢复" }
            if (match?.available != true) {
                val owned = storage.privateFile(key)
                check(!owned.exists() || (owned.isFile && archiveKey(owned) == content)) {
                    "已有副本与备份内容不一致，已保留原文件"
                }
            }
            val repair = match != null && !match.available && match.comic.inUserFolder
            comic.id to ArchiveTarget(key, content, recoverPrivately = repair)
        }
    }

    private suspend fun merge(
        snapshot: LibrarySnapshot,
        files: List<File>,
        resolved: Map<Long, ArchiveTarget>,
    ): String {
        val chapters = snapshot.chapters.groupBy { it.comicId }
        val seriesIds =
            snapshot.comics
                .filter { it.sourceType == BookSourceType.PDF_SERIES }
                .mapTo(mutableSetOf()) { it.id }
        require(snapshot.version >= 2 || chapters.isEmpty())
        require(seriesIds.containsAll(chapters.keys)) { "PDF 章节缺少所属漫画" }
        for (rows in chapters.values) {
            require(
                rows.all {
                    it.chapterIndex >= 0 &&
                        it.pageCount >= 0 &&
                        it.relativePath.isNotBlank() &&
                        pdfToken.matches(it.pageToken)
                }
            )
            require(rows.distinctBy { it.pageToken }.size == rows.size) { "备份中有重复的 PDF 章节" }
            val readable = rows.filterNot { it.isMissing }
            require(readable.distinctBy { it.chapterIndex }.size == readable.size) {
                "备份中的 PDF 章节顺序有冲突"
            }
        }
        val created = mutableListOf<File>()
        fun publish(source: File, target: File) {
            target.parentFile?.mkdirs()
            check(!target.exists() && source.renameTo(target)) { "无法保存备份文件，已保留原有内容" }
            created += target
        }
        val archives = snapshot.archives.mapIndexed { i, comic -> comic.id to files[i] }.toMap()
        val pages =
            snapshot.pages
                .mapIndexed { i, page -> page to files[archives.size + i] }
                .groupBy { it.first.comicId }
        val albums = snapshot.comics.filter { it.sourceType == BookSourceType.CREATED_ALBUM }
        require(pages.keys == albums.map { it.id }.toSet())
        require(snapshot.pages.distinctBy { it.id }.size == snapshot.pages.size)
        for (page in snapshot.pages) {
            require(
                page.id == UUID.fromString(page.id).toString() && extension.matches(page.extension)
            )
        }
        fun restorePage(
            id: Long,
            page: AlbumPageEntity,
            source: File,
            position: Int,
        ): AlbumPageEntity {
            val path = AlbumRepository.albumRelativePath(id, page.id, page.extension)
            publish(source, resolveAlbumPageFile(app.filesDir, path))
            return page.copy(comicId = id, position = position, relativePath = path)
        }
        val dao = db.comicDao()
        val local = mutableMapOf<String, ComicEntity>()
        val ids = mutableMapOf<Long, Long>()
        val albumPositions = mutableMapOf<String, Map<Int, Int>>()
        val albumPagePositions = mutableMapOf<String, Int>()

        suspend fun mergeAlbum(
            existing: ComicEntity,
            comic: ComicEntity,
            content: List<Pair<AlbumPageEntity, File>>,
        ) {
            // Keep local ordering; append pages added on the other device once.
            val pageDao = db.albumPageDao()
            val localPages = pageDao.getByComicId(existing.id).associateBy { it.id }
            val additions = mutableListOf<AlbumPageEntity>()
            val positions = mutableMapOf<Int, Int>()
            for ((page, source) in content) {
                val current = localPages[page.id]
                val position = current?.position ?: (localPages.size + additions.size)
                if (current != null) {
                    val file = resolveAlbumPageFile(app.filesDir, current.relativePath)
                    if (!file.exists()) publish(source, file)
                } else {
                    additions += restorePage(existing.id, page, source, position)
                }
                positions[page.position] = position
                albumPagePositions[page.id] = position
            }
            if (additions.isNotEmpty()) {
                pageDao.insertAll(additions)
                dao.updatePageCount(existing.id, localPages.size + additions.size)
            }
            // A restored database may have the album rows but none of the image files. Only
            // mark it readable once local-only pages are present as well.
            if (
                existing.isMissing &&
                localPages.values.all {
                    resolveAlbumPageFile(app.filesDir, it.relativePath).isFile
                }
            ) {
                dao.setMissing(listOf(existing.id), false)
            }
            albumPositions[comic.fileKey] = positions
            if (comic.lastReadAt > existing.lastReadAt) {
                val page =
                    content.firstOrNull { it.first.id == comic.lastReadPageId }?.first
                        ?: content[comic.lastReadPage].first
                dao.updateAlbumProgress(
                    existing.id,
                    positions.getValue(page.position),
                    page.id,
                    comic.lastReadAt,
                )
            }
        }

        var linked = 0
        val recovered = mutableListOf<ComicEntity>()
        var skippedProgress = 0
        try {
            db.withTransaction {
                val groups =
                    snapshot.groups.associate { group ->
                        require(group.name.isNotBlank())
                        val groupId =
                            db.comicGroupDao().getByName(group.name)?.id
                                ?: db.comicGroupDao().insert(group.copy(id = 0))
                        require(groupId > 0)
                        group.id to groupId
                    }
                for (original in snapshot.comics) {
                    val target = resolved[original.id]
                    val comic =
                        target?.let {
                            original.copy(fileKey = it.key, archiveContentKey = it.contentKey)
                        } ?: original
                    require(
                        comic.id > 0 &&
                            comic.fileKey.isNotBlank() &&
                            !comic.isDraft &&
                            comic.lastReadPage >= 0 &&
                            comic.lastReadChapterIndex >= 0
                    )
                    val album = comic.sourceType == BookSourceType.CREATED_ALBUM
                    val series = comic.id in seriesIds
                    val content = pages[comic.id].orEmpty().sortedBy { it.first.position }
                    require(content.indices.all { content[it].first.position == it })
                    val group = groups[comic.groupId]
                    // Album keys include a local row ID. Match by page UUID across devices instead.
                    val existing =
                        if (album) {
                            content
                                .firstNotNullOfOrNull { db.albumPageDao().getById(it.first.id) }
                                ?.let { dao.getById(it.comicId) }
                        } else dao.getByFileKey(comic.fileKey)
                    val saved =
                        if (existing != null) {
                            // A link may have been converted to an owned copy since this backup.
                            val converted =
                                comic.sourceType == BookSourceType.EXTERNAL_ARCHIVE &&
                                    existing.sourceType == BookSourceType.IMPORTED_ARCHIVE
                            require(existing.sourceType == comic.sourceType || converted) {
                                "备份与本机的漫画类型冲突"
                            }
                            if (comic.sourceType == BookSourceType.IMPORTED_ARCHIVE) {
                                val digest = checkNotNull(comic.archiveContentKey)
                                val file = storage.privateFile(existing.fileKey)
                                val repair =
                                    existing.inUserFolder && target?.recoverPrivately == true
                                if ((!existing.inUserFolder || repair) && !file.exists())
                                    publish(archives.getValue(comic.id), file)
                                if (repair) {
                                    storage.excludeRetainedFile(existing)
                                    dao.updateImportedIdentity(
                                        existing.id,
                                        Uri.fromFile(file).toString(),
                                        digest,
                                        existing.pageCount,
                                    )
                                    recovered += existing
                                } else {
                                    if (existing.archiveContentKey == null)
                                        dao.rememberArchiveContentKey(
                                            existing.id,
                                            existing.uri,
                                            digest,
                                        )
                                    if (existing.isMissing)
                                        dao.setMissing(listOf(existing.id), false)
                                }
                            }
                            if (comic.onShelf) dao.setOnShelf(existing.id, true)
                            if (existing.groupId == null && group != null)
                                dao.updateGroup(existing.id, group)
                            if (album) {
                                mergeAlbum(existing, comic, content)
                            } else if (!series && comic.lastReadAt > existing.lastReadAt) {
                                dao.updateProgress(
                                    existing.id,
                                    comic.lastReadChapterIndex,
                                    comic.lastReadPage,
                                    comic.lastReadAt,
                                )
                            }
                            checkNotNull(dao.getById(existing.id))
                        } else {
                            val file =
                                archives[comic.id]?.let { source ->
                                    // An interrupted import may already have published verified
                                    // bytes.
                                    storage.privateFile(comic.fileKey).also {
                                        if (!it.exists()) publish(source, it)
                                    }
                                }
                            val missing = !album && file == null
                            if (missing) linked++
                            val token = UUID.randomUUID().toString()
                            val id =
                                dao.insert(
                                    comic.copy(
                                        id = 0,
                                        uri =
                                            file?.let { Uri.fromFile(it).toString() }
                                                ?: "inkleaf://restore/$token",
                                        fileKey =
                                            if (album) "album:pending:$token" else comic.fileKey,
                                        groupId = group,
                                        folderId = null,
                                        pageCount = if (album) content.size else comic.pageCount,
                                        isMissing = missing,
                                        coverPath = null,
                                    )
                                )
                            check(id > 0)
                            if (album) {
                                dao.updateIdentity(
                                    id,
                                    AlbumRepository.albumUri(id),
                                    AlbumRepository.albumFileKey(id),
                                )
                                val restoredPages =
                                    content.mapIndexed { index, (page, source) ->
                                        restorePage(id, page, source, index)
                                    }
                                db.albumPageDao().insertAll(restoredPages)
                                restoredPages.forEach { page ->
                                    albumPagePositions[page.id] = page.position
                                }
                            }
                            checkNotNull(dao.getById(id))
                        }
                    if (series && !mergePdfChapters(saved, comic, chapters[comic.id].orEmpty())) {
                        skippedProgress++
                    }
                    local[original.fileKey] = saved
                    ids[comic.id] = saved.id
                }
                snapshot.bookmarks.forEach { bookmark ->
                    require(
                        bookmark.globalPageIndex >= 0 &&
                            bookmark.chapterIndex >= 0 &&
                            bookmark.pageIndex >= 0
                    )
                    val position = albumPagePositions[bookmark.pageIdentity]
                    db.bookmarkDao()
                        .insert(
                            bookmark.copy(
                                id = 0,
                                comicId = ids.getValue(bookmark.comicId),
                                globalPageIndex = position ?: bookmark.globalPageIndex,
                                pageIndex = position ?: bookmark.pageIndex,
                            )
                        )
                }
                val sessions = db.readingSessionDao()
                snapshot.history.forEach { row ->
                    ReadingSessionMapping.toCompleted(row)
                    // Deleted albums leave history behind. Their row IDs are device-local.
                    val key = local[row.comicFileKey]?.fileKey
                        ?: if (row.comicFileKey.startsWith("album:")) "restore:session:${row.id}"
                        else row.comicFileKey
                    val existing = sessions.getById(row.id)
                    if (existing == null) {
                        sessions.insert(row.copy(comicFileKey = key))
                    } else if (
                        // Only advance a checkpoint snapshot, never a live or finalized session.
                        existing.resumableSlot == null && existing.comicFileKey == key &&
                            existing.startedAt == row.startedAt &&
                            existing.endReason == ReadingSessionEndReason.UNKNOWN.name &&
                            row.activeReadingMillis >= existing.activeReadingMillis &&
                            row.lastCheckpointAt >= existing.lastCheckpointAt &&
                            (row.lastCheckpointAt > existing.lastCheckpointAt ||
                                row.activeReadingMillis > existing.activeReadingMillis ||
                                row.endReason != existing.endReason)
                    ) {
                        sessions.update(row.copy(comicFileKey = key))
                    }
                }
                snapshot.favorites.forEachIndexed { index, favorite ->
                    val comic = local[favorite.sourceFileKey]
                    val pageIdentity = favorite.pageIdentity?.takeIf(String::isNotBlank)
                    val page =
                        if (pageIdentity == null) {
                            albumPositions[favorite.sourceFileKey]?.get(favorite.pageIndex)
                                ?: favorite.pageIndex
                        } else if (comic?.sourceType == BookSourceType.CREATED_ALBUM) {
                            albumPagePositions[pageIdentity] ?: favorite.pageIndex
                        } else {
                            favorite.pageIndex
                        }
                    require(page >= 0)
                    val key =
                        comic?.fileKey ?: unlinkedFavoriteKey(favorite) ?: return@forEachIndexed
                    val existing =
                        if (pageIdentity == null) {
                            db.favoriteDao().getBySourcePage(key, page)
                        } else {
                            db.favoriteDao().getBySourcePageIdentity(key, pageIdentity)
                        }
                    if (existing == null) {
                        require(extension.matches(favorite.imagePath))
                        val target =
                            File(
                                app.filesDir,
                                "favorites/pages/${UUID.randomUUID()}.${favorite.imagePath}",
                            )
                        publish(files[archives.size + snapshot.pages.size + index], target)
                        db.favoriteDao()
                            .insert(
                                favorite.copy(
                                    id = 0,
                                    sourceComicId = comic?.id ?: 0,
                                    sourceFileKey = key,
                                    pageIndex = page,
                                    pageCount =
                                        if (comic?.sourceType == BookSourceType.CREATED_ALBUM)
                                            comic.pageCount
                                        else favorite.pageCount,
                                    imagePath = target.absolutePath,
                                    thumbnailPath = null,
                                )
                            )
                    }
                }
                val memberships =
                    db.onlineComicGroupDao().getAll().mapTo(mutableSetOf()) {
                        it.pluginId to it.sourceId
                    }
                snapshot.onlineGroups.forEach { row ->
                    if (memberships.add(row.pluginId to row.sourceId))
                        groups[row.groupId]?.let {
                            db.onlineComicGroupDao().upsert(row.copy(groupId = it))
                        }
                }
            }
        } catch (e: Throwable) {
            created.forEach { it.delete() }
            throw e
        }
        recovered.forEach { ReaderCache.wipeBook(app, it.id) }
        recovered
            .map { it.uri.toUri().archiveTree() }
            .distinct()
            .forEach { storage.releaseIfUnused(it) }
        // The online store commits independently. A retry deduplicates everything already merged.
        try {
            online.restoreUserData(
                snapshot.online,
                files.drop(archives.size + snapshot.pages.size + snapshot.favorites.size),
            )
        } catch (e: Exception) {
            throw IllegalStateException("本地数据已恢复，在线记录恢复失败，可重新导入备份", e)
        }
        return buildString {
            if (linked > 0) append("已恢复，$linked 本外部漫画需重新选择文件或关联原文件夹")
            else append("已合并书架和阅读记录，在线漫画需安装对应漫画源")
            if (recovered.isNotEmpty()) append("；${recovered.size} 本无法访问的副本已恢复到应用内，原文件未改动")
            if (skippedProgress > 0) append("；$skippedProgress 本 PDF 无法核对章节，已保留本机进度")
        }
    }

    /** Isolate deleted albums from reused row IDs. Return null for an existing original snapshot. */
    private suspend fun unlinkedFavoriteKey(favorite: FavoritePageEntity): String? {
        // The prefix survives re-export. Check the original key as well when returning home.
        val prefix = "restore:favorite:${favorite.addedAt}:"
        val original = favorite.sourceFileKey.removePrefix(prefix)
        if (!original.startsWith("album:")) return favorite.sourceFileKey
        val pageIdentity = favorite.pageIdentity?.takeIf(String::isNotBlank)
        val previous =
            if (pageIdentity == null) {
                db.favoriteDao().getBySourcePage(original, favorite.pageIndex)
            } else {
                db.favoriteDao().getBySourcePageIdentity(original, pageIdentity)
            }
        if (
            previous != null &&
                previous.addedAt == favorite.addedAt &&
                previous.sourceTitle == favorite.sourceTitle
        ) return null
        return "$prefix$original"
    }

    /**
     * The local directory owns its order. Never inject stale placeholder rows into a live series.
     */
    private suspend fun mergePdfChapters(
        local: ComicEntity,
        incoming: ComicEntity,
        rows: List<PdfChapterSnapshot>,
    ): Boolean {
        val chapterDao = db.chapterDao()
        val existing = chapterDao.getByComicId(local.id)
        val chapters =
            if (
                existing.isEmpty() && local.isMissing && local.folderId == null && rows.isNotEmpty()
            ) {
                rows.map { it.pendingChapter(local.id) }.also { chapterDao.insertAll(it) }
            } else existing
        if (incoming.lastReadAt <= local.lastReadAt) return true
        val dao = db.comicDao()
        if (rows.isEmpty() && chapters.isEmpty()) {
            if (incoming.lastReadPageId != null) return false
            dao.updateProgress(
                local.id,
                incoming.lastReadChapterIndex,
                incoming.lastReadPage,
                incoming.lastReadAt,
            )
            return true
        }
        val source =
            if (incoming.lastReadPageId != null) {
                val token =
                    BookmarkPageIdentity.pdfChapterToken(incoming.lastReadPageId, incoming.lastReadPage)
                        ?: return false
                rows.singleOrNull { it.pageToken == token }
            } else {
                // Older backups only have the index. Keep the legacy readable-row preference.
                val candidates = rows.filter { it.chapterIndex == incoming.lastReadChapterIndex }
                candidates.filterNot { it.isMissing }.ifEmpty { candidates }.singleOrNull()
            } ?: return false
        val chapter =
            chapters.singleOrNull { BookmarkPageIdentity.pdfToken(it) == source.pageToken }
                ?.takeUnless { it.wasMissingBeforeRestore } ?: return false
        dao.updateProgress(
            local.id,
            chapter.chapterIndex,
            incoming.lastReadPage,
            incoming.lastReadAt,
            BookmarkPageIdentity.pdf(chapter, incoming.lastReadPage),
        )
        return true
    }

    private suspend fun copyBounded(
        input: InputStream,
        output: OutputStream,
        limit: Long,
        digest: MessageDigest? = null,
    ): Long {
        val bytes = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val length = input.read(bytes)
            if (length < 0) return total
            total += length
            check(total <= limit) { "备份超出大小限制或设备剩余空间不足" }
            digest?.update(bytes, 0, length)
            output.write(bytes, 0, length)
        }
    }

    private companion object {
        const val MANIFEST = "inkleaf.json"
        const val MAX_METADATA = 32 * 1024 * 1024
        const val MAX_FILES = 100_000
        const val MAX_PAYLOAD = 64L * 1024 * 1024 * 1024
        val extension = Regex("[a-z0-9]{1,8}")
        val pdfToken = Regex("[a-f0-9]{64}")
    }
}

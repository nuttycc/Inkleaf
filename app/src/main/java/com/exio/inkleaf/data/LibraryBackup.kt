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

    private data class Payload(val length: Long?, val key: String?, val open: () -> InputStream)

    private suspend fun capture(): Pair<LibrarySnapshot, List<Payload>> {
        val comics = db.comicDao().observeAll().first()
        val albumIds =
            comics
                .filter { it.sourceType == BookSourceType.CREATED_ALBUM }
                .mapTo(mutableSetOf()) { it.id }
        val pages = db.albumPageDao().getAll().filter { it.comicId in albumIds }
        check(pages.map { it.comicId }.toSet() == albumIds) { "部分图册缺少页面，无法创建完整备份" }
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
                Payload(length, comic.fileKey.takeIf { it.startsWith("archive:") }) {
                    storage.read(comic)
                }
            }
        val files =
            pages.map { resolveAlbumPageFile(app.filesDir, it.relativePath) } +
                favorites.map { File(it.imagePath) } +
                records.flatMap { record ->
                    record.pageFavorites.map(online::resolvePageFavoriteSnapshot)
                }
        val snapshot =
            LibrarySnapshot(
                version = 1,
                groups = db.comicGroupDao().observeGroupsWithCount().first().map { it.group },
                comics = comics.map { it.copy(uri = "", coverPath = null, folderId = null) },
                pages = pages.map { it.copy(relativePath = "") },
                bookmarks = db.bookmarkDao().observeAll().first().map { it.bookmark },
                favorites =
                    favorites.map {
                        it.copy(imagePath = File(it.imagePath).extension, thumbnailPath = null)
                    },
                history = db.readingSessionDao().completedSessions(),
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
                    val output = checkNotNull(resolver.openOutputStream(uri, "wt")) { "无法写入所选位置" }
                    ZipOutputStream(output.buffered()).use { zip ->
                        zip.putNextEntry(ZipEntry(MANIFEST))
                        zip.write(metadata)
                        zip.closeEntry()
                        zip.setLevel(0)
                        var remaining = MAX_PAYLOAD
                        files.forEachIndexed { index, file ->
                            progress("正在备份文件 ${index + 1} / ${files.size}")
                            zip.putNextEntry(ZipEntry("data/$index"))
                            val digest = file.key?.let { MessageDigest.getInstance("SHA-256") }
                            val bytes = file.open().use { copyBounded(it, zip, remaining, digest) }
                            check(bytes > 0 && (file.length == null || bytes == file.length)) {
                                "备份时文件发生变化，请丢弃未完成的备份并重试"
                            }
                            if (digest != null)
                                check(
                                    "archive:${ReaderPageCacheKey.hex(digest.digest())}" == file.key
                                ) {
                                    "独立副本的内容已变化，请检查文件并丢弃未完成的备份"
                                }
                            remaining -= bytes
                            zip.closeEntry()
                        }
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
                        require(data.version == 1 && data.fileCount in 0..MAX_FILES)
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
                        val resolved =
                            snapshot.archives.associate { comic ->
                                comic.id to
                                    resolveArchiveKey(comic.fileKey, archiveKeys.getValue(comic.id))
                            }
                        currentCoroutineContext().ensureActive()
                        withContext(NonCancellable) { merge(snapshot, files, resolved) }
                    }
                }
            } finally {
                stage.deleteRecursively()
            }
        }

    // A converted link may keep its original document key. That key alone cannot identify
    // the same book on another device. Only reuse it when the two copies agree byte for byte.
    private suspend fun resolveArchiveKey(original: String, content: String): String {
        if (original != content) {
            val legacy = db.comicDao().getByFileKey(original)
            if (legacy?.sourceType == BookSourceType.IMPORTED_ARCHIVE) {
                if (storage.contentKey(legacy) == content) return original
            }
        }
        val local = db.comicDao().getByFileKey(content)
        if (local?.inUserFolder == true) {
            check(storage.contentKey(local) == content) {
                "无法核对自选文件夹中的《${local.title}》，请检查文件和授权后重试"
            }
            return content
        }
        val owned = storage.privateFile(content)
        check(!owned.exists() || (owned.isFile && archiveKey(owned) == content)) {
            "已有副本与备份内容不一致，已保留原文件"
        }
        return content
    }

    private suspend fun merge(
        snapshot: LibrarySnapshot,
        files: List<File>,
        resolved: Map<Long, String>,
    ): String {
        require(snapshot.comics.distinctBy { it.id }.size == snapshot.comics.size)
        require(snapshot.comics.distinctBy { it.fileKey }.size == snapshot.comics.size)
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
                    val comic =
                        resolved[original.id]?.let { original.copy(fileKey = it) } ?: original
                    require(
                        comic.id > 0 &&
                            comic.fileKey.isNotBlank() &&
                            !comic.isDraft &&
                            comic.lastReadPage >= 0 &&
                            comic.lastReadChapterIndex >= 0
                    )
                    val album = comic.sourceType == BookSourceType.CREATED_ALBUM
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
                                val file = storage.privateFile(existing.fileKey)
                                if (!existing.inUserFolder && !file.exists())
                                    publish(archives.getValue(comic.id), file)
                                if (existing.isMissing) dao.setMissing(listOf(existing.id), false)
                            }
                            if (comic.onShelf) dao.setOnShelf(existing.id, true)
                            if (existing.groupId == null && group != null)
                                dao.updateGroup(existing.id, group)
                            if (album) {
                                mergeAlbum(existing, comic, content)
                            } else if (comic.lastReadAt > existing.lastReadAt) {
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
                                db.albumPageDao()
                                    .insertAll(
                                        content.mapIndexed { index, (page, source) ->
                                            restorePage(id, page, source, index)
                                        }
                                    )
                            }
                            checkNotNull(dao.getById(id))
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
                snapshot.history.forEach { row ->
                    ReadingSessionMapping.toCompleted(row)
                    if (db.readingSessionDao().getById(row.id) == null)
                        db.readingSessionDao()
                            .insert(
                                row.copy(
                                    comicFileKey =
                                        local[row.comicFileKey]?.fileKey ?: row.comicFileKey
                                )
                            )
                }
                snapshot.favorites.forEachIndexed { index, favorite ->
                    val comic = local[favorite.sourceFileKey]
                    val key = comic?.fileKey ?: favorite.sourceFileKey
                    val page =
                        albumPositions[favorite.sourceFileKey]?.get(favorite.pageIndex)
                            ?: favorite.pageIndex
                    require(page >= 0)
                    if (db.favoriteDao().getBySourcePage(key, page) == null) {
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
        // The online store commits independently. A retry deduplicates everything already merged.
        try {
            online.restoreUserData(
                snapshot.online,
                files.drop(archives.size + snapshot.pages.size + snapshot.favorites.size),
            )
        } catch (e: Exception) {
            throw IllegalStateException("本地数据已恢复，在线记录恢复失败，可重新导入备份", e)
        }
        return if (linked > 0) "已恢复，$linked 本外部漫画需重新选择文件或关联原文件夹" else "已合并书架和阅读记录，在线漫画需安装对应漫画源"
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
    }
}

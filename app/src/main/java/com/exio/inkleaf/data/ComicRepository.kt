package com.exio.inkleaf.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import com.exio.inkleaf.data.db.AppDatabase
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.ChapterEntity
import com.exio.inkleaf.data.db.ComicEntity
import com.exio.inkleaf.data.db.ComicGroupEntity
import com.exio.inkleaf.data.db.FolderWithCount
import com.exio.inkleaf.data.db.GroupWithCount
import com.exio.inkleaf.data.db.LibraryExclusionEntity
import com.exio.inkleaf.data.db.LibraryFolderEntity
import com.exio.inkleaf.data.db.LibraryFolderType
import com.exio.inkleaf.data.db.OnlineComicGroupEntity
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 一次全库扫描的结果汇总 */
data class ScanResult(
    val added: Int,
    val markedMissing: Int,
    val restored: Int,
    val alreadyInLibrary: Int,
    val failedFolders: List<String>, // 无法访问的目录名
    val warnings: List<String> = emptyList(),
    val seriesConfirmations: List<SeriesScanConfirmation> = emptyList(),
)

data class SeriesScanConfirmation(
    val treeUri: String,
    val folderId: Long?,
    val comicId: Long? = null,
    val displayName: String,
    val metrics: LibraryScanner.ScanMetrics,
    val legacyComicTitle: String? = null,
    val allowLargeScan: Boolean = true,
)

/** 添加库目录的首扫结果，或未添加的原因。 */
sealed interface AddFolderOutcome {
    data class Added(val scan: ScanResult) : AddFolderOutcome

    data object Duplicate : AddFolderOutcome

    data class Rejected(val message: String) : AddFolderOutcome
}

/** addOrGetComic 的结果：单本是新加入、已存在，还是从失效状态恢复 */
sealed interface AddComicOutcome {
    val comic: ComicEntity

    data class Added(override val comic: ComicEntity) : AddComicOutcome

    data class AlreadyInLibrary(override val comic: ComicEntity) : AddComicOutcome

    data class Restored(override val comic: ComicEntity) : AddComicOutcome
}

/** addSeriesFolderAndSync 的结果：已添加（含章节数）、目录已存在、或没有 PDF */
sealed interface AddSeriesFolderOutcome {
    data class Added(
        val comic: ComicEntity,
        val chaptersAdded: Int,
        val duplicateNameCount: Int,
        val inaccessibleDirectoryCount: Int,
        val skippedVirtualPdfCount: Int,
        val reconnected: Boolean = false,
    ) : AddSeriesFolderOutcome

    data class NeedsConfirmation(val request: SeriesScanConfirmation) : AddSeriesFolderOutcome

    data class HardLimit(
        val metrics: LibraryScanner.ScanMetrics,
        val limit: LibraryScanner.ScanLimit,
    ) : AddSeriesFolderOutcome

    data class Overlap(val comicTitle: String, val fileCount: Int) : AddSeriesFolderOutcome

    data class Incomplete(val discoveredPdfCount: Int, val inaccessibleDirectoryCount: Int) :
        AddSeriesFolderOutcome

    data object Duplicate : AddSeriesFolderOutcome

    data class Empty(val inaccessibleDirectoryCount: Int = 0, val skippedVirtualPdfCount: Int = 0) :
        AddSeriesFolderOutcome
}

sealed interface GroupWriteOutcome {
    data class Success(val groupId: Long? = null) : GroupWriteOutcome

    data object BlankName : GroupWriteOutcome

    data object Duplicate : GroupWriteOutcome

    data object Missing : GroupWriteOutcome
}

/** 业务数据的统一入口：ViewModel 不直接接触 DAO、文件系统和权限 API。 自身无状态（数据库是单例），随处构造无代价——所以暂时不需要依赖注入框架。 */
class ComicRepository(context: Context) {
    private val appContext = context.applicationContext
    private val db = AppDatabase.getInstance(appContext)
    private val dao = db.comicDao()
    private val folderDao = db.libraryFolderDao()
    private val exclusionDao = db.libraryExclusionDao()
    private val groupDao = db.comicGroupDao()
    private val onlineGroupDao = db.onlineComicGroupDao()
    private val scanner = LibraryScanner(appContext)
    internal val archives = ArchiveStorage(appContext)

    private sealed interface SeriesFolderSyncOutcome {
        data class Success(val added: Int, val warning: String? = null) : SeriesFolderSyncOutcome

        data class NeedsConfirmation(val request: SeriesScanConfirmation, val warning: String?) :
            SeriesFolderSyncOutcome

        data class Failed(val message: String?) : SeriesFolderSyncOutcome
    }

    fun observeAll(): Flow<List<ComicEntity>> = dao.observeAll()

    fun observeAllChapters(): Flow<List<ChapterEntity>> = db.chapterDao().observeAll()

    suspend fun getComic(id: Long): ComicEntity? = dao.getById(id)

    /** Only query the provider when the user actually opens a book's management sheet. */
    internal suspend fun describeStorage(comic: ComicEntity): String =
        withContext(Dispatchers.IO) {
            val folder = comic.folderId?.let { folderDao.getById(it)?.displayName }
            val (location, size) =
                when (comic.sourceType) {
                    BookSourceType.CREATED_ALBUM -> {
                        val pages = db.albumPageDao().getByComicId(comic.id)
                        val files =
                            pages.map { resolveAlbumPageFile(appContext.filesDir, it.relativePath) }
                        "应用内 · 图册" to
                            files
                                .takeIf { it.isNotEmpty() && it.all(File::isFile) }
                                ?.sumOf { it.length() }
                    }
                    BookSourceType.IMPORTED_ARCHIVE ->
                        if (comic.inUserFolder) {
                            val uri = comic.uri.toUri()
                            val directory =
                                DocumentFile.fromTreeUri(appContext, uri.archiveTree())?.name
                                    ?: uri.authority
                            val doc = DocumentFile.fromSingleUri(appContext, uri)
                            "独立副本 · $directory · ${doc?.name ?: comic.title}" to doc?.length()
                        } else "应用内 · 独立副本" to archives.privateFile(comic.fileKey).length()
                    BookSourceType.PDF_SERIES -> {
                        val chapters = db.chapterDao().getReadableByComicId(comic.id)
                        val bytes =
                            chapters
                                .takeIf { it.isNotEmpty() && it.all { row -> (row.size ?: 0) > 0 } }
                                ?.sumOf { checkNotNull(it.size) }
                        "PDF 文件夹 · ${folder ?: comic.title} · ${chapters.size} 章" to bytes
                    }
                    BookSourceType.EXTERNAL_ARCHIVE -> {
                        val uri = comic.uri.toUri()
                        val doc = DocumentFile.fromSingleUri(appContext, uri)
                        val name = doc?.name ?: comic.title
                        listOfNotNull("原文件", folder ?: uri.authority, name).joinToString(" · ") to
                            doc?.length()
                    }
                }
            val label = size?.takeIf { it > 0 }?.let { Formatter.formatFileSize(appContext, it) }
            "$location · ${label ?: "大小未知"}"
        }

    suspend fun setOnShelf(id: Long, value: Boolean) = dao.setOnShelf(id, value)

    suspend fun shelveFolder(folderId: Long): Int = dao.shelveFolder(folderId)

    /** 打开一本书。SAF Uri 的解析收在数据层，UI 不接触存储地址格式 */
    suspend fun openBook(comic: ComicEntity): ComicVolume {
        if (comic.sourceType == BookSourceType.CREATED_ALBUM) {
            return AlbumComicVolume(
                context = appContext,
                pages = db.albumPageDao().getByComicId(comic.id),
                title = comic.title,
            )
        }
        // Keep missing chapters in the volume so the reader can show them as disabled in the
        // chapter list. ChapterDao places them after readable chapters so live indices remain
        // contiguous even when a removed file shares an old chapterIndex with a live file.
        if (comic.sourceType == BookSourceType.IMPORTED_ARCHIVE && !comic.inUserFolder) {
            val book = ComicBook.openOwned(archives.privateFile(comic.fileKey))
            return ZipComicVolume(book, comic.title, appContext)
        }
        val chapters = db.chapterDao().getByComicId(comic.id)
        return if (comic.sourceType == BookSourceType.PDF_SERIES || chapters.isNotEmpty()) {
            PdfComicVolume(
                context = appContext,
                chapters = chapters,
                pfdResolver = { uriString ->
                    runCatching {
                            appContext.contentResolver.openFileDescriptor(uriString.toUri(), "r")
                        }
                        .getOrNull()
                },
            )
        } else {
            val book =
                ComicBook.open(appContext, comic.uri.toUri(), comic.id, comic.archiveContentKey)
            ZipComicVolume(book, comic.title, appContext)
        }
    }

    fun observeGroups(): Flow<List<GroupWithCount>> = groupDao.observeGroupsWithCount()

    fun observeOnlineGroups(): Flow<List<OnlineComicGroupEntity>> = onlineGroupDao.observeAll()

    suspend fun groupExists(id: Long): Boolean = groupDao.getById(id) != null

    suspend fun createGroup(name: String): GroupWriteOutcome {
        val normalized = normalizeGroupName(name) ?: return GroupWriteOutcome.BlankName
        if (groupDao.getByName(normalized) != null) return GroupWriteOutcome.Duplicate
        val id =
            groupDao.insert(
                ComicGroupEntity(name = normalized, createdAt = System.currentTimeMillis())
            )
        return if (id == -1L) {
            GroupWriteOutcome.Duplicate
        } else {
            GroupWriteOutcome.Success(id)
        }
    }

    suspend fun renameGroup(id: Long, name: String): GroupWriteOutcome {
        val normalized = normalizeGroupName(name) ?: return GroupWriteOutcome.BlankName
        val group = groupDao.getById(id) ?: return GroupWriteOutcome.Missing
        val sameNameGroup = groupDao.getByName(normalized)
        if (sameNameGroup != null && sameNameGroup.id != group.id) {
            return GroupWriteOutcome.Duplicate
        }
        if (group.name != normalized) {
            groupDao.updateName(id, normalized)
        }
        return GroupWriteOutcome.Success(id)
    }

    suspend fun deleteGroup(id: Long) {
        // Group and online memberships share one database, so a single transaction covers both.
        db.withTransaction {
            onlineGroupDao.clearGroup(id)
            groupDao.deleteKeepingComics(id)
        }
    }

    suspend fun setComicGroup(comicId: Long, groupId: Long?): GroupWriteOutcome =
        db.withTransaction {
            if (groupId != null && groupDao.getById(groupId) == null) {
                GroupWriteOutcome.Missing
            } else {
                dao.updateGroup(comicId, groupId)
                GroupWriteOutcome.Success(groupId)
            }
        }

    suspend fun setOnlineComicGroup(
        pluginId: String,
        sourceId: String,
        groupId: Long?,
    ): GroupWriteOutcome =
        db.withTransaction {
            if (groupId != null && groupDao.getById(groupId) == null) {
                GroupWriteOutcome.Missing
            } else {
                if (groupId == null) {
                    onlineGroupDao.delete(pluginId, sourceId)
                } else {
                    onlineGroupDao.upsert(OnlineComicGroupEntity(pluginId, sourceId, groupId))
                }
                GroupWriteOutcome.Success(groupId)
            }
        }

    /** A normal import shelves the book; explicit repair only changes the document it reads. */
    suspend fun addOrGetComic(uri: Uri, reconnectId: Long? = null): AddComicOutcome =
        withContext(Dispatchers.IO) {
            val uriString = uri.toString()
            // A picked document and the same document discovered via its tree share a key.
            val fileKey =
                ComicIdentity.safKey(uri).takeIf { it.startsWith("saf:") }
                    ?: ComicIdentity.fileKey(appContext, uri)
            val title = guessTitle(uri)
            syncMutex.withLock {
                val match = findArchive(uriString, fileKey, reconnectId)
                val existing =
                    if (reconnectId == null) match
                    else {
                        val target = checkNotNull(dao.getById(reconnectId)) { "漫画已移除" }
                        check(target.sourceType == BookSourceType.EXTERNAL_ARCHIVE) {
                            "保存方式已变化，请重新选择漫画"
                        }
                        check(match == null || match.id == target.id) { "所选文件已属于另一本漫画" }
                        target
                    }
                val resolver = appContext.contentResolver
                val grants = persistedReadGrants()
                // A failed root scan records a folder issue without marking every book missing.
                // A fresh direct grant cannot make the old tree-document URI readable again.
                val lostGrant =
                    existing?.sourceType == BookSourceType.EXTERNAL_ARCHIVE &&
                        existing.readGrantUri() !in grants
                val pageCount =
                    validateArchiveLink(
                        uri,
                        existing?.takeIf { reconnectId != null || it.isMissing || lostGrant },
                    )
                if (
                    existing?.inUserFolder == true &&
                        ComicIdentity.safKey(existing.uri.toUri()) == fileKey
                ) {
                    // A grant for the picked URI does not restore access to the saved tree URI.
                    check(existing.readGrantUri() in grants) { "请重新授权文件夹或选择恢复独立副本" }
                    val actual =
                        checkNotNull(archives.contentKey(existing)) { "无法访问原副本，请重新授权文件夹或选择恢复独立副本" }
                    check(
                        existing.archiveContentKey == null || existing.archiveContentKey == actual
                    ) {
                        "所选文件与原副本不一致，已保留原记录"
                    }
                    if (existing.archiveContentKey == null)
                        dao.rememberArchiveContentKey(existing.id, existing.uri, actual)
                    return@withLock db.withTransaction { existingComicOutcome(existing) }
                }
                check(existing == null || existing.sourceType == BookSourceType.EXTERNAL_ARCHIVE) {
                    "该位置曾保存过副本，请改用独立副本以核对内容"
                }
                val direct =
                    reconnectId != null || existing?.folderId == null || existing.isMissing || lostGrant
                val acquire = direct && uri !in grants
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    if (acquire)
                        resolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    val result =
                        try {
                            saveArchiveLink(
                                uriString,
                                fileKey,
                                title,
                                pageCount,
                                existing,
                                direct,
                                shelve = reconnectId == null,
                            )
                        } catch (error: Throwable) {
                            if (acquire) releaseDocument(uri)
                            throw error
                        }
                    if (direct && existing != null) {
                        ReaderCache.wipeBook(appContext, existing.id)
                        if (existing.folderId == null && existing.uri != uriString)
                            releaseDocument(existing.uri.toUri())
                    }
                    result
                }
            }
        }

    private suspend fun saveArchiveLink(
        uri: String,
        fileKey: String,
        title: String,
        pageCount: Int,
        existing: ComicEntity?,
        direct: Boolean,
        shelve: Boolean,
    ): AddComicOutcome =
        db.withTransaction {
            exclusionDao.deleteByFileKey(fileKey)
            if (existing == null) {
                val id =
                    dao.insert(
                        ComicEntity(
                            uri = uri,
                            fileKey = fileKey,
                            title = title,
                            pageCount = pageCount,
                            addedAt = System.currentTimeMillis(),
                        )
                    )
                check(id > 0) { "漫画已存在，请重新选择" }
                return@withTransaction AddComicOutcome.Added(checkNotNull(dao.getById(id)))
            }
            if (direct) dao.reconnect(existing.id, null, uri)
            dao.updatePageCount(existing.id, pageCount)
            val current = checkNotNull(dao.getById(existing.id))
            if (shelve) existingComicOutcome(current.copy(isMissing = existing.isMissing))
            else AddComicOutcome.Restored(current)
        }

    // Keep fileKey stable for sessions, favorites and repeated restores. A file selected directly
    // and the same document seen through a tree can have different URI strings.
    private suspend fun findArchive(
        uri: String,
        key: String,
        reconnectId: Long? = null,
    ): ComicEntity? {
        dao.getByUri(uri)?.let {
            return it
        }
        dao.getByFileKey(key)?.let { book ->
            check(
                book.id == reconnectId ||
                    book.sourceType != BookSourceType.EXTERNAL_ARCHIVE ||
                    !book.uri.startsWith("content://") ||
                    ComicIdentity.safKey(book.uri.toUri()) == ComicIdentity.safKey(uri.toUri())
            ) {
                "该文件的记录已关联到其他位置，请在原书中重新选择文件"
            }
            return book
        }
        if (!key.startsWith("saf:")) return null
        val current =
            dao.getStandaloneDocumentUris().firstOrNull { ComicIdentity.safKey(it.toUri()) == key }
        return current?.let { dao.getByUri(it) }
    }

    /** Called under syncMutex. Never use the book's old cache to validate the replacement. */
    private suspend fun validateArchiveLink(uri: Uri, target: ComicEntity?): Int {
        val probeId = Long.MIN_VALUE
        return try {
            validateAndCloseArchive(ComicBook.open(appContext, uri, probeId), target)
        } finally {
            ReaderCache.wipeBook(appContext, probeId)
        }
    }

    /** Validate the exact bytes being linked or copied before reusing a library row. */
    private suspend fun validateAndCloseArchive(book: ComicBook, target: ComicEntity?): Int {
        try {
            if (target == null) return book.pageCount
            check(target.lastReadAt == 0L || target.lastReadPage in 0 until book.pageCount) {
                "原进度超出所选文件的页数，请确认是同一本漫画"
            }
            val anchors =
                db.bookmarkDao()
                    .getForComic(target.id)
                    .mapNotNull { it.pageIdentity }
                    .filter { it.startsWith("zip-v1:") }
                    .toMutableSet()
            for (index in 0 until book.pageCount) {
                if (anchors.isEmpty()) break
                book.pageIdentity(index)?.let { anchors.remove(it) }
            }
            check(anchors.isEmpty()) { "所选文件与原书的书签不匹配，请确认是同一本漫画" }
            return book.pageCount
        } finally {
            book.close()
        }
    }

    private fun persistedReadGrants(): Set<Uri> =
        appContext.contentResolver.persistedUriPermissions
            .asSequence()
            .filter { it.isReadPermission }
            .map { it.uri }
            .toSet()

    private fun ComicEntity.readGrantUri(): Uri {
        val document = uri.toUri()
        return if (folderId != null || inUserFolder) document.archiveTree() else document
    }

    private fun releaseDocument(uri: Uri) {
        if (uri.scheme == "content")
            runCatching {
                appContext.contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
    }

    // Some share providers only allow the original stream to be opened once.
    suspend fun previewComic(uri: Uri): ComicEntity =
        ComicEntity(
            uri = uri.toString(),
            fileKey = ComicIdentity.safKey(uri),
            title = guessTitle(uri),
            addedAt = 0,
        )

    suspend fun importComic(uri: Uri, replaceId: Long? = null): AddComicOutcome =
        importArchive(previewComic(uri), replaceId, preview = null)

    internal suspend fun importPreview(comic: ComicEntity, volume: ComicVolume): AddComicOutcome =
        importArchive(comic, replaceId = null, preview = (volume as? ZipComicVolume)?.archiveFile)

    /** An unavailable destination must not prevent recovery from an exported CBZ. */
    internal suspend fun restoreCopy(id: Long, uri: Uri) =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                val book = checkNotNull(dao.getById(id)) { "漫画已移除" }
                check(book.sourceType == BookSourceType.IMPORTED_ARCHIVE && book.isMissing) {
                    "副本状态已变化，请返回书库重试"
                }
                val staged = File(appContext.filesDir, "imported/restore.tmp")
                staged.parentFile?.mkdirs()
                try {
                    val key = copyImportedComic(uri, staged, null)
                    val count = validateAndCloseArchive(ComicBook.openOwned(staged), book)
                    // A pre-v22 conversion may be unavailable before its first digest is recorded.
                    check(
                        if (book.archiveContentKey != null) key == book.archiveContentKey
                        else count == book.pageCount
                    ) {
                        "所选文件与原副本不一致，已保留原记录"
                    }
                    currentCoroutineContext().ensureActive()
                    val saved = archives.publish(staged, book.title, book.fileKey, key, root = null)
                    withContext(NonCancellable) {
                        try {
                            db.withTransaction {
                                archives.excludeRetainedFile(book)
                                dao.updateImportedIdentity(id, saved.uri, key, count)
                            }
                        } catch (error: Throwable) {
                            saved.rollback()
                            throw error
                        }
                        ReaderCache.wipeBook(appContext, id)
                        if (book.inUserFolder)
                            archives.releaseIfUnused(book.uri.toUri().archiveTree())
                    }
                } finally {
                    staged.delete()
                }
            }
        }

    private suspend fun importArchive(
        source: ComicEntity,
        replaceId: Long?,
        preview: File?,
    ): AddComicOutcome =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                val match = findArchive(source.uri, source.fileKey)
                val linked = match?.takeIf { it.sourceType == BookSourceType.EXTERNAL_ARCHIVE }
                val target =
                    if (replaceId == null) linked
                    else {
                        val comic = checkNotNull(dao.getById(replaceId)) { "漫画已移除" }
                        check(comic.sourceType == BookSourceType.EXTERNAL_ARCHIVE) { "只能重新选择外部文件" }
                        check(comic.uri == source.uri) { "原文件已变化，请重新选择漫画" }
                        comic
                    }

                // A single staging file under the process-wide lock is safe to reuse after a crash.
                val directory = File(appContext.filesDir, "imported").apply { mkdirs() }
                val staged = File(directory, "import.tmp")
                try {
                    val key = copyImportedComic(source.uri.toUri(), staged, preview)
                    val pageCount = validateAndCloseArchive(ComicBook.openOwned(staged), target)
                    // Converting a link preserves its own history even if another copy exists.
                    val copy = if (target == null) archives.findCopy(key, match) else null
                    if (copy != null && copy.available) {
                        return@withLock db.withTransaction {
                            val current = checkNotNull(dao.getById(copy.comic.id))
                            if (current.archiveContentKey == null)
                                dao.rememberArchiveContentKey(current.id, current.uri, key)
                            existingComicOutcome(current.copy(archiveContentKey = key))
                        }
                    }
                    val previous = target ?: copy?.comic
                    val fileKey = previous?.fileKey ?: key
                    currentCoroutineContext().ensureActive()
                    val saved = archives.publish(staged, source.title, fileKey, key)
                    withContext(NonCancellable) {
                        val outcome =
                            try {
                                saveImportedComic(
                                    fileKey,
                                    key,
                                    saved.uri,
                                    source.title,
                                    pageCount,
                                    shelve = replaceId == null,
                                )
                            } catch (error: Throwable) {
                                saved.rollback()
                                throw error
                            }
                        if (previous != null) ReaderCache.wipeBook(appContext, previous.id)
                        if (target != null && target.folderId == null)
                            releaseDocument(target.uri.toUri())
                        if (previous?.inUserFolder == true)
                            archives.releaseIfUnused(previous.uri.toUri().archiveTree())
                        outcome
                    }
                } finally {
                    staged.delete()
                }
            }
        }

    private suspend fun saveImportedComic(
        fileKey: String,
        contentKey: String,
        uri: String,
        title: String,
        pageCount: Int,
        shelve: Boolean,
    ): AddComicOutcome =
        db.withTransaction {
            val current = dao.getByFileKey(fileKey)
            if (current == null) {
                val id =
                    dao.insert(
                        ComicEntity(
                            uri = uri,
                            fileKey = fileKey,
                            title = title,
                            pageCount = pageCount,
                            addedAt = System.currentTimeMillis(),
                            sourceType = BookSourceType.IMPORTED_ARCHIVE,
                            archiveContentKey = contentKey,
                        )
                    )
                check(id > 0) { "漫画已存在，请重新选择" }
                return@withTransaction AddComicOutcome.Added(checkNotNull(dao.getById(id)))
            }
            archives.excludeRetainedFile(current)
            if (shelve) dao.setOnShelf(current.id, true)
            dao.updateImportedIdentity(current.id, uri, contentKey, pageCount)
            val updated = checkNotNull(dao.getById(current.id))
            when {
                !current.onShelf && updated.onShelf -> AddComicOutcome.Added(updated)
                current.isMissing -> AddComicOutcome.Restored(updated)
                else -> AddComicOutcome.AlreadyInLibrary(updated)
            }
        }

    private suspend fun copyImportedComic(uri: Uri, staged: File, preview: File?): String =
        try {
            val input =
                preview?.takeIf { it.isFile }?.inputStream()
                    ?: appContext.contentResolver.openInputStream(uri)
                    ?: throw ComicOpenException("无法读取所选文件")
            input.use { source -> staged.outputStream().use { archiveKey(source, it) } }
        } catch (error: SecurityException) {
            throw ComicOpenException("没有权限读取该文件，无法导入", error)
        } catch (error: FileNotFoundException) {
            throw ComicOpenException("找不到原文件，无法导入", error)
        } catch (error: IOException) {
            throw ComicOpenException("保存漫画副本失败：${error.message}", error)
        }

    suspend fun saveProgress(id: Long, sourceType: BookSourceType, progress: ChapterProgress) {
        val page = progress.pageIndex
        if (sourceType == BookSourceType.CREATED_ALBUM) {
            val pageId = db.albumPageDao().getIdByPosition(id, page)
            dao.updateAlbumProgress(id, page, pageId, System.currentTimeMillis())
        } else if (sourceType == BookSourceType.PDF_SERIES) {
            val chapterId = progress.chapterId ?: return
            db.withTransaction {
                val chapter = db.chapterDao().getById(id, chapterId) ?: return@withTransaction
                if (chapter.isMissing) return@withTransaction
                if (chapter.isNew) db.chapterDao().markRead(chapter.id)
                dao.updateProgress(
                    id,
                    chapter.chapterIndex,
                    page,
                    System.currentTimeMillis(),
                    BookmarkPageIdentity.pdf(chapter, page),
                )
            }
        } else {
            dao.updateProgress(id, progress.chapterIndex, page, System.currentTimeMillis())
        }
    }

    /** Runs on reader IO after the first page is ready. Persist counts before any large reads. */
    suspend fun backfillMetadata(comic: ComicEntity, volume: ComicVolume) {
        backfillPageCounts(comic, volume)
        if (
            comic.sourceType == BookSourceType.IMPORTED_ARCHIVE &&
                comic.archiveContentKey == null &&
                volume is ZipComicVolume
        ) {
            // Use the opened bytes once for pre-v22 converted links. Eviction can race this read.
            val key =
                try {
                    archiveKey(volume.archiveFile)
                } catch (_: IOException) {
                    null
                }
            if (key != null) dao.rememberArchiveContentKey(comic.id, comic.uri, key)
        }
        currentCoroutineContext().ensureActive()
        if (comic.coverPath != null && File(comic.coverPath).exists()) return
        val cover =
            try {
                val page = comic.coverPageId?.let(volume::findPageByIdentity) ?: 0
                Covers.createReaderCover(appContext, comic.id, volume, page)
            } catch (e: CancellationException) {
                throw e
            } catch (_: OutOfMemoryError) {
                // The reader is already displaying a bitmap; leave the cover for a later open.
                return
            } catch (_: Exception) {
                null
            }
        if (cover != null) {
            applyGeneratedCover(comic, cover)
        } else if (comic.coverPath != null) {
            dao.updateCoverIfUnchanged(comic.id, comic.coverPath, null)
        }
    }

    private suspend fun backfillPageCounts(comic: ComicEntity, volume: ComicVolume) {
        val total = volume.totalPageCount
        val chapters = (volume as? PdfComicVolume)?.chapters.orEmpty()
        val changes =
            chapters.mapIndexedNotNull { index, chapter ->
                val count = volume.chapterPageCount(index)
                if (count > 0 && count != chapter.pageCount) chapter.id to count else null
            }
        if (comic.pageCount == total && changes.isEmpty()) return

        // A scan may have replaced or reordered chapters while the first page was decoding.
        // Use the opened rows' IDs and validate the snapshot in the same transaction as the writes.
        db.withTransaction {
            val current = dao.getById(comic.id) ?: return@withTransaction
            if (
                current.uri != comic.uri || current.fileKey != comic.fileKey ||
                    current.sourceType != comic.sourceType || current.pageCount != comic.pageCount
            ) return@withTransaction
            if (chapters.isNotEmpty()) {
                val rows = db.chapterDao().getByComicId(comic.id)
                if (rows.size != chapters.size) return@withTransaction
                rows.forEachIndexed { index, row ->
                    // Saving progress can clear isNew without changing the source.
                    val opened = chapters[index]
                    if (row != opened && row != opened.copy(isNew = row.isNew)) return@withTransaction
                }
            }
            if (current.pageCount != total) dao.updatePageCount(comic.id, total)
            changes.forEach { (id, count) -> db.chapterDao().updatePageCount(id, count) }
        }
    }

    suspend fun setCoverFromPage(
        comicId: Long,
        volume: ComicVolume,
        page: Int,
    ): Unit = withContext(Dispatchers.IO) {
        if (page !in 0 until volume.totalPageCount) {
            throw IllegalArgumentException("页码超出范围")
        }
        val cover =
            try {
                Covers.createReaderCover(appContext, comicId, volume, page) ?: error("封面生成失败")
            } catch (e: OutOfMemoryError) {
                throw ComicOpenException("内存不足，无法生成封面", e)
            }
        // A background cover can land while this page decodes. Read the path we actually replace
        // inside the write transaction, otherwise that file becomes an orphan.
        withContext(NonCancellable) {
            val previous =
                try {
                    replaceReaderCover(comicId, volume, page, cover)
                } catch (error: Throwable) {
                    cover.delete()
                    throw error
                }
            if (previous != null && previous != cover.absolutePath) File(previous).delete()
        }
    }

    private suspend fun replaceReaderCover(
        comicId: Long,
        volume: ComicVolume,
        page: Int,
        cover: File,
    ): String? = db.withTransaction {
        val comic = dao.getById(comicId) ?: error("书架记录不存在")
        if (comic.sourceType == BookSourceType.CREATED_ALBUM) {
            val pageId = volume.pageIdentity(page) ?: error("图册页面不存在")
            check(db.albumPageDao().getById(pageId)?.comicId == comicId) { "图册页面不存在" }
            dao.updateAlbumCover(comicId, cover.absolutePath, pageId)
        } else {
            dao.updateCover(comicId, cover.absolutePath)
        }
        comic.coverPath
    }

    /** Permanent removal from the library. Shelf removal must only call setOnShelf. */
    suspend fun deleteComic(comic: ComicEntity) {
        if (comic.sourceType == BookSourceType.CREATED_ALBUM) {
            albumFileMutex.withLock {
                dao.deleteById(comic.id)
                deleteComicArtifacts(comic)
            }
            return
        }
        syncMutex.withLock {
            val current = dao.getById(comic.id) ?: return
            check(current.sourceType == comic.sourceType && current.uri == comic.uri) {
                "保存方式已变化，请重新确认"
            }
            db.withTransaction {
                if (comic.inUserFolder) {
                    archives.excludeRetainedFile(comic)
                } else if (shouldPersistLibraryExclusion(comic.sourceType)) {
                    exclusionDao.upsert(
                        LibraryExclusionEntity(
                            fileKey =
                                if (comic.uri.startsWith("content://"))
                                    ComicIdentity.safKey(comic.uri.toUri())
                                else comic.fileKey,
                            excludedAt = System.currentTimeMillis(),
                        )
                    )
                } else if (comic.sourceType == BookSourceType.PDF_SERIES) {
                    comic.folderId?.let { folderId ->
                        if (folderDao.getById(folderId)?.type == LibraryFolderType.SERIES) {
                            folderDao.deleteById(folderId)
                        }
                    }
                }
                dao.deleteById(comic.id)
            }
            if (comic.inUserFolder) {
                archives.releaseIfUnused(comic.uri.toUri().archiveTree())
            } else if (comic.sourceType == BookSourceType.PDF_SERIES && comic.folderId != null) {
                archives.releaseIfUnused(comic.uri.toUri())
            } else if (comic.sourceType == BookSourceType.EXTERNAL_ARCHIVE) {
                if (comic.folderId == null) releaseDocument(comic.uri.toUri())
            }
            deleteComicArtifacts(comic)
        }
    }

    fun observeFolders(): Flow<List<FolderWithCount>> = folderDao.observeFoldersWithCount()

    /** Do not occupy a detached PDF tree with an empty ZIP library. Mixed folders are valid. */
    private suspend fun detachedSeriesConflict(treeUri: Uri): AddFolderOutcome.Rejected? {
        val key = ComicIdentity.folderKey(treeUri)
        val comic = dao.getByUri(treeUri.toString()) ?: dao.getByFileKey(key) ?: return null
        if (
            comic.sourceType != BookSourceType.PDF_SERIES ||
                comic.folderId != null ||
                !comic.isMissing
        ) {
            return null
        }
        // A series moved elsewhere can still have the original folder key.
        if (
            !comic.uri.startsWith("inkleaf://restore/") &&
                ComicIdentity.folderKey(comic.uri.toUri()) != key
        ) {
            return null
        }
        try {
            if (scanner.scanFolder(treeUri).isNotEmpty()) return null
        } catch (_: LibraryScanner.FolderAccessException) {
            return AddFolderOutcome.Rejected("无法访问该目录，请重新选择文件夹")
        }
        return AddFolderOutcome.Rejected("请在本地书库长按原漫画，选择“重新关联 PDF 文件夹”")
    }

    /** Keep the same comic IDs so that reauthorizing a tree reconnects bookmarks and history. */
    suspend fun removeFolder(folder: LibraryFolderEntity) {
        syncMutex.withLock {
            db.withTransaction {
                dao.detachFolder(folder.id)
                folderDao.deleteById(folder.id)
            }
            archives.releaseIfUnused(folder.treeUri.toUri())
        }
    }

    /**
     * 添加库目录的完整编排：插库 → 首扫 → 补封面。 收在数据层，让多个入口（书架 FAB 菜单、设置页目录管理）共享同一份 业务逻辑——入口可以有多个，编排只能有一份。
     * SecurityException（树权限拿不到）原样上抛，由调用方提示用户
     */
    suspend fun addFolderAndSync(treeUri: Uri): AddFolderOutcome {
        val added =
            syncMutex.withLock {
                val uri = treeUri.toString()
                val existing = folderDao.getByTreeUri(uri)
                if (existing == null) detachedSeriesConflict(treeUri)?.let { return it }
                // An already registered tree may only need its permission renewed.
                appContext.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                if (existing != null) return@withLock false
                val name = DocumentFile.fromTreeUri(appContext, treeUri)?.name ?: "未命名目录"
                db.withTransaction {
                    if (folderDao.getByTreeUri(uri) != null) return@withTransaction false
                    folderDao.insert(
                        LibraryFolderEntity(
                            treeUri = uri,
                            displayName = name,
                            addedAt = System.currentTimeMillis(),
                        )
                    )
                    true
                }
            }
        val result = syncAllFolders()
        backfillCovers()
        if (!added && result.restored == 0 && result.added == 0 && result.failedFolders.isEmpty())
            return AddFolderOutcome.Duplicate
        return AddFolderOutcome.Added(result)
    }

    /**
     * Scans and validates a PDF tree before committing any library rows. A confirmed large import
     * repeats the metadata-only scan with soft limits disabled; no Cursor or provider state is kept
     * across the confirmation dialog.
     */
    suspend fun addSeriesFolderAndSync(
        treeUri: Uri,
        approvedLargeScan: Boolean = false,
        comicId: Long? = null,
        approvedLegacyLink: Boolean = false,
    ): AddSeriesFolderOutcome {
        if (comicId == null && folderDao.getByTreeUri(treeUri.toString()) != null) {
            return AddSeriesFolderOutcome.Duplicate
        }
        val displayName = DocumentFile.fromTreeUri(appContext, treeUri)?.name ?: "未命名目录"
        val scan =
            scanner.scanPdfsRecursively(
                treeUri = treeUri,
                confirmationThresholds =
                    if (approvedLargeScan) null else LibraryScanner.SOFT_SCAN_THRESHOLDS,
            )

        when (scan.stopReason) {
            LibraryScanner.ScanStopReason.CONFIRMATION_REQUIRED ->
                return AddSeriesFolderOutcome.NeedsConfirmation(
                    SeriesScanConfirmation(
                        treeUri = treeUri.toString(),
                        folderId = null,
                        comicId = comicId,
                        displayName = displayName,
                        metrics = scan.metrics,
                    )
                )
            LibraryScanner.ScanStopReason.HARD_LIMIT_REACHED ->
                return AddSeriesFolderOutcome.HardLimit(
                    metrics = scan.metrics,
                    limit = requireNotNull(scan.limit),
                )
            null -> Unit
        }
        if (!scan.isComplete) {
            return AddSeriesFolderOutcome.Incomplete(
                discoveredPdfCount = scan.files.size,
                inaccessibleDirectoryCount = scan.inaccessibleDirectoryCount,
            )
        }
        if (scan.files.isEmpty()) {
            return AddSeriesFolderOutcome.Empty(
                inaccessibleDirectoryCount = scan.inaccessibleDirectoryCount,
                skippedVirtualPdfCount = scan.skippedVirtualPdfCount,
            )
        }
        val outcome =
            syncMutex.withLock {
                commitSeriesScan(
                    treeUri,
                    displayName,
                    scan,
                    comicId,
                    approvedLargeScan,
                    approvedLegacyLink,
                )
            }
        try {
            backfillSeriesCover(outcome)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The directory is already linked. The reader can regenerate the cover on first open.
        }
        return outcome
    }

    /** Called under syncMutex. Recheck ownership after the scan and after any confirmation. */
    private suspend fun commitSeriesScan(
        treeUri: Uri,
        displayName: String,
        scan: LibraryScanner.PdfScanResult,
        comicId: Long?,
        approvedLargeScan: Boolean,
        approvedLegacyLink: Boolean,
    ): AddSeriesFolderOutcome {
        val uri = treeUri.toString()
        val selected = folderDao.getByTreeUri(uri)
        val byKey = dao.getByFileKey(ComicIdentity.folderKey(treeUri))
        val byUri = dao.getByUri(uri)
        val target =
            if (comicId != null) checkNotNull(dao.getById(comicId)) { "原漫画已被移除" }
            else byUri ?: byKey
        if (
            (selected != null && (comicId == null || selected.id != target?.folderId)) ||
                (byKey != null && byKey.id != target?.id) ||
                (byUri != null && byUri.id != target?.id) ||
                (comicId == null && target?.folderId != null)
        ) {
            return AddSeriesFolderOutcome.Duplicate
        }
        val previous =
            target?.folderId?.let { id ->
                val folder = folderDao.getById(id)
                check(
                    folder?.type == LibraryFolderType.SERIES &&
                        dao.getByFolderId(id).singleOrNull()?.id == target.id
                ) {
                    "原文件夹关联已变化，请重新选择漫画"
                }
                folder
            }
        findSeriesOverlap(scan.files, excludeComicId = target?.id)?.let { (title, count) ->
            return AddSeriesFolderOutcome.Overlap(title, count)
        }
        if (target != null) {
            check(target.sourceType == BookSourceType.PDF_SERIES) { "所选文件夹已用于其他漫画" }
            if (db.chapterDao().countByComicId(target.id) == 0) {
                check(
                    target.lastReadAt == 0L || target.lastReadChapterIndex in scan.files.indices
                ) {
                    "原进度超出所选文件夹的章节数，请核对文件夹"
                }
                if (!approvedLegacyLink) {
                    return AddSeriesFolderOutcome.NeedsConfirmation(
                        SeriesScanConfirmation(
                            treeUri = uri,
                            folderId = null,
                            comicId = target.id,
                            displayName = displayName,
                            metrics = scan.metrics,
                            legacyComicTitle = target.title,
                            allowLargeScan = approvedLargeScan,
                        )
                    )
                }
            }
        }

        val metrics = scan.metrics.takeIf { approvedLargeScan }
        val issue = seriesScanIssue(displayName, 0, scan.skippedVirtualPdfCount)
        val folder =
            LibraryFolderEntity(
                id = previous?.id ?: 0,
                treeUri = uri,
                displayName = displayName,
                addedAt = previous?.addedAt ?: System.currentTimeMillis(),
                type = LibraryFolderType.SERIES,
                approvedPdfCount = metrics?.pdfCount ?: 0,
                approvedDirectoryCount = metrics?.directoryCount ?: 0,
                approvedEntryCount = metrics?.entryCount ?: 0,
                scanIssueKey = issue?.first,
                scanIssue = issue?.second,
            )
        val resolver = appContext.contentResolver
        val hadReadGrant =
            resolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission }
        var acquired = false
        try {
            return db.withTransaction {
                val folderId =
                    if (previous == null) folderDao.insert(folder)
                    else {
                        folderDao.update(folder)
                        folder.id
                    }
                // Read progress again inside the transaction, after any concurrent reader save.
                val comic =
                    if (target == null) ensureSeriesComic(folder.copy(id = folderId), treeUri)
                    else {
                        dao.reconnect(target.id, folderId, uri)
                        checkNotNull(dao.getById(target.id))
                    }
                val added = syncSeriesChapters(comic, scan.files, reconnect = target != null)
                val result =
                    AddSeriesFolderOutcome.Added(
                        comic = checkNotNull(dao.getById(comic.id)),
                        chaptersAdded = added,
                        duplicateNameCount = duplicateDisplayNameCount(scan.files),
                        inaccessibleDirectoryCount = scan.inaccessibleDirectoryCount,
                        skippedVirtualPdfCount = scan.skippedVirtualPdfCount,
                        reconnected = target != null,
                    )
                // Permission failure must roll back the same transaction as the chapter updates.
                if (!hadReadGrant) {
                    resolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                    acquired = true
                }
                result
            }
        } finally {
            // Cancellation can arrive just after commit. Consult actual ownership before release.
            withContext(NonCancellable) {
                if (acquired && folderDao.getByTreeUri(uri) == null) {
                    runCatching {
                        resolver.releasePersistableUriPermission(
                            treeUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                }
                if (
                    previous != null &&
                        previous.treeUri != uri &&
                        folderDao.getById(previous.id)?.treeUri == uri
                ) {
                    archives.releaseIfUnused(previous.treeUri.toUri())
                }
            }
        }
    }

    /**
     * 全库同步：对每个目录做"扫描结果 vs 数据库"的集合 diff，三分类处理。 整个过程幂等（重复执行结果相同）——扫描中途被取消/杀进程都无害， 下次重扫即可收敛到正确状态。
     *
     * 进程级锁串行化并发调用（Repository 随处构造，多个 ViewModel 可能 同时发起扫描）：两次扫描从同一快照各算一遍"新书"会重复插入； 排队的那次等到锁后跑的是无变化的空
     * diff，几乎零成本
     */
    suspend fun syncAllFolders(checkStandalone: Boolean = false): ScanResult =
        syncMutex.withLock {
            var added = 0
            var markedMissing = 0
            var restored = 0
            var alreadyInLibrary = 0
            val failed = mutableListOf<String>()
            val warnings = mutableListOf<String>()
            val confirmations = mutableListOf<SeriesScanConfirmation>()

            for (folder in folderDao.getAll()) {
                when (folder.type) {
                    LibraryFolderType.SERIES -> {
                        when (val outcome = syncSeriesFolder(folder, approvedExpansion = false)) {
                            is SeriesFolderSyncOutcome.Success ->
                                outcome.warning?.let(warnings::add)
                            is SeriesFolderSyncOutcome.NeedsConfirmation -> {
                                confirmations.add(outcome.request)
                                outcome.warning?.let(warnings::add)
                            }

                            is SeriesFolderSyncOutcome.Failed -> outcome.message?.let(failed::add)
                        }
                    }
                    LibraryFolderType.LIBRARY -> {
                        val partial = syncLibraryFolder(folder)
                        added += partial.added
                        markedMissing += partial.markedMissing
                        restored += partial.restored
                        alreadyInLibrary += partial.alreadyInLibrary
                        failed += partial.failedFolders
                    }
                }
            }
            // Probe individual documents only on demand or to recover a previously broken link.
            // Never reattach a deliberately detached folder or a backup placeholder by probing it.
            val copies = dao.standaloneArchives(BookSourceType.IMPORTED_ARCHIVE, checkStandalone)
            val links =
                dao.standaloneArchives(BookSourceType.EXTERNAL_ARCHIVE, checkStandalone).filter {
                    it.uri.startsWith("content://") && !it.uri.contains("/tree/")
                }
            // A picker can temporarily make a revoked document readable until the task closes.
            val grants =
                if (links.isNotEmpty() || copies.any { it.inUserFolder })
                    withContext(Dispatchers.IO) { persistedReadGrants() }
                else emptySet()
            for (book in copies + links) {
                val missing =
                    (book.uri.startsWith("content://") && book.readGrantUri() !in grants) ||
                        !archiveReadable(book, verifyContent = book.isMissing)
                if (missing != book.isMissing) {
                    dao.setMissing(listOf(book.id), missing)
                    if (missing) markedMissing++ else restored++
                }
            }
            ScanResult(
                added = added,
                markedMissing = markedMissing,
                restored = restored,
                alreadyInLibrary = alreadyInLibrary,
                failedFolders = failed,
                warnings = warnings,
                seriesConfirmations = confirmations,
            )
        }

    suspend fun approveSeriesFolderExpansion(folderId: Long): ScanResult =
        syncMutex.withLock {
            val folder =
                folderDao.getAll().firstOrNull { it.id == folderId }
                    ?: return@withLock ScanResult(0, 0, 0, 0, listOf("目录不存在"))
            val warnings = mutableListOf<String>()
            val failed = mutableListOf<String>()
            when (val outcome = syncSeriesFolder(folder, approvedExpansion = true)) {
                is SeriesFolderSyncOutcome.Success -> outcome.warning?.let(warnings::add)
                is SeriesFolderSyncOutcome.NeedsConfirmation -> outcome.warning?.let(warnings::add)
                is SeriesFolderSyncOutcome.Failed -> outcome.message?.let(failed::add)
            }
            ScanResult(0, 0, 0, 0, failed, warnings)
        }

    /** 同步单个漫画库目录：每个文件是一本独立漫画。 返回该目录的 diff 计数，由 [syncAllFolders] 汇总。 */
    private suspend fun syncLibraryFolder(folder: LibraryFolderEntity): ScanResult {
        val scanned =
            try {
                scanner.scanFolder(folder.treeUri.toUri()).distinctBy { it.fileKey }
            } catch (_: LibraryScanner.FolderAccessException) {
                val message = "无法访问「${folder.displayName}」，请重新关联文件夹"
                updateFolderIssue(folder, "root-inaccessible", message)
                return ScanResult(0, 0, 0, 0, listOf(message))
            }

        if (folder.scanIssue != null)
            folderDao.update(folder.copy(scanIssue = null, scanIssueKey = null))

        val existing = dao.getByFolderId(folder.id)
        val diff =
            computeLibrarySyncDiff(
                scanned = scanned.map { LibraryScanEntry(uri = it.uri, fileKey = it.fileKey) },
                existing =
                    existing.map {
                        LibraryExistingEntry(
                            id = it.id,
                            uri = it.uri,
                            fileKey = it.fileKey,
                            isMissing = it.isMissing,
                        )
                    },
                excludedKeys = getExcludedFileKeys(scanned.map { it.fileKey }),
            )
        // 扫描结果里没有的文件不一定真的被删了：先试试能不能打开。读得通就不标失效，
        // 避免把一次扫描遗漏或身份键变化误报成「文件消失」。
        val unreadable = unreadableComicIds(diff.toMarkMissing, existing)
        val scannedByKey = scanned.associateBy { it.fileKey }

        return db.withTransaction {
            var added = 0
            var restored = 0

            // 同一本文件换了身份键 → 刷写新键并清掉失效标记，而不是 miss + 新插
            diff.identityUpdates.forEach { update ->
                dao.updateIdentity(update.id, update.uri, update.fileKey)
            }
            if (diff.restored.isNotEmpty()) {
                diff.restored.chunked(SQLITE_MAX_VARIABLES).forEach { dao.setMissing(it, false) }
                restored += diff.restored.size
            }

            // 目录里有、库里没有 → 新书入库
            val knownComics = getComicsByFileKeys(diff.newFiles.map { it.fileKey })
            for (known in knownComics) {
                if (!known.isMissing || known.sourceType != BookSourceType.EXTERNAL_ARCHIVE) continue
                // Manual relinking keeps the old fileKey for history. Only a backup placeholder
                // has no current document to compare with the scanned SAF identity.
                val placeholder = known.folderId == null && known.uri.startsWith("inkleaf://restore/")
                if (!placeholder && ComicIdentity.safKey(known.uri.toUri()) != known.fileKey) continue
                dao.reconnect(known.id, folder.id, scannedByKey.getValue(known.fileKey).uri)
                restored++
            }
            val knownKeys = knownComics.mapTo(mutableSetOf()) { it.fileKey }
            if (diff.newFiles.size > knownKeys.size) {
                dao.getStandaloneDocumentUris().mapTo(knownKeys) {
                    ComicIdentity.safKey(it.toUri())
                }
            }
            val newFiles = diff.newFiles.filter { it.fileKey !in knownKeys }
            if (newFiles.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val insertedIds =
                    dao.insertAll(
                        newFiles.map {
                            ComicEntity(
                                uri = it.uri,
                                fileKey = it.fileKey,
                                title =
                                    titleFromFileName(
                                        scannedByKey.getValue(it.fileKey).displayName
                                    ),
                                folderId = folder.id,
                                addedAt = now,
                                onShelf = false,
                            )
                        }
                    )
                added += insertedIds.count { it != -1L }
            }

            // 库里有、扫描里没有、而且确实打不开 → 标记失效（保留进度，文件回来可恢复）
            if (unreadable.isNotEmpty()) {
                unreadable.chunked(SQLITE_MAX_VARIABLES).forEach { dao.setMissing(it, true) }
            }

            ScanResult(added, unreadable.size, restored, diff.alreadyInLibrary, emptyList())
        }
    }

    private suspend fun unreadableComicIds(
        candidates: List<Long>,
        existing: List<ComicEntity>,
    ): Set<Long> =
        withContext(Dispatchers.IO) {
            if (candidates.isEmpty()) return@withContext emptySet()
            val uris = existing.associate { it.id to it.uri }
            candidates.filterTo(linkedSetOf()) { id -> !isReadable(uris[id].orEmpty()) }
        }

    private suspend fun archiveReadable(book: ComicEntity, verifyContent: Boolean = true) =
        withContext(Dispatchers.IO) {
            when {
                book.sourceType != BookSourceType.IMPORTED_ARCHIVE -> isReadable(book.uri)
                verifyContent && book.archiveContentKey != null ->
                    archives.contentKey(book) == book.archiveContentKey
                book.inUserFolder -> isReadable(book.uri)
                else -> archives.privateFile(book.fileKey).isFile
            }
        }

    internal suspend fun checkFailedOpen(book: ComicEntity) {
        if (
            book.sourceType != BookSourceType.IMPORTED_ARCHIVE &&
                book.sourceType != BookSourceType.EXTERNAL_ARCHIVE
        )
            return
        // A digest check can read the entire document. Only check the current URI once.
        syncMutex.withLock {
            val current = dao.getById(book.id) ?: return@withLock
            if (current.uri == book.uri && !current.isMissing && !archiveReadable(current))
                dao.setMissing(listOf(current.id), true)
        }
    }

    private fun isReadable(uri: String): Boolean =
        uri.isNotEmpty() &&
            runCatching {
                    appContext.contentResolver.openFileDescriptor(uri.toUri(), "r")?.use { true }
                        ?: false
                }
                .getOrDefault(false)

    private suspend fun syncSeriesFolder(
        folder: LibraryFolderEntity,
        approvedExpansion: Boolean,
    ): SeriesFolderSyncOutcome {
        val treeUri = folder.treeUri.toUri()
        val scan =
            try {
                scanner.scanPdfsRecursively(
                    treeUri = treeUri,
                    confirmationThresholds =
                        if (approvedExpansion) null else confirmationThresholdsFor(folder),
                )
            } catch (_: LibraryScanner.FolderAccessException) {
                val message = "无法访问目录：${folder.displayName}"
                val changed = updateFolderIssue(folder, "root-inaccessible", message)
                return SeriesFolderSyncOutcome.Failed(message.takeIf { changed })
            }

        when (scan.stopReason) {
            LibraryScanner.ScanStopReason.CONFIRMATION_REQUIRED -> {
                val issue = "《${folder.displayName}》目录规模显著增加，需要确认后继续扫描"
                val changed =
                    updateFolderIssue(folder, "confirmation:${scan.limit}:${scan.metrics}", issue)
                return SeriesFolderSyncOutcome.NeedsConfirmation(
                    request =
                        SeriesScanConfirmation(
                            treeUri = folder.treeUri,
                            folderId = folder.id,
                            displayName = folder.displayName,
                            metrics = scan.metrics,
                        ),
                    warning = issue.takeIf { changed },
                )
            }

            LibraryScanner.ScanStopReason.HARD_LIMIT_REACHED -> {
                val issue = "《${folder.displayName}》超过安全扫描上限"
                val changed = updateFolderIssue(folder, "hard-limit:${scan.limit}", issue)
                return SeriesFolderSyncOutcome.Failed(issue.takeIf { changed })
            }

            null -> Unit
        }

        return db.withTransaction {
            val comic = ensureSeriesComic(folder, treeUri)
            findSeriesOverlap(scan.files, excludeComicId = comic.id)?.let { overlap ->
                val issue = "《${folder.displayName}》与《${overlap.first}》有 ${overlap.second} 个重复 PDF"
                val changed =
                    updateFolderIssue(folder, "overlap:${overlap.first}:${overlap.second}", issue)
                return@withTransaction SeriesFolderSyncOutcome.Failed(issue.takeIf { changed })
            }

            var added = 0
            if (scan.files.isEmpty() && scan.isComplete) {
                if (!comic.isMissing) dao.setMissing(listOf(comic.id), true)
            } else if (scan.files.isNotEmpty()) {
                if (comic.isMissing) dao.setMissing(listOf(comic.id), false)
                added = syncSeriesChapters(comic, scan.files, scan.isComplete)
            }

            var updatedFolder = folder
            if (approvedExpansion) {
                updatedFolder =
                    updatedFolder.copy(
                        approvedPdfCount = scan.metrics.pdfCount,
                        approvedDirectoryCount = scan.metrics.directoryCount,
                        approvedEntryCount = scan.metrics.entryCount,
                    )
            }
            val incompleteIssue =
                seriesScanIssue(
                    folder.displayName,
                    scan.inaccessibleDirectoryCount,
                    scan.skippedVirtualPdfCount,
                )
            val issueChanged =
                folder.scanIssueKey != incompleteIssue?.first ||
                    folder.scanIssue != incompleteIssue?.second
            val finalFolder =
                updatedFolder.copy(
                    scanIssueKey = incompleteIssue?.first,
                    scanIssue = incompleteIssue?.second,
                )
            if (finalFolder != folder) folderDao.update(finalFolder)
            val warning = incompleteIssue?.second?.takeIf { issueChanged }
            SeriesFolderSyncOutcome.Success(added = added, warning = warning)
        }
    }

    /** 保证指定 SERIES 目录在 comics 表里有一行记录。没有则插入， 有则返回已有记录（含失效记录）。 */
    private suspend fun ensureSeriesComic(folder: LibraryFolderEntity, treeUri: Uri): ComicEntity {
        val existing = dao.getByFolderId(folder.id).firstOrNull()
        if (existing != null) return existing

        val now = System.currentTimeMillis()
        val folderKey = ComicIdentity.folderKey(treeUri)
        val id =
            dao.insert(
                ComicEntity(
                    uri = treeUri.toString(),
                    fileKey = folderKey,
                    title = folder.displayName,
                    addedAt = now,
                    onShelf = false,
                    folderId = folder.id,
                    sourceType = BookSourceType.PDF_SERIES,
                )
            )
        return dao.getById(id) ?: error("系列漫画插入失败")
    }

    /**
     * 按扫描到的 PDF 列表同步章节表：新增、恢复、标记失效、清理已移除章节。 diff 计算在 [ChapterSync.computeDiff]（纯函数，单测覆盖），落库在
     * `ChapterDao.applyDiff`（一个事务，原子提交）。返回实际新增的章节数。
     */
    private suspend fun syncSeriesChapters(
        comic: ComicEntity,
        scannedPdfs: List<LibraryScanner.ScannedFile>,
        completeScan: Boolean = true,
        reconnect: Boolean = false,
    ): Int {
        val chapterDao = db.chapterDao()
        val existing = chapterDao.getByComicId(comic.id)
        val lastRead = comic.lastReadPdfChapter(existing)
        val diff =
            ChapterSync.computeDiff(
                existing = existing,
                scanned = scannedPdfs,
                comicId = comic.id,
                titleOf = ::titleFromFileName,
                completeScan = completeScan,
                reconnect = reconnect,
                lastReadChapterIndex =
                    lastRead?.chapterIndex ?: comic.lastReadChapterIndex.takeIf { comic.lastReadAt > 0 },
            )
        val newIndex = lastRead?.let { ChapterSync.resolveChapterIndex(it, diff) }
        if (reconnect && existing.isNotEmpty() && comic.lastReadAt > 0) {
            // A chapter already absent at backup time may still be absent. Keep its identity
            // pending without preventing the user from linking the rest of the series.
            check(newIndex != null || lastRead?.wasMissingBeforeRestore == true) {
                "无法确定上次阅读的章节，已保留原关联"
            }
        }
        chapterDao.applyDiff(diff)
        if (existing.isNotEmpty() && diff.addedCount > 0) {
            dao.markUpdated(comic.id, System.currentTimeMillis())
        }

        // Anchor legacy progress even on the very scan that first loses this chapter.
        if (lastRead != null) {
            val index = newIndex ?: comic.lastReadChapterIndex
            if (comic.lastReadPageId == null || index != comic.lastReadChapterIndex) {
                dao.remapPdfProgress(
                    comic.id,
                    index,
                    BookmarkPageIdentity.pdf(lastRead, comic.lastReadPage),
                )
            }
        }

        return diff.addedCount
    }

    private suspend fun findSeriesOverlap(
        files: List<LibraryScanner.ScannedFile>,
        excludeComicId: Long?,
    ): Pair<String, Int>? {
        val conflicts =
            files
                .map { it.fileKey }
                .chunked(SQLITE_MAX_VARIABLES)
                .flatMap { keys -> db.chapterDao().getByFileKeys(keys) }
                .filter { excludeComicId == null || it.comicId != excludeComicId }
        if (conflicts.isEmpty()) return null
        val firstComicId = conflicts.first().comicId
        val title = dao.getById(firstComicId)?.title ?: "另一部漫画"
        return title to conflicts.map { it.fileKey }.distinct().size
    }

    private fun duplicateDisplayNameCount(files: List<LibraryScanner.ScannedFile>): Int =
        groupScannedFilesByDisplayName(files).values.filter { it.size > 1 }.sumOf { it.size }

    private fun seriesScanIssue(
        displayName: String,
        inaccessibleDirectoryCount: Int,
        skippedVirtualPdfCount: Int,
    ): Pair<String, String>? {
        if (inaccessibleDirectoryCount <= 0 && skippedVirtualPdfCount <= 0) return null
        val details =
            buildList {
                    if (inaccessibleDirectoryCount > 0) {
                        add("$inaccessibleDirectoryCount 个目录暂时无法扫描")
                    }
                    if (skippedVirtualPdfCount > 0) {
                        add("$skippedVirtualPdfCount 个虚拟 PDF 无法直接打开")
                    }
                }
                .joinToString("，")
        return "scan-warning:$inaccessibleDirectoryCount:$skippedVirtualPdfCount" to
            "《$displayName》$details"
    }

    private suspend fun updateFolderIssue(
        folder: LibraryFolderEntity,
        issueKey: String?,
        issue: String?,
    ): Boolean {
        val changed = folder.scanIssueKey != issueKey || folder.scanIssue != issue
        if (changed) folderDao.update(folder.copy(scanIssueKey = issueKey, scanIssue = issue))
        return changed
    }

    private fun confirmationThresholdsFor(
        folder: LibraryFolderEntity
    ): LibraryScanner.ScanThresholds {
        fun next(approved: Int, soft: Int, hard: Int): Int {
            if (approved <= 0) return soft
            return (approved.toLong() * APPROVAL_GROWTH_FACTOR)
                .coerceAtLeast(soft.toLong())
                .coerceAtMost(hard.toLong() + 1L)
                .toInt()
        }

        val soft = LibraryScanner.SOFT_SCAN_THRESHOLDS
        val hard = LibraryScanner.HARD_SCAN_THRESHOLDS
        return LibraryScanner.ScanThresholds(
            pdfCount = next(folder.approvedPdfCount, soft.pdfCount, hard.pdfCount),
            directoryCount =
                next(folder.approvedDirectoryCount, soft.directoryCount, hard.directoryCount),
            entryCount = next(folder.approvedEntryCount, soft.entryCount, hard.entryCount),
        )
    }

    /**
     * 给 PDF 章节目录补封面。首次导入时 comics 表刚插入，封面为空； 通过 [ComicVolume] 读第一个可读章节的第一页生成封面。
     *
     * 仍需从首个可读章节生成封面，因为目录可能包含不可读的 PDF。所有 PDF 打开都走 Dispatchers.IO，避免在主线程做 native 解析。
     */
    private suspend fun backfillSeriesCover(outcome: AddSeriesFolderOutcome) {
        val comic = (outcome as? AddSeriesFolderOutcome.Added)?.comic ?: return
        val updatedComic = dao.getById(comic.id) ?: return
        if (updatedComic.coverPath != null && File(updatedComic.coverPath).exists()) return

        withContext(Dispatchers.IO) {
            val volume = runCatching { openBook(updatedComic) }.getOrNull() ?: return@withContext
            try {
                val coverChapter = volume.firstReadableChapterIndex()
                val coverPage = coverChapter?.let { volume.chapterStartPage(it) }
                if (coverPage != null) {
                    val bytes = runCatching { volume.loadPageBytes(coverPage) }.getOrNull()
                    bytes?.let {
                        val cover = Covers.createCoverFile(appContext, updatedComic.id, it)
                        cover?.let { file -> applyGeneratedCover(updatedComic, file) }
                    }
                }
            } finally {
                volume.close()
            }
        }
    }

    /**
     * 给没有封面的书补封面。用 ZipInputStream 顺序流读到第一个图片条目就停， 不需要像阅读那样把整个文件复制到缓存（封面不需要随机访问）。 每补一张就 UPDATE 一次 →
     * 书架上封面逐张"长出来"。
     */
    suspend fun backfillCovers() =
        withContext(Dispatchers.IO) {
            for (comic in dao.getComicsWithoutCover()) {
                coroutineContext.ensureActive() // 用户退出时及时停下，下次继续（幂等）
                if (comic.sourceType == BookSourceType.CREATED_ALBUM) {
                    val pages = db.albumPageDao().getByComicId(comic.id)
                    val coverPage =
                        pages.firstOrNull { it.id == comic.coverPageId } ?: pages.firstOrNull()
                    val file =
                        coverPage
                            ?.let {
                                runCatching {
                                        resolveAlbumPageFile(appContext.filesDir, it.relativePath)
                                    }
                                    .getOrNull()
                            }
                            ?.takeIf(File::isFile) ?: continue
                    val cover = Covers.createCoverFile(appContext, comic.id, file) ?: continue
                    applyGeneratedCover(comic, cover)
                    continue
                }
                // PDF 章节目录的封面在首次导入或首次打开时通过 PdfComicVolume 生成
                if (db.chapterDao().countByComicId(comic.id) > 0) continue
                val bytes =
                    runCatching { readFirstImageBytes(comic.uri.toUri()) }.getOrNull() ?: continue
                val cover = Covers.createCoverFile(appContext, comic.id, bytes) ?: continue
                applyGeneratedCover(comic, cover)
            }
        }

    /**
     * 顺序读 zip 流，返回第一个图片条目的字节。 注意 zip 条目顺序未必等于页码顺序，取到的可能不是第 1 页—— 作为封面缩略图够用；首次打开时 backfillMetadata
     * 不会覆盖已有封面。
     */
    private fun readFirstImageBytes(uri: Uri): ByteArray? {
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && ComicBook.isImageEntry(entry.name)) {
                        return zip.readBytes()
                    }
                    entry = zip.nextEntry
                }
            }
        }
        return null
    }

    /** 用 DocumentFile 查询文件的显示名（SAF Uri 本身不含可读文件名） */
    private suspend fun guessTitle(uri: Uri): String =
        withContext(Dispatchers.IO) {
            val name =
                DocumentFile.fromSingleUri(appContext, uri)?.name
                    ?: uri.lastPathSegment?.substringAfterLast('/')
                    ?: "未命名漫画"
            titleFromFileName(name)
        }

    /** 文件名 → 书架标题的唯一规则（手动添加与目录扫描两条入库路径共用） */
    private fun titleFromFileName(name: String): String = name.substringBeforeLast('.')

    /** 自动生成的封面落库。updateCoverIfUnchanged 只在行内 coverPath 仍是 快照值时生效——期间用户手动换过封面则放弃并删掉刚生成的文件 */
    private suspend fun applyGeneratedCover(comic: ComicEntity, cover: File) {
        // Once the file exists, finish the conditional update or discard this exact file even
        // if the reader closes. Never mask cancellation during page decoding or archive hashing.
        withContext(NonCancellable) {
            var applied = false
            try {
                applied = dao.updateCoverIfUnchanged(comic.id, comic.coverPath, cover.absolutePath) > 0
            } finally {
                if (!applied) cover.delete()
            }
        }
    }

    /** 删除一本书的全部派生磁盘产物：封面文件 + 阅读缓存（zip 副本、缩略图） */
    private fun deleteComicArtifacts(comic: ComicEntity) {
        comic.coverPath?.let { File(it).delete() }
        if (comic.sourceType == BookSourceType.CREATED_ALBUM) {
            File(appContext.filesDir, "albums/${comic.id}").deleteRecursively()
        } else if (comic.sourceType == BookSourceType.IMPORTED_ARCHIVE && !comic.inUserFolder) {
            archives.privateFile(comic.fileKey).delete()
        }
        ReaderCache.wipeBook(appContext, comic.id)
    }

    private suspend fun existingComicOutcome(comic: ComicEntity): AddComicOutcome {
        if (!comic.onShelf) dao.setOnShelf(comic.id, true)
        if (!comic.onShelf && !comic.isMissing)
            return AddComicOutcome.Added(comic.copy(onShelf = true))
        if (!comic.isMissing) return AddComicOutcome.AlreadyInLibrary(comic)
        dao.setMissing(listOf(comic.id), false)
        return AddComicOutcome.Restored(dao.getById(comic.id)!!)
    }

    private suspend fun getComicsByFileKeys(fileKeys: List<String>): List<ComicEntity> {
        val distinctKeys = fileKeys.distinct()
        if (distinctKeys.isEmpty()) return emptyList()
        return distinctKeys.chunked(SQLITE_MAX_VARIABLES).flatMap { dao.getByFileKeys(it) }
    }

    private suspend fun getExcludedFileKeys(fileKeys: Collection<String>): Set<String> {
        val distinctKeys = fileKeys.distinct()
        if (distinctKeys.isEmpty()) return emptySet()
        return distinctKeys
            .chunked(SQLITE_MAX_VARIABLES)
            .flatMap { exclusionDao.getExcludedFileKeys(it) }
            .toSet()
    }

    private fun normalizeGroupName(name: String): String? = name.trim().takeIf { it.isNotEmpty() }

    companion object {
        /** Repository 实例随处构造（自身无状态），扫描锁必须放进程级单例处 */
        internal val syncMutex = Mutex()
        private const val SQLITE_MAX_VARIABLES = 500
        private const val APPROVAL_GROWTH_FACTOR = 2L
    }
}

internal fun importedComicFileName(fileKey: String): String =
    "${ReaderPageCacheKey.sha256Hex(fileKey.toByteArray(Charsets.UTF_8))}.cbz"

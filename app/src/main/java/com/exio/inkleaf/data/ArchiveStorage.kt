package com.exio.inkleaf.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import com.exio.inkleaf.data.db.AppDatabase
import com.exio.inkleaf.data.db.BookSourceType
import com.exio.inkleaf.data.db.ComicEntity
import com.exio.inkleaf.data.db.LibraryExclusionEntity
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

internal val ComicEntity.inUserFolder: Boolean
    get() = sourceType == BookSourceType.IMPORTED_ARCHIVE && uri.startsWith("content://")

internal fun Uri.archiveTree(): Uri =
    DocumentsContract.buildTreeDocumentUri(
        checkNotNull(authority),
        DocumentsContract.getTreeDocumentId(this),
    )

// Synchronous cleanup must preserve the original failure on rollback and in finally blocks.
private inline fun deleteArchiveFile(delete: () -> Boolean): Boolean =
    try {
        delete().also { if (!it) Timber.w("Could not delete archive file") }
    } catch (error: Exception) {
        Timber.w("Archive file deletion failed: %s", error.javaClass.simpleName)
        false
    }

internal fun File.discardStagedCopy() {
    // Publishing to private storage may already have moved the staging file.
    deleteArchiveFile { delete() || !exists() }
}

internal inline fun tryArchiveCleanup(action: () -> Unit) {
    try {
        action()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Timber.w("Post-commit archive cleanup failed: %s", error.javaClass.simpleName)
    }
}

/** The preference only selects the next destination. Existing books always use their own URI. */
internal class ArchiveStorage(private val context: Context) {
    private val prefs = context.getSharedPreferences("archive_storage", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    private val db = AppDatabase.getInstance(context)
    private val dao = db.comicDao()

    val tree: Uri?
        get() = prefs.getString("tree", null)?.toUri()

    val destination: String
        get() = prefs.getString("name", null) ?: "应用内存储"

    val importHint: String
        get() = if (tree == null) "副本保存在应用内，卸载前请先导出。" else "副本保存到「$destination」，卸载应用后文件仍会保留。"

    private val flags =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    // DocumentFile.canWrite also accepts a directory that can only be deleted.
    private fun canCreateFiles(directory: Uri): Boolean {
        val capabilities =
            resolver.query(directory, arrayOf(Document.COLUMN_FLAGS), null, null, null)?.use {
                if (!it.moveToFirst()) return@use 0
                it.getInt(it.getColumnIndexOrThrow(Document.COLUMN_FLAGS))
            } ?: 0
        return capabilities and Document.FLAG_DIR_SUPPORTS_CREATE != 0
    }

    private fun saveDestination(uri: Uri?, name: String?) =
        prefs.edit().putString("tree", uri?.toString()).putString("name", name).commit()

    suspend fun select(uri: Uri?) =
        withContext(Dispatchers.IO) {
            ComicRepository.syncMutex.withLock {
                val old = tree
                val oldName = prefs.getString("name", null)
                val name =
                    uri?.let {
                        val dir = DocumentFile.fromTreeUri(context, it)
                        check(
                            dir != null && dir.isDirectory && dir.canRead() && canCreateFiles(dir.uri)
                        ) {
                            "此文件夹不支持读取或创建文件，请选择其他位置"
                        }
                        resolver.takePersistableUriPermission(it, flags)
                        dir.name ?: it.lastPathSegment ?: "自选文件夹"
                    }
                withContext(NonCancellable) {
                    if (!saveDestination(uri, name)) {
                        // SharedPreferences updates memory before reporting a failed disk write.
                        saveDestination(old, oldName)
                        if (uri != null && uri != old) releaseIfUnused(uri)
                        error("无法保存目录设置")
                    }
                    if (old != null && old != uri) releaseIfUnused(old)
                }
            }
        }

    private fun inTree(comic: ComicEntity, root: Uri): Boolean =
        comic.inUserFolder &&
            ComicIdentity.folderKey(comic.uri.toUri()) == ComicIdentity.folderKey(root)

    private suspend fun usesTree(root: Uri): Boolean =
        tree == root ||
            dao.getBySourceType(BookSourceType.IMPORTED_ARCHIVE).any { inTree(it, root) }

    suspend fun releaseIfUnused(root: Uri) {
        if (usesTree(root)) return
        val release =
            if (db.libraryFolderDao().getByTreeUri(root.toString()) == null) flags
            else Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.releasePersistableUriPermission(root, release) }
    }

    // The original document stays in a user-owned tree and may be visible to a library scan.
    suspend fun excludeRetainedFile(comic: ComicEntity) {
        if (!comic.inUserFolder) return
        db.libraryExclusionDao()
            .upsert(
                LibraryExclusionEntity(
                    fileKey = ComicIdentity.safKey(comic.uri.toUri()),
                    excludedAt = System.currentTimeMillis(),
                )
            )
    }

    fun privateFile(key: String) = File(context.filesDir, "imported/${importedComicFileName(key)}")

    fun read(comic: ComicEntity): InputStream =
        if (comic.inUserFolder) {
            checkNotNull(resolver.openInputStream(comic.uri.toUri())) { "无法读取《${comic.title}》的副本" }
        } else privateFile(comic.fileKey).inputStream()

    suspend fun contentKey(comic: ComicEntity): String? =
        try {
            read(comic).use { archiveKey(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    suspend fun exportCopy(source: ComicEntity, destination: CbzDestination) {
        ComicRepository.syncMutex.withLock {
            val comic = checkNotNull(dao.getById(source.id)) { "副本已移除，请返回书库重试" }
            check(comic.sourceType == BookSourceType.IMPORTED_ARCHIVE && comic.uri == source.uri) {
                "副本位置已变化，请返回书库重试"
            }
            val original = if (comic.inUserFolder) comic.uri.toUri() else null
            read(comic).use { input ->
                destination.write(resolver, original) { output ->
                    val key = archiveKey(input, output)
                    check(comic.archiveContentKey == null || comic.archiveContentKey == key) {
                        "《${comic.title}》的副本内容已变化，请检查原文件"
                    }
                    if (comic.archiveContentKey == null)
                        dao.rememberArchiveContentKey(comic.id, comic.uri, key)
                }
            }
        }
    }

    data class CopyMatch(val comic: ComicEntity, val available: Boolean)

    private fun hasReadGrant(root: Uri) =
        resolver.persistedUriPermissions.any { it.uri == root && it.isReadPermission }

    private fun hasDurableAccess(comic: ComicEntity) =
        !comic.inUserFolder || hasReadGrant(comic.uri.toUri().archiveTree())

    /** Called under syncMutex. A provider's document ID alone is never proof of ownership. */
    suspend fun findCopy(
        digest: String,
        preferred: ComicEntity?,
        allowContentMatch: Boolean = true,
    ): CopyMatch? {
        if (preferred?.sourceType == BookSourceType.IMPORTED_ARCHIVE) {
            if (preferred.archiveContentKey == digest) return verifyCopy(preferred, digest)
            // Pre-v22 conversions can only be identified while the original copy is readable.
            if (preferred.archiveContentKey == null && contentKey(preferred) == digest)
                return CopyMatch(preferred, available = hasDurableAccess(preferred))
        }
        if (!allowContentMatch) return null
        val existing =
            dao.getByFileKey(digest) ?: dao.findArchiveCopies(digest).singleOrNull() ?: return null
        return verifyCopy(existing, digest)
    }

    private suspend fun verifyCopy(comic: ComicEntity, digest: String): CopyMatch {
        check(
            comic.sourceType == BookSourceType.IMPORTED_ARCHIVE && comic.archiveContentKey == digest
        ) {
            "相同内容的漫画身份与现有记录冲突"
        }
        val actual = contentKey(comic)
        check(actual == null || actual == digest) { "《${comic.title}》的副本内容已变化，已保留原文件" }
        return CopyMatch(comic, available = actual != null && hasDurableAccess(comic))
    }

    /**
     * Caller holds syncMutex, outside any transaction. Copying and verification are cancellable;
     * once published, finish the transaction and its cleanup before allowing cancellation again.
     */
    suspend fun <T> commitCopy(
        staged: File,
        title: String,
        fileKey: String,
        digest: String,
        root: Uri? = tree,
        write: suspend (uri: String) -> T,
        afterCommit: suspend () -> Unit,
    ): T {
        currentCoroutineContext().ensureActive()
        val saved = publish(staged, title, fileKey, digest, root)
        return withContext(NonCancellable) {
            val result =
                try {
                    db.withTransaction { write(saved.uri) }
                } catch (error: Throwable) {
                    saved.rollback()
                    throw error
                }
            // Reporting a cleanup error as a failed import would trigger a retry after commit.
            tryArchiveCleanup { afterCommit() }
            result
        }
    }

    /** Part of commitCopy's transaction. Only retire the old copy if its row took the new URI. */
    suspend fun replaceImportedIdentity(
        comic: ComicEntity,
        uri: String,
        digest: String,
        pageCount: Int,
    ) {
        excludeRetainedFile(comic)
        check(dao.updateImportedIdentity(comic.id, uri, digest, pageCount) == 1) { "漫画已移除" }
    }

    /** Only files allocated by this operation may be removed if its database write fails. */
    private class Published(val uri: String, private val delete: (() -> Boolean)? = null) {
        fun rollback() {
            if (delete != null) deleteArchiveFile(delete)
        }
    }

    private suspend fun publish(
        staged: File,
        title: String,
        fileKey: String,
        digest: String,
        root: Uri?,
    ): Published {
        if (root == null) {
            val target = privateFile(fileKey)
            val uri = Uri.fromFile(target).toString()
            if (target.exists()) {
                check(target.isFile && archiveKey(target) == digest) { "已有副本与所选文件内容不一致" }
                return Published(uri)
            }
            target.parentFile?.mkdirs()
            check(staged.renameTo(target)) { "无法保存漫画副本" }
            return Published(uri, target::delete)
        }
        val file =
            DocumentFile.fromTreeUri(context, root)
                ?.createFile(AlbumExporter.CBZ_MIME_TYPE, fileNameForTitle(title))
                ?: error("无法在「$destination」创建副本，请在设置中重新授权或更换目录")
        try {
            checkNotNull(resolver.openOutputStream(file.uri, "wt")) { "无法写入所选目录" }
                .use { output ->
                    staged.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                    }
                }
            check(resolver.openInputStream(file.uri)?.use { archiveKey(it) } == digest) {
                "写入后校验失败，已保留原文件"
            }
            // A picker can temporarily reopen a revoked tree. Do not retire a private copy on
            // the strength of that transient access, even if writing and verification succeeded.
            check(hasReadGrant(root)) {
                "无法长期读取「$destination」，请在设置中重新授权文件夹"
            }
            return Published(file.uri.toString(), file::delete)
        } catch (e: Throwable) {
            deleteArchiveFile(file::delete)
            throw e
        }
    }

    /** Commit one verified copy at a time. A retry skips books already at the destination. */
    suspend fun migrate(progress: (String) -> Unit): String =
        withContext(Dispatchers.IO) {
            ComicRepository.syncMutex.withLock {
                val root = tree
                val all = dao.getBySourceType(BookSourceType.IMPORTED_ARCHIVE)
                val pending =
                    all.filter { if (root == null) it.inUserFolder else !inTree(it, root) }
                if (pending.isEmpty()) return@withLock "没有需要迁移的独立副本"
                // Finish each tree's permission cleanup with its last book. A cancelled batch may
                // never visit this tree again, because subsequent migrations skip completed books.
                val lastByTree =
                    pending.asSequence().filter { it.inUserFolder }.associateBy { it.uri.toUri().archiveTree() }
                var moved = 0
                var retained = 0
                val errors = mutableListOf<String>()
                val staged = File(context.cacheDir, "migrate.tmp")
                for ((index, comic) in pending.withIndex()) {
                    progress("正在迁移 ${index + 1} / ${pending.size}：${comic.title}")
                    try {
                        val source = if (comic.inUserFolder) staged else privateFile(comic.fileKey)
                        val digest =
                            if (comic.inUserFolder) {
                                read(comic).use { input ->
                                    staged.outputStream().use { archiveKey(input, it) }
                                }
                            } else archiveKey(source)
                        check(
                            comic.archiveContentKey == null || comic.archiveContentKey == digest
                        ) {
                            "副本内容已变化"
                        }
                        ComicBook.openOwned(source).close()
                        commitCopy(
                            source,
                            comic.title,
                            comic.fileKey,
                            digest,
                            root,
                            write = { uri ->
                                replaceImportedIdentity(comic, uri, digest, comic.pageCount)
                            },
                        ) {
                            if (comic.inUserFolder) {
                                val previous = comic.uri.toUri().archiveTree()
                                if (lastByTree[previous]?.id == comic.id) releaseIfUnused(previous)
                            } else if (!deleteArchiveFile(source::delete)) retained++
                        }
                        moved++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors +=
                            "《${comic.title}》：${(e as? IllegalStateException)?.message ?: "请检查文件、目录权限和剩余空间"}"
                    } finally {
                        staged.discardStagedCopy()
                    }
                }
                buildString {
                    append("已迁移 $moved / ${pending.size} 本到「$destination」。")
                    if (retained > 0) append("$retained 个应用内旧文件未能清理。")
                    if (errors.isNotEmpty())
                        append("其余副本保留原位置，可重试。\n${errors.take(4).joinToString("\n")}")
                }
            }
        }
}

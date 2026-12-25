package com.exio.inkleaf.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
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

internal val ComicEntity.inUserFolder: Boolean
    get() = sourceType == BookSourceType.IMPORTED_ARCHIVE && uri.startsWith("content://")

internal fun Uri.archiveTree(): Uri =
    DocumentsContract.buildTreeDocumentUri(
        checkNotNull(authority),
        DocumentsContract.getTreeDocumentId(this),
    )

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

    suspend fun select(uri: Uri?) =
        withContext(Dispatchers.IO) {
            ComicRepository.syncMutex.withLock {
                val old = tree
                val name =
                    uri?.let {
                        val dir = DocumentFile.fromTreeUri(context, it)
                        check(dir != null && dir.isDirectory && dir.canRead() && dir.canWrite()) {
                            "无法读写此文件夹，请选择其他位置"
                        }
                        resolver.takePersistableUriPermission(it, flags)
                        dir.name ?: it.lastPathSegment ?: "自选文件夹"
                    }
                check(
                    prefs.edit().putString("tree", uri?.toString()).putString("name", name).commit()
                ) {
                    "无法保存目录设置"
                }
                if (old != null && old != uri) releaseIfUnused(old)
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

    /** Both export actions supply a newly created document. */
    suspend fun exportCopy(source: ComicEntity, destination: Uri) {
        if (source.inUserFolder) {
            check(ComicIdentity.safKey(source.uri.toUri()) != ComicIdentity.safKey(destination)) {
                "导出位置与原副本相同，请选择其他位置"
            }
        }
        try {
            ComicRepository.syncMutex.withLock {
                val comic = checkNotNull(dao.getById(source.id)) { "副本已移除，请返回书库重试" }
                check(
                    comic.sourceType == BookSourceType.IMPORTED_ARCHIVE && comic.uri == source.uri
                ) {
                    "副本位置已变化，请返回书库重试"
                }
                val key =
                    read(comic).use { input ->
                        checkNotNull(resolver.openOutputStream(destination, "wt")) { "无法写入所选位置" }
                            .use { archiveKey(input, it) }
                    }
                check(comic.archiveContentKey == null || comic.archiveContentKey == key) {
                    "《${comic.title}》的副本内容已变化，请检查原文件"
                }
                if (comic.archiveContentKey == null)
                    dao.rememberArchiveContentKey(comic.id, comic.uri, key)
            }
        } catch (error: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, destination) }
            throw error
        }
    }

    data class CopyMatch(val comic: ComicEntity, val available: Boolean)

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
                return CopyMatch(preferred, available = true)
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
        return CopyMatch(comic, available = actual != null)
    }

    /** Only files allocated by this operation may be removed if its database write fails. */
    class Published(val uri: String, val rollback: () -> Unit)

    suspend fun publish(
        staged: File,
        title: String,
        fileKey: String,
        digest: String,
        root: Uri? = tree,
    ): Published {
        if (root == null) {
            val target = privateFile(fileKey)
            val uri = Uri.fromFile(target).toString()
            if (target.exists()) {
                check(target.isFile && archiveKey(target) == digest) { "已有副本与所选文件内容不一致" }
                return Published(uri) {}
            }
            target.parentFile?.mkdirs()
            check(staged.renameTo(target)) { "无法保存漫画副本" }
            return Published(uri) { target.delete() }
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
            return Published(file.uri.toString()) { file.delete() }
        } catch (e: Throwable) {
            file.delete()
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
                        val saved = publish(source, comic.title, comic.fileKey, digest)
                        withContext(NonCancellable) {
                            try {
                                db.withTransaction {
                                    excludeRetainedFile(comic)
                                    dao.updateImportedIdentity(
                                        comic.id,
                                        saved.uri,
                                        digest,
                                        comic.pageCount,
                                    )
                                }
                            } catch (e: Throwable) {
                                saved.rollback()
                                throw e
                            }
                            moved++
                            if (!comic.inUserFolder && !source.delete()) retained++
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors +=
                            "《${comic.title}》：${(e as? IllegalStateException)?.message ?: "请检查文件、目录权限和剩余空间"}"
                    } finally {
                        staged.delete()
                    }
                }
                pending
                    .filter { it.inUserFolder }
                    .map { it.uri.toUri().archiveTree() }
                    .distinct()
                    .forEach { releaseIfUnused(it) }
                buildString {
                    append("已迁移 $moved / ${pending.size} 本到「$destination」。")
                    if (retained > 0) append("$retained 个应用内旧文件未能清理。")
                    if (errors.isNotEmpty())
                        append("其余副本保留原位置，可重试。\n${errors.take(4).joinToString("\n")}")
                }
            }
        }
}

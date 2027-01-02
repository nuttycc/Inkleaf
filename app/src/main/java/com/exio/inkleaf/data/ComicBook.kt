package com.exio.inkleaf.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.exio.inkleaf.closeQuietly
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 打开漫画失败时抛出，message 直接用于界面展示；httpCode 携带结构化的 HTTP 状态码（非 HTTP 失败为 null）供错误分类使用，避免文案被改后分类失效。 */
class ComicOpenException(
    message: String,
    cause: Throwable? = null,
    val httpCode: Int? = null,
) : Exception(message, cause)

/**
 * 一本已打开的漫画。所有读取任务结束后再关闭，关闭后不可继续读取。
 */
class ComicBook
private constructor(
    private val archive: ComicArchive,
    private val pageEntries: List<ZipEntry>,
    val sourceRevision: String,
    private val cachePin: Closeable?,
) {
    internal suspend fun contentKey(copyTo: OutputStream?) = archive.contentKey(copyTo)

    val pageCount: Int
        get() = pageEntries.size

    fun pageIdentity(index: Int): String? =
        pageEntries.getOrNull(index)?.let { BookmarkPageIdentity.zip(it) }

    fun findPageByIdentity(pageIdentity: String): Int? =
        BookmarkPageIdentity.findZipPage(pageEntries, pageIdentity)

    /** Keep the entry stream on IO and close it before dispatching the result to the caller. */
    internal suspend fun <T> readPage(index: Int, read: suspend (InputStream) -> T): T =
        withContext(Dispatchers.IO) {
            archive.read(pageEntries[index], thumbnail = false).use { read(it) }
        }

    /** 读取第 index 页的原始图片字节（导出、封面等使用） */
    suspend fun loadPageBytes(index: Int): ByteArray = readPage(index) { it.readBytes() }

    internal suspend fun <T> readThumbnailPage(index: Int, read: suspend (InputStream) -> T): T =
        withContext(Dispatchers.IO) {
            archive.read(pageEntries[index], thumbnail = true).use { read(it) }
        }

    /** 关闭 zip。副本文件保留在磁盘上供下次秒开（淘汰交给 ReaderCache） */
    fun close() {
        archive.closeQuietly()
        cachePin?.close()
    }

    companion object {
        private val IMAGE_EXT = Regex(".*\\.(jpe?g|png|webp|gif)$", RegexOption.IGNORE_CASE)

        /** 原文件和预览优先按需读取；顺序流及需要核验完整摘要的副本仍使用工作文件。 */
        suspend fun open(
            context: Context,
            uri: Uri,
            comicId: Long,
            expectedContentKey: String? = null,
        ): ComicBook = openOnIo {
            ReaderCache.openPinnedBook(context, comicId) { pin ->
                openCached(context, uri, comicId, expectedContentKey, pin)
            }
        }

        private suspend fun openOnIo(open: suspend () -> ComicBook): ComicBook {
            var opened: ComicBook? = null
            try {
                return withContext(Dispatchers.IO) { open().also { opened = it } }
            } catch (e: CancellationException) {
                // Dispatch back to the caller can be cancelled after the archive has opened.
                opened?.close()
                throw e
            }
        }

        private suspend fun openCached(
            context: Context,
            uri: Uri,
            comicId: Long,
            expectedContentKey: String?,
            pin: Closeable,
        ): ComicBook {
            try {
                // Keep the original source-revision inputs for existing history and bookmarks.
                val doc = DocumentFile.fromSingleUri(context, uri)
                val sourceSize = doc?.length() ?: 0L
                val sourceMtime = doc?.lastModified() ?: 0L
                val cacheFile =
                    ReaderCache.cachedZipFile(
                        context,
                        comicId,
                        sourceSize,
                        sourceMtime,
                        expectedContentKey ?: "uri:$uri",
                    )
                if (comicId > 0 && sourceSize > 0 && cacheFile.exists()) {
                    cacheFile.setLastModified(System.currentTimeMillis())
                    val cached = try {
                        ZipFile(cacheFile)
                    } catch (_: ZipException) {
                        null // Rebuild a damaged copy once, from the current source.
                    }
                    if (cached != null) {
                        return createFromZip(FileComicArchive(cached), sourceSize, sourceMtime, pin)
                    }
                    ReaderCache.wipeBook(context, comicId)
                }

                val asset = context.contentResolver.openAssetFileDescriptor(uri, "r")
                    ?: throw ComicOpenException("无法读取所选文件")
                var transferred = false
                try {
                    if (expectedContentKey == null) {
                        val direct = DocumentComicArchive.openIfSeekable(asset)
                        if (direct != null) {
                            transferred = true
                            return createFromZip(direct, sourceSize, sourceMtime, pin)
                        }
                    }
                    ReaderCache.wipeBook(context, comicId)
                    asset.createInputStream().use { copyToCache(context, it, cacheFile, expectedContentKey) }
                } finally {
                    if (!transferred) asset.closeQuietly()
                }
                return createFromZip(FileComicArchive(ZipFile(cacheFile)), sourceSize, sourceMtime, pin)
            } catch (e: Throwable) {
                if (e !is CancellationException) ReaderCache.wipeBook(context, comicId)
                throw asComicOpenException(e)
            }
        }

        suspend fun openOwned(file: File): ComicBook = openOnIo {
            try {
                if (!file.isFile) throw FileNotFoundException(file.absolutePath)
                createFromZip(FileComicArchive(ZipFile(file)), file.length(), file.lastModified())
            } catch (e: Throwable) {
                throw asComicOpenException(e)
            }
        }

        private fun createFromZip(
            archive: ComicArchive,
            sourceSize: Long,
            sourceMtime: Long,
            cachePin: Closeable? = null,
        ): ComicBook {
            try {
                val pages =
                    archive
                        .entries()
                        .filter { !it.isDirectory && isImageEntry(it.name) }
                        .sortedWith { a, b -> ChapterSort.compareNatural(a.name, b.name) }
                        .toList()
                if (pages.isEmpty()) throw ComicOpenException("压缩包里没有找到图片")
                return ComicBook(
                    archive = archive,
                    pageEntries = pages,
                    sourceRevision = calculateSourceRevision(sourceSize, sourceMtime, pages),
                    cachePin = cachePin,
                )
            } catch (e: Throwable) {
                archive.closeQuietly()
                throw e
            }
        }

        private fun asComicOpenException(error: Throwable): Throwable =
            when (error) {
                is ComicOpenException,
                is CancellationException -> error
                is SecurityException ->
                    ComicOpenException("没有权限读取该文件，可能已被移动或权限已失效", error)
                is FileNotFoundException -> ComicOpenException("找不到原文件，可能已被移动或删除", error)
                is ZipException -> ComicOpenException("不是有效的漫画压缩包", error)
                else -> ComicOpenException("打开漫画失败：${error.message}", error)
            }

        /** 复制到"同目录 .tmp 再原子改名"：进程在复制中途被杀也不会留下 一个貌似完整、实则截断的副本被下次误复用 */
        private suspend fun copyToCache(
            context: Context,
            input: InputStream,
            dest: File,
            expectedContentKey: String?,
        ) {
            dest.parentFile?.mkdirs()
            // Concurrent opens must never publish a different writer's partial copy.
            val tmp = File(dest.parentFile, "${dest.name}.${UUID.randomUUID()}.tmp")
            try {
                tmp.outputStream().use { output ->
                    if (expectedContentKey != null) {
                        if (archiveKey(input, output) != expectedContentKey)
                            throw ComicOpenException("副本内容已变化，已保留原阅读记录")
                    } else {
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (!tmp.renameTo(dest)) {
                    throw ComicOpenException("缓存副本写入失败")
                }
                // A cache hit changes only recency. Queue maintenance only when publishing bytes.
                ReaderCache.scheduleBudgetEnforcement(context)
            } catch (e: Throwable) {
                tmp.delete()
                throw e
            }
        }

        /** zip 条目是否是有效的漫画页图片（封面回填等场景也复用此判断） */
        fun isImageEntry(entryName: String): Boolean {
            if (entryName.startsWith("__MACOSX/")) return false // macOS 压缩残留目录
            val fileName = entryName.substringAfterLast('/')
            if (fileName.startsWith(".")) return false // 隐藏文件，如 ._page1.jpg
            return IMAGE_EXT.matches(fileName)
        }

        private fun calculateSourceRevision(
            sourceSize: Long,
            sourceMtime: Long,
            pages: List<ZipEntry>,
        ): String =
            ReaderPageCacheKey.sourceRevision(
                buildList {
                    add("zip")
                    add(sourceSize.toString())
                    add(sourceMtime.toString())
                    pages.forEach { page ->
                        add(page.name)
                        add(page.crc.toString())
                        add(page.size.toString())
                        add(page.compressedSize.toString())
                    }
                }
            )
    }
}

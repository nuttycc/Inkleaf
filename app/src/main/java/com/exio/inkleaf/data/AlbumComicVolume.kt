package com.exio.inkleaf.data

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import com.exio.inkleaf.data.db.AlbumPageEntity
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads a user-created album directly from app-private page files. */
class AlbumComicVolume(
    context: Context,
    private val pages: List<AlbumPageEntity>,
    private val title: String,
) : ComicVolume {
    private val appContext = context.applicationContext
    private val filesDir = appContext.filesDir

    override val totalPageCount: Int = pages.size
    override val sourceRevision: String =
        ReaderPageCacheKey.sourceRevision(
            buildList {
                add("album")
                pages.forEach { page ->
                    val file = resolveAlbumPageFile(filesDir, page.relativePath)
                    add(page.id)
                    add(page.relativePath)
                    add(file.length().toString())
                    add(file.lastModified().toString())
                }
            }
        )
    override val chapterCount: Int = 1

    override fun chapterTitle(chapterIndex: Int): String = title

    override fun chapterStartPage(chapterIndex: Int): Int = 0

    override fun chapterPageCount(chapterIndex: Int): Int = pages.size

    override fun globalToChapterPage(globalPage: Int): ChapterProgress =
        ChapterProgress(0, globalPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))

    override fun chapterPageToGlobal(chapterIndex: Int, pageIndex: Int): Int =
        pageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0))

    override fun pageIdentity(globalPage: Int): String? = pages.getOrNull(globalPage)?.id

    override fun findPageByIdentity(pageIdentity: String): Int? =
        pages.indexOfFirst { it.id == pageIdentity }.takeIf { it >= 0 }

    override suspend fun loadPageBytes(globalPage: Int): ByteArray =
        withContext(Dispatchers.IO) {
            pageFile(globalPage).readBytes()
        }

    override suspend fun <T> exportPage(globalPage: Int, sink: PageImageSink<T>): T =
        withContext(Dispatchers.IO) {
            pageFile(globalPage).inputStream().use { it.exportImage(sink) }
        }

    override val supportsTargetedPageBitmap: Boolean = true
    override val supportsImageProcessing: Boolean = true

    override suspend fun loadPageBitmap(
        globalPage: Int,
        request: PageRenderRequest?,
    ): ImageBitmap? {
        if (request == null) return null
        return withContext(Dispatchers.IO) {
            pageFile(globalPage).inputStream().use { decodePageStream(appContext, it, request) }
        }
    }

    override fun close() = Unit

    private fun pageFile(globalPage: Int): File {
        check(pages.isNotEmpty()) { "图册中没有可读取的页面" }
        val page = pages[globalPage.coerceIn(0, pages.lastIndex)]
        return resolveAlbumPageFile(filesDir, page.relativePath).also { file ->
            check(file.isFile) { "图册页面不存在：${page.displayName}" }
        }
    }
}

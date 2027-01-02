package com.exio.inkleaf.data

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import java.io.OutputStream

/**
 * 把现有的 zip/cbz 单文件漫画包装成 [ComicVolume]。
 *
 * 单文件漫画逻辑上只有一个章节，chapterIndex 固定为 0。
 */
class ZipComicVolume(
    private val book: ComicBook,
    private val title: String,
    context: Context,
) : ComicVolume {
    private val appContext = context.applicationContext

    internal suspend fun contentKey(copyTo: OutputStream? = null) = book.contentKey(copyTo)

    override val totalPageCount: Int
        get() = book.pageCount

    override val sourceRevision: String
        get() = book.sourceRevision

    override val chapterCount: Int
        get() = 1

    override fun chapterTitle(chapterIndex: Int): String = title

    override fun chapterStartPage(chapterIndex: Int): Int = 0

    override fun chapterPageCount(chapterIndex: Int): Int = book.pageCount

    override fun globalToChapterPage(globalPage: Int): ChapterProgress =
        ChapterProgress(0, globalPage.coerceIn(0, (book.pageCount - 1).coerceAtLeast(0)))

    override fun chapterPageToGlobal(chapterIndex: Int, pageIndex: Int): Int =
        pageIndex.coerceIn(0, (book.pageCount - 1).coerceAtLeast(0))

    override fun pageIdentity(globalPage: Int): String? = book.pageIdentity(globalPage)

    override fun findPageByIdentity(pageIdentity: String): Int? =
        book.findPageByIdentity(pageIdentity)

    override suspend fun loadPageBytes(globalPage: Int): ByteArray =
        book.loadPageBytes(globalPage.coerceIn(0, book.pageCount - 1))

    override suspend fun <T> exportPage(globalPage: Int, sink: PageImageSink<T>): T =
        book.readPage(globalPage) { it.exportImage(sink) }

    override val supportsTargetedPageBitmap: Boolean = true
    override val supportsImageProcessing: Boolean = true

    override suspend fun loadPageBitmap(
        globalPage: Int,
        request: PageRenderRequest?,
    ): ImageBitmap? {
        if (request == null) return null
        return book.readPage(globalPage) { decodePageStream(appContext, it, request) }
    }

    override suspend fun renderThumbnail(globalPage: Int, targetWidth: Int): ImageBitmap =
        book.readThumbnailPage(globalPage) {
            decodePageStream(appContext, it, thumbnailRenderRequest(targetWidth))
        }

    override fun close() = book.close()
}

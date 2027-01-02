package com.exio.inkleaf.data

import androidx.compose.ui.graphics.ImageBitmap
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Invoke the writer once before returning. The volume owns its input and the caller owns the output. */
typealias PageImageSink<T> = suspend (extension: String, write: (OutputStream) -> Unit) -> T

internal suspend fun <T> InputStream.exportImage(sink: PageImageSink<T>): T {
    val context = currentCoroutineContext()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var count = 0
    while (count < 12) {
        val read = read(buffer, count, buffer.size - count)
        if (read <= 0) break
        count += read
    }
    if (count == 0) throw ComicOpenException("图片内容为空")
    return sink(imageExtension(buffer.copyOf(minOf(count, 12)))) { output ->
        while (count > 0) {
            context.ensureActive()
            output.write(buffer, 0, count)
            count = read(buffer)
        }
    }
}

/** Physical-pixel bounds for formats, such as PDF, that can render at a requested resolution. */
data class PageRenderRequest(
    val maxWidthPx: Int,
    val maxHeightPx: Int,
    val maxPixels: Long,
    val maxDimensionPx: Int,
    val processing: PageProcessing? = null,
) {
    init {
        require(maxWidthPx > 0 && maxHeightPx > 0)
        require(maxPixels > 0)
        require(maxDimensionPx > 0)
    }
}

/** Limit tall strips as well as ordinary pages, including when rendering from a PDF. */
internal fun thumbnailRenderRequest(targetWidth: Int): PageRenderRequest {
    val maxHeight = targetWidth * 4
    return PageRenderRequest(
        maxWidthPx = targetWidth,
        maxHeightPx = maxHeight,
        maxPixels = targetWidth.toLong() * maxHeight,
        maxDimensionPx = maxHeight,
    )
}

data class ChapterMetadata(
    val pageCount: Int,
    val isReadable: Boolean,
)

/**
 * 一本已打开的漫画，对 UI 层隐藏底层是 zip/cbz 还是 PDF 目录。
 *
 * 调用约定：close() 之后不可再调用读取方法。
 */
interface ComicVolume {
    /** 全书总页数（跨所有章节） */
    val totalPageCount: Int

    /** Stable token that changes whenever page content or ordering may have changed. */
    val sourceRevision: String

    /** 章节数量 */
    val chapterCount: Int

    /** 获取第 [chapterIndex] 章的标题 */
    fun chapterTitle(chapterIndex: Int): String

    /** 获取第 [chapterIndex] 章在全书中的起始全局页码 */
    fun chapterStartPage(chapterIndex: Int): Int

    /** 获取第 [chapterIndex] 章的页数 */
    fun chapterPageCount(chapterIndex: Int): Int

    /** Whether the chapter can currently be opened for reading. */
    fun isChapterReadable(chapterIndex: Int): Boolean = chapterPageCount(chapterIndex) > 0

    /** Reads chapter metadata as one immutable snapshot for chapter-list UIs. */
    fun probeChapterMetadata(): List<ChapterMetadata> =
        List(chapterCount) { chapterIndex ->
            ChapterMetadata(
                pageCount = chapterPageCount(chapterIndex).coerceAtLeast(0),
                isReadable = isChapterReadable(chapterIndex),
            )
        }

    /** Finds the first chapter that can currently be opened. */
    fun firstReadableChapterIndex(): Int? =
        (0 until chapterCount).firstOrNull { chapterIndex ->
            isChapterReadable(chapterIndex)
        }

    /** 将全局页码转换为 (章节索引, 章节内页码) */
    fun globalToChapterPage(globalPage: Int): ChapterProgress

    /** 将 (章节索引, 章节内页码) 转换为全局页码 */
    fun chapterPageToGlobal(chapterIndex: Int, pageIndex: Int): Int

    /**
     * Stable identity for a page when the underlying book can be edited. Immutable volumes can use
     * the default null value and fall back to the page index.
     */
    fun pageIdentity(globalPage: Int): String? = null

    /** Finds the current global position of a stable page identity after source edits. */
    fun findPageByIdentity(pageIdentity: String): Int? {
        if (pageIdentity.isBlank()) return null
        return (0 until totalPageCount).firstOrNull { this.pageIdentity(it) == pageIdentity }
    }

    /** 读取第 [globalPage] 页的原始图片字节（zip/cbz 是压缩图片数据，PDF 是渲染后的 PNG） */
    suspend fun loadPageBytes(globalPage: Int): ByteArray

    suspend fun <T> exportPage(globalPage: Int, sink: PageImageSink<T>): T {
        val bytes = loadPageBytes(globalPage)
        return sink(imageExtension(bytes)) { it.write(bytes) }
    }

    /**
     * Invalidates a retryable source cache entry after the decoder rejects its bytes.
     *
     * Returns `true` only when the caller may retry the page: the reader retries the decode
     * exactly once per page after a `true` result. Implementations must not perform blocking
     * I/O, because the reader calls this from the UI thread on decode failure.
     */
    fun invalidatePage(globalPage: Int): Boolean = false

    /** Whether this volume can rasterize a page for the reader's current physical viewport. */
    val supportsTargetedPageBitmap: Boolean
        get() = false

    /** Raster artwork only. Document renderers retain their own sampling and zoom policy. */
    val supportsImageProcessing: Boolean
        get() = false

    /** Vector pages can benefit from another render when the reader zooms in. */
    val supportsZoomedPageBitmap: Boolean
        get() = false

    /**
     * 按阅读视口直接返回位图。PDF 省去 PNG 往返，ZIP 和图册从流采样解码。
     * 返回 null 时，前台可回退到 [loadPageBytes]；预取不做回退。
     */
    suspend fun loadPageBitmap(
        globalPage: Int,
        request: PageRenderRequest? = null,
    ): ImageBitmap? = null

    /** Render directly at thumbnail size. Volumes with a separate read channel can override. */
    suspend fun renderThumbnail(globalPage: Int, targetWidth: Int): ImageBitmap? =
        loadPageBitmap(globalPage, thumbnailRenderRequest(targetWidth))

    /** 关闭所有底层资源 */
    fun close()
}

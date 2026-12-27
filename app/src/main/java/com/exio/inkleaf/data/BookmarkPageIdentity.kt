package com.exio.inkleaf.data

import com.exio.inkleaf.data.db.ChapterEntity
import java.util.zip.ZipEntry

/**
 * Restored chapters are all inaccessible until linked. Keep the original availability on re-export.
 */
internal val ChapterEntity.wasMissingBeforeRestore: Boolean
    get() = isMissing && !fileKey.startsWith("restore:pdf:")

/** Source-specific page identity tokens used by bookmarks and reader caches. */
internal object BookmarkPageIdentity {
    fun zip(entryName: String, crc: Long, size: Long): String =
        "zip-v1:${ReaderPageCacheKey.sourceRevision(listOf(entryName, crc.toString(), size.toString()))}"

    fun zip(entry: ZipEntry): String = zip(entry.name, entry.crc, entry.size)

    fun findZipPage(entries: List<ZipEntry>, identity: String): Int? =
        entries.indexOfFirst { zip(it) == identity }.takeIf { it >= 0 }

    fun pdfToken(fileKey: String): String =
        ReaderPageCacheKey.sourceRevision(listOf("pdf-chapter", fileKey))

    /** A relocated chapter still owns the original token when its old path is reused. */
    fun alternatePdfToken(fileKey: String, ordinal: Int): String =
        ReaderPageCacheKey.sourceRevision(listOf("pdf-chapter", fileKey, ordinal.toString()))

    fun pdfToken(chapter: ChapterEntity): String = chapter.pageToken ?: pdfToken(chapter.fileKey)

    fun pdf(chapter: ChapterEntity, pageIndex: Int): String = pdfPage(pdfToken(chapter), pageIndex)

    fun pdf(chapterFileKey: String, pageIndex: Int): String =
        pdfPage(pdfToken(chapterFileKey), pageIndex)

    private fun pdfPage(chapterToken: String, pageIndex: Int): String {
        require(pageIndex >= 0)
        return "pdf-v1:$pageIndex:$chapterToken"
    }

    fun pdfLocalPage(identity: String): Int? {
        if (!identity.startsWith(PDF_PREFIX)) return null
        return identity.substringAfter(PDF_PREFIX).substringBefore(':').toIntOrNull()?.takeIf {
            it >= 0
        }
    }

    private const val PDF_PREFIX = "pdf-v1:"
}

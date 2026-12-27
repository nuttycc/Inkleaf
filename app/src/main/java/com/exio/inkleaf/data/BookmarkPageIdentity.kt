package com.exio.inkleaf.data

import com.exio.inkleaf.data.db.ChapterEntity
import com.exio.inkleaf.data.db.ComicEntity
import java.util.zip.ZipEntry

internal const val RESTORED_PDF_PREFIX = "restore:pdf:"
internal const val RESTORED_MISSING_PDF_PREFIX = "restore:missing:"

/**
 * Restored chapters are all inaccessible until linked. Keep the original availability on re-export.
 */
internal val ChapterEntity.wasMissingBeforeRestore: Boolean
    get() = isMissing && !fileKey.startsWith(RESTORED_PDF_PREFIX)

/** Resolve before filtering missing rows: a live chapter can take over the old index. */
internal fun ComicEntity.lastReadPdfChapter(chapters: List<ChapterEntity>): ChapterEntity? {
    if (lastReadAt <= 0L || chapters.isEmpty()) return null
    if (lastReadPageId != null) {
        val token = BookmarkPageIdentity.pdfChapterToken(lastReadPageId, lastReadPage) ?: return null
        return chapters.singleOrNull { BookmarkPageIdentity.pdfToken(it) == token }
    }
    // Legacy backups had only an index, including pending rows from an unlinked folder.
    val candidates = chapters.filter { it.chapterIndex == lastReadChapterIndex }
    return candidates.filterNot { it.wasMissingBeforeRestore }.ifEmpty { candidates }.singleOrNull()
}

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

    fun pdfChapterToken(identity: String, pageIndex: Int): String? {
        val prefix = "$PDF_PREFIX$pageIndex:"
        return if (identity.startsWith(prefix)) identity.substring(prefix.length) else null
    }

    private fun pdfPage(chapterToken: String, pageIndex: Int): String {
        require(pageIndex >= 0)
        return "$PDF_PREFIX$pageIndex:$chapterToken"
    }

    fun pdfLocalPage(identity: String): Int? {
        if (!identity.startsWith(PDF_PREFIX)) return null
        return identity.substringAfter(PDF_PREFIX).substringBefore(':').toIntOrNull()?.takeIf {
            it >= 0
        }
    }

    private const val PDF_PREFIX = "pdf-v1:"
}

package com.exio.inkleaf.data

import com.exio.inkleaf.data.db.ChapterEntity
import com.exio.inkleaf.data.db.ComicEntity

/**
 * 一次扫描对章节表的修改。由 ChapterDao.applyDiff 在仓库的扫描事务内写入。
 *
 * 普通扫描按 fileKey 匹配。重新关联可改变 fileKey，但保留章节主键和书签使用的 pageToken。
 * chapterIndex 仅代表展示顺序，重排后按章节主键映射阅读进度。
 */
data class ChapterDiff(
    val toInsert: List<ChapterEntity>,
    val toUpdate: List<ChapterEntity>,
    val toRestore: List<Long>,
    val toMarkMissing: List<Long>,
    val toDelete: List<Long>,
) {
    val addedCount: Int
        get() = toInsert.size
}

/** 用扫描前的章节和阅读记录一起决定章节变更与续读位置。 */
internal object ChapterSync {
    data class Plan(
        val chapters: ChapterDiff,
        val progress: ProgressRemap?,
        val markUpdated: Boolean,
    )

    /** 扫描只能调整章节序号、补全页面身份，保留章内页码和阅读时间。 */
    data class ProgressRemap(val chapterIndex: Int, val pageId: String)

    /**
     * [existing] 包括缺失章节。先认出原章，再按 [scan] 的文件顺序分配新序号，
     * 避免另一章占用旧序号后继承阅读进度。
     */
    fun plan(
        comic: ComicEntity,
        existing: List<ChapterEntity>,
        scan: LibraryScanner.PdfScanResult,
        reconnect: Boolean,
        titleOf: (String) -> String,
    ): Plan {
        val scanned = scan.files
        val completeScan = scan.isComplete
        require(!reconnect || completeScan)
        val lastRead = comic.lastReadPdfChapter(existing)
        // Keep all candidates at the saved index when the original chapter is ambiguous.
        val protectedIndex =
            lastRead?.chapterIndex ?: comic.lastReadChapterIndex.takeIf { comic.lastReadAt > 0L }
        val reservedTokens = existing.mapTo(mutableSetOf()) { BookmarkPageIdentity.pdfToken(it) }
        val hasConflicts = reservedTokens.size != existing.size
        // No old bookmark can tell us which of two already identical tokens it belongs to.
        check(!reconnect || !hasConflicts) { "原有 PDF 章节标识重复，无法安全地重新关联" }
        val existingByKey =
            when {
                reconnect && existing.isNotEmpty() -> matchRelocated(existing, scanned)
                completeScan && !hasConflicts && existing.any { it.isPendingRestore } ->
                    matchReturningFiles(existing, scanned, reservedTokens)
                else -> existing.associateBy { it.fileKey }
            }
        val titles = buildChapterTitles(scanned, titleOf)

        // The same matches determine which chapters are missing and where reading resumes.
        val matchedIndices = mutableMapOf<Long, Int>()
        val toInsert = mutableListOf<ChapterEntity>()
        val toUpdate = mutableListOf<ChapterEntity>()
        val toRestore = mutableListOf<Long>()
        scanned.forEachIndexed { index, pdf ->
            val cur = existingByKey[pdf.fileKey]
            val newTitle = titles.getValue(pdf.fileKey)
            if (cur == null) {
                if (!completeScan) return@forEachIndexed
                toInsert.add(
                    ChapterEntity(
                        comicId = comic.id,
                        chapterIndex = index,
                        uri = pdf.uri,
                        fileKey = pdf.fileKey,
                        title = newTitle,
                        relativePath = pdf.relativePath,
                        mimeType = pdf.mimeType,
                        size = pdf.size,
                        lastModified = pdf.lastModified,
                        isNew = existing.isNotEmpty(),
                        pageToken = reserveToken(pdf.fileKey, reservedTokens),
                    )
                )
            } else {
                if (!completeScan && cur.isMissing) return@forEachIndexed
                val contentChanged =
                    metadataChanged(cur.size, pdf.size) ||
                        metadataChanged(cur.lastModified, pdf.lastModified)
                val updated =
                    cur.copy(
                        chapterIndex = if (completeScan) index else cur.chapterIndex,
                        uri = pdf.uri,
                        fileKey = pdf.fileKey,
                        title = newTitle,
                        relativePath = pdf.relativePath,
                        mimeType = pdf.mimeType ?: cur.mimeType,
                        size = pdf.size ?: cur.size,
                        lastModified = pdf.lastModified ?: cur.lastModified,
                        pageCount = if (contentChanged) 0 else cur.pageCount,
                        pageToken = BookmarkPageIdentity.pdfToken(cur),
                    )
                if (updated != cur) toUpdate.add(updated)
                if (completeScan) {
                    matchedIndices[cur.id] = index
                    if (cur.isMissing) toRestore.add(cur.id)
                }
            }
        }

        // 文件消失的章节：之前正常 → 标记失效（保留进度，文件回来可恢复）
        val toMarkMissing =
            if (completeScan) {
                existing.filter { !it.isMissing && it.id !in matchedIndices }.map { it.id }
            } else {
                emptyList()
            }
        // Keep the last position's missing candidates and any token that cannot be rebuilt
        // from the current document ID. Otherwise a later return loses its original bookmarks.
        val toDelete =
            if (completeScan && !reconnect && !hasConflicts) {
                existing
                    .filter {
                        it.isMissing &&
                            it.id !in matchedIndices &&
                            it.chapterIndex != protectedIndex &&
                            (it.pageToken == null ||
                                it.pageToken == BookmarkPageIdentity.pdfToken(it.fileKey))
                    }
                    .map { it.id }
            } else {
                emptyList()
            }

        // A partial scan preserves the old order and availability, even for unseen chapters.
        val readableIndex =
            if (completeScan) lastRead?.let { matchedIndices[it.id] }
            else lastRead?.takeUnless { it.isMissing }?.chapterIndex
        if (reconnect && existing.isNotEmpty() && comic.lastReadAt > 0L) {
            // A chapter already absent at backup time may stay pending after a successful link.
            check(readableIndex != null || lastRead?.wasMissingBeforeRestore == true) {
                "无法确定上次阅读的章节，已保留原关联"
            }
        }
        return Plan(
            chapters = ChapterDiff(toInsert, toUpdate, toRestore, toMarkMissing, toDelete),
            progress = remapProgress(comic, lastRead, readableIndex),
            markUpdated = existing.isNotEmpty() && toInsert.isNotEmpty(),
        )
    }

    private fun remapProgress(
        comic: ComicEntity,
        lastRead: ChapterEntity?,
        readableIndex: Int?,
    ): ProgressRemap? {
        if (lastRead == null) return null
        // Anchor legacy progress even on the scan that first loses the chapter.
        val index = readableIndex ?: comic.lastReadChapterIndex
        if (comic.lastReadPageId != null && index == comic.lastReadChapterIndex) return null
        return ProgressRemap(index, BookmarkPageIdentity.pdf(lastRead, comic.lastReadPage))
    }

    private fun reserveToken(fileKey: String, reserved: MutableSet<String>): String {
        var token = BookmarkPageIdentity.pdfToken(fileKey)
        var ordinal = 0
        while (!reserved.add(token)) {
            token = BookmarkPageIdentity.alternatePdfToken(fileKey, ++ordinal)
        }
        return token
    }

    private val ChapterEntity.isPendingRestore: Boolean
        get() = isMissing && fileKey.startsWith(RESTORED_MISSING_PDF_PREFIX)

    /**
     * A chapter absent during backup may first return after the directory is already linked.
     * Keep all current document IDs authoritative and only reuse unambiguous placeholders.
     */
    private fun matchReturningFiles(
        existing: List<ChapterEntity>,
        scanned: List<LibraryScanner.ScannedFile>,
        reservedTokens: Set<String>,
    ): Map<String, ChapterEntity> {
        val matches = existing.associateByTo(mutableMapOf()) { it.fileKey }
        val byPath = existing.groupBy { it.relativePath.lowercase() }
        val candidates = scanned.groupBy { it.relativePath.lowercase() }
        for ((path, files) in candidates) {
            val file = files.singleOrNull() ?: continue
            if (file.fileKey in matches) continue
            val chapter = byPath[path]?.singleOrNull() ?: continue
            if (!chapter.isPendingRestore || !matchesMetadata(chapter, file)) continue
            val token = BookmarkPageIdentity.pdfToken(file.fileKey)
            if (token in reservedTokens && token != BookmarkPageIdentity.pdfToken(chapter)) continue
            matches[file.fileKey] = chapter
        }
        return matches
    }

    private fun matchesMetadata(chapter: ChapterEntity, file: LibraryScanner.ScannedFile): Boolean {
        val sameSize = (chapter.size ?: 0) > 0 && chapter.size == file.size
        val sameTime = (chapter.lastModified ?: 0) > 0 && chapter.lastModified == file.lastModified
        return sameSize || (sameTime && !metadataChanged(chapter.size, file.size))
    }

    /**
     * Match stable document IDs first. A restored row only has its original token; a different
     * provider needs a unique relative path on both sides and corroborating metadata. Do not let
     * traversal order decide which of two similarly named files inherits a bookmark.
     */
    private fun matchRelocated(
        existing: List<ChapterEntity>,
        scanned: List<LibraryScanner.ScannedFile>,
    ): Map<String, ChapterEntity> {
        val byKey = existing.associateBy { it.fileKey }
        val byToken = existing.associateBy { BookmarkPageIdentity.pdfToken(it) }
        // Claim *all* current document IDs before considering any historic token. A second
        // file at the original location must never take the relocated chapter's bookmarks.
        val matches = mutableMapOf<String, ChapterEntity>()
        for (file in scanned) {
            matches[file.fileKey] = byKey[file.fileKey] ?: continue
        }
        val claimed = matches.values.mapTo(mutableSetOf()) { it.id }
        for (file in scanned) {
            if (file.fileKey in matches) continue
            val chapter = byToken[BookmarkPageIdentity.pdfToken(file.fileKey)] ?: continue
            if (chapter.id in claimed) continue
            // Restored rows have no current document ID. If this path was reused, only the
            // path + metadata checks below can distinguish the files after restoring a backup.
            if (BookmarkPageIdentity.alternatePdfToken(file.fileKey, 1) in byToken) continue
            check(!metadataChanged(chapter.size, file.size)) {
                "《${chapter.title}》的文件大小与原记录不符，请检查目录"
            }
            claimed.add(chapter.id)
            matches[file.fileKey] = chapter
        }

        val remaining =
            existing.filter { it.id !in claimed }.groupBy { it.relativePath.lowercase() }
        val candidates =
            scanned.filter { it.fileKey !in matches }.groupBy { it.relativePath.lowercase() }
        for ((path, chapters) in remaining) {
            val files = candidates[path] ?: continue
            check(chapters.size == 1 && files.size == 1) { "无法区分同名 PDF：$path，请核对文件夹" }
            val chapter = chapters.single()
            val file = files.single()
            check(matchesMetadata(chapter, file)) {
                "无法核对《${chapter.title}》，请确认选择了原 PDF 文件夹"
            }
            claimed.add(chapter.id)
            matches[file.fileKey] = chapter
        }
        check(matches.isNotEmpty()) { "没有找到原有章节，请选择同一本漫画的 PDF 文件夹" }
        val missing = existing.count { !it.wasMissingBeforeRestore && it.id !in claimed }
        check(missing == 0) { "有 $missing 章未找到，原关联已保留。请补齐文件并核对文件名后重试" }
        return matches
    }

    private fun buildChapterTitles(
        scanned: List<LibraryScanner.ScannedFile>,
        titleOf: (String) -> String,
    ): Map<String, String> {
        return groupScannedFilesByDisplayName(scanned)
            .values
            .flatMap { group ->
                if (group.size == 1) {
                    val file = group.single()
                    listOf(file.fileKey to titleOf(file.displayName))
                } else {
                    duplicatePathTitles(group, titleOf).toList()
                }
            }
            .toMap()
    }

    private fun duplicatePathTitles(
        duplicates: List<LibraryScanner.ScannedFile>,
        titleOf: (String) -> String,
    ): Map<String, String> {
        val segmentsByKey = duplicates.associate { it.fileKey to it.relativePath.split('/') }
        val maxDepth = segmentsByKey.values.maxOf { it.size }
        val suffixCounts =
            (2..maxDepth).associateWith { length ->
                duplicates
                    .groupingBy { file ->
                        segmentsByKey
                            .getValue(file.fileKey)
                            .takeLast(length)
                            .joinToString("/")
                            .lowercase()
                    }
                    .eachCount()
            }

        val candidates =
            duplicates.associate { file ->
                val segments = segmentsByKey.getValue(file.fileKey)
                val uniqueSuffix =
                    (2..maxDepth).firstNotNullOfOrNull { length ->
                        val suffix = segments.takeLast(length).joinToString("/")
                        suffix.takeIf { suffixCounts.getValue(length)[suffix.lowercase()] == 1 }
                    } ?: file.relativePath
                file.fileKey to titleOf(uniqueSuffix)
            }

        val repeatedCandidates = candidates.entries.groupBy { it.value.lowercase() }
        return buildMap {
            repeatedCandidates.values.forEach { entries ->
                if (entries.size == 1) {
                    val entry = entries.single()
                    put(entry.key, entry.value)
                } else {
                    entries
                        .sortedBy { it.key }
                        .forEachIndexed { index, entry ->
                            put(entry.key, "${entry.value} [${index + 1}]")
                        }
                }
            }
        }
    }

    private fun metadataChanged(previous: Long?, scanned: Long?): Boolean =
        previous != null && scanned != null && previous != scanned
}

internal fun groupScannedFilesByDisplayName(
    files: List<LibraryScanner.ScannedFile>
): Map<String, List<LibraryScanner.ScannedFile>> = files.groupBy { it.displayName.lowercase() }

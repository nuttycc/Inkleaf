package com.exio.inkleaf.data

import com.exio.inkleaf.data.db.ChapterEntity

/**
 * 一次章节扫描 diff 的纯计算结果。落库由 [ChapterDao.applyDiff] 在一个事务里完成。
 *
 * 普通扫描按 fileKey 匹配。重新关联可改变 fileKey，但保留章节主键和书签使用的 pageToken。 chapterIndex 仅代表展示顺序，重排后按章节主键映射阅读进度。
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

/**
 * 章节扫描 diff 的纯函数实现，无 DB / Android 依赖，可在 JVM 单测里覆盖 追加 / 中间插章 / 删中间章 / 全删 / 重排 / 恢复 等场景。
 *
 * 演化出的"先算后落"结构也让 [ComicRepository.syncSeriesChapters] 的逻辑 可读可测，不再和数据访问耦合在一起。
 */
object ChapterSync {

    /**
     * @param existing 库里该 comic 的全部章节（顺序不限）
     * @param scanned 扫描到的 PDF，调用方已按章节顺序排好
     * @param comicId 所属 comic id
     * @param titleOf 扫描文件显示名 → 章节标题（通常是去扩展名）
     */
    fun computeDiff(
        existing: List<ChapterEntity>,
        scanned: List<LibraryScanner.ScannedFile>,
        comicId: Long,
        titleOf: (String) -> String,
        completeScan: Boolean = true,
        reconnect: Boolean = false,
        lastReadChapterIndex: Int? = null,
    ): ChapterDiff {
        require(!reconnect || completeScan)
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
        val matchedIds = scanned.mapNotNullTo(mutableSetOf()) { existingByKey[it.fileKey]?.id }
        val titles = buildChapterTitles(scanned, titleOf)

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
                        comicId = comicId,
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
                if (completeScan && cur.isMissing) toRestore.add(cur.id)
            }
        }

        // 文件消失的章节：之前正常 → 标记失效（保留进度，文件回来可恢复）
        val toMarkMissing =
            if (completeScan) {
                existing.filter { !it.isMissing && it.id !in matchedIds }.map { it.id }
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
                            it.id !in matchedIds &&
                            it.chapterIndex != lastReadChapterIndex &&
                            (it.pageToken == null ||
                                it.pageToken == BookmarkPageIdentity.pdfToken(it.fileKey))
                    }
                    .map { it.id }
            } else {
                emptyList()
            }

        return ChapterDiff(toInsert, toUpdate, toRestore, toMarkMissing, toDelete)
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

    /** A missing chapter has no readable index until it returns. */
    fun resolveChapterIndex(chapter: ChapterEntity, diff: ChapterDiff): Int? {
        if (chapter.isMissing && chapter.id !in diff.toRestore) return null
        if (chapter.id in diff.toMarkMissing) return null
        return diff.toUpdate.find { it.id == chapter.id }?.chapterIndex ?: chapter.chapterIndex
    }
}

internal fun groupScannedFilesByDisplayName(
    files: List<LibraryScanner.ScannedFile>
): Map<String, List<LibraryScanner.ScannedFile>> = files.groupBy { it.displayName.lowercase() }

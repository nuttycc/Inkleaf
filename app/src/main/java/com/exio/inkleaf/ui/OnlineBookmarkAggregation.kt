package com.exio.inkleaf.ui

import com.exio.inkleaf.data.OnlineChapterIdentity
import com.exio.inkleaf.data.OnlinePageIdentity
import com.exio.inkleaf.plugin.ChapterSummary
import com.exio.inkleaf.plugin.OnlineChapterVolume
import com.exio.inkleaf.plugin.OnlinePageBookmark

/** Unopened chapters show the recorded number. Only the actual volume can verify a page. */
internal fun onlineBookmarkItems(
    bookmarks: List<OnlinePageBookmark>,
    chapters: List<ChapterSummary>,
    currentChapter: OnlineChapterIdentity,
    opened: OnlineChapterVolume,
    keyOf: (OnlinePageIdentity) -> String,
): List<ReaderBookmarkItem> =
    bookmarks.map { bookmark ->
        val location = bookmark.location
        val identity = location.identity
        val chapterIndex = chapters.indexOfFirst { it.chapterId == identity.chapter.chapterId }
        val chapter = chapters.getOrNull(chapterIndex)
        val resolution =
            when {
                identity.chapter.content != currentChapter.content ->
                    OnlinePageResolution.Unavailable
                identity.chapter == currentChapter ->
                    opened.resolveOnlinePageReference(currentChapter, location)
                chapter?.available != true -> OnlinePageResolution.Unavailable
                else -> null
            }
        val exact = (resolution as? OnlinePageResolution.Exact)?.page
        ReaderBookmarkItem(
            key = keyOf(identity),
            target = ReaderBookmarkTarget.Online(location),
            chapterOrder = chapterIndex.takeIf { it >= 0 } ?: Int.MAX_VALUE,
            pageIndex = exact ?: location.pageIndex,
            globalPage = null,
            chapterTitle =
                bookmark.chapterTitleSnapshot?.takeIf(String::isNotBlank)
                    ?: chapter?.title?.takeIf(String::isNotBlank)
                    ?: "未知章节",
            stale = resolution is OnlinePageResolution.Approximate,
            available = resolution != OnlinePageResolution.Unavailable,
            addedAtMs = bookmark.addedAtMs,
            thumbnailPage = exact,
        )
    }

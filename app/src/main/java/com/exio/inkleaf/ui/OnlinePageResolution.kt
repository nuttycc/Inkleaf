package com.exio.inkleaf.ui

import com.exio.inkleaf.data.OnlineChapterIdentity
import com.exio.inkleaf.data.OnlinePageLocation
import com.exio.inkleaf.plugin.OnlineChapterVolume
import com.exio.inkleaf.plugin.isLegacyPageOrdinal

internal sealed interface OnlinePageResolution {
    data class Exact(val page: Int) : OnlinePageResolution

    data class Approximate(val page: Int) : OnlinePageResolution

    data object Unavailable : OnlinePageResolution
}

internal fun OnlineChapterVolume.resolveOnlinePageReference(
    chapter: OnlineChapterIdentity,
    location: OnlinePageLocation,
): OnlinePageResolution {
    if (location.identity.chapter != chapter) return OnlinePageResolution.Unavailable
    return resolveOnlinePageReference(
        chapter,
        location.identity.pageId,
        location.pageIndex,
        location.chapterRevision,
    )
}

/** Resolve against the opened page list, never against a chapter summary's date or count. */
internal fun OnlineChapterVolume.resolveOnlinePageReference(
    chapter: OnlineChapterIdentity,
    pageId: String?,
    pageIndex: Int?,
    chapterRevision: String?,
): OnlinePageResolution {
    val descriptors = pages
    val ordinal =
        pageIndex != null &&
            isLegacyPageOrdinal(chapter.content.pluginId, chapter.chapterId, pageId, pageIndex)
    if (pageId != null && !ordinal) {
        val exact = descriptors.indexOfFirst { it.pageId == pageId }
        // If a real ID disappeared, another picture at the old index is not its replacement.
        return if (exact >= 0) OnlinePageResolution.Exact(exact)
        else OnlinePageResolution.Unavailable
    }
    if (pageIndex == null || pageIndex < 0 || descriptors.isEmpty()) {
        return OnlinePageResolution.Unavailable
    }
    if (
        !ordinal &&
            chapterRevision == sourceRevision &&
            pageIndex in descriptors.indices &&
            descriptors[pageIndex].pageId == null
    ) {
        return OnlinePageResolution.Exact(pageIndex)
    }
    return OnlinePageResolution.Approximate(pageIndex.coerceAtMost(descriptors.lastIndex))
}

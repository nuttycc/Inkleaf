package com.exio.inkleaf.plugin

import android.graphics.BitmapFactory
import com.exio.inkleaf.data.ComicOpenException
import com.exio.inkleaf.diagnostics.runBestEffort
import com.exio.inkleaf.replaceFileAtomically
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Prepare the image outside the record lock. Only a successful insert takes ownership of it. */
internal suspend fun OnlineContentRepository.addPageFavorite(
    page: OnlineChapterVolume.MarkPage,
): Boolean =
    withContext(Dispatchers.IO) {
        val bytes = page.loadBytes()
        ensureActive()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw ComicOpenException("本页图像无法解码")
        }
        val mimeType = bounds.outMimeType ?: "application/octet-stream"
        val destination =
            pageFavoriteSnapshotFile(page.location.identity, snapshotExtension(mimeType))
        val temporary = File.createTempFile("favorite-", ".tmp", destination.parentFile)
        var reserved = false
        var published = false
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            ensureActive()
            // Reserve the name exclusively before replacing it, even in case of a collision.
            if (!destination.createNewFile()) throw IOException("无法创建收藏图片")
            reserved = true
            replaceFileAtomically(temporary.toPath(), destination.toPath())
            published =
                recordPageFavoriteSnapshot(
                    location = page.location,
                    snapshotFile = destination,
                    mimeType = mimeType,
                    width = bounds.outWidth,
                    height = bounds.outHeight,
                    chapterTitleSnapshot = page.chapterTitle,
                )
            published
        } finally {
            // Keep this inside withContext: cancellation on the return to Main can follow a commit.
            temporary.deleteUnpublishedSnapshot()
            if (reserved && !published) destination.deleteUnpublishedSnapshot()
        }
    }

private fun File.deleteUnpublishedSnapshot() {
    runBestEffort("Deleting unpublished favorite snapshot") { Files.deleteIfExists(toPath()) }
}

private fun snapshotExtension(mimeType: String): String =
    when (mimeType.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/avif" -> "avif"
        else -> "img"
    }

package com.exio.inkleaf.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** ACTION_CREATE_DOCUMENT can return an existing document of the requested MIME type. */
internal suspend fun ContentResolver.checkPickedExport(uri: Uri) {
    currentCoroutineContext().ensureActive()
    val empty =
        try {
            // Reject a known nonempty file before a cloud provider downloads it. A zero or
            // unknown size alone is inconclusive; require a successful read through EOF.
            val mayBeEmpty =
                query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use false
                    val column = cursor.getColumnIndex(OpenableColumns.SIZE)
                    column < 0 || cursor.isNull(column) || cursor.getLong(column) <= 0
                } == true
            currentCoroutineContext().ensureActive()
            mayBeEmpty && openInputStream(uri)?.use { it.read() } == -1
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw IllegalStateException("无法检查所选文件，请换用可读写的位置", e)
        }
    currentCoroutineContext().ensureActive()
    check(empty) { "无法确认所选文件为空，请使用新文件名" }
}

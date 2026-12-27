package com.exio.inkleaf.data

import android.content.ContentResolver
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** ACTION_CREATE_DOCUMENT may return an existing file. Only a tree export owns its new document. */
internal sealed class CbzDestination {
    class Picked(val uri: Uri) : CbzDestination()

    class InFolder(val directory: DocumentFile, val name: String) : CbzDestination()

    suspend fun write(
        resolver: ContentResolver,
        source: Uri? = null,
        writeContent: suspend (OutputStream) -> Unit,
    ) {
        currentCoroutineContext().ensureActive()
        val created: DocumentFile?
        val uri: Uri
        when (this) {
            is Picked -> {
                created = null
                uri = this.uri
            }
            is InFolder -> {
                created = checkNotNull(directory.createFile(AlbumExporter.CBZ_MIME_TYPE, name)) {
                    "无法创建导出文件"
                }
                uri = created.uri
            }
        }
        check(source == null || ComicIdentity.safKey(source) != ComicIdentity.safKey(uri)) {
            "导出位置与原副本相同，请选择其他位置"
        }
        if (created == null) resolver.checkPickedExport(uri)
        try {
            currentCoroutineContext().ensureActive()
            checkNotNull(resolver.openOutputStream(uri, "wt")) { "无法写入所选位置" }
                .use {
                    currentCoroutineContext().ensureActive()
                    writeContent(it)
                    currentCoroutineContext().ensureActive()
                }
        } catch (error: Throwable) {
            // A picker result does not grant ownership. Never reopen it for cleanup.
            created?.delete()
            throw error
        }
    }
}

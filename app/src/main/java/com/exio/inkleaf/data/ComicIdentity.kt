package com.exio.inkleaf.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import com.exio.inkleaf.data.ComicIdentity.fileKey
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Stable identity for a comic file.
 *
 * SAF document IDs are only provider-local. A single local file can be exposed through different
 * providers, so prefer the provider-independent file stat, then fall back to MediaStore and finally
 * the SAF document identity.
 */
object ComicIdentity {
    fun fileKey(context: Context, uri: Uri): String {
        fileDescriptorKey(context, uri)?.let {
            return it
        }
        mediaStoreKey(context, uri)?.let {
            return it
        }
        return safKey(uri)
    }

    private fun mediaStoreKey(context: Context, uri: Uri): String? =
        runCatching { MediaStore.getMediaUri(context, uri) }
            .getOrNull()
            ?.normalizeScheme()
            ?.toString()
            ?.let { "media:$it" }

    private fun fileDescriptorKey(context: Context, uri: Uri): String? =
        runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    val stat = Os.fstat(pfd.fileDescriptor)
                    if (OsConstants.S_ISREG(stat.st_mode)) {
                        "stat:${stat.st_dev}:${stat.st_ino}"
                    } else {
                        null
                    }
                }
            }
            .getOrNull()

    internal fun safKey(uri: Uri): String {
        val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        if (documentId.isNullOrBlank()) return "uri:${uri.normalizeScheme()}"
        return safDocumentKey(uri.authority, documentId)
    }

    /**
     * Cheap descendant identity for SAF enumeration; unlike [fileKey], this never opens the file.
     */
    fun safDocumentKey(authority: String?, documentId: String): String {
        val provider = authority?.takeIf { it.isNotBlank() } ?: "unknown"
        return "saf:$provider:$documentId"
    }

    /** 目录树 URI 的稳定身份。树 URI 不能直接用 [fileKey]（无法打开文件描述符）， 所以用 documentId 作为标识。 */
    fun folderKey(treeUri: Uri): String {
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        if (documentId.isNullOrBlank()) return "tree:${treeUri.normalizeScheme()}"
        val provider = treeUri.authority?.takeIf { it.isNotBlank() } ?: "unknown"
        return "saf-tree:$provider:$documentId"
    }
}

/** Owned files can outlive the original inode or the provider's temporary sharing URI. */
internal suspend fun archiveKey(file: File): String = file.inputStream().use { archiveKey(it) }

internal suspend fun archiveKey(input: InputStream, copyTo: OutputStream? = null): String =
    archiveKey(copyTo) { buffer -> input.read(buffer) }

internal suspend inline fun archiveKey(copyTo: OutputStream?, read: (ByteArray) -> Int): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = read(buffer)
        if (n < 0) break
        digest.update(buffer, 0, n)
        copyTo?.write(buffer, 0, n)
    }
    return "archive:${ReaderPageCacheKey.hex(digest.digest())}"
}

package com.exio.inkleaf.update

import android.content.Context
import com.exio.inkleaf.replaceFileAtomically
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request

data class ApkDownloadProgress(val downloadedBytes: Long, val totalBytes: Long?)

/**
 * Downloads an APK to the app's cache directory with progress reporting.
 *
 * The downloaded file is placed in a dedicated subdirectory so the FileProvider can serve it
 * without exposing unrelated cache contents.
 */
class AppUpdateApkDownloader(private val context: Context, private val callFactory: Call.Factory) {
    suspend fun download(
        entry: AppUpdateEntry,
        onProgress: (ApkDownloadProgress) -> Unit = {},
    ): File =
        withContext(Dispatchers.IO) {
            val url = entry.apkUrl.trim()
            val directory = File(context.cacheDir, "app-updates")
            if (!directory.mkdirs() && !directory.isDirectory) {
                throw IOException("Unable to create update cache directory")
            }

            val fileName = "Inkleaf-${entry.versionCode}.apk"
            val target = File(directory, fileName)
            if (target.isFile && target.verifyApk(entry)) {
                onProgress(ApkDownloadProgress(target.length(), target.length()))
                return@withContext target
            }

            val request = Request.Builder().url(url).build()
            val response = callFactory.newCall(request).execute()
            response.use { result ->
                if (!result.isSuccessful) {
                    throw IOException("APK 下载失败: HTTP ${result.code}")
                }
                val contentLength = result.body.contentLength().takeIf { it >= 0L }
                if (
                    entry.sizeBytes != null &&
                        contentLength != null &&
                        contentLength != entry.sizeBytes
                ) {
                    throw IOException("APK 大小与更新清单不符")
                }
                val totalBytes = entry.sizeBytes ?: contentLength
                val digest = MessageDigest.getInstance("SHA-256")
                val partial = File.createTempFile(fileName, ".partial", directory)
                try {
                    val input = result.body.byteStream()
                    var downloaded = 0L
                    partial.outputStream().buffered().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            if (totalBytes != null && downloaded > totalBytes) {
                                throw IOException("APK 大小与更新清单不符")
                            }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            onProgress(ApkDownloadProgress(downloaded, totalBytes))
                        }
                    }
                    if (downloaded == 0L || (totalBytes != null && downloaded != totalBytes)) {
                        throw IOException("APK 下载不完整")
                    }
                    if (!entry.sha256.equals(digest.hexDigest(), ignoreCase = true)) {
                        throw IOException("APK 校验失败")
                    }
                    currentCoroutineContext().ensureActive()
                    replaceFileAtomically(partial.toPath(), target.toPath())
                    target
                } finally {
                    partial.delete()
                }
            }
        }
}

/**
 * When staging an update, verify exactly what is written, including after a permission round trip.
 */
internal suspend fun File.verifyApk(entry: AppUpdateEntry, output: OutputStream? = null): Boolean {
    if (entry.sizeBytes != null && length() != entry.sizeBytes) return false
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
        }
    }
    return entry.sha256.equals(digest.hexDigest(), ignoreCase = true)
}

private fun MessageDigest.hexDigest(): String = digest().joinToString("") { "%02x".format(it) }

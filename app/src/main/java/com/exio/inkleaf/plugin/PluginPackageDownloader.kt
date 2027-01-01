package com.exio.inkleaf.plugin

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class PluginDownloadSource(
    val url: String,
    val entry: PluginRepoEntry? = null,
)

data class PluginDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val resumed: Boolean,
)

/** A displayable failure that contains no download URL, file path or response body. */
internal class PluginDownloadException(message: String) : IOException(message)

/** Downloads local-install-compatible packages with a bounded partial-file resume path. */
class PluginPackageDownloader(
    client: OkHttpClient = OkHttpClient(),
    private val cacheDirectory: File,
    networkContext: Context? = null,
) {
    private val callFactory: Call.Factory =
        PluginNetworkPolicy.createCallFactory(
            networkContext,
            client,
            followSslRedirects = false,
        )

    suspend fun download(
        source: PluginDownloadSource,
        onProgress: (PluginDownloadProgress) -> Unit = {},
    ): File =
        withContext(Dispatchers.IO) {
            val url = source.url.trim()
            val parsedUrl = url.toHttpUrlOrNull()
            if (parsedUrl?.isHttps != true) throw PluginDownloadException("下载地址必须使用 HTTPS")
            if (url.length > 8192) throw PluginDownloadException("下载地址过长")
            if (!cacheDirectory.mkdirs() && !cacheDirectory.isDirectory)
                throw PluginDownloadException("无法创建下载目录，请检查剩余存储空间")
            val key = sha256String(url)
            val partial = cacheDirectory.resolve("$key.zip.partial")
            val completed = cacheDirectory.resolve("$key.zip")
            val expectedHash = source.entry?.sha256
            val expectedSize = source.entry?.sizeBytes
            // A plain URL can serve different releases over time. Only a pinned digest permits
            // reuse of a previous download or appending new bytes to an interrupted transfer.
            if (
                expectedHash != null && completed.isFile &&
                    (expectedSize == null || completed.length() == expectedSize) &&
                    expectedHash.equals(sha256(completed), ignoreCase = true)
            ) {
                onProgress(
                    PluginDownloadProgress(completed.length(), completed.length(), resumed = false)
                )
                return@withContext completed
            }

            val existingBytes = partial.takeIf { expectedHash != null && it.isFile }?.length() ?: 0L
            val requestBuilder = Request.Builder().url(parsedUrl)
            if (existingBytes > 0L) requestBuilder.header("Range", "bytes=$existingBytes-")
            val response = callFactory.newCall(requestBuilder.build()).execute()
            response.use { result ->
                if (!result.isSuccessful) {
                    if (result.code == 416) partial.delete()
                    throw PluginDownloadException("下载失败（HTTP ${result.code}）")
                }
                val resumed = existingBytes > 0L && result.code == 206
                val startBytes = if (resumed) existingBytes else 0L
                if (!resumed && partial.exists() && !partial.delete())
                    throw PluginDownloadException("无法清理未完成的下载")
                val contentLength = result.body.contentLength().takeIf { it >= 0L }
                val total = contentLength?.let { it + startBytes } ?: expectedSize
                if (total != null && total > PluginStorageLimits.MAX_PACKAGE_BYTES) {
                    partial.delete()
                    throw PluginDownloadException("安装包超出大小限制")
                }
                result.body.byteStream().use { input ->
                    java.io.FileOutputStream(partial, resumed).buffered().use { output ->
                        copyBounded(input, output, startBytes, total, resumed, onProgress)
                    }
                }
            }
            if (partial.length() > PluginStorageLimits.MAX_PACKAGE_BYTES) {
                throw PluginDownloadException("安装包超出大小限制")
            }
            expectedSize?.let { expected ->
                if (partial.length() != expected) {
                    partial.delete()
                    throw PluginDownloadException("安装包大小与目录不符，请刷新仓库")
                }
            }
            expectedHash?.let { expected ->
                if (!expected.equals(sha256(partial), ignoreCase = true)) {
                    partial.delete()
                    throw PluginDownloadException("安装包校验失败，请刷新仓库")
                }
            }
            if (completed.exists() && !completed.delete())
                throw PluginDownloadException("无法替换已下载的安装包")
            if (!partial.renameTo(completed))
                throw PluginDownloadException("无法保存安装包，请检查剩余存储空间")
            completed
        }

    private suspend fun copyBounded(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        startBytes: Long,
        totalBytes: Long?,
        resumed: Boolean,
        onProgress: (PluginDownloadProgress) -> Unit,
    ) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var downloaded = startBytes
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            downloaded += count
            if (downloaded > PluginStorageLimits.MAX_PACKAGE_BYTES) {
                throw PluginDownloadException("安装包超出大小限制")
            }
            output.write(buffer, 0, count)
            onProgress(PluginDownloadProgress(downloaded, totalBytes, resumed))
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256String(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}

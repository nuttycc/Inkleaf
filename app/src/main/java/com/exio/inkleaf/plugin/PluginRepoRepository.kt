package com.exio.inkleaf.plugin

import com.exio.inkleaf.replaceFileAtomically
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** A repository index together with the wall-clock time and URL it was fetched from. */
@Serializable
data class PluginRepoCacheEntry(
    val index: PluginRepoIndex,
    val fetchedAtMs: Long,
    val sourceUrl: String? = null,
)

internal data class PluginRepoSelection(val url: String, val cache: PluginRepoCacheEntry?)

/** Fetches remote plugin repository indexes over HTTPS, persisting the last good result. */
class PluginRepoRepository(
    private val callFactory: Call.Factory,
    private val cacheFile: File,
    private val addressFile: File,
    private val maxIndexBytes: Int = DEFAULT_MAX_INDEX_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val storage = Mutex()

    internal suspend fun restore(): PluginRepoSelection = withContext(Dispatchers.IO) {
        storage.withLock {
            val cache = readCache(cacheFile)
            val saved = if (addressFile.exists()) addressFile.readText().trim() else null
            val legacy = cache?.sourceUrl?.takeIf { it.toHttpUrlOrNull()?.isHttps == true }
            val url = saved ?: legacy ?: PluginRepoContract.DEFAULT_REPO_URL
            if (saved == null && legacy != null) {
                // Migrate old caches without making offline reading depend on a successful write.
                try { writeAtomically(addressFile, legacy) } catch (_: IOException) { /* Retry on fetch. */ }
            }
            val matching = cache?.takeIf {
                (it.sourceUrl ?: PluginRepoContract.DEFAULT_REPO_URL) == url &&
                    it.index.plugins.distinctBy { plugin -> plugin.id }.size == it.index.plugins.size
            }
            PluginRepoSelection(url, matching)
        }
    }

    /** Fetch outside the storage lock. Only an explicit selection may replace a saved address. */
    internal suspend fun fetchIndex(url: String, select: Boolean): PluginRepoCacheEntry {
        val entry = PluginRepoCacheEntry(fetchAndParse(url), clock(), url)
        return withContext(Dispatchers.IO) {
            storage.withLock {
                if (select || !addressFile.exists()) {
                    try {
                        writeAtomically(addressFile, url)
                    } catch (error: IOException) {
                        throw IOException("无法保存仓库地址，请检查剩余存储空间", error)
                    }
                } else if (addressFile.readText().trim() != url) {
                    throw IOException("仓库地址已改变，请重新加载")
                }
                try {
                    writeAtomically(cacheFile, cacheJson.encodeToString(entry))
                } catch (_: IOException) {
                    // The address is durable. Losing the offline fast path does not invalidate the response.
                }
                entry
            }
        }
    }

    /** True once the persisted entry is older than the cache lifetime. */
    fun isCacheExpired(entry: PluginRepoCacheEntry): Boolean =
        clock() - entry.fetchedAtMs >= PluginRepoContract.CACHE_TTL_MS

    private suspend fun fetchAndParse(url: String): PluginRepoIndex =
        withContext(Dispatchers.IO) {
            val trimmed = url.trim()
            val parsedUrl =
                trimmed.toHttpUrlOrNull()
                    ?: throw IOException("仓库地址无效")
            if (!parsedUrl.isHttps) throw IOException("仓库地址必须使用 HTTPS")
            val request = Request.Builder().url(parsedUrl).build()
            val response =
                try {
                    callFactory.newCall(request).execute()
                } catch (error: IOException) {
                    throw IOException("无法连接仓库，请检查网络或仓库地址", error)
                }
            response.use { result ->
                if (!result.isSuccessful) {
                    throw IOException("仓库请求失败（HTTP ${result.code}）")
                }
                val body = result.body
                val bytes =
                    body.byteStream().use { input ->
                        val buffer = input.readBytes()
                        buffer
                    }
                if (bytes.size > maxIndexBytes) {
                    throw IOException("插件仓库索引超出大小限制")
                }
                try {
                    PluginRepoIndexParser.parse(String(bytes, Charsets.UTF_8))
                } catch (error: PluginRepoIndexFormatException) {
                    throw IOException(error.message, error)
                }
            }
        }

    private fun writeAtomically(file: File, payload: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            temp.writeText(payload)
            replaceFileAtomically(temp.toPath(), file.toPath())
        } finally {
            temp.delete()
        }
    }

    private fun readCache(file: File): PluginRepoCacheEntry? =
        try {
            cacheJson.decodeFromString<PluginRepoCacheEntry>(file.readText())
        } catch (_: Throwable) {
            null
        }

    private companion object {
        const val DEFAULT_MAX_INDEX_BYTES = 2 * 1024 * 1024
        val cacheJson =
            Json {
                ignoreUnknownKeys = true
            }
    }
}

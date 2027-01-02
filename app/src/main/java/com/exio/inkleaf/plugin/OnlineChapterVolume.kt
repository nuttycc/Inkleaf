package com.exio.inkleaf.plugin

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.exio.inkleaf.data.ChapterProgress
import com.exio.inkleaf.data.ComicOpenException
import com.exio.inkleaf.data.ComicVolume
import com.exio.inkleaf.data.Covers
import com.exio.inkleaf.data.OnlineChapterIdentity
import com.exio.inkleaf.data.OnlineContentIdentity
import com.exio.inkleaf.data.OnlinePageCache
import com.exio.inkleaf.data.OnlinePageCacheIdentity
import com.exio.inkleaf.data.OnlinePageCacheKey
import com.exio.inkleaf.data.OnlinePageLoadPriority
import com.exio.inkleaf.data.OnlinePageLocation
import java.io.IOException
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer

internal data class OnlineChapterRefresh(
    val pages: List<PageDescriptor>,
    val cacheIdentity: OnlinePageCacheIdentity,
)

/** Adapts one plugin chapter to the host reader's source-neutral volume contract. */
internal class OnlineChapterVolume(
    private val chapterId: String,
    private val title: String,
    override val sourceRevision: String,
    pages: List<PageDescriptor>,
    private val client: Call.Factory,
    private val cache: OnlinePageCache,
    initialCacheIdentity: OnlinePageCacheIdentity,
    private val refreshChapter: (suspend () -> OnlineChapterRefresh?)? = null,
    private val networkRetryDelaysMillis: List<Long> = DEFAULT_NETWORK_RETRY_DELAYS_MILLIS,
    private val retryDelay: suspend (Long) -> Unit = { delay(it) },
) : ComicVolume {
    override val supportsImageProcessing: Boolean = true

    private val closed = AtomicBoolean(false)
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    private val refreshMutex = Mutex()
    private val decodeRetriedPages = ConcurrentHashMap.newKeySet<Int>()
    private val protectedIdentities = ConcurrentHashMap.newKeySet<OnlinePageCacheIdentity>()
    private val protectionLock = Any()
    private val source = MutableStateFlow(ChapterSource(pages, initialCacheIdentity))
    // Keep source-provided IDs separate from revision/index fallbacks so they cannot collide.
    private val pageIdentities = onlinePageIdentities(sourceRevision, pages)

    init {
        require(chapterId.isNotBlank()) { "chapterId must not be blank" }
        require(sourceRevision.isNotBlank()) { "sourceRevision must not be blank" }
        require(pages.isNotEmpty()) { "Online chapter must contain at least one page" }
        require(pages.indices.all { pages[it].index == it }) { "Page indexes must be contiguous" }
        require(pages.all { it.pageId == null || it.pageId.isNotBlank() }) {
            "Page ids must be non-blank"
        }
        val providedPageIds = pages.mapNotNull { it.pageId }
        require(providedPageIds.distinct().size == providedPageIds.size) {
            "Page ids must be unique"
        }
        require(pageIdentities.distinct().size == pageIdentities.size) {
            "Page identities must be unique"
        }
        protect(initialCacheIdentity)
    }

    internal val pages: List<PageDescriptor>
        get() = source.value.pages

    // Reference identity distinguishes A → B → A even if a slow observer never saw B.
    internal class CacheGeneration(val prefix: String)

    internal val cacheGeneration: CacheGeneration
        get() = source.value.generation

    internal val cacheGenerations: Flow<CacheGeneration> =
        source.map { it.generation }.distinctUntilChanged()

    internal val cacheKeyPrefix: String
        get() = cacheGeneration.prefix

    override val totalPageCount: Int = pages.size
    override val chapterCount: Int = 1

    override fun chapterTitle(chapterIndex: Int): String {
        require(chapterIndex == 0) { "Online volume contains one chapter" }
        return title
    }

    override fun chapterStartPage(chapterIndex: Int): Int {
        require(chapterIndex == 0) { "Online volume contains one chapter" }
        return 0
    }

    override fun chapterPageCount(chapterIndex: Int): Int {
        require(chapterIndex == 0) { "Online volume contains one chapter" }
        return totalPageCount
    }

    override fun globalToChapterPage(globalPage: Int): ChapterProgress {
        requirePage(globalPage)
        return ChapterProgress(chapterIndex = 0, pageIndex = globalPage)
    }

    override fun chapterPageToGlobal(chapterIndex: Int, pageIndex: Int): Int {
        require(chapterIndex == 0) { "Online volume contains one chapter" }
        requirePage(pageIndex)
        return pageIndex
    }

    override fun pageIdentity(globalPage: Int): String {
        return pageIdentities[requirePage(globalPage)]
    }

    /** Pin the descriptor and cache key together, before a mark can queue behind another write. */
    inner class MarkPage(content: OnlineContentIdentity, pageIndex: Int) {
        private val target = targetFor(requirePage(pageIndex))
        val volume = this@OnlineChapterVolume
        val location = target.descriptor.locationFor(content, pageIndex)
        val chapterTitle = title

        suspend fun loadBytes(): ByteArray =
            loadPage(
                location.pageIndex,
                OnlinePageLoadPriority.FOREGROUND,
                allowDescriptorRefresh = true,
                pinnedTarget = target,
            )
    }

    fun locationFor(content: OnlineContentIdentity, pageIndex: Int): OnlinePageLocation =
        pages[pageIndex].locationFor(content, pageIndex)

    private fun PageDescriptor.locationFor(
        content: OnlineContentIdentity,
        pageIndex: Int,
    ): OnlinePageLocation =
        OnlinePageLocation.create(
            chapter = OnlineChapterIdentity(content, chapterId),
            pageId = pageId,
            pageIndex = pageIndex,
            chapterRevision = sourceRevision,
        )

    override suspend fun loadPageBytes(globalPage: Int): ByteArray {
        return loadPage(
            globalPage,
            OnlinePageLoadPriority.FOREGROUND,
            allowDescriptorRefresh = true,
        )
    }

    override suspend fun renderThumbnail(globalPage: Int, targetWidth: Int): ImageBitmap? {
        val bytes =
            loadPage(globalPage, OnlinePageLoadPriority.SPECULATIVE, allowDescriptorRefresh = true)
        return Covers.decodeSampled(
                bytes,
                targetWidth,
                Bitmap.Config.RGB_565,
                maxHeight = targetWidth * 4,
            )
            ?.asImageBitmap()
    }

    internal suspend fun prefetchPage(globalPage: Int) {
        loadPage(globalPage, OnlinePageLoadPriority.SPECULATIVE, allowDescriptorRefresh = false)
    }

    internal fun replaceDescriptors(refresh: OnlineChapterRefresh): Boolean =
        replaceDescriptors(refresh, expected = null, thumbnailPage = null)

    private fun replaceDescriptors(
        refresh: OnlineChapterRefresh,
        expected: ChapterSource?,
        thumbnailPage: Int?,
    ): Boolean {
        if (!sameStablePages(refresh.pages)) return false
        protect(refresh.cacheIdentity)
        // HTTP retries and periodic revalidation can race. Publish descriptors, disk identity
        // and generation together; rotating URLs alone must not invalidate thumbnails.
        val prefix = refresh.cacheIdentity.readerCacheKeyPrefix
        source.update { previous ->
            // Periodic revalidation can republish identical descriptors while the HTTP refresh
            // is in flight. Only a real target change supersedes its result.
            if (expected != null && !previous.hasSameTargets(expected)) return true
            val generation = previous.generation.takeIf { it.prefix == prefix } ?: CacheGeneration(prefix)
            // A prefix change automatically reissues visible requests. Each page may cause it
            // once in that chain, even if several rejected pages take turns changing the prefix.
            // A foreground or periodic refresh starts a new chain. URL-only retries stay local.
            val rotatedBy = when {
                thumbnailPage == null -> emptySet()
                generation === previous.generation -> previous.rotatedByThumbnails
                else -> previous.rotatedByThumbnails + thumbnailPage
            }
            ChapterSource(refresh.pages, refresh.cacheIdentity, generation, rotatedBy)
        }
        // The replacement brings fresh bytes for the same stable pages, so each page deserves
        // a new decode retry against the new cache identity.
        decodeRetriedPages.clear()
        return true
    }

    override fun invalidatePage(globalPage: Int): Boolean {
        val page = requirePage(globalPage)
        if (!decodeRetriedPages.add(page)) return false
        cache.invalidate(targetFor(page).key)
        return true
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        calls.forEach { it.cancel() }
        calls.clear()
        // protect() and this release section share protectionLock so a concurrent protect()
        // cannot add a cache protection after close() has released and cleared the set.
        synchronized(protectionLock) {
            protectedIdentities.forEach(cache::releaseChapter)
            protectedIdentities.clear()
        }
    }

    private fun requirePage(globalPage: Int): Int {
        require(globalPage in pageIdentities.indices) { "Page index is out of bounds" }
        return globalPage
    }

    /**
     * Returns cached or downloaded page bytes with transforms applied before caching.
     * Retries once with refreshed descriptors when an eligible HTTP rejection allows it.
     */
    private suspend fun loadPage(
        globalPage: Int,
        priority: OnlinePageLoadPriority,
        allowDescriptorRefresh: Boolean,
        pinnedTarget: PageTarget? = null,
    ): ByteArray {
        check(!closed.get()) { "Online volume is closed" }
        val page = requirePage(globalPage)
        val target = pinnedTarget ?: targetFor(page)
        return try {
            cache.getOrLoad(target.key, priority) {
                PageImageTransforms.apply(download(target.descriptor, priority), chapterId, target.descriptor)
            }
        } catch (error: PageResponseException) {
            if (
                allowDescriptorRefresh &&
                    error.code in DESCRIPTOR_REFRESH_CODES &&
                    refreshTarget(target, page, priority)
            ) {
                // Retry expired URLs, but a queued favorite must never cross access scopes or
                // plugin versions. Pass the checked target through so a second refresh can't race it.
                val retry = targetFor(page)
                if (pinnedTarget != null && retry.key != target.key) {
                    throw ComicOpenException("页面内容已更新，请重新收藏")
                }
                loadPage(page, priority, allowDescriptorRefresh = false, pinnedTarget = retry)
            } else {
                throw error.toComicOpenException()
            }
        }
    }

    private suspend fun refreshTarget(
        failed: PageTarget,
        page: Int,
        priority: OnlinePageLoadPriority,
    ): Boolean =
        refreshMutex.withLock {
            val snapshot = source.value
            if (targetFor(page, snapshot) != failed) return@withLock true
            val thumbnailPage = page.takeIf { priority == OnlinePageLoadPriority.SPECULATIVE }
            if (thumbnailPage in snapshot.rotatedByThumbnails) return@withLock false
            val refreshed = refreshChapter?.invoke() ?: return@withLock false
            replaceDescriptors(refreshed, expected = snapshot, thumbnailPage = thumbnailPage)
        }

    private fun targetFor(page: Int, snapshot: ChapterSource = source.value): PageTarget {
        return PageTarget(
            descriptor = snapshot.pages[page],
            key = OnlinePageCacheKey.create(snapshot.cacheIdentity, pageIdentities[page]),
        )
    }

    private fun sameStablePages(candidate: List<PageDescriptor>): Boolean {
        if (candidate.size != pageIdentities.size) return false
        return onlinePageIdentities(sourceRevision, candidate) == pageIdentities
    }

    private fun protect(identity: OnlinePageCacheIdentity) {
        synchronized(protectionLock) {
            if (closed.get()) return
            if (protectedIdentities.add(identity)) cache.protectChapter(identity)
        }
    }

    private suspend fun download(
        page: PageDescriptor,
        priority: OnlinePageLoadPriority,
    ): ByteArray {
        // The request is immutable and body-less, so one instance is safe to reuse across retries.
        val request =
            Request.Builder()
                .url(page.url)
                .apply {
                    page.headers.forEach { (name, value) -> header(name, value) }
                    page.referer?.let { header("Referer", it) }
                }
                .build()
        var retry = false
        var networkAttempt = 0
        while (true) {
            try {
                return execute(request)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                if (
                    priority == OnlinePageLoadPriority.FOREGROUND &&
                        networkAttempt < networkRetryDelaysMillis.size
                ) {
                    // DNS/连接类失败立即重试几乎必然复现，退避后才有恢复机会
                    retryDelay(networkRetryDelaysMillis[networkAttempt])
                    networkAttempt += 1
                    continue
                }
                throw ComicOpenException(error.message ?: "页面下载失败", error)
            } catch (error: PageResponseException) {
                val retryable = error.code == 429 || error.code in 500..599
                if (priority == OnlinePageLoadPriority.FOREGROUND && retryable && !retry) {
                    val waitMillis = error.retryAfterMillis
                    when {
                        waitMillis != null -> {
                            if (waitMillis > MAX_RETRY_AFTER_MS) {
                                // Retry-After 同样出现在 5xx 上：保留真实状态码，避免 503 被误分类为限流
                                throw ComicOpenException(
                                    message =
                                        if (error.code == 429) {
                                            "请求过于频繁，请稍后重试"
                                        } else {
                                            "页面请求失败（HTTP ${error.code}）"
                                        },
                                    httpCode = error.code,
                                )
                            }
                            delay(waitMillis.milliseconds)
                        }

                        // A 429 without Retry-After still signals rate limiting; back off briefly
                        // instead of hammering the server again immediately.
                        error.code == 429 -> delay(DEFAULT_RETRY_BACKOFF_MS.milliseconds)

                        else -> {
                            // 5xx without Retry-After: the next attempt may succeed right away.
                        }
                    }
                    retry = true
                    continue
                }
                throw error
            }
        }
    }

    private suspend fun execute(request: Request): ByteArray =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            if (closed.get()) {
                continuation.cancel(IllegalStateException("Online volume is closed"))
                return@suspendCancellableCoroutine
            }
            calls += call
            if (closed.get()) {
                calls -= call
                call.cancel()
                continuation.cancel(IllegalStateException("Online volume is closed"))
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation {
                calls -= call
                call.cancel()
            }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: java.io.IOException) {
                        calls -= call
                        continuation.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        calls -= call
                        val result = runCatching {
                            response.use {
                                if (!it.isSuccessful) {
                                    throw PageResponseException(
                                        code = it.code,
                                        retryAfterMillis =
                                            retryAfterMillis(it.header("Retry-After")),
                                    )
                                }
                                it.body.readPageBytes(PluginRuntimePolicy.MAX_IMAGE_BYTES)
                            }
                        }
                        result.fold(
                            onSuccess = { bytes ->
                                continuation.resume(bytes) { _, _, _ -> }
                            },
                            onFailure = { error ->
                                continuation.resumeWithException(error)
                            },
                        )
                    }
                }
            )
        }

    private fun retryAfterMillis(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        value.trim().toLongOrNull()?.let { seconds ->
            if (seconds < 0L) return null
            return seconds.coerceAtMost(Long.MAX_VALUE / 1_000L) * 1_000L
        }
        return runCatching {
                val target =
                    ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
                Duration.between(Instant.now(), target).toMillis().coerceAtLeast(0L)
            }
            .getOrNull()
    }

    private data class PageTarget(
        val descriptor: PageDescriptor,
        val key: OnlinePageCacheKey,
    )

    private class ChapterSource(
        val pages: List<PageDescriptor>,
        val cacheIdentity: OnlinePageCacheIdentity,
        val generation: CacheGeneration = CacheGeneration(cacheIdentity.readerCacheKeyPrefix),
        val rotatedByThumbnails: Set<Int> = emptySet(),
    ) {
        fun hasSameTargets(other: ChapterSource): Boolean =
            generation === other.generation && pages == other.pages
    }

    private class PageResponseException(
        val code: Int,
        val retryAfterMillis: Long?,
    ) : Exception() {
        fun toComicOpenException(): ComicOpenException =
            ComicOpenException("页面请求失败（HTTP $code）", httpCode = code)
    }

    private companion object {
        val DESCRIPTOR_REFRESH_CODES = setOf(401, 403, 404)
        const val MAX_RETRY_AFTER_MS = 30_000L
        const val DEFAULT_RETRY_BACKOFF_MS = 1_000L

        /** 前台网络类失败的退避序列：共 1 次原始尝试 + 2 次退避重试。 */
        val DEFAULT_NETWORK_RETRY_DELAYS_MILLIS = listOf(500L, 2_000L)
    }
}

/**
 * Builds ordered cache identities from page IDs, falling back to revision and position.
 * Includes image transforms so bytes restored with different transforms cannot share a cache entry.
 */
internal fun onlinePageIdentities(
    sourceRevision: String,
    pages: List<PageDescriptor>,
): List<String> = pages.mapIndexed { index, page ->
    val identity =
        page.pageId?.let { pageId -> "id:${pageId.length}:$pageId" }
            ?: "revision-index:${sourceRevision.length}:$sourceRevision:$index"
    // Cached bytes are only reusable when the transform that produced them is unchanged, so the
    // declaration is part of the identity rather than only of the download step.
    identity + PageImageTransforms.identitySuffix(page.imageTransform)
}

internal fun ResponseBody.readPageBytes(maxBytes: Long): ByteArray {
    require(maxBytes >= 0L) { "maxBytes must not be negative" }
    if (contentLength() > maxBytes) throw ComicOpenException("页面图像超过大小限制")
    val input = source()
    val output = Buffer()
    var total = 0L
    while (true) {
        val remaining = maxBytes - total
        val readLimit = if (remaining >= 64 * 1024L) 64 * 1024L else remaining + 1L
        val read = input.read(output, readLimit)
        if (read < 0L) break
        total += read
        if (total > maxBytes) throw ComicOpenException("页面图像超过大小限制")
    }
    return output.readByteArray()
}

/** Resolves a revision without ever treating a remote image URL as durable identity. */
internal fun resolveOnlineChapterRevision(
    chapterId: String,
    requestedRevision: String?,
    response: PluginPagesResponse,
): String {
    response.revision?.takeIf(String::isNotBlank)?.let {
        return it
    }
    requestedRevision?.takeIf(String::isNotBlank)?.let {
        return it
    }
    val pageIds = response.pages.map { it.pageId?.takeIf(String::isNotBlank) }
    if (pageIds.any { it == null }) {
        throw ComicOpenException("插件页面缺少稳定 ID，且未提供章节版本")
    }
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(chapterId.toByteArray(Charsets.UTF_8))
    pageIds.forEach { pageId ->
        digest.update(0.toByte())
        digest.update(requireNotNull(pageId).toByteArray(Charsets.UTF_8))
    }
    return "page-ids:${digest.digest().toLowerHex()}"
}

private fun ByteArray.toLowerHex(): String =
    joinToString(separator = "") { byte ->
        "%02x".format(byte.toInt() and 0xff)
    }

/** Only these sources used the chapter and one-based ordinal as a purported page ID. */
internal fun isLegacyPageOrdinal(
    pluginId: String,
    chapterId: String,
    pageId: String?,
    index: Int,
): Boolean =
    when (pluginId) {
        "io.inkleaf.source.copycomic", "io.inkleaf.source.zaimanhua" ->
            pageId == "$chapterId-${index + 1}"
        "io.inkleaf.source.wnacg" -> pageId == "$chapterId/${index + 1}"
        else -> false
    }

/**
 * Installed plugins can predate the ordered-list revisions. Normalize their responses before
 * opening, refreshing or caching any page. Never change a stored ID (also a snapshot/removal key).
 * The old plugin can't provide the new edition metadata, so keep its fingerprints separate.
 */
internal fun PluginPagesResponse.bindLegacyPageOrdinals(pluginId: String): PluginPagesResponse {
    fun ordinal(page: PageDescriptor) =
        isLegacyPageOrdinal(pluginId, chapterId, page.pageId, page.index)

    if (pages.none(::ordinal)) return this
    val paths = pages.map { page ->
        page.url.substringBefore('?').substringBefore('#').substringAfter("://").substringAfter('/', "")
    }
    val distinct = paths.none { it.isBlank() } && paths.toSet().size == paths.size
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(revision.orEmpty().toByteArray(Charsets.UTF_8))
    digest.update(0.toByte())
    pages.forEachIndexed { index, page ->
        digest.update((if (distinct) paths[index] else page.url).toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
    }
    return copy(
        revision = "legacy-images-v1:${digest.digest().toLowerHex()}",
        pages = pages.map { if (ordinal(it)) it.copy(pageId = null) else it },
    )
}

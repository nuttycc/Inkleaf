package com.exio.inkleaf.ui

import android.app.Application
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.exio.inkleaf.data.ComicVolume
import com.exio.inkleaf.data.ReaderCache
import com.exio.inkleaf.plugin.OnlineChapterVolume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One volume and one cache generation. All bookkeeping runs on the reader's main dispatcher. */
internal class ReaderThumbnails(
    parent: CoroutineScope,
    private val source: ThumbnailSource,
) {
    private val lifetime = SupervisorJob(parent.coroutineContext.job)
    private val scope = parent + lifetime
    private val cache = ReaderThumbnailCache<Int>()
    // A page stays in flight through the disk write. Until publication its value is null.
    private val loading = mutableMapOf<Int, ImageBitmap?>()
    private var retired by mutableStateOf(false)
    private var prewarm: Job? = null
    private var pendingPage: Int? = null

    private val active: Boolean get() = !retired && lifetime.isActive && source.isCurrent

    fun forVolume(volume: ComicVolume): ReaderThumbnails? =
        takeIf { source.volume === volume && active }

    /** A full-size page may use a placeholder without starting speculative work. */
    fun cached(page: Int): ImageBitmap? = if (active) cache.images[page] else null

    /** A visible filmstrip cell or bookmark owns its image in exactly the set it requested. */
    @Composable
    fun image(page: Int): ImageBitmap? {
        val image = cached(page)
        if (image == null) {
            LaunchedEffect(this, page) { request(page) }
        } else {
            DisposableEffect(this, page, image) {
                val owner = Any()
                cache.acquire(page, owner)
                onDispose { cache.release(page, owner) }
            }
        }
        return image
    }

    @MainThread
    fun request(page: Int) {
        scope.launch { load(page) }
    }

    /** A page turn supersedes only the unstarted part of the local prewarm window. */
    @MainThread
    fun prewarmAround(page: Int) {
        if (!active || cache.images.size >= PREWARM_LIMIT) return
        pendingPage = page
        if (prewarm?.isActive == true) return
        prewarm = scope.launch {
            while (active) {
                val center = pendingPage ?: break
                pendingPage = null
                delay(350L)
                for (offset in PREWARM_OFFSETS) {
                    if (pendingPage != null) break
                    if (cache.images.size >= PREWARM_LIMIT || loading.isNotEmpty()) return@launch
                    load(center + offset)
                }
            }
        }
    }

    private suspend fun load(page: Int) {
        if (!active || page !in 0 until source.volume.totalPageCount) return
        // launch attaches to lifetime before entering here. Claim the page before the first
        // suspension, including when the prewarm loop calls us directly.
        if (cache.get(page) != null) return
        val alreadyLoading = page in loading
        try {
            if (alreadyLoading) {
                // Eviction or an OOM on another page can drop a published image mid-write.
                // Restore it for the new owner without decoding or writing it twice.
                loading[page]?.let { cache.put(page, it) }
                return
            }
            loading[page] = null
            source.load(page) publish@{ image ->
                if (!active) return@publish false
                loading[page] = image
                cache.put(page, image)
                active
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: OutOfMemoryError) {
            cache.clear()
        } catch (_: Exception) {
            // Leave the cell empty and retryable the next time it becomes visible.
        } finally {
            if (!alreadyLoading) loading.remove(page)
        }
    }

    @MainThread
    suspend fun retire() {
        retired = true
        lifetime.cancelAndJoin()
        cache.clear()
    }

    @MainThread
    fun close() {
        retired = true
        lifetime.cancel()
        cache.clear()
    }

    private companion object {
        const val PREWARM_LIMIT = 24
        val PREWARM_OFFSETS = intArrayOf(0, 1, -1)
    }
}

/** Publish before the optional disk write. A revoked generation must not start that write. */
internal sealed class ThumbnailSource(val volume: ComicVolume) {
    open val isCurrent: Boolean get() = true

    abstract suspend fun load(page: Int, publish: (ImageBitmap) -> Boolean)

    protected companion object {
        const val TARGET_WIDTH = 168 // 56dp at 3x
    }
}

internal class LocalThumbnailSource(
    private val app: Application,
    private val comicId: Long,
    volume: ComicVolume,
) : ThumbnailSource(volume) {
    private val decode = Mutex()

    override suspend fun load(page: Int, publish: (ImageBitmap) -> Boolean) {
        val identity = volume.pageIdentity(page)
        val cached = ReaderCache.readThumbnail(app, comicId, page, identity, TARGET_WIDTH)
        // A volume may switch dispatchers internally. Hold the permit across suspension.
        val image =
            cached ?: decode.withLock {
                withContext(Dispatchers.Default) { volume.renderThumbnail(page, TARGET_WIDTH) }
            } ?: return
        if (publish(image) && cached == null) {
            ReaderCache.writeThumbnail(app, comicId, page, identity, image.asAndroidBitmap())
        }
    }
}

internal class OnlineThumbnailSource(
    private val app: Application,
    private val opened: OnlineChapterVolume,
    private val uses: ReaderVolumeUseRegistry<ComicVolume>,
    private val generation: OnlineChapterVolume.CacheGeneration,
) : ThumbnailSource(opened) {
    override val isCurrent: Boolean get() = generation === opened.cacheGeneration

    override suspend fun load(page: Int, publish: (ImageBitmap) -> Boolean) {
        if (!uses.acquire(opened)) return
        try {
            val namespace = generation.prefix
            val identity = opened.pageIdentity(page)
            val cached = ReaderCache.readOnlineThumbnail(app, namespace, page, identity)
            if (!isCurrent) return
            val image =
                cached?.asImageBitmap() ?: withContext(Dispatchers.IO) {
                    opened.renderThumbnail(page, TARGET_WIDTH)
                } ?: return
            if (publish(image) && cached == null) {
                ReaderCache.writeOnlineThumbnail(app, namespace, page, identity, image.asAndroidBitmap())
            }
        } finally {
            uses.release(opened)
        }
    }
}

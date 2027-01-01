package com.exio.inkleaf.ui

import android.util.LruCache
import androidx.annotation.MainThread
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import com.exio.inkleaf.data.ComicOpenException
import com.exio.inkleaf.data.ComicVolume
import com.exio.inkleaf.data.PageRenderRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/** One local reader. All bookkeeping runs on Main; volumes perform the actual reads on IO. */
internal class ReaderPageBitmaps(private val scope: CoroutineScope) {
    private data class Key(
        val volume: ComicVolume,
        val page: Int,
        val identity: ReaderPageStateKey,
        val request: PageRenderRequest,
    )

    private class Load(val result: Deferred<ImageBitmap?>) {
        var readers = 0
    }

    // Reserve room for displayed pages, transient decoder buffers, thumbnails and Coil's cache.
    private val budget = minOf(Runtime.getRuntime().maxMemory() / 8, 32L * 1024 * 1024).toInt()
    private val cache =
        object : LruCache<Key, ImageBitmap>(budget) {
            override fun sizeOf(key: Key, value: ImageBitmap): Int =
                value.asAndroidBitmap().allocationByteCount
        }
    private val loads = mutableMapOf<Key, Load>()
    private val decodeMutex = Mutex()
    private var prefetchJob: Job? = null
    private var visible = false
    private var closed = false

    @MainThread
    fun setVisible(value: Boolean) {
        visible = value && !closed
        if (!visible) {
            prefetchJob?.cancel()
            // Compose can still be drawing an evicted bitmap. Drop references; never recycle it.
            cache.evictAll()
        }
    }

    @MainThread
    fun close() {
        closed = true
        setVisible(false)
        loads.values.toList().forEach { it.result.cancel() }
    }

    /** Seed the first composition from the same cache used by the asynchronous loader. */
    @MainThread
    fun cached(
        volume: ComicVolume,
        page: Int,
        identity: ReaderPageStateKey,
        request: PageRenderRequest,
    ): ImageBitmap? = cache.get(Key(volume, page, identity, request))

    private fun startLoad(key: Key): Load {
        val result = scope.async {
            // Hold the permit across IO suspensions, including native decodes winding down after
            // cancellation. A dispatcher limit alone would let another page enter during IO.
            decodeMutex.withLock {
                ensureActive()
                try {
                    key.volume.loadPageBitmap(key.page, key.request)
                } catch (error: OutOfMemoryError) {
                    if (key.request.processing == null) throw error
                    ensureActive()
                    cache.evictAll()
                    Timber.w("Retry local page without image processing")
                    key.volume.loadPageBitmap(key.page, key.request.copy(processing = null))
                }
            }
        }
        return Load(result).also { loads[key] = it }
    }

    @MainThread
    fun prefetch(volume: ComicVolume, page: Int, request: PageRenderRequest): Job {
        prefetchJob?.cancel()
        return scope.launch {
            delay(PREFETCH_DELAY_MS)
            // Prefer the next page if two ordinary ARGB viewports won't fit together.
            val pixels = minOf(request.maxPixels, request.maxWidthPx.toLong() * request.maxHeightPx)
            var remaining = budget
            for (neighbor in intArrayOf(page + 1, page - 1)) {
                ensureActive()
                if (!visible || loads.isNotEmpty() || pixels > remaining / 4) break
                if (neighbor !in 0 until volume.totalPageCount) continue
                try {
                    val identity = PageIdentity.stateKey(volume, neighbor)
                    val key = Key(volume, neighbor, identity, request)
                    val bitmap = load(key, prefetchBudget = remaining) ?: continue
                    remaining -= bitmap.asAndroidBitmap().allocationByteCount
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Leave failures uncached; a visible page can report the error or retry.
                    break
                }
            }
        }.also { prefetchJob = it }
    }

    @MainThread
    suspend fun load(
        volume: ComicVolume,
        page: Int,
        identity: ReaderPageStateKey,
        request: PageRenderRequest,
    ): ImageBitmap? = load(Key(volume, page, identity, request))

    private suspend fun load(key: Key, prefetchBudget: Int? = null): ImageBitmap? {
        currentCoroutineContext().ensureActive()
        if (closed) throw CancellationException("Reader closed")
        cache.get(key)?.let { return it }
        val load = loads[key] ?: startLoad(key)
        // Claim a matching decode before cancelling the old window's interest in it.
        load.readers++
        try {
            if (prefetchBudget == null) prefetchJob?.cancel()
            val bitmap = load.result.await() ?: return null
            currentCoroutineContext().ensureActive()
            if (visible && bitmap.asAndroidBitmap().allocationByteCount in 1..(prefetchBudget ?: budget)) {
                cache.put(key, bitmap)
            }
            return bitmap
        } catch (error: OutOfMemoryError) {
            // A high-depth source or EXIF rotation can need more than the viewport estimate.
            cache.evictAll()
            throw ComicOpenException("内存不足，无法加载本页", error)
        } finally {
            if (--load.readers == 0) {
                loads.remove(key)
                load.result.cancel()
            }
        }
    }

    private companion object {
        const val PREFETCH_DELAY_MS = 120L
    }
}

package com.exio.inkleaf.ui

import androidx.annotation.MainThread
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import java.util.LinkedHashMap

/**
 * A byte-bounded, access-ordered thumbnail cache.
 *
 * Owners are temporary UI cells. An owned entry stays available while that cell can still draw it;
 * once the cell leaves composition, the entry becomes eligible for the next LRU trim. Bitmap
 * lifetime is deliberately separate from Compose lifetime: evicting an entry only drops the cache
 * reference, because a frame may still hold the [ImageBitmap].
 */
internal class ReaderThumbnailCache<K>(
    private val budgetBytes: Long = DEFAULT_BUDGET_BYTES,
    private val onEvicted: (K, ImageBitmap) -> Unit = { _, _ -> },
) {
    init {
        require(budgetBytes > 0L) { "Thumbnail cache budget must be positive" }
    }

    private data class Entry(
        val bitmap: ImageBitmap,
        val owners: MutableSet<Any> = mutableSetOf(),
    )

    /** Compose-observable view of the canonical entries. */
    val images = mutableStateMapOf<K, ImageBitmap>()

    private val entries = LinkedHashMap<K, Entry>(16, 0.75f, true)
    private var bytes = 0L

    @MainThread
    fun get(key: K): ImageBitmap? = entries[key]?.bitmap

    /** Returns false when the bitmap is too large to retain under the cache budget. */
    @MainThread
    fun put(key: K, bitmap: ImageBitmap): Boolean {
        val allocation = bitmap.asAndroidBitmap().allocationByteCount.toLong()
        remove(key)
        if (allocation <= 0L || allocation > budgetBytes) return false

        entries[key] = Entry(bitmap)
        images[key] = bitmap
        bytes += allocation
        trim()
        return entries[key]?.bitmap === bitmap
    }

    @MainThread
    fun acquire(key: K, owner: Any) {
        entries[key]?.let {
            it.owners += owner
        }
    }

    @MainThread
    fun release(key: K, owner: Any) {
        entries[key]?.let { entry ->
            entry.owners -= owner
            trim()
        }
    }

    @MainThread
    fun clear() {
        entries.clear()
        images.clear()
        bytes = 0L
    }

    private fun remove(key: K) {
        val removed = entries.remove(key) ?: return
        bytes -= removed.bitmap.asAndroidBitmap().allocationByteCount.toLong()
        images.remove(key)
        onEvicted(key, removed.bitmap)
    }

    private fun trim() {
        if (bytes <= budgetBytes) return
        val iterator = entries.entries.iterator()
        while (bytes > budgetBytes && iterator.hasNext()) {
            val candidate = iterator.next()
            if (candidate.value.owners.isNotEmpty()) continue
            iterator.remove()
            bytes -= candidate.value.bitmap.asAndroidBitmap().allocationByteCount.toLong()
            images.remove(candidate.key)
            onEvicted(candidate.key, candidate.value.bitmap)
        }
    }

    private companion object {
        val DEFAULT_BUDGET_BYTES =
            minOf(Runtime.getRuntime().maxMemory() / 8, 32L * 1024 * 1024)
                .coerceAtLeast(1)
    }
}

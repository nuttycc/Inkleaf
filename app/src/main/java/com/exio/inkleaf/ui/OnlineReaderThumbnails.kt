package com.exio.inkleaf.ui

import android.app.Application
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.exio.inkleaf.data.ComicVolume
import com.exio.inkleaf.plugin.OnlineChapterVolume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** The reader serializes chapter commits. Each binding in turn serializes that chapter's refreshes. */
internal class OnlineReaderThumbnails(
    private val scope: CoroutineScope,
    private val app: Application,
    private val uses: ReaderVolumeUseRegistry<ComicVolume>,
    private val currentPage: () -> Int,
) {
    var current by mutableStateOf<ReaderThumbnails?>(null)
        private set

    private var binding: Job? = null
    private var closed = false

    /** Called only after verifying the candidate, immediately before committing its chapter. */
    @MainThread
    suspend fun bind(opened: OnlineChapterVolume, startPage: Int) {
        binding?.cancel()
        current?.retire()
        binding?.join()
        if (closed) return
        current = null
        binding = scope.launch {
            var installed: OnlineChapterVolume.CacheGeneration? = null
            // A thumbnail HTTP retry can itself refresh the descriptors. Only this parent
            // observes changes and waits for the old children; a load never waits for itself.
            opened.cacheGenerations.collect {
                if (installed === opened.cacheGeneration) return@collect
                current?.retire()
                ensureActive()
                // Another refresh may have arrived while draining the previous generation.
                val latest = opened.cacheGeneration
                val source = OnlineThumbnailSource(app, opened, uses, latest)
                val thumbnails = ReaderThumbnails(this, source)
                current = thumbnails
                thumbnails.request(if (installed == null) startPage else currentPage())
                installed = latest
            }
        }
    }

    @MainThread
    fun close() {
        closed = true
        binding?.cancel()
        current?.close()
        current = null
    }
}

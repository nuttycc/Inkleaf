package com.exio.inkleaf.ui

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Scale
import com.exio.inkleaf.data.PageProcessing
import com.exio.inkleaf.data.PageRenderRequest
import com.exio.inkleaf.data.processedPageDecoder
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Avoid restarting a page decode on every pinch event. Pan alone never invalidates the image. */
@Composable
internal fun processedRenderRequest(
    viewport: IntSize,
    zoom: ReaderZoomState?,
    processing: PageProcessing?,
): PageRenderRequest? {
    if (processing == null || viewport.width <= 0 || viewport.height <= 0) return null
    val scale = if (zoom != null && zoom.isZoomed) {
        val settled by produceState(initialValue = 1f, key1 = zoom) {
            snapshotFlow { if (zoom.isMultiTouchGesture) null else zoom.scale }.collectLatest {
                if (it != null) {
                    delay(180L)
                    value = it
                }
            }
        }
        settled
    } else 1f
    val size = IntSize((viewport.width * scale).roundToInt(), (viewport.height * scale).roundToInt())
    return pageRenderBounds(size, processing = processing)
}

/** The original and processed painters stay alive only while the comparison panel is open. */
internal class PageComparison {
    var original by mutableStateOf<ImageBitmap?>(null)
    var pressed by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var attempt by mutableIntStateOf(0)
        private set

    fun retry() {
        failed = false
        attempt++
    }
}

private fun pageImageRequest(
    context: Context,
    bytes: ByteArray,
    key: String,
    viewport: IntSize,
    request: PageRenderRequest?,
    prefetch: Boolean = false,
): ImageRequest {
    val builder = ImageRequest.Builder(context).data(bytes).scale(Scale.FIT).crossfade(150)
    if (request == null) {
        builder.memoryCacheKey(key).size(viewport.width, viewport.height)
    } else {
        builder.memoryCacheKey("processed:v1:$key:$request")
            .size(request.maxWidthPx, request.maxHeightPx)
            .decoderFactory(processedPageDecoder(bytes, request, prefetch))
    }
    return builder.build()
}

internal suspend fun onlineComparisonBitmap(
    context: Context, bytes: ByteArray, key: String, viewport: IntSize,
): ImageBitmap? {
    val request = pageImageRequest(context, bytes, key, viewport, null)
    val result = context.imageLoader.execute(request)
    return (result.drawable as? BitmapDrawable)?.bitmap?.asImageBitmap()
}

@Composable
internal fun rememberOnlinePagePainter(
    bytes: ByteArray,
    key: String,
    viewport: IntSize,
    request: PageRenderRequest?,
    isCurrentPage: Boolean,
    onSuccess: () -> Unit,
    onError: (Throwable) -> Unit,
): Painter {
    val context = LocalContext.current
    // A page changing position in the pager should not restart an in-flight request.
    val model = remember(context, bytes, key, viewport, request) {
        pageImageRequest(context, bytes, key, viewport, request, prefetch = !isCurrentPage)
    }
    // Keep the last successful frame of this page visible while changing scale or parameters.
    var previous by remember(bytes, key) { mutableStateOf<Painter?>(null) }
    return rememberAsyncImagePainter(
        model = model,
        transform = { state ->
            if (state is AsyncImagePainter.State.Loading) state.copy(painter = previous) else state
        },
        onState = { state ->
            when (state) {
                is AsyncImagePainter.State.Success -> {
                    previous = state.painter
                    onSuccess()
                }
                is AsyncImagePainter.State.Error -> onError(state.result.throwable)
                else -> Unit
            }
        },
        contentScale = ContentScale.Fit,
    )
}

package com.exio.inkleaf.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil.decode.BitmapFactoryDecoder
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.decode.ImageSource
import coil.request.Options
import coil.size.Scale
import coil.size.Size
import java.io.InputStream
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import timber.log.Timber

/**
 * Decode on the volume's IO thread. Keep Coil's sampling and EXIF handling without an
 * ImageRequest, a whole-page byte array, or a second entry in the app's image memory cache.
 */
internal suspend fun decodePageStream(
    context: Context,
    input: InputStream,
    request: PageRenderRequest,
    allowRgb565: Boolean = false,
): ImageBitmap {
    return ImageSource(input.source().buffer(), context).use { source ->
        val result = decodePage(context, source, request, allowRgb565)
        (result.drawable as BitmapDrawable).bitmap.asImageBitmap()
    }
}

/** Keep Coil's byte fetch, error handling and memory cache for online pages. */
internal fun processedPageDecoder(bytes: ByteArray, request: PageRenderRequest, prefetch: Boolean) =
    Decoder.Factory { result, options, _ ->
        Decoder {
            // Let the visible page acquire the working bitmap first. A cache hit skips this decoder.
            if (prefetch) delay(120L)
            try {
                decodePage(options.context, result.source, request)
            } catch (_: OutOfMemoryError) {
                // The decoder consumed its source. Reopen the already-fetched bytes at display size.
                currentCoroutineContext().ensureActive()
                Timber.w("Retry online page without image processing")
                ImageSource(bytes.inputStream().source().buffer(), options.context).use {
                    decodePage(options.context, it, request.copy(processing = null))
                }
            }
        }
    }

// Cover the high-resolution decode as well as filtering, including Coil's adjacent online pages.
private val processingLock = Mutex()

private suspend fun decodePage(
    context: Context,
    source: ImageSource,
    request: PageRenderRequest,
    allowRgb565: Boolean = false,
): DecodeResult {
    val width = minOf(request.maxWidthPx, request.maxDimensionPx)
    val height = minOf(request.maxHeightPx, request.maxDimensionPx)
    val scale = minOf(1.0, sqrt(request.maxPixels.toDouble() / (width.toLong() * height)))
    val options =
        Options(
            context = context,
            size =
                Size(
                    (width * scale).toInt().coerceAtLeast(1),
                    (height * scale).toInt().coerceAtLeast(1),
                ),
            scale = Scale.FIT,
            allowInexactSize = true,
            allowRgb565 = allowRgb565,
        )
    val processing = request.processing ?: return BitmapFactoryDecoder(source, options).decode()

    return processingLock.withLock {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        source.source().peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return@withLock BitmapFactoryDecoder(source, options).decode()

        // A square FIT bound is independent of EXIF rotation. Keep room for a result and strips;
        // an explicit system resize with prefiltering needs one additional full-size bitmap.
        val inputBytes = if (bounds.outConfig == Bitmap.Config.RGBA_F16) 8 else 4
        val intermediate = processing.downsampling == Downsampling.SYSTEM && processing.filtersInput
        val bytesPerPixel = inputBytes + 4 + if (intermediate) 4 else 0
        val pixels = minOf(request.maxPixels, Runtime.getRuntime().maxMemory() / 4 / bytesPerPixel)
        val longest = maxOf(w, h)
        val factor = minOf(1.0, sqrt(pixels.toDouble() / (w.toLong() * h)))
        // Leave room for rounding the shorter side up to a whole pixel.
        val side = if (factor == 1.0) minOf(longest, request.maxDimensionPx) else {
            ((longest * factor).toInt() - 1).coerceIn(1, request.maxDimensionPx)
        }
        val working = options.copy(size = Size(side, side), allowRgb565 = false)
        val decoded = BitmapFactoryDecoder(source, working).decode()
        val bitmap = (decoded.drawable as BitmapDrawable).bitmap
        try {
            val output = withContext(Dispatchers.Default) { processPage(bitmap, request, longest) }
            if (output === bitmap) return@withLock decoded
            bitmap.recycle()
            DecodeResult(BitmapDrawable(context.resources, output), isSampled = true)
        } catch (failure: Throwable) {
            // Only a private, unpublished decode can be released synchronously.
            bitmap.recycle()
            throw failure
        }
    }
}

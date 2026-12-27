package com.exio.inkleaf.data

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil.decode.BitmapFactoryDecoder
import coil.decode.ImageSource
import coil.request.Options
import coil.size.Scale
import coil.size.Size
import java.io.InputStream
import kotlin.math.sqrt
import okio.buffer
import okio.source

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
    return ImageSource(input.source().buffer(), context).use { source ->
        val drawable = BitmapFactoryDecoder(source, options).decode().drawable
        (drawable as BitmapDrawable).bitmap.asImageBitmap()
    }
}

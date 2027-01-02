package com.exio.inkleaf.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 封面缩略图生成工具 */
object Covers {
    private const val TARGET_WIDTH = 400

    /** A private decode on reader IO, independent of the displayed bitmap and its LRU. */
    internal suspend fun createReaderCover(
        context: Context,
        comicId: Long,
        volume: ComicVolume,
        page: Int,
    ): File? {
        // Bound the extra allocation while the reader holds a full viewport. This also avoids
        // rendering PDF to PNG or buffering a whole ZIP entry just to sample it again.
        val request = thumbnailRenderRequest(TARGET_WIDTH)
        val bitmap = volume.loadPageBitmap(page, request)?.asAndroidBitmap() ?: return null
        currentCoroutineContext().ensureActive()
        return saveCoverBitmap(context, comicId, bitmap)
    }

    internal suspend fun createCoverFile(context: Context, comicId: Long, input: InputStream): File {
        val bitmap = decodePageStream(context, input, thumbnailRenderRequest(TARGET_WIDTH))
        return saveCoverBitmap(context, comicId, bitmap.asAndroidBitmap())
    }

    suspend fun createCoverFile(context: Context, comicId: Long, imageFile: File): File? =
        withContext(Dispatchers.IO) {
            runCatching {
                    val bitmap = decodeSampled(imageFile, TARGET_WIDTH, maxHeight = TARGET_WIDTH * 4)
                        ?: return@runCatching null
                    saveCoverBitmap(context, comicId, bitmap)
                }
                .getOrNull()
        }

    /**
     * 两步降采样解码（封面与胶片缩略图共用）。
     *
     * 为什么不直接解码原图再缩小？一张 2000x3000 的页解码后占 2000*3000*4 ≈ 23MB 内存，只为了生成一张缩略图太浪费，还可能 OOM。 标准做法分两步：
     * 1. inJustDecodeBounds = true 只读出图片尺寸，不分配像素内存
     * 2. 按目标宽度算 inSampleSize（只能取 2 的幂，每翻倍宽高各减半）， 解码时直接按 1/N 尺寸读出，内存占用降为 1/N²
     *
     * config 传 RGB_565 时每像素 2 字节（无透明通道），缩略图场景 画质无损感、内存再减半；null = 用系统默认（ARGB_8888）。
     */
    fun decodeSampled(
        bytes: ByteArray,
        targetWidth: Int,
        config: Bitmap.Config? = null,
        maxHeight: Int? = null,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = bounds.sampleOptions(targetWidth, maxHeight, config) ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    fun decodeSampled(
        file: File,
        targetWidth: Int,
        config: Bitmap.Config? = null,
        maxHeight: Int? = null,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val opts = bounds.sampleOptions(targetWidth, maxHeight, config) ?: return null
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun BitmapFactory.Options.sampleOptions(
        targetWidth: Int,
        maxHeight: Int?,
        config: Bitmap.Config?,
    ): BitmapFactory.Options? {
        if (outWidth <= 0 || outHeight <= 0 || targetWidth <= 0) return null
        var sampleSize = 1
        while (outWidth / sampleSize / 2 >= targetWidth ||
            (maxHeight != null && outHeight.toLong() > maxHeight.toLong() * sampleSize)) {
            if (sampleSize > Int.MAX_VALUE / 2) return null
            sampleSize *= 2
        }
        return BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            config?.let { inPreferredConfig = it }
        }
    }

    private fun saveCoverBitmap(context: Context, comicId: Long, bitmap: Bitmap): File {
        try {
            val dir = File(context.filesDir, "covers").apply { mkdirs() }
            // Automatic backfill and a manual cover change can finish in the same millisecond.
            val file = File.createTempFile("$comicId-cover-", ".jpg", dir)
            try {
                file.outputStream().use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out))
                }
                return file
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
        } finally {
            bitmap.recycle()
        }
    }
}

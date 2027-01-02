package com.exio.inkleaf.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 把图片字节写入系统相册 Pictures/Inkleaf，返回最终 Uri。minSdk 29 的 scoped storage 下无需权限。 */
suspend fun saveImageBytesToGallery(
    context: Context,
    bytes: ByteArray,
    displayName: String,
): Uri = saveImageToGallery(context, imageExtension(bytes), displayName) { it.write(bytes) }

internal suspend fun saveImageToGallery(
    context: Context,
    extension: String,
    displayName: String,
    writeImage: (OutputStream) -> Unit,
): Uri =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val values =
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$displayName.$extension")
                put(MediaStore.Images.Media.MIME_TYPE, mimeTypeFor(extension))
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/Inkleaf",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }

        val uri =
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("无法创建相册文件")
        try {
            resolver.openOutputStream(uri)?.use { output ->
                writeImage(output)
                (output as? java.io.FileOutputStream)?.fd?.sync()
            } ?: throw IOException("无法写入相册文件")
            coroutineContext.ensureActive()
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) != 1) throw IOException("无法发布相册图片")
            uri
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }.onFailure { e.addSuppressed(it) }
            throw e
        }
    }

/** 从字节嗅探图片扩展名（jpg/png/webp/gif），未知格式回退 jpg */
internal fun imageExtension(bytes: ByteArray): String =
    when {
        bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte() -> "jpg"

        bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() -> "png"

        bytes.size >= 12 &&
            bytes[0] == 0x52.toByte() &&
            bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x46.toByte() &&
            bytes[3] == 0x46.toByte() &&
            bytes[8] == 0x57.toByte() &&
            bytes[9] == 0x45.toByte() &&
            bytes[10] == 0x42.toByte() &&
            bytes[11] == 0x50.toByte() -> "webp"

        bytes.size >= 6 &&
            bytes[0] == 0x47.toByte() &&
            bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x46.toByte() -> "gif"

        else -> "jpg"
    }

internal fun mimeTypeFor(extension: String): String =
    when (extension.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        else -> "image/jpeg"
    }

/** 文件名安全化：替换非法字符、截断、空串兜底 */
internal fun sanitizeFileName(value: String): String =
    value.replace(Regex("""[\\/:*?"<>|]"""), "_").take(48).ifBlank { "Inkleaf" }

/** 离线页面的相册文件名：漫画标题 + 从 1 开始的页序号。 */
internal fun galleryDisplayName(title: String, page: Int): String =
    "${sanitizeFileName(title)}_p${page + 1}"

/** 在线页面的相册文件名：漫画标题 + 章节标题 + 从 1 开始的页序号。 */
internal fun galleryDisplayName(title: String, chapterTitle: String, page: Int): String =
    "${sanitizeFileName(title)}_${sanitizeFileName(chapterTitle)}_p${page + 1}"

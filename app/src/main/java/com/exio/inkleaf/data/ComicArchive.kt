package com.exio.inkleaf.data

import android.content.res.AssetFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import com.exio.inkleaf.closeQuietly
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile as ChannelZipFile

/** The volume owns the archive. Each reader owns just its entry stream. */
internal interface ComicArchive : Closeable {
    fun entries(): Sequence<ZipEntry>
    fun read(entry: ZipEntry, thumbnail: Boolean): InputStream
    suspend fun contentKey(copyTo: OutputStream?): String
}

internal class FileComicArchive(private val zip: ZipFile) : ComicArchive {
    // Android ZipFile serializes reads on the instance. Keep filmstrip reads independent.
    private val thumbnails = try {
        ZipFile(zip.name)
    } catch (failure: Throwable) {
        zip.closeQuietly()
        throw failure
    }

    override fun entries(): Sequence<ZipEntry> = zip.entries().asSequence()

    override fun read(entry: ZipEntry, thumbnail: Boolean): InputStream =
        (if (thumbnail) thumbnails else zip).getInputStream(entry)

    override suspend fun contentKey(copyTo: OutputStream?): String =
        File(zip.name).inputStream().use { archiveKey(it, copyTo) }

    override fun close() {
        zip.closeQuietly()
        thumbnails.closeQuietly()
    }
}

/** Reads a whole, seekable SAF document through the descriptor granted by its provider. */
internal class DocumentComicArchive private constructor(
    private val asset: AssetFileDescriptor,
    private val original: StructStat,
    private val zip: ChannelZipFile,
) : ComicArchive {
    companion object {
        /** On null the caller still owns the *unconsumed* stream, including one-shot pipes. */
        fun openIfSeekable(asset: AssetFileDescriptor): DocumentComicArchive? {
            if (asset.startOffset != 0L) return null
            val fd = asset.fileDescriptor
            val stat = try {
                val info = Os.fstat(fd)
                if (!OsConstants.S_ISREG(info.st_mode) || info.st_size <= 0) return null
                if (asset.declaredLength >= 0 && asset.declaredLength != info.st_size) return null
                if (Os.lseek(fd, 0, OsConstants.SEEK_CUR) != 0L) return null
                info
            } catch (_: ErrnoException) {
                return null
            }

            // FileInputStream(fd) borrows the fd on Android. The asset stays open until close().
            val channel = FileInputStream(fd).channel
            val zip = ChannelZipFile.builder()
                .setSeekableByteChannel(channel)
                .setIgnoreLocalFileHeader(true)
                .setUseUnicodeExtraFields(false)
                .get()
            return DocumentComicArchive(asset, stat, zip)
        }
    }

    // Commons Compress normalizes backslashes in DOS names. Existing page identities, sort
    // order and source revisions use the exact UTF-8 name returned by java.util.zip.ZipFile.
    private class DocumentEntry(val source: ZipArchiveEntry) :
        ZipEntry(source.rawName.decodeToString(throwOnInvalidSequence = true)) {
        init {
            crc = source.crc
            size = source.size
            compressedSize = source.compressedSize
        }
    }

    override fun entries(): Sequence<ZipEntry> = zip.entries.asSequence().map { entry ->
        // Match the platform ZIP reader's path and method restrictions before filtering images.
        val page = DocumentEntry(entry)
        val path = page.name
        if (path.startsWith('/') || (".." in path && path.split('/').any { it == ".." })) {
            throw ZipException("Invalid ZIP entry path")
        }
        if (entry.generalPurposeBit.usesEncryption() ||
            (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED)) {
            throw ZipException("Unsupported ZIP entry")
        }
        page
    }

    private fun checkUnchanged() {
        val now = Os.fstat(asset.fileDescriptor)
        if (now.st_size != original.st_size || now.st_mtim != original.st_mtim) {
            throw ComicOpenException("漫画文件已变化，请重新打开")
        }
    }

    override fun read(entry: ZipEntry, thumbnail: Boolean): InputStream {
        checkUnchanged()
        // Lazy local header lookup uses the shared cursor. Entry bodies use positional reads.
        val source = (entry as DocumentEntry).source
        val raw = synchronized(zip) { zip.getRawInputStream(source) }
            ?: throw ZipException("Missing ZIP entry data")
        if (source.method == ZipEntry.STORED) return raw
        // Raw DEFLATE needs a trailing padding byte. Android's InflaterInputStream owns the
        // inflater and ends it on close. Match the platform ZIP reader's large-entry buffer.
        val padded = SequenceInputStream(raw, ByteArrayInputStream(byteArrayOf(0)))
        return InflaterInputStream(padded, Inflater(true), 64 * 1024)
    }

    /** Saving a preview must read the same open document, even for a single-use URI. */
    override suspend fun contentKey(copyTo: OutputStream?): String {
        checkUnchanged()
        var offset = 0L
        val key = archiveKey(copyTo) { buffer ->
            if (offset == original.st_size) return@archiveKey -1
            val count = minOf(buffer.size.toLong(), original.st_size - offset).toInt()
            val n = Os.pread(asset.fileDescriptor, buffer, 0, count, offset)
            if (n <= 0) throw IOException("Unexpected end of document")
            offset += n
            n
        }
        checkUnchanged()
        return key
    }

    override fun close() {
        zip.closeQuietly()
        asset.closeQuietly()
    }
}

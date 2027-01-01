package com.exio.inkleaf.diagnostics

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.exio.inkleaf.BuildConfig
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

internal object LocalDiagnostics {
    val trail = DiagnosticBuffer(capacity = 50, maxChars = 200)
    val networkInterceptor = DiagnosticNetworkInterceptor()
    private val logTree = DiagnosticLogTree()
    lateinit var history: DiagnosticHistory
        private set
    private lateinit var scope: CoroutineScope

    fun install(context: Context, applicationScope: CoroutineScope) {
        scope = applicationScope
        history = DiagnosticHistory(File(context.noBackupFilesDir, "diagnostics"))
        Timber.plant(logTree)
        scope.launch { runBestEffort("Pruning diagnostic history") { history.records() } }
        trail.add("App started")
    }

    private fun summary(detail: String = ""): String = buildString {
        appendLine("Inkleaf ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.GIT_COMMIT}")
        appendLine("Time: ${Instant.now()}")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        if (detail.isNotBlank()) appendLine(detail.take(96_000))
        appendLine("\nRecent activity:")
        append(trail.snapshot().joinToString("\n"))
    }

    private fun errorSnapshot(detail: String): String {
        val recent = logTree.logs.snapshot(10)
        val network = networkInterceptor.requests.snapshot(10)
        return redactDiagnostics(
            buildString {
                appendLine(summary(detail))
                if (network.isNotEmpty()) appendLine("\nHTTP:\n${network.joinToString("\n")}")
                if (recent.isNotEmpty()) appendLine("\nRecent logs:")
                recent.forEach { appendLine(it.take(800)) }
            }
        )
    }

    fun recordError(detail: String): String {
        val text = errorSnapshot(detail)
        scope.launch { runBestEffort("Saving error report") { history.save(text) } }
        return text
    }

    // The process may terminate as soon as the previous exception handler runs.
    fun recordCrash(error: Throwable) {
        try {
            history.save(errorSnapshot("Crash: ${error.stackTraceToString()}"))
        } catch (_: Throwable) {
            // Even an out-of-memory failure here must not replace the original crash.
        }
    }

    suspend fun report(description: String, record: File?, compact: Boolean = false): DiagnosticReport =
        withContext(Dispatchers.IO) {
            val note = if (description.isBlank()) "" else "Description: ${description.trim()}\n\n"
            if (record != null) return@withContext DiagnosticReport(note + record.readText())
            val limit = if (compact) 10 else Int.MAX_VALUE
            DiagnosticReport(note + summary(), logTree.logs.snapshot(limit), networkInterceptor.requests.snapshot(limit))
        }

    suspend fun export(
        resolver: ContentResolver,
        destination: Uri,
        description: String,
        record: File?,
        screenshot: Uri?,
    ) = withContext(Dispatchers.IO) {
        val report = report(description, record)
        // Re-encode the selected image to omit location and other EXIF metadata.
        val bitmap = screenshot?.let { uri ->
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > 2560) decoder.setTargetSampleSize((longest - 1) / 2560 + 1)
            }
        }
        try {
            checkNotNull(resolver.openOutputStream(destination, "wt")).use { output ->
                if (bitmap == null) report.writeZip(output)
                else report.writeZip(output) { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
        } finally {
            bitmap?.recycle()
        }
    }
}

package com.exio.inkleaf.diagnostics

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.exio.inkleaf.BuildConfig
import com.exio.inkleaf.plugin.PluginNetworkPolicy
import com.ms.square.debugoverlay.BugReportDataContributor
import com.ms.square.debugoverlay.DebugOverlay
import com.ms.square.debugoverlay.extension.timber.DebugOverlayTimberTree
import com.ms.square.debugoverlay.model.LogEntry
import java.io.File
import java.io.OutputStream
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

internal object LocalDiagnostics {
    val trail = DiagnosticTrail()
    lateinit var history: DiagnosticHistory
        private set
    private lateinit var scope: CoroutineScope

    fun install(context: Context, applicationScope: CoroutineScope) {
        scope = applicationScope
        history = DiagnosticHistory(File(context.noBackupFilesDir, "diagnostics"))
        scope.launch { runCatching { history.records() } }
        trail.add("App started")
        DebugOverlay.addBugReportContributor(
            object : BugReportDataContributor {
                override val filename = "inkleaf.txt"

                override fun writeTo(outputStream: OutputStream) {
                    outputStream.write(redactDiagnostics(summary()).toByteArray())
                }
            }
        )
    }

    private fun summary(detail: String = ""): String = buildString {
        appendLine("Inkleaf ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.GIT_COMMIT}")
        appendLine("Time: ${Instant.now()}")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        if (detail.isNotBlank()) appendLine(detail.take(96_000))
        appendLine("\nRecent activity:")
        append(trail.snapshot())
    }

    // DebugOverlay 2.7.1 exposes both buffers as Flow backed by StateFlow. Never block a crash
    // handler waiting for an emission if a future version replaces either buffer.
    private fun recentLogs(): List<LogEntry> {
        val tree = Timber.forest().filterIsInstance<DebugOverlayTimberTree>().firstOrNull()
        return (tree?.logs as? StateFlow<List<LogEntry>>)?.value.orEmpty()
    }

    private fun errorSnapshot(detail: String): String {
        val recent = recentLogs().takeLast(10)
        val network = PluginNetworkPolicy.diagnosticRequests().takeLast(10)
        return redactDiagnostics(
            buildString {
                appendLine(summary(detail))
                if (network.isNotEmpty()) appendLine("\nHTTP:\n${network.joinToString("\n")}")
                if (recent.isNotEmpty()) appendLine("\nRecent logs:")
                recent.forEach { appendLine("${it.level} ${it.message.take(800)}") }
            }
        )
    }

    fun recordError(detail: String): String {
        val text = errorSnapshot(detail)
        scope.launch { runCatching { history.save(text) } }
        return text
    }

    // The process may terminate as soon as the previous exception handler runs.
    fun recordCrash(error: Throwable) {
        runCatching { history.save(errorSnapshot("Crash: ${error.stackTraceToString()}")) }
    }

    suspend fun report(description: String, record: File?, compact: Boolean = false): DiagnosticReport =
        withContext(Dispatchers.IO) {
            val note = if (description.isBlank()) "" else "Description: ${description.trim()}\n\n"
            if (record != null) return@withContext DiagnosticReport(note + record.readText())
            val recent = recentLogs()
            val logs = (if (compact) recent.takeLast(10) else recent).map {
                "${Instant.ofEpochMilli(it.timestampMs)} ${it.level} ${it.message.take(16_384)}"
            }
            DiagnosticReport(note + summary(), logs, PluginNetworkPolicy.diagnosticRequests())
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

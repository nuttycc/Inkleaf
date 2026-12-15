package com.exio.inkleaf.diagnostics

import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private val sensitiveField = Regex(
    """(?i)(?:authorization|cookie|token|password|passwd|secret|api[_-]?key|credential|session[_-]?id|signature|密码|密钥)[\w.-]{0,64}["']?\s*[:=：].*"""
)
private val privateValue = Regex(
    """(?i)(?<![a-z0-9_.+-])[a-z][\w+.-]*://\S+|(?:bearer|basic)\s+\S+|/(?:storage|sdcard|data|mnt|document)/.*|(?<![\w.+-])[\w.+-]+@[\w.-]+\.[a-z]+"""
)

internal fun redactDiagnostics(text: String): String =
    text.lineSequence().joinToString("\n") { line ->
        privateValue.replace(sensitiveField.replace(line, "[redacted]"), "[redacted]")
    }

internal class DiagnosticBuffer(private val capacity: Int, private val maxChars: Int) {
    private val events = ArrayDeque<String>()

    fun add(event: String) {
        val text = redactDiagnostics(event.take(maxChars))
        synchronized(events) {
            if (events.size == capacity) events.removeFirst()
            events.addLast("${Instant.now()} $text")
        }
    }

    fun snapshot(limit: Int = capacity): List<String> = synchronized(events) { events.takeLast(limit) }
}

internal class DiagnosticReport(
    summary: String,
    logs: List<String> = emptyList(),
    network: List<String> = emptyList(),
) {
    val summary = redactDiagnostics(summary)
    private val logs = logs.takeLast(300).map { redactDiagnostics(it.take(16_384)) }
    private val network = network.map(::redactDiagnostics)

    fun clipboardText(): String = buildString {
        appendLine(summary.take(32_000))
        if (network.isNotEmpty()) appendLine("\nHTTP:\n${network.takeLast(10).joinToString("\n")}")
        if (logs.isNotEmpty()) {
            appendLine("\nRecent logs:")
            logs.takeLast(10).forEach { appendLine(it.take(800)) }
        }
    }

    fun writeZip(output: OutputStream, screenshot: ((OutputStream) -> Unit)? = null) {
        ZipOutputStream(output.buffered()).use { zip ->
            fun text(name: String, value: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
            text("report.txt", summary)
            if (logs.isNotEmpty()) text("timber.log", logs.joinToString("\n"))
            if (network.isNotEmpty()) text("network.log", network.joinToString("\n"))
            if (screenshot != null) {
                zip.putNextEntry(ZipEntry("screenshot.png"))
                screenshot(zip)
                zip.closeEntry()
            }
        }
    }
}

/** Only error snapshots survive process death. */
internal class DiagnosticHistory(private val directory: File) {
    @Synchronized
    fun save(report: String) {
        directory.mkdirs()
        val file = File.createTempFile("error-", ".txt", directory)
        file.writeText(redactDiagnostics(report.take(128_000)))
        records()
    }

    @Synchronized
    fun records(): List<File> {
        val cutoff = System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000L
        var bytes = 0L
        return directory.listFiles().orEmpty()
            .filter { it.isFile && it.extension == "txt" }
            .sortedByDescending { it.lastModified() }
            .filterIndexed { index, file ->
                bytes += file.length()
                val keep = index < 50 && file.lastModified() >= cutoff && bytes <= 20 * 1024 * 1024
                if (!keep) file.delete()
                keep
            }
    }
}

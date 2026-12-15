package com.exio.inkleaf.diagnostics

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticReportTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `clipboard and archive redact secrets in messages and nested exceptions`() {
        val report = DiagnosticReport(
            summary = """
                GET https://example.org/private?key=hidden
                Authorization: Bearer hidden
                Cookie: sid=hidden; user=hidden
                Caused by: java.io.IOException: /storage/emulated/0/hidden comic.pdf
                User hidden@example.org content://provider/hidden
                读取失败：/storage/emulated/0/hidden.pdf
                访问https://hidden.example.org
                密码：hidden
                at reader.open(Reader.kt:57)
            """.trimIndent(),
            logs = listOf("{\"access_token\":\"hidden\"}", "X-Api-Key=hidden", "HTTP 503"),
            network = listOf("GET 503 90ms"),
        )
        val files = archive(report)
        assertEquals(setOf("report.txt", "timber.log", "network.log"), files.keys)
        for (text in listOf(report.clipboardText(), files.values.joinToString())) {
            assertFalse(text, text.contains("hidden"))
            assertTrue(text.contains("Reader.kt:57"))
            assertTrue(text.contains("GET 503 90ms"))
        }
    }

    @Test
    fun `archive retains more logs than clipboard and only includes requested screenshot`() {
        val report = DiagnosticReport("翻页失败", (0..300).map { "event-$it" })
        val logs = archive(report).getValue("timber.log").lines()
        assertEquals(300, logs.size)
        assertEquals("event-1", logs.first())
        assertFalse(report.clipboardText().contains("event-290"))
        assertTrue(report.clipboardText().contains("event-300"))
        val output = ByteArrayOutputStream()
        report.writeZip(output) { it.write("image".toByteArray()) }
        assertEquals("image", files(output)["screenshot.png"])
    }

    @Test
    fun `history expires records after seven days even when under budget`() {
        val dir = temp.newFolder()
        val old = dir.resolve("old.txt").apply { writeText("expired"); setLastModified(1L) }
        assertTrue(DiagnosticHistory(dir).records().isEmpty())
        assertFalse(old.exists())
    }

    @Test
    fun `reopening history prunes over budget records and keeps newest`() {
        val dir = temp.newFolder()
        val large = dir.resolve("large.txt").apply {
            java.io.RandomAccessFile(this, "rw").use { it.setLength(21 * 1024 * 1024L) }
            setLastModified(System.currentTimeMillis() - 5000)
        }
        DiagnosticHistory(dir).save("Crash: password=hidden")
        val record = DiagnosticHistory(dir).records().single()
        assertFalse(record.readText().contains("hidden"))
        assertFalse(large.exists())
    }

    @Test
    fun `history keeps the newest fifty errors when storage is plentiful`() {
        val dir = temp.newFolder()
        val now = System.currentTimeMillis()
        repeat(51) { index ->
            dir.resolve("$index.txt").apply { writeText("failure"); setLastModified(now - index * 2000L) }
        }
        val records = DiagnosticHistory(dir).records()
        assertEquals(50, records.size)
        assertEquals("0.txt", records.first().name)
        assertFalse(dir.resolve("50.txt").exists())
    }

    @Test
    fun `trail evicts the oldest actions`() {
        val trail = DiagnosticBuffer(capacity = 50, maxChars = 200)
        repeat(51) { trail.add("page $it") }
        val actions = trail.snapshot()
        assertEquals(50, actions.size)
        assertTrue(actions.first().endsWith("page 1"))
        assertTrue(actions.last().endsWith("page 50"))
    }

    @Test
    fun `Timber buffer limits history and redacts exception details before export`() {
        val tree = DiagnosticLogTree()
        repeat(300) { tree.i("event %d", it) }
        tree.e(IOException("https://private.example/secret"), "load failed")
        val logs = tree.logs.snapshot()
        assertEquals(300, logs.size)
        assertTrue(logs.first().endsWith("INFO event 1"))
        val last = tree.logs.snapshot(1).single()
        assertTrue(last.contains("ERROR load failed"))
        assertTrue(last.contains("IOException"))
        assertFalse(last.contains("private.example"))
    }

    @Test
    fun `HTTP diagnostics preserve responses and failures and omit request data`() {
        val recorder = DiagnosticNetworkInterceptor()
        val failure = IOException("private failure detail")
        val client = OkHttpClient.Builder()
            .addInterceptor(recorder)
            .addInterceptor { chain ->
                if (chain.request().method == "HEAD") throw failure
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Unavailable")
                    .body("private payload".toResponseBody())
                    .build()
            }
            .build()
        val request = Request.Builder().url("https://private.example/content").header("X-ID", "private").build()
        client.newCall(request).execute().use { assertEquals("private payload", it.body.string()) }
        assertSame(failure, assertThrows(IOException::class.java) {
            client.newCall(request.newBuilder().head().build()).execute()
        })
        val entries = recorder.requests.snapshot()
        assertEquals(2, entries.size)
        assertTrue(entries[0].contains("GET 503 "))
        assertTrue(entries[1].contains("HEAD failed "))
        assertFalse(entries.any { it.contains("private") })
    }

    private fun archive(report: DiagnosticReport): Map<String, String> {
        val output = ByteArrayOutputStream()
        report.writeZip(output)
        return files(output)
    }

    private fun files(output: ByteArrayOutputStream) =
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes().decodeToString() }
        }
}

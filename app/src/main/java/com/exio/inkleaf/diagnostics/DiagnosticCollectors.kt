package com.exio.inkleaf.diagnostics

import android.util.Log
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.Response
import timber.log.Timber

internal class DiagnosticLogTree : Timber.Tree() {
    val logs = DiagnosticBuffer(capacity = 300, maxChars = 16_384)

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        val level = when (priority) {
            Log.VERBOSE -> "VERBOSE"
            Log.DEBUG -> "DEBUG"
            Log.INFO -> "INFO"
            Log.WARN -> "WARN"
            Log.ERROR -> "ERROR"
            Log.ASSERT -> "ASSERT"
            else -> priority.toString()
        }
        logs.add("$level $message")
    }
}

internal class DiagnosticNetworkInterceptor : Interceptor {
    val requests = DiagnosticBuffer(capacity = 100, maxChars = 80)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val start = System.nanoTime()
        var status = "failed"
        try {
            return chain.proceed(request).also { status = it.code.toString() }
        } finally {
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            requests.add("${request.method} $status ${elapsed}ms")
        }
    }
}

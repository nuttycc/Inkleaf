package com.exio.inkleaf.plugin

import android.content.Context
import com.exio.inkleaf.replaceFileAtomically
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer

@Serializable
data class PluginHttpRequest(
    val method: String = "GET",
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val bodyBase64: String? = null,
)

@Serializable
data class PluginHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val bodyBase64: String? = null,
    val bodyHandle: String? = null,
    val bodySizeBytes: Long,
)

@Serializable
data class PluginHttpRead(
    val handle: String,
    val offset: Long = 0L,
    val maxBytes: Int = 384 * 1024,
)

@Serializable
data class PluginHttpChunk(
    val handle: String,
    val offset: Long,
    val bodyBase64: String,
    val eof: Boolean,
)

@Serializable data class PluginKvGet(val key: String)

@Serializable data class PluginKvSet(val key: String, val value: JsonElement)

@Serializable data class PluginKvDelete(val key: String)

@Serializable data class PluginHttpClose(val handle: String)

@Serializable data class PluginClockSleep(val durationMs: Long)

/** Input for settings.get; id matches PluginSettingDescriptor.id from describe(). */
@Serializable data class PluginSettingGet(val id: String)

/**
 * Host-written, plugin-read-only access to source settings.
 *
 * This stays separate from plugin-owned, read-write kv storage so plugin code cannot silently
 * change a user's choice. Null means there is no stored value or descriptor default.
 */
fun interface PluginSettingsReader {
    suspend fun read(pluginId: String, settingId: String): String?
}

@Serializable
data class PluginLogEntry(
    val level: String,
    val message: String,
    val fields: Map<String, String> = emptyMap(),
)

@Serializable data class PluginCookieSet(val url: String, val setCookie: String)

private data class PluginBodyHandle(
    val pluginId: String,
    val body: ByteArray,
    val createdAtMs: Long,
)

/** Main-process capabilities and resources belonging to one plugin connection. */
class PluginHostSession(
    private val pluginId: String,
    pluginDirectory: File,
    private val json: Json = defaultJson,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val logger: PluginLogger =
        TimberPluginLogger(pluginId),
    private val globalHttpSemaphore: Semaphore = DEFAULT_GLOBAL_HTTP_SEMAPHORE,
    private val settingsReader: PluginSettingsReader = PluginSettingsReader { _, _ -> null },
    private val networkContext: Context? = null,
) : PluginRpcHostHandler, AutoCloseable {
    private val closed = CompletableDeferred<Unit>()
    private val lifecycleLock = Any()
    private val kv = PluginKvStore(pluginDirectory.resolve("kv.json"), json, ::persistIfOpen)
    private val cookieJar by lazy {
        PersistentPluginCookieJar(pluginDirectory.resolve("cookies.json"), json, ::persistIfOpen)
    }
    private val httpSemaphore = Semaphore(PluginRuntimePolicy.MAX_PLUGIN_HTTP_CONCURRENCY)
    private val bodyHandles = ConcurrentHashMap<String, PluginBodyHandle>()
    private val httpClientDelegate = lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }
    private val httpCallFactoryDelegate = lazy {
        PluginNetworkPolicy.createCallFactory(
            networkContext,
            httpClientDelegate.value,
            followSslRedirects = true,
        )
    }
    private val httpClient: OkHttpClient
        get() = httpClientDelegate.value

    /**
     * The single catalogue of host capabilities.
     *
     * The same list drives the Kotlin dispatch in [handle] and, through
     * [PluginBootstrap.script], the JS `host` object the plugin is handed, so a capability exists on
     * both sides of the seam or on neither.
     */
    internal val hostMethods: List<PluginHostMethod> =
        listOf(
            PluginHostMethod("http.request", PluginHostJsArgs.Request) { _, params ->
                json.encodeToJsonElement(httpRequest(json.decodeFromJsonElement<PluginHttpRequest>(params)))
            },
            PluginHostMethod("http.read", PluginHostJsArgs.Request) { _, params ->
                json.encodeToJsonElement(readBody(json.decodeFromJsonElement<PluginHttpRead>(params)))
            },
            PluginHostMethod("http.close", PluginHostJsArgs.Request) { _, params ->
                val request = json.decodeFromJsonElement<PluginHttpClose>(params)
                bodyHandles.remove(request.handle)
                buildJsonObject { put("closed", true) }
            },
            PluginHostMethod("kv.get", PluginHostJsArgs.Request) { _, params ->
                val request = json.decodeFromJsonElement<PluginKvGet>(params)
                kv.get(request.key) ?: JsonNull
            },
            PluginHostMethod("kv.set", PluginHostJsArgs.Request) { _, params ->
                val request = json.decodeFromJsonElement<PluginKvSet>(params)
                kv.set(request.key, request.value)
                buildJsonObject { put("stored", true) }
            },
            PluginHostMethod("kv.delete", PluginHostJsArgs.Request) { _, params ->
                val request = json.decodeFromJsonElement<PluginKvDelete>(params)
                buildJsonObject { put("deleted", kv.delete(request.key)) }
            },
            PluginHostMethod("kv.keys", PluginHostJsArgs.Signal) { _, _ ->
                json.encodeToJsonElement(kv.keys())
            },
            // User-selected source settings are read-only to plugins. Plugin-owned kv storage
            // remains a separate read-write channel. Missing values resolve to null.
            PluginHostMethod("settings.get", PluginHostJsArgs.Field("id")) { _, params ->
                val request = json.decodeFromJsonElement<PluginSettingGet>(params)
                settingsReader.read(pluginId, request.id)?.let(::JsonPrimitive) ?: JsonNull
            },
            PluginHostMethod("cookie.list", PluginHostJsArgs.Signal) { _, _ ->
                json.encodeToJsonElement(cookieJar.snapshot())
            },
            PluginHostMethod("cookie.set", PluginHostJsArgs.Request) { _, params ->
                val request = json.decodeFromJsonElement<PluginCookieSet>(params)
                cookieJar.set(request)
                buildJsonObject { put("stored", true) }
            },
            PluginHostMethod("cookie.clear", PluginHostJsArgs.Signal) { _, _ ->
                cookieJar.clear()
                buildJsonObject { put("cleared", true) }
            },
            PluginHostMethod("clock.now", PluginHostJsArgs.Signal) { _, _ ->
                buildJsonObject { put("epochMs", clockMs()) }
            },
            PluginHostMethod("clock.sleep", PluginHostJsArgs.Field("durationMs")) { _, params ->
                val request = json.decodeFromJsonElement<PluginClockSleep>(params)
                if (request.durationMs < 0L || request.durationMs > PluginRuntimePolicy.HARD_DEADLINE_MS) {
                    throw quotaError("clock.sleep duration is outside the host limit")
                }
                delay(request.durationMs)
                buildJsonObject { put("slept", request.durationMs) }
            },
            PluginHostMethod("log", PluginHostJsArgs.Log) { _, params ->
                val request = json.decodeFromJsonElement<PluginLogEntry>(params)
                logger.append(request)
                buildJsonObject { put("logged", true) }
            },
        )

    private val hostMethodsByName: Map<String, PluginHostMethod> = hostMethods.associateBy { it.name }

    init {
        require(hostMethodsByName.size == hostMethods.size) {
            "Host method names must be unique: ${hostMethods.map { it.name }}"
        }
    }

    override suspend fun handle(method: String, params: JsonElement): JsonElement {
        if (closed.isCompleted) throw hostError("Plugin host session is closed")
        val entry =
            hostMethodsByName[method]
                ?: throw PluginRpcException(
                    PluginRpcError(PluginErrorCode.PLUGIN_PROTOCOL, "Unknown host method: $method")
                )
        return entry.invoke(this, params)
    }

    // An old OkHttp callback or a cancelled write must not overwrite a replacement session's files.
    private fun persistIfOpen(file: File, value: String) {
        synchronized(lifecycleLock) {
            if (!closed.isCompleted) writeAtomically(file, value)
        }
    }

    override fun close() {
        synchronized(lifecycleLock) {
            if (!closed.complete(Unit)) return
            bodyHandles.clear()
            if (httpClientDelegate.isInitialized()) {
                httpClient.dispatcher.cancelAll()
                httpClient.dispatcher.executorService.shutdownNow()
                httpClient.connectionPool.evictAll()
            }
        }
    }

    private suspend fun httpRequest(request: PluginHttpRequest): PluginHttpResponse {
        if (closed.isCompleted) throw hostError("Plugin host session is closed")
        val url = request.url.toHttpUrlOrNull() ?: throw invalidArgumentError("Invalid HTTP URL")
        if (url.scheme != "http" && url.scheme != "https") {
            throw invalidArgumentError("Only http and https URLs are allowed")
        }
        if (
            request.method.length !in 1..16 ||
                !request.method.all { it in 'A'..'Z' || it in 'a'..'z' }
        ) {
            throw invalidArgumentError("Invalid HTTP method")
        }
        if (!PluginNetworkPolicy.areValidHttpHeaders(request.headers)) {
            throw invalidArgumentError("Invalid HTTP headers")
        }
        val body =
            request.bodyBase64?.let {
                try {
                    Base64.getDecoder().decode(it)
                } catch (error: IllegalArgumentException) {
                    throw invalidArgumentError("bodyBase64 is invalid", error)
                }
            }
        if (body != null && body.size > PluginRuntimePolicy.MAX_HTTP_RESPONSE_BYTES) {
            throw quotaError("HTTP request body exceeds the host limit")
        }
        val builder = Request.Builder().url(url)
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        val method = request.method.uppercase(Locale.US)
        val contentType =
            request.headers.entries
                .firstOrNull { (name, _) -> name.equals("Content-Type", ignoreCase = true) }
                ?.value
        val requestBody =
            when {
                body != null -> body.toRequestBody(contentType)
                method in METHODS_REQUIRING_BODY -> ByteArray(0).toRequestBody(contentType)
                else -> null
            }
        try {
            builder.method(method, requestBody)
        } catch (error: IllegalArgumentException) {
            throw invalidArgumentError(
                error.message ?: "Invalid HTTP method/body combination",
                error,
            )
        }
        // A plugin's fifth request must wait without taking a slot away from other plugins.
        return httpSemaphore.withPermit {
            globalHttpSemaphore.withPermit {
                val callFactory =
                    synchronized(lifecycleLock) {
                        if (closed.isCompleted) throw hostError("Plugin host session is closed")
                        httpCallFactoryDelegate.value
                    }
                executeHttp(callFactory, builder.build())
            }
        }
    }

    private suspend fun executeHttp(factory: Call.Factory, request: Request): PluginHttpResponse {
        val call = factory.newCall(request)
        val result = CompletableDeferred<PluginHttpResponse>()
        val callback = object : Callback {
            override fun onFailure(call: Call, e: IOException) = fail(e)

            override fun onResponse(call: Call, response: Response) {
                try {
                    result.complete(response.use { readResponse(it) })
                } catch (error: Throwable) {
                    fail(error)
                }
            }

            private fun fail(error: Throwable) {
                result.completeExceptionally(
                    error as? PluginRpcException ?: PluginRpcException(
                        PluginRpcError(PluginErrorCode.NETWORK, error.message ?: "HTTP request failed", true),
                        error,
                    )
                )
            }
        }
        try {
            call.enqueue(callback)
        } catch (error: Exception) {
            throw PluginRpcException(
                PluginRpcError(PluginErrorCode.HOST_UNAVAILABLE, "HTTP client is closed", true),
                error,
            )
        }
        return try {
            result.await()
        } finally {
            // Cancelling the coroutine alone doesn't mean OkHttp has finished reading or storing
            // the body. Keep this job (and its permits) alive until the callback has finished.
            if (!result.isCompleted) {
                call.cancel()
                withContext(NonCancellable) {
                    select<Unit> {
                        result.onJoin { }
                        closed.onJoin { }
                    }
                }
            }
        }
    }

    internal suspend fun <T> withBodyCleanup(call: suspend () -> T): T {
        val retained = bodyHandles.keys.toSet()
        return try {
            call()
        } catch (error: CancellationException) {
            // A response may have produced a handle just before JS aborted its Promise.
            bodyHandles.keys.removeIf { it !in retained }
            throw error
        }
    }

    private fun readResponse(response: Response): PluginHttpResponse {
        val bytes = response.body.readBounded(PluginRuntimePolicy.MAX_HTTP_RESPONSE_BYTES.toLong())
        val headers =
            response.headers.toMultimap().mapValues { (_, values) -> values.joinToString(",") }
        if (bytes.size <= HTTP_INLINE_BODY_BYTES) {
            return PluginHttpResponse(
                statusCode = response.code,
                headers = headers,
                bodyBase64 = Base64.getEncoder().encodeToString(bytes),
                bodySizeBytes = bytes.size.toLong(),
            )
        }
        val handle = "b-${UUID.randomUUID()}"
        synchronized(lifecycleLock) {
            if (closed.isCompleted) throw hostError("Plugin host session is closed")
            bodyHandles[handle] = PluginBodyHandle(pluginId, bytes, clockMs())
            trimBodyHandles()
        }
        return PluginHttpResponse(
            statusCode = response.code,
            headers = headers,
            bodyHandle = handle,
            bodySizeBytes = bytes.size.toLong(),
        )
    }

    private fun readBody(request: PluginHttpRead): PluginHttpChunk {
        val handle =
            bodyHandles[request.handle]
                ?: throw PluginRpcException(
                    PluginRpcError(PluginErrorCode.NOT_FOUND, "HTTP body handle not found")
                )
        if (handle.pluginId != pluginId) {
            throw PluginRpcException(
                PluginRpcError(PluginErrorCode.NOT_FOUND, "HTTP body handle not found")
            )
        }
        if (request.offset < 0L || request.offset > handle.body.size) {
            throw invalidArgumentError("HTTP body offset is invalid")
        }
        val size = request.maxBytes.coerceIn(1, HTTP_CHUNK_BYTES)
        val start = request.offset.toInt()
        val end = (start + size).coerceAtMost(handle.body.size)
        val chunk = handle.body.copyOfRange(start, end)
        val eof = end == handle.body.size
        if (eof) bodyHandles.remove(request.handle, handle)
        return PluginHttpChunk(
            handle = request.handle,
            offset = end.toLong(),
            bodyBase64 = Base64.getEncoder().encodeToString(chunk),
            eof = eof,
        )
    }

    private fun trimBodyHandles() {
        val cutoff = clockMs() - 5L * 60L * 1000L
        bodyHandles.entries.removeIf { it.value.createdAtMs < cutoff }
        if (bodyHandles.size <= 16) return
        bodyHandles.entries
            .sortedBy { it.value.createdAtMs }
            .take(bodyHandles.size - 16)
            .forEach { bodyHandles.remove(it.key) }
    }

    private fun invalidArgumentError(message: String, cause: Throwable? = null) =
        PluginRpcException(PluginRpcError(PluginErrorCode.INVALID_ARGUMENT, message), cause)

    private fun quotaError(message: String) =
        PluginRpcException(PluginRpcError(PluginErrorCode.QUOTA_EXCEEDED, message))

    private fun hostError(message: String) =
        PluginRpcException(
            PluginRpcError(PluginErrorCode.HOST_UNAVAILABLE, message, retryable = true)
        )

    private companion object {
        const val HTTP_INLINE_BODY_BYTES = 512 * 1024
        const val HTTP_CHUNK_BYTES = 384 * 1024
        val METHODS_REQUIRING_BODY = setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")
        val DEFAULT_GLOBAL_HTTP_SEMAPHORE =
            Semaphore(PluginRuntimePolicy.MAX_GLOBAL_HTTP_CONCURRENCY)
        val defaultJson = Json {
            encodeDefaults = true
            explicitNulls = false
            ignoreUnknownKeys = true
        }
    }
}

private fun ByteArray.toRequestBody(contentType: String?) =
    toRequestBody(contentType?.toMediaTypeOrNull())

private fun ResponseBody.readBounded(maxBytes: Long): ByteArray {
    val source = source()
    val output = Buffer()
    var total = 0L
    while (true) {
        val read = source.read(output, 64 * 1024L)
        if (read < 0L) break
        total += read
        if (total > maxBytes) {
            throw PluginRpcException(
                PluginRpcError(
                    PluginErrorCode.QUOTA_EXCEEDED,
                    "HTTP response exceeds the host limit",
                )
            )
        }
    }
    return output.readByteArray()
}

@Serializable
private data class StoredCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String,
    val expiresAt: Long,
    val secure: Boolean,
    val httpOnly: Boolean,
    val hostOnly: Boolean,
    val persistent: Boolean = true,
)

private class PersistentPluginCookieJar(
    private val file: File,
    private val json: Json,
    private val write: (File, String) -> Unit,
) : CookieJar {
    private val lock = Any()
    private val cookies = mutableListOf<StoredCookie>()

    init {
        synchronized(lock) {
            if (file.isFile) {
                cookies +=
                    try {
                        json.decodeFromString<List<StoredCookie>>(
                            file.readText(StandardCharsets.UTF_8)
                        )
                    } catch (error: Throwable) {
                        throw PluginRpcException(
                            PluginRpcError(
                                PluginErrorCode.HOST_UNAVAILABLE,
                                "Cookie state is corrupt",
                            ),
                            error,
                        )
                    }
            }
            removeExpired(System.currentTimeMillis())
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> =
        synchronized(lock) {
            removeExpired(System.currentTimeMillis())
            cookies.mapNotNull { it.toCookie()?.takeIf { cookie -> cookie.matches(url) } }
        }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) =
        synchronized(lock) {
            cookies.forEach { cookie ->
                this.cookies.removeIf {
                    it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
                }
                if (cookie.expiresAt >= System.currentTimeMillis()) {
                    this.cookies += cookie.toStored()
                }
            }
            persist()
        }

    fun snapshot(): List<Map<String, String>> =
        synchronized(lock) {
            removeExpired(System.currentTimeMillis())
            cookies.map {
                mapOf(
                    "name" to it.name,
                    "domain" to it.domain,
                    "path" to it.path,
                    "value" to it.value,
                )
            }
        }

    fun clear() =
        synchronized(lock) {
            cookies.clear()
            persist()
        }

    fun set(request: PluginCookieSet) =
        synchronized(lock) {
            val url =
                request.url.toHttpUrlOrNull()
                    ?: throw PluginRpcException(
                        PluginRpcError(PluginErrorCode.INVALID_ARGUMENT, "Invalid cookie URL")
                    )
            val cookie =
                Cookie.parse(url, request.setCookie)
                    ?: throw PluginRpcException(
                        PluginRpcError(PluginErrorCode.INVALID_ARGUMENT, "Invalid Set-Cookie value")
                    )
            saveFromResponse(url, listOf(cookie))
        }

    private fun removeExpired(now: Long) {
        cookies.removeIf { it.expiresAt != Long.MAX_VALUE && it.expiresAt <= now }
    }

    private fun persist() {
        write(file, json.encodeToString(cookies))
    }
}

private fun StoredCookie.toCookie(): Cookie? =
    runCatching {
            Cookie.Builder()
                .name(name)
                .value(value)
                .apply { if (hostOnly) hostOnlyDomain(domain) else domain(domain) }
                .path(path)
                .apply { if (persistent) expiresAt(expiresAt) }
                .apply {
                    if (secure) secure()
                    if (httpOnly) httpOnly()
                }
                .build()
        }
        .getOrNull()

private fun Cookie.toStored() =
    StoredCookie(
        name = name,
        value = value,
        domain = domain,
        path = path,
        expiresAt = expiresAt,
        secure = secure,
        httpOnly = httpOnly,
        hostOnly = hostOnly,
        persistent = persistent,
    )

private class PluginKvStore(
    private val file: File,
    private val json: Json,
    private val persist: (File, String) -> Unit,
) {
    private val lock = Any()

    fun get(key: String): JsonElement? =
        synchronized(lock) {
            validateKey(key)
            read()[key]
        }

    fun set(key: String, value: JsonElement) =
        synchronized(lock) {
            validateKey(key)
            val valueBytes =
                json
                    .encodeToString(JsonElement.serializer(), value)
                    .toByteArray(StandardCharsets.UTF_8)
                    .size
            if (valueBytes > PluginRuntimePolicy.MAX_KV_VALUE_BYTES) {
                throw PluginRpcException(
                    PluginRpcError(
                        PluginErrorCode.QUOTA_EXCEEDED,
                        "KV value exceeds the host limit",
                    )
                )
            }
            val next = read().toMutableMap()
            next[key] = value
            val encoded = json.encodeToString(JsonElement.serializer(), JsonObject(next))
            if (
                encoded.toByteArray(StandardCharsets.UTF_8).size >
                    PluginRuntimePolicy.MAX_KV_NAMESPACE_BYTES
            ) {
                throw PluginRpcException(
                    PluginRpcError(
                        PluginErrorCode.QUOTA_EXCEEDED,
                        "KV namespace exceeds the host limit",
                    )
                )
            }
            write(encoded)
        }

    fun delete(key: String): Boolean =
        synchronized(lock) {
            validateKey(key)
            val next = read().toMutableMap()
            val removed = next.remove(key) != null
            if (removed) write(json.encodeToString(JsonElement.serializer(), JsonObject(next)))
            removed
        }

    fun keys(): List<String> = synchronized(lock) { read().keys.sorted() }

    private fun read(): JsonObject {
        if (!file.isFile) return JsonObject(emptyMap())
        return runCatching {
                json.parseToJsonElement(file.readText(StandardCharsets.UTF_8)).jsonObject
            }
            .getOrElse {
                throw PluginRpcException(
                    PluginRpcError(PluginErrorCode.HOST_UNAVAILABLE, "KV state is corrupt"),
                    it,
                )
            }
    }

    private fun write(value: String) {
        persist(file, value)
    }

    private fun validateKey(key: String) {
        if (key.isBlank() || key.length > 256) {
            throw PluginRpcException(
                PluginRpcError(PluginErrorCode.INVALID_ARGUMENT, "Invalid KV key")
            )
        }
    }
}

interface PluginLogger {
    fun append(entry: PluginLogEntry)
}

private class TimberPluginLogger(private val pluginId: String) : PluginLogger {
    override fun append(entry: PluginLogEntry) {
        val message = formatPluginLog(pluginId, entry)
        when (entry.level.lowercase(Locale.ROOT)) {
            "error" -> timber.log.Timber.e(message)
            "warn", "warning" -> timber.log.Timber.w(message)
            "debug" -> timber.log.Timber.d(message)
            else -> timber.log.Timber.i(message)
        }
    }
}

internal fun formatPluginLog(pluginId: String, entry: PluginLogEntry): String {
    return buildString {
        fun appendLimited(value: String) {
            val count = minOf(value.length, MAX_PLUGIN_LOG_RECORD_CHARS - length)
            if (count > 0) append(value, 0, count)
        }

        appendLimited("[$pluginId] ")
        appendLimited(entry.message)
        for ((key, value) in entry.fields) {
            if (length >= MAX_PLUGIN_LOG_RECORD_CHARS) break
            val normalizedKey = key.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
            val sensitive =
                SENSITIVE_PLUGIN_LOG_FIELD_MARKERS.any { marker ->
                    normalizedKey.contains(marker)
                }
            appendLimited(" | ")
            appendLimited(key)
            appendLimited("=")
            appendLimited(if (sensitive) "[REDACTED]" else value)
        }
    }
}

private const val MAX_PLUGIN_LOG_RECORD_CHARS = 16 * 1024
private val SENSITIVE_PLUGIN_LOG_FIELD_MARKERS =
    setOf("authorization", "cookie", "password", "token", "secret", "apikey", "credential")

private fun writeAtomically(file: File, value: String) {
    file.parentFile?.let { parent ->
        if (!parent.mkdirs() && !parent.isDirectory)
            throw IOException("Unable to create ${parent.path}")
    }
    val temp = file.resolveSibling("${file.name}.tmp-${UUID.randomUUID()}")
    try {
        temp.writeText(value, StandardCharsets.UTF_8)
        replaceFileAtomically(temp.toPath(), file.toPath())
    } finally {
        if (temp.exists()) temp.delete()
    }
}

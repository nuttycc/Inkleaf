package com.exio.inkleaf.plugin

import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class PluginRpcError(
    val code: String,
    val message: String,
    val retryable: Boolean = false,
    val details: JsonElement = JsonObject(emptyMap()),
)

sealed interface PluginRpcMessage {
    data class Request(
        val requestId: String,
        val method: String,
        val params: JsonElement = JsonObject(emptyMap()),
    ) : PluginRpcMessage

    data class Response(
        val requestId: String,
        val result: JsonElement? = null,
        val error: PluginRpcError? = null,
        val hostResponse: Boolean = false,
    ) : PluginRpcMessage

    data class HostRequest(
        val requestId: String,
        val method: String,
        val params: JsonElement = JsonObject(emptyMap()),
    ) : PluginRpcMessage

    data class Cancel(val requestId: String) : PluginRpcMessage

    data object Ready : PluginRpcMessage
}

class PluginRpcProtocolException(message: String) : Exception(message)

class PluginRpcException(
    val error: PluginRpcError,
    cause: Throwable? = null,
) : Exception(error.message, cause)

/** JSON codec shared by the plugin and its Host. */
class PluginRpcCodec(
    private val maxMessageBytes: Int = PluginRuntimePolicy.MAX_MESSAGE_BYTES,
    private val json: Json = defaultJson,
) {
    fun encode(message: PluginRpcMessage): String {
        val objectValue =
            when (message) {
                is PluginRpcMessage.Request ->
                    buildJsonObject {
                        put("kind", "request")
                        put("requestId", message.requestId)
                        put("method", message.method)
                        put("params", message.params)
                    }
                is PluginRpcMessage.HostRequest ->
                    buildJsonObject {
                        put("kind", "host_request")
                        put("requestId", message.requestId)
                        put("method", message.method)
                        put("params", message.params)
                    }
                is PluginRpcMessage.Response ->
                    buildJsonObject {
                        put("kind", if (message.hostResponse) "host_response" else "response")
                        put("requestId", message.requestId)
                        message.result?.let { put("result", it) }
                        message.error?.let { error ->
                            put(
                                "error",
                                buildJsonObject {
                                    put("code", error.code)
                                    put("message", error.message)
                                    put("retryable", error.retryable)
                                    put("details", error.details)
                                },
                            )
                        }
                    }
                is PluginRpcMessage.Cancel ->
                    buildJsonObject {
                        put("kind", "cancel")
                        put("requestId", message.requestId)
                    }
                PluginRpcMessage.Ready -> buildJsonObject { put("kind", "ready") }
            }
        val encoded = json.encodeToString(JsonElement.serializer(), objectValue)
        checkSize(encoded)
        return encoded
    }

    fun decode(encoded: String): PluginRpcMessage {
        checkSize(encoded)
        val objectValue =
            try {
                json.parseToJsonElement(encoded).jsonObject
            } catch (error: Throwable) {
                throw PluginRpcProtocolException(
                    "RPC message is not a JSON object: ${error.message}"
                )
            }
        val kind = objectValue.requiredString("kind")
        return when (kind) {
            "request" ->
                PluginRpcMessage.Request(
                    requestId = objectValue.requiredRequestId(),
                    method = objectValue.requiredMethod(),
                    params = objectValue["params"] ?: JsonObject(emptyMap()),
                )
            "host_request" ->
                PluginRpcMessage.HostRequest(
                    requestId = objectValue.requiredRequestId(),
                    method = objectValue.requiredMethod(),
                    params = objectValue["params"] ?: JsonObject(emptyMap()),
                )
            "response" -> objectValue.response(hostResponse = false)
            "host_response" -> objectValue.response(hostResponse = true)
            "cancel" -> PluginRpcMessage.Cancel(objectValue.requiredRequestId())
            "ready" -> PluginRpcMessage.Ready
            else -> throw PluginRpcProtocolException("Unknown RPC message kind: $kind")
        }
    }

    private fun checkSize(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8).size
        if (bytes > maxMessageBytes) {
            throw PluginRpcException(
                PluginRpcError(
                    code = PluginErrorCode.QUOTA_EXCEEDED,
                    message = "RPC message exceeds $maxMessageBytes bytes",
                    retryable = false,
                )
            )
        }
    }

    private fun JsonObject.response(hostResponse: Boolean): PluginRpcMessage.Response {
        val result = this["result"]
        val error =
            this["error"]?.let { value ->
                val errorObject = value.jsonObject
                PluginRpcError(
                    code = errorObject.requiredString("code"),
                    message = errorObject.requiredString("message"),
                    retryable =
                        errorObject["retryable"]
                            ?.jsonPrimitive
                            ?.contentOrNull
                            ?.toBooleanStrictOrNull() ?: false,
                    details = errorObject["details"] ?: JsonObject(emptyMap()),
                )
            }
        if (result == null && error == null) {
            throw PluginRpcProtocolException("RPC response must contain result or error")
        }
        if (result != null && error != null) {
            throw PluginRpcProtocolException("RPC response cannot contain both result and error")
        }
        return PluginRpcMessage.Response(
            requestId = requiredRequestId(),
            result = result,
            error = error,
            hostResponse = hostResponse,
        )
    }

    private fun JsonObject.requiredString(key: String): String {
        val value = this[key]?.jsonPrimitive?.contentOrNull
        if (value.isNullOrBlank()) throw PluginRpcProtocolException("RPC field '$key' is missing")
        return value
    }

    private fun JsonObject.requiredRequestId(): String {
        val value = requiredString("requestId")
        if (value.length > PluginRuntimePolicy.MAX_REQUEST_ID_LENGTH) {
            throw PluginRpcProtocolException("RPC requestId is too long")
        }
        return value
    }

    private fun JsonObject.requiredMethod(): String {
        val value = requiredString("method")
        if (value.length > PluginRuntimePolicy.MAX_METHOD_LENGTH) {
            throw PluginRpcProtocolException("RPC method is too long")
        }
        return value
    }

    private companion object {
        val defaultJson = Json {
            explicitNulls = false
            ignoreUnknownKeys = true
            isLenient = false
        }
    }
}

interface PluginRpcTransport {
    fun send(message: String)
    fun sendRequest(message: String, timeoutMs: Long)
}

fun interface PluginRpcHostHandler {
    suspend fun handle(method: String, params: JsonElement): JsonElement
}

/** One top-level call owns all Host work on this connection until both sides are idle. */
class PluginRpcClient(
    private val transport: PluginRpcTransport,
    private val hostHandler: PluginRpcHostHandler? = null,
    private val codec: PluginRpcCodec = PluginRpcCodec(),
    private val maxPending: Int = PluginRuntimePolicy.MAX_PENDING_RPC,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val onFailure: (PluginRpcException) -> Unit = {},
) : AutoCloseable {
    private class Invocation(val id: String) {
        val result = CompletableDeferred<PluginRpcMessage.Response>()
        var cancelling = false
    }

    private class HostWork(val method: String, val job: Job)

    private val idCounter = AtomicLong(0L)
    private var active: Invocation? = null
    private val hostRequests = mutableMapOf<String, HostWork>()
    private val ready = CompletableDeferred<Unit>()
    private val stateLock = Any()
    private val closed = AtomicBoolean(false)

    suspend fun awaitReady() {
        ready.await()
        awaitHostJobs()
    }

    suspend fun call(
        method: String,
        params: JsonElement = JsonObject(emptyMap()),
        timeoutMs: Long = PluginRuntimePolicy.NORMAL_DEADLINE_MS,
    ): JsonElement {
        currentCoroutineContext().ensureActive()
        val call = Invocation(nextRequestId())
        val encoded = codec.encode(PluginRpcMessage.Request(call.id, method, params))
        val limit = timeoutMs.coerceIn(1L, PluginRuntimePolicy.HARD_DEADLINE_MS)
        synchronized(stateLock) {
            ensureOpen()
            check(active == null) { "Concurrent top-level plugin calls" }
            active = call
        }
        try {
            try {
                transport.sendRequest(encoded, limit)
            } catch (error: Throwable) {
                throw mapTransportError(error).also(::failAll)
            }
            val response = withTimeoutOrNull(limit) { awaitIdle(call) }
                ?: throw PluginRpcException(
                    PluginRpcError(PluginErrorCode.TIMEOUT, "Plugin call exceeded its deadline", true)
                ).also(::failAll)
            response.error?.let { throw PluginRpcException(it) }
            return response.result ?: JsonNull
        } catch (error: CancellationException) {
            withContext(NonCancellable) { cancelAndDrain(call) }
            throw error
        } finally {
            synchronized(stateLock) { active = null }
        }
    }

    private suspend fun awaitIdle(call: Invocation): PluginRpcMessage.Response {
        val response = call.result.await()
        // The service sends the response only after the JS turn and its microtasks have drained.
        awaitHostJobs()
        return response
    }

    private suspend fun awaitHostJobs() {
        synchronized(stateLock) { hostRequests.values.map { it.job } }.joinAll()
    }

    private suspend fun cancelAndDrain(call: Invocation) {
        val jobs = synchronized(stateLock) {
            call.cancelling = true
            hostRequests.values.filter { it.method != "http.close" }.map { it.job }
        }
        val drained = runCatching {
            if (!call.result.isCompleted) send(PluginRpcMessage.Cancel(call.id))
            jobs.forEach { it.cancel() }
            withTimeoutOrNull(PluginRuntimePolicy.CANCEL_GRACE_MS) { awaitIdle(call) }
        }.getOrNull()
        if (drained == null) {
            failAll(PluginRpcException(PluginRpcError(PluginErrorCode.CANCELLED, "Plugin did not stop")))
        }
    }

    fun onMessage(encoded: String, completed: Boolean) {
        if (closed.get()) return
        val message =
            try {
                codec.decode(encoded).also { decoded ->
                    // Only the isolated engine loop can report a completed turn. A JS Host
                    // message cannot release the caller's permit while JS is still executing.
                    check(completed == (decoded is PluginRpcMessage.Response || decoded == PluginRpcMessage.Ready))
                }
            } catch (error: Throwable) {
                failAll(
                    PluginRpcException(
                        PluginRpcError(
                            PluginErrorCode.PLUGIN_PROTOCOL,
                            "Malformed message from plugin",
                        ),
                        error,
                    )
                )
                return
            }
        when (message) {
            PluginRpcMessage.Ready -> if (!ready.complete(Unit)) unexpectedMessage()
            is PluginRpcMessage.Response -> {
                val call = synchronized(stateLock) { active }
                if (message.hostResponse || call == null || call.id != message.requestId ||
                    !call.result.complete(message)) unexpectedMessage()
            }
            is PluginRpcMessage.HostRequest -> handleHostRequest(message)
            is PluginRpcMessage.Request -> unexpectedMessage()
            is PluginRpcMessage.Cancel -> {
                synchronized(stateLock) { hostRequests[message.requestId] }?.job?.cancel()
            }
        }
    }

    private fun unexpectedMessage() {
        failAll(PluginRpcException(PluginRpcError(PluginErrorCode.PLUGIN_PROTOCOL, "Unexpected plugin message")))
    }

    fun failAll(error: PluginRpcException) {
        if (!closed.compareAndSet(false, true)) return
        // Mark the runtime unusable before resuming any waiter that may release its permit.
        onFailure(error)
        scope.cancel()
        synchronized(stateLock) { active }?.result?.completeExceptionally(error)
        ready.completeExceptionally(error)
    }

    override fun close() {
        failAll(
            PluginRpcException(
                PluginRpcError(PluginErrorCode.RUNTIME_TERMINATED, "Plugin runtime was closed")
            )
        )
    }

    private fun handleHostRequest(message: PluginRpcMessage.HostRequest) {
        val handler = hostHandler
        if (handler == null) {
            sendHostError(
                message.requestId,
                PluginRpcError(PluginErrorCode.HOST_UNAVAILABLE, "Host bridge is unavailable"),
            )
            return
        }
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = handler.handle(message.method, message.params)
                    currentCoroutineContext().ensureActive()
                    send(PluginRpcMessage.Response(message.requestId, result, hostResponse = true))
                } catch (error: PluginRpcException) {
                    if (!closed.get()) sendHostError(message.requestId, error.error)
                } catch (error: CancellationException) {
                    // The JS abort listener already rejected the Promise and removed its id.
                    throw error
                } catch (error: Throwable) {
                    sendHostError(
                        message.requestId,
                        PluginRpcError(
                            PluginErrorCode.HOST_UNAVAILABLE,
                            error.message ?: "Host call failed",
                            true,
                        ),
                    )
                }
            }
        var rejection: PluginRpcError? = null
        synchronized(stateLock) {
            when {
                closed.get() ->
                    rejection =
                        PluginRpcError(
                            PluginErrorCode.RUNTIME_TERMINATED,
                            "Plugin runtime was closed",
                        )
                active?.cancelling == true && message.method != "http.close" ->
                    rejection = PluginRpcError(PluginErrorCode.CANCELLED, "Plugin call cancelled")
                ready.isCompleted && (active == null || active?.result?.isCompleted == true) ->
                    rejection = PluginRpcError(PluginErrorCode.PLUGIN_PROTOCOL, "No active plugin call")
                hostRequests.size >= maxPending ->
                    rejection =
                        PluginRpcError(
                            PluginErrorCode.QUOTA_EXCEEDED,
                            "Plugin pending host RPC limit reached",
                        )
                hostRequests.containsKey(message.requestId) ->
                    rejection =
                        PluginRpcError(PluginErrorCode.PLUGIN_PROTOCOL, "Duplicate host request id")
                else -> hostRequests[message.requestId] = HostWork(message.method, job)
            }
        }
        if (rejection != null) {
            job.cancel()
            sendHostError(message.requestId, requireNotNull(rejection))
        } else {
            // Includes lazy jobs cancelled before their coroutine body ever runs.
            job.invokeOnCompletion { synchronized(stateLock) { hostRequests.remove(message.requestId) } }
            job.start()
        }
    }

    private fun sendHostError(requestId: String, error: PluginRpcError) {
        runCatching {
                transport.send(
                    codec.encode(
                        PluginRpcMessage.Response(requestId, error = error, hostResponse = true)
                    )
                )
            }
            .onFailure { sendFailure -> failAll(mapTransportError(sendFailure)) }
    }

    private fun send(message: PluginRpcMessage) {
        try {
            transport.send(codec.encode(message))
        } catch (error: Throwable) {
            val mapped = mapTransportError(error)
            failAll(mapped)
            throw mapped
        }
    }

    private fun mapTransportError(error: Throwable): PluginRpcException =
        if (error is PluginRpcException) {
            error
        } else {
            PluginRpcException(
                PluginRpcError(
                    PluginErrorCode.RUNTIME_TERMINATED,
                    "Plugin message transport failed",
                    retryable = true,
                ),
                error,
            )
        }

    private fun nextRequestId(): String = "h-${idCounter.incrementAndGet()}"

    private fun ensureOpen() {
        if (closed.get()) {
            throw PluginRpcException(
                PluginRpcError(PluginErrorCode.RUNTIME_TERMINATED, "Plugin RPC client is closed")
            )
        }
    }
}

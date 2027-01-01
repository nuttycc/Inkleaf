package com.exio.inkleaf.plugin

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.exio.inkleaf.closeQuietly
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlinx.coroutines.channels.Channel

/** One reader and one writer per endpoint. JS and Host callbacks only enqueue bounded frames. */
internal class PluginPipes(input: ParcelFileDescriptor, output: ParcelFileDescriptor) :
    PluginRpcTransport, AutoCloseable {
    private val reader = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(input))
    private val writer = DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(output))
    private val outgoing = Channel<Frame>(2 * PluginRuntimePolicy.MAX_PENDING_RPC + 2)

    // Main -> service: positive absolute elapsedRealtime deadline for a new turn, zero for
    // continuations. Service -> main: only the engine loop may mark a turn complete or failed.
    class Frame(val tag: Long, val bytes: ByteArray) {
        fun text(): String = bytes.decodeToString(throwOnInvalidSequence = true)
    }

    override fun send(message: String) = enqueue(0, message.encodeToByteArray())

    override fun sendRequest(message: String, timeoutMs: Long) =
        enqueue(SystemClock.elapsedRealtime() + timeoutMs, message.encodeToByteArray())

    fun sendScript(script: ByteArray) = enqueue(0, script, PluginRuntimePolicy.MAX_MAIN_SCRIPT_BYTES)

    fun complete(response: String) = enqueue(COMPLETE, response.encodeToByteArray())

    fun fail(error: PluginRpcError) {
        val response = PluginRpcMessage.Response("runtime", error = error)
        enqueue(FAILED, PluginRpcCodec().encode(response).encodeToByteArray())
    }

    private fun enqueue(tag: Long, bytes: ByteArray, limit: Int = PluginRuntimePolicy.MAX_MESSAGE_BYTES) {
        if (bytes.size > limit || outgoing.trySend(Frame(tag, bytes)).isFailure) {
            throw PluginRpcException(PluginRpcError(PluginErrorCode.QUOTA_EXCEEDED, "Plugin pipe limit exceeded"))
        }
    }

    suspend fun writeLoop() {
        for (frame in outgoing) {
            writer.writeLong(frame.tag)
            writer.writeInt(frame.bytes.size)
            writer.write(frame.bytes)
        }
    }

    fun read(limit: Int = PluginRuntimePolicy.MAX_MESSAGE_BYTES): Frame {
        val tag = reader.readLong()
        val length = reader.readInt()
        if (length !in 0..limit) throw IOException("Invalid plugin frame length: $length")
        return Frame(tag, ByteArray(length).also { reader.readFully(it) })
    }

    fun finishWriting() {
        outgoing.close()
    }

    override fun close() {
        outgoing.cancel()
        reader.closeQuietly()
        writer.closeQuietly()
    }

    companion object {
        const val COMPLETE = -1L
        const val FAILED = -2L

        fun connect(service: IPluginRuntime): PluginPipes {
            val (childInput, hostOutput) = ParcelFileDescriptor.createPipe()
            try {
                val (hostInput, childOutput) = ParcelFileDescriptor.createPipe()
                try {
                    childInput.use { childOutput.use { service.connect(childInput, childOutput) } }
                    return PluginPipes(hostInput, hostOutput)
                } catch (error: Throwable) {
                    hostInput.close()
                    throw error
                }
            } catch (error: Throwable) {
                childInput.close()
                hostOutput.close()
                throw error
            }
        }
    }
}

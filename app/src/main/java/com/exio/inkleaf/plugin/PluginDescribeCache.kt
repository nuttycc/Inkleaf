package com.exio.inkleaf.plugin

import com.exio.inkleaf.diagnostics.runBestEffort
import com.exio.inkleaf.replaceFileAtomically
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Disposable per-source cache for [PluginDescribeResponse], keyed by plugin id and active version.
 *
 * Avoids cold-starting every installed source isolate just to render Discover feed chips. Callers
 * invalidate entries on version changes, settings reload, or uninstall.
 */
class PluginDescribeCache(
    private val cacheDirectory: File,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
    private val memory = ConcurrentHashMap<String, CachedDescribeRecord>()
    private val locks = Array(LOCK_STRIPE_COUNT) { Mutex() }

    suspend fun get(pluginId: String, pluginVersion: String): PluginDescribeResponse? {
        if (pluginVersion.isBlank()) return null
        memory[pluginId]?.let { cached ->
            if (cached.pluginVersion == pluginVersion) return cached.describe
        }
        return lockFor(pluginId).withLock {
            memory[pluginId]?.let { cached ->
                if (cached.pluginVersion == pluginVersion) return@withLock cached.describe
            }
            withContext(Dispatchers.IO) { readDisk(pluginId, pluginVersion) }
        }
    }

    suspend fun put(pluginId: String, pluginVersion: String, describe: PluginDescribeResponse) {
        if (pluginVersion.isBlank()) return
        val record = CachedDescribeRecord(pluginId, pluginVersion, describe)
        lockFor(pluginId).withLock {
            memory[pluginId] = record
            withContext(Dispatchers.IO) { writeDisk(record) }
        }
    }

    suspend fun clear(pluginId: String) {
        lockFor(pluginId).withLock {
            memory.remove(pluginId)
            withContext(Dispatchers.IO) {
                val file = fileFor(pluginId)
                if (file.exists()) file.delete()
            }
        }
    }

    private fun readDisk(pluginId: String, pluginVersion: String): PluginDescribeResponse? {
        val file = fileFor(pluginId)
        if (!file.isFile) return null
        return try {
            val record = json.decodeFromString<CachedDescribeRecord>(file.readText(StandardCharsets.UTF_8))
            if (record.pluginId != pluginId || record.pluginVersion != pluginVersion) {
                null
            } else {
                memory[pluginId] = record
                record.describe
            }
        } catch (_: Throwable) {
            runBestEffort("Deleting unreadable plugin description") {
                Files.deleteIfExists(file.toPath())
            }
            null
        }
    }

    private fun writeDisk(record: CachedDescribeRecord) {
        try {
            if (!cacheDirectory.exists() && !cacheDirectory.mkdirs() && !cacheDirectory.isDirectory) {
                return
            }
            val target = fileFor(record.pluginId)
            val temp = File(cacheDirectory, "${target.name}.${UUID.randomUUID()}.tmp")
            temp.writeText(json.encodeToString(record), StandardCharsets.UTF_8)
            try {
                replaceFileAtomically(temp.toPath(), target.toPath())
            } finally {
                if (temp.exists()) temp.delete()
            }
        } catch (_: IOException) {
            // Disposable cache: ignore disk write failures so discovery still succeeds.
        }
    }

    private fun lockFor(pluginId: String): Mutex =
        locks[(pluginId.hashCode() and Int.MAX_VALUE) % locks.size]

    private fun fileFor(pluginId: String): File = File(cacheDirectory, "${sha256Hex(pluginId)}.json")

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Serializable
    private data class CachedDescribeRecord(
        val pluginId: String,
        val pluginVersion: String,
        val describe: PluginDescribeResponse,
    )

    private companion object {
        const val LOCK_STRIPE_COUNT = 16
    }
}

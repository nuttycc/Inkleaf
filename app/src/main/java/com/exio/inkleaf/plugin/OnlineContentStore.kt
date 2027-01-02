package com.exio.inkleaf.plugin

import com.exio.inkleaf.replaceFileAtomically
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The wire format stays a single list. Committed lists are immutable and sorted by content key. */
@Serializable
internal data class OnlineContentState(val records: List<OnlineComicRecord> = emptyList()) {
    fun indexOf(key: OnlineContentKey): Int = records.binarySearch { keyOrder.compare(it.key, key) }

    operator fun get(key: OnlineContentKey): OnlineComicRecord? = records.getOrNull(indexOf(key))
}

private val keyOrder = compareBy<OnlineContentKey>({ it.pluginId }, { it.sourceId })

// A pending IO result can be stale even before collectLatest has received the next signal.
internal class OnlineContentRevision(
    private val counter: StateFlow<Long>,
    private val value: Long = counter.value,
) {
    val isCurrent: Boolean get() = counter.value == value

    fun latest() = OnlineContentRevision(counter)
}

/**
 * One owner per canonical state file. The repository holds this monitor across the entire
 * read/modify/replace operation, including the file ownership decisions for restored favorites.
 * No subscriber or process lifetime is needed to make a write durable.
 */
internal class OnlineContentStore private constructor(val file: File) {
    private data class Stamp(val key: Any?, val size: Long, val modified: FileTime)

    private class Snapshot(val stamp: Stamp?, val state: OnlineContentState)

    private class Observer(val matches: (OnlineComicRecord?, OnlineComicRecord) -> Boolean) {
        val revision = MutableStateFlow(0L)
    }

    private val observers = mutableSetOf<Observer>()
    private var committed: Snapshot? = null
    private var readFailed = false

    fun isCommitted(state: OnlineContentState): Boolean = committed?.state === state

    // Compare file identity as well as time/size: an atomic replacement can preserve both.
    private fun File.stamp(): Stamp {
        val attributes = Files.readAttributes(toPath(), BasicFileAttributes::class.java)
        if (!attributes.isRegularFile) throw IOException("Online content state is not a regular file")
        return Stamp(attributes.fileKey(), attributes.size(), attributes.lastModifiedTime())
    }

    fun read(json: Json): OnlineContentState {
        val previous = committed
        val snapshot =
            try {
                val stamp =
                    try {
                        file.stamp()
                    } catch (_: NoSuchFileException) {
                        null
                    }
                if (previous != null && previous.stamp == stamp) return previous.state
                val state =
                    if (stamp == null) OnlineContentState()
                    else {
                        val decoded = json.decodeFromString<OnlineContentState>(file.readText())
                        immutableState(decoded.records, null)
                    }
                Snapshot(stamp, state)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                committed = null
                if (!readFailed) {
                    readFailed = true
                    invalidate(observers.toList())
                }
                throw IOException("Unable to read online content state", error)
            }
        committed = snapshot
        val recovered = readFailed
        readFailed = false
        // External replacement, deletion and retry after a failed read affect the whole store.
        if (previous != null || recovered) invalidate(observers.toList())
        return snapshot.state
    }

    fun writeRecord(record: OnlineComicRecord, json: Json): OnlineComicRecord {
        val state = checkNotNull(committed).state
        val index = state.indexOf(record.key)
        val previous = state.records.getOrNull(index)
        val updated = record.immutableCopy(previous)
        val records = ArrayList(state.records)
        if (index >= 0) records[index] = updated else records.add(-index - 1, updated)
        val next = OnlineContentState(Collections.unmodifiableList(records))
        commit(next, json, observers.filter { it.matches(previous, updated) })
        return updated
    }

    /** Batch operations merge into the existing records; none removes a content key. */
    fun writeAll(records: List<OnlineComicRecord>, json: Json) {
        val current = checkNotNull(committed).state
        val next = immutableState(records, current)
        val changed =
            next.records.mapNotNull { record ->
                val old = current[record.key]
                if (old === record) null else old to record
            }
        val affected =
            observers.filter { observer ->
                changed.any { (old, record) -> observer.matches(old, record) }
            }
        commit(next, json, affected)
    }

    private fun immutableState(
        records: List<OnlineComicRecord>,
        previous: OnlineContentState?,
    ): OnlineContentState {
        val sorted =
            records.mapTo(ArrayList(records.size)) { record ->
                val old = previous?.get(record.key)
                if (old != null && old == record) old else record.immutableCopy(old)
            }
        sorted.sortWith(compareBy(keyOrder) { it.key })
        for (i in 1 until sorted.size) {
            require(sorted[i - 1].key != sorted[i].key) { "Duplicate online content key" }
        }
        return OnlineContentState(Collections.unmodifiableList(sorted))
    }

    private fun commit(state: OnlineContentState, json: Json, affected: List<Observer>) {
        val directory = requireNotNull(file.parentFile)
        if (!directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Unable to create online content directory")
        }
        val temp = file.resolveSibling("${file.name}.tmp-${UUID.randomUUID()}")
        val snapshot: Snapshot
        try {
            temp.writeText(json.encodeToString(OnlineContentState.serializer(), state))
            snapshot = Snapshot(temp.stamp(), state)
            replaceFileAtomically(temp.toPath(), file.toPath())
        } catch (error: Throwable) {
            runCatching { temp.delete() }
            throw error
        }
        // Nothing that touches the filesystem or evaluates observer predicates after replacement.
        committed = snapshot
        invalidate(affected)
    }

    private fun invalidate(affected: List<Observer>) {
        for (observer in affected) observer.revision.value++
    }

    private companion object {
        private val stores = mutableMapOf<File, WeakReference<OnlineContentStore>>()

        fun open(file: File): OnlineContentStore {
            val path = file.canonicalFile
            return synchronized(stores) {
                stores[path]?.get() ?: OnlineContentStore(path).also { store ->
                    stores.values.removeAll { it.get() == null }
                    stores[path] = WeakReference(store)
                }
            }
        }
    }

    /** Resolve the canonical path on IO. An inaccessible path must not terminate a UI collector. */
    class Owner(private val file: File) {
        // Registration takes the owner monitor before the store. Repository operations already
        // holding the store monitor must be able to look it up without taking the owner monitor.
        @Volatile private var opened: OnlineContentStore? = null
        private val waiting = mutableSetOf<Observer>()

        val store: OnlineContentStore
            get() = opened ?: resolve()

        @Synchronized
        private fun resolve(): OnlineContentStore {
            opened?.let { return it }
            val target = open(file)
            if (waiting.isNotEmpty()) {
                synchronized(target) {
                    target.observers.addAll(waiting)
                    target.invalidate(waiting.toList())
                }
                waiting.clear()
            }
            opened = target
            return target
        }

        /** Register before the initial read. A stopped collector retains no per-comic subscription. */
        fun changes(
            matches: (OnlineComicRecord?, OnlineComicRecord) -> Boolean,
        ): Flow<OnlineContentRevision> =
            flow {
                val observer = Observer(matches)
                synchronized(this@Owner) {
                    try {
                        val target = store
                        synchronized(target) { target.observers.add(observer) }
                    } catch (_: IOException) {
                        // The initial read reports the failure. A retry attaches all waiting readers.
                        waiting.add(observer)
                    }
                }
                try {
                    observer.revision.collect { emit(OnlineContentRevision(observer.revision, it)) }
                } finally {
                    synchronized(this@Owner) {
                        if (!waiting.remove(observer)) {
                            val target = checkNotNull(opened)
                            synchronized(target) { target.observers.remove(observer) }
                        }
                    }
                }
            }
                .flowOn(Dispatchers.IO)
                .conflate()
    }
}

// Kotlin read-only types do not prevent callers from retaining or casting a mutable backing
// collection. Copy only changed branches; progress writes share all unchanged metadata and marks.
private fun OnlineComicRecord.immutableCopy(previous: OnlineComicRecord?) =
    copy(
        detail = if (detail === previous?.detail) detail else detail?.immutableCopy(),
        chapters =
            if (chapters === previous?.chapters) chapters
            else
                Collections.unmodifiableList(
                    chapters.map { chapter ->
                        chapter.copy(opaqueContext = chapter.opaqueContext?.immutableCopy())
                    }
                ),
        references = references.immutableCopy(previous?.references),
        newChapterIds = newChapterIds.immutableCopy(previous?.newChapterIds),
        pageBookmarks = pageBookmarks.immutableCopy(previous?.pageBookmarks),
        pageFavorites = pageFavorites.immutableCopy(previous?.pageFavorites),
        readingSessions = readingSessions.immutableCopy(previous?.readingSessions),
    )

private fun <T> List<T>.immutableCopy(previous: List<T>?): List<T> =
    when {
        this === previous -> this
        isEmpty() -> emptyList()
        else -> Collections.unmodifiableList(ArrayList(this))
    }

private fun <T> Set<T>.immutableCopy(previous: Set<T>?): Set<T> =
    when {
        previous != null && this == previous -> previous
        isEmpty() -> emptySet()
        else -> Collections.unmodifiableSet(LinkedHashSet(this))
    }

private fun ComicDetail.immutableCopy() =
    copy(
        cover = cover?.copy(headers = Collections.unmodifiableMap(LinkedHashMap(cover.headers))),
        tags = tags.immutableCopy(null),
        opaqueContext = opaqueContext?.immutableCopy(),
    )

private fun JsonElement.immutableCopy(): JsonElement =
    when (this) {
        is JsonObject -> JsonObject(Collections.unmodifiableMap(mapValues { it.value.immutableCopy() }))
        is JsonArray -> JsonArray(Collections.unmodifiableList(map { it.immutableCopy() }))
        is JsonPrimitive -> this
    }

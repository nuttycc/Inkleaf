package com.exio.inkleaf.plugin

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class FavoritePreferences(
    // null asks once when the user next saves a comic. Anonymous sessions never persist a choice.
    val linked: Boolean? = null,
    val defaultFolder: PluginFilterOption? = null,
    val subscriptions: Map<String, Set<String>> = emptyMap(),
    val lastCheck: Long = 0,
)

internal data class FavoriteSyncResult(
    val added: Int = 0,
    val failedFolders: Set<String> = emptySet(),
)

internal class WebsiteFavorites(
    context: Context,
    private val sessions: PluginSessionStateRepository,
    private val catalog: PluginCatalog,
    private val actions: SourceActionRunner,
    private val library: OnlineContentRepository,
) {
    private val prefs = context.getSharedPreferences("website_favorites", Context.MODE_PRIVATE)
    private val syncLocks = ConcurrentHashMap<String, Mutex>()

    // A complete pass owns its baseline. Login changes and unsubscribes can still interrupt it.
    private fun syncLock(id: String) = syncLocks.computeIfAbsent(id) { Mutex() }

    private fun key(id: String, account: String) = "$id\n$account"

    private fun readPreferences(id: String, account: String): FavoritePreferences =
        prefs.getString(key(id, account), null)?.let {
            Json.decodeFromString<FavoritePreferences>(it)
        } ?: FavoritePreferences()

    suspend fun preferences(id: String, session: PluginSessionState) =
        withContext(Dispatchers.IO) {
            val account =
                session.account?.takeIf { session.signedIn }
                    ?: return@withContext FavoritePreferences()
            readPreferences(id, account)
        }

    suspend fun edit(
        id: String,
        session: PluginSessionState,
        transform: (FavoritePreferences) -> FavoritePreferences,
    ) =
        withContext(Dispatchers.IO) {
            actions.commitForAccount(id, session) {
                val account = checkNotNull(session.account) { "网站未提供账号名称，无法记住偏好" }
                val current = readPreferences(id, account)
                val next = transform(current)
                if (next == current) return@commitForAccount
                check(
                    prefs.edit().putString(key(id, account), Json.encodeToString(next)).commit()
                ) {
                    "无法保存收藏偏好"
                }
            }
        }

    private suspend fun requireAccount(id: String, session: PluginSessionState) {
        check(session.signedIn && sessions.state(id) == session) { "登录已变更，请重新打开网站收藏" }
    }

    /** The favorites feed supports a dynamic folder filter; use fresh pages, never browse cache. */
    suspend fun page(
        id: String,
        session: PluginSessionState,
        folder: String,
        cursor: String?,
    ): PluginSearchPage {
        check(session.signedIn) { "请先登录网站" }
        val filters = if (folder.isEmpty()) emptyMap() else mapOf("folder" to folder)
        return actions.withAccount(id, session) {
            catalog.browse(id, PluginBrowseRequest("favorites", cursor, filters = filters))
        }
    }

    suspend fun wholeFolder(
        id: String,
        session: PluginSessionState,
        folder: String,
    ): List<ComicSummary> {
        val items = linkedMapOf<String, ComicSummary>()
        val cursors = mutableSetOf<String?>()
        var cursor: String? = null
        do {
            check(cursors.size < 500 && cursors.add(cursor)) { "收藏列表分页异常或过长，请分批选择" }
            val page = page(id, session, folder, cursor)
            if (folder.isNotEmpty() && (cursor == null || page.folders.isNotEmpty())) {
                check(page.folders.any { it.id == folder }) { "收藏夹已变更，请重新选择" }
            }
            page.items.forEach { items[it.sourceId] = it }
            cursor = page.nextCursor
        } while (cursor != null)
        return items.values.toList()
    }

    suspend fun addToShelf(
        id: String,
        session: PluginSessionState,
        items: Collection<ComicSummary>,
    ): Int =
        withContext(Dispatchers.IO) {
            actions.commitForAccount(id, session) { library.addToShelf(id, items) }
        }

    suspend fun subscribe(
        id: String,
        session: PluginSessionState,
        folder: String,
        enabled: Boolean,
    ) {
        if (!enabled) {
            edit(id, session) { it.copy(subscriptions = it.subscriptions - folder) }
            return
        }
        // Re-subscribing must not make an earlier pass look current, even for an identical list.
        syncLock(id).withLock {
            requireAccount(id, session)
            if (folder in preferences(id, session).subscriptions) return
            val baseline = wholeFolder(id, session, folder).mapTo(mutableSetOf()) { it.sourceId }
            edit(id, session) { it.copy(subscriptions = it.subscriptions + (folder to baseline)) }
        }
    }

    suspend fun sync(id: String, session: PluginSessionState, manual: Boolean): FavoriteSyncResult =
        withContext(Dispatchers.IO) { syncLock(id).withLock { syncLocked(id, session, manual) } }

    private suspend fun syncLocked(
        id: String,
        session: PluginSessionState,
        manual: Boolean,
    ): FavoriteSyncResult {
        requireAccount(id, session)
        val prefs = preferences(id, session)
        if (
            prefs.subscriptions.isEmpty() ||
                (!manual && System.currentTimeMillis() - prefs.lastCheck < 6 * 60 * 60_000L)
        )
            return FavoriteSyncResult()
        var added = 0
        val failed = mutableSetOf<String>()
        for ((folder, baseline) in prefs.subscriptions) {
            val incoming =
                try {
                    wholeFolder(id, session, folder).filterNot { it.sourceId in baseline }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A broken folder must not block its siblings. A changed login stops all work.
                    if (e is PluginRpcException && e.error.code == PluginErrorCode.AUTH_REQUIRED)
                        throw e
                    requireAccount(id, session)
                    failed += folder
                    continue
                }
            if (incoming.isEmpty()) continue
            // Only advance after a successful local write. Never mirror removals.
            edit(id, session) { current ->
                if (folder !in current.subscriptions) return@edit current
                added += library.addToShelf(id, incoming)
                current.copy(
                    subscriptions =
                        current.subscriptions +
                            (folder to (baseline + incoming.map { it.sourceId }))
                )
            }
        }
        // Only a successful check of a still-subscribed folder earns a cooldown.
        edit(id, session) { current ->
            failed.retainAll(current.subscriptions.keys)
            if (failed.size < current.subscriptions.size)
                current.copy(lastCheck = System.currentTimeMillis())
            else current
        }
        return FavoriteSyncResult(added, failed)
    }

    suspend fun syncSubscribed(plugins: List<InstalledPlugin>) {
        for (plugin in plugins.filter { it.isUsable }) {
            val id = plugin.state.pluginId
            try {
                val session = sessions.state(id)
                if (session.signedIn && session.account != null) sync(id, session, manual = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                /* Keep the baseline and retry on the next foreground refresh. */
            }
        }
    }
}

internal val PluginSearchPage.folders: List<PluginFilterOption>
    get() = filters.firstOrNull { it.id == "folder" }?.options.orEmpty()

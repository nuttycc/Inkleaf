package com.exio.inkleaf.plugin

import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

@Serializable
data class PluginDescribeResponse(
    val schemaVersion: Int = 1,
    val feeds: List<PluginFeedDescriptor> = emptyList(),
    val actions: List<PluginActionDescriptor> = emptyList(),
    val filters: List<PluginFilterDescriptor> = emptyList(),
    val settings: List<PluginSettingDescriptor> = emptyList(),
)

/** The plugin's answer to the host's lightweight session check. */
@Serializable
data class PluginSessionCheck(val signedIn: Boolean = false, val account: String? = null)

@Serializable
data class PluginFeedDescriptor(
    val id: String,
    val title: String,
    val filters: List<PluginFilterDescriptor> = emptyList(),
    /** Shown by the host when this feed returns no items. */
    val emptyMessage: String? = null,
)

@Serializable
data class PluginActionDescriptor(
    val id: String,
    val title: String,
    val kind: String = "action",
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    /**
     * Where the host offers the action. A source action belongs to the source screen (login,
     * refresh); a comic action runs against one comic and receives its sourceId as input.
     */
    val scope: String = PluginActionScope.SOURCE,
    /**
     * Optional area heading. An action that shares a section with settings is offered inside that
     * area (the login action sits with the credentials), instead of the generic action list.
     * Omitting it keeps the pre-1.3 behaviour, so older plugins need no changes.
     */
    val section: String? = null,
    /**
     * Optional setting id whose picker carries this action on its title line. Such an action is
     * not offered on the area heading, because it belongs to the list it acts on.
     */
    val pickerSettingId: String? = null,
    /**
     * When set, the host asks the plugin for choices with `actionOptions` and sends the chosen
     * option id as input[OPTION_INPUT_ID]. Used for choices only known at runtime, such as an
     * account's favorite folders.
     */
    val optionTitle: String? = null,
) {
    companion object {
        const val OPTION_INPUT_ID = "optionId"
    }
}

object PluginActionScope {
    const val SOURCE = "source"
    const val COMIC = "comic"
    val supported: Set<String> = setOf(SOURCE, COMIC)
}

object PluginActionKind {
    const val ACTION = "action"
    const val LOGIN = "login"
    const val LOGOUT = "logout"
    const val CLEAR_SESSION = "clearSession"
    const val VERIFY_CREDENTIALS = "verifyCredentials"

    /** Account-scoped favorites; the host groups these into one save surface. */
    const val FAVORITE = "favorite"

    /** Kinds that accept credentials and should mark the source signed in. */
    val signInKinds: Set<String> = setOf(LOGIN, VERIFY_CREDENTIALS)

    /** Kinds that end the current session and should clear the host's signed-in state. */
    val signOutKinds: Set<String> = setOf(LOGOUT, CLEAR_SESSION)
}

/** The actions a given surface is allowed to offer. */
fun PluginDescribeResponse.actionsInScope(scope: String): List<PluginActionDescriptor> =
    actions.filter { it.scope == scope }

@Serializable
data class PluginFilterDescriptor(
    val id: String,
    val title: String,
    val type: String = "text",
    val options: List<PluginFilterOption> = emptyList(),
)

@Serializable data class PluginFilterOption(val id: String, val title: String)

@Serializable
data class PluginSettingDescriptor(
    val id: String,
    val title: String,
    val type: String = "text",
    val secret: Boolean = false,
    val required: Boolean = false,
    val defaultValue: String? = null,
    /** Select settings reuse the filter-option structure. */
    val options: List<PluginFilterOption> = emptyList(),
    /**
     * Optional group heading. Sources that expose many knobs would otherwise render as one long
     * flat list. Omitting it keeps the pre-1.2 behaviour, so older plugins need no changes.
     */
    val section: String? = null,
)

@Serializable
data class PluginSearchRequest(
    val query: String,
    val cursor: String? = null,
    val limit: Int = 40,
    val filters: Map<String, String> = emptyMap(),
)

@Serializable
data class PluginBrowseRequest(
    val feedId: String,
    val cursor: String? = null,
    val limit: Int = 40,
    val filters: Map<String, String> = emptyMap(),
)

@Serializable
data class PluginSearchPage(
    val items: List<ComicSummary> = emptyList(),
    val nextCursor: String? = null,
    /**
     * Filters discovered while browsing, such as an account's folders. The host shows them beside
     * the feed's declared filters; they cannot be known at describe() time.
     */
    val filters: List<PluginFilterDescriptor> = emptyList(),
)

@Serializable
data class ComicSummary(
    val sourceId: String,
    val title: String,
    val subtitle: String? = null,
    val cover: PageImage? = null,
    val tags: List<String> = emptyList(),
    val opaqueContext: JsonElement? = null,
)

@Serializable
data class ComicDetail(
    val sourceId: String,
    val title: String,
    val subtitle: String? = null,
    val description: String? = null,
    val cover: PageImage? = null,
    val tags: List<String> = emptyList(),
    val status: String? = null,
    val opaqueContext: JsonElement? = null,
)

@Serializable
data class PluginDetailRequest(val sourceId: String, val opaqueContext: JsonElement? = null)

@Serializable
data class PluginChapterRequest(val sourceId: String, val opaqueContext: JsonElement? = null)

@Serializable
data class ChapterSummary(
    val chapterId: String,
    val title: String,
    val number: Double? = null,
    val publishedAt: String? = null,
    val revision: String? = null,
    val available: Boolean = true,
    val opaqueContext: JsonElement? = null,
)

@Serializable
data class PluginChaptersResponse(
    val sourceId: String,
    val chapters: List<ChapterSummary> = emptyList(),
    val revision: String? = null,
)

@Serializable
data class PluginPagesRequest(
    val sourceId: String,
    val chapterId: String,
    val revision: String? = null,
    val opaqueContext: JsonElement? = null,
)

@Serializable
data class PluginPagesResponse(
    val sourceId: String,
    val chapterId: String,
    val revision: String? = null,
    val pages: List<PageDescriptor> = emptyList(),
    val accessScope: String? = null,
)

/** A source-declared transform the host applies to downloaded image bytes before caching them. */
@Serializable
data class PageImageTransform(
    val type: PageImageTransformType,
    val scrambleId: Int,
)

@Serializable
enum class PageImageTransformType {
    @SerialName("jmSegmentation")
    JM_SEGMENTATION,
}

@Serializable
data class PageDescriptor(
    val pageId: String? = null,
    val index: Int,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val referer: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val opaqueContext: JsonElement? = null,
    val imageTransform: PageImageTransform? = null,
)

@Serializable
data class PageImage(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val referer: String? = null,
)

@Serializable
data class PluginActionRequest(
    val actionId: String,
    val input: JsonElement = JsonObject(emptyMap()),
)

/** Runtime choices for an action that declares [PluginActionDescriptor.optionTitle]. */
@Serializable
data class PluginActionOptions(
    val options: List<PluginFilterOption> = emptyList(),
    val selected: String? = null,
    /**
     * Whether the action's effect is already present, such as a comic already sitting in an
     * account folder. The host then offers the matching destructive action instead of adding.
     */
    val applied: Boolean = false,
)

data class PluginSearchResult(
    val pluginId: String,
    val page: PluginSearchPage? = null,
    val error: PluginRpcError? = null,
)

class PluginContentValidationException(message: String) : Exception(message)

object PluginContentCodec {
    val json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = true
    }

    fun encode(value: Any): JsonElement =
        when (value) {
            is PluginDescribeResponse -> json.encodeToJsonElement(value)
            is PluginSearchRequest -> json.encodeToJsonElement(value)
            is PluginBrowseRequest -> json.encodeToJsonElement(value)
            is PluginDetailRequest -> json.encodeToJsonElement(value)
            is PluginChapterRequest -> json.encodeToJsonElement(value)
            is PluginPagesRequest -> json.encodeToJsonElement(value)
            is PluginActionRequest -> json.encodeToJsonElement(value)
            else ->
                throw IllegalArgumentException("Unsupported plugin DTO: ${value::class.java.name}")
        }

    fun describe(value: JsonElement): PluginDescribeResponse =
        normalizeDescribe(json.decodeFromJsonElement(value))

    fun sessionCheck(value: JsonElement): PluginSessionCheck =
        json.decodeFromJsonElement(value)

    fun searchPage(value: JsonElement, pluginId: String): PluginSearchPage =
        json.decodeFromJsonElement<PluginSearchPage>(value).let { page ->
            validateContentPage(page, pluginId, "search")
            page.copy(filters = page.filters.filter { it.type in SUPPORTED_FEED_FILTER_TYPES })
        }

    fun browsePage(value: JsonElement, pluginId: String): PluginSearchPage =
        json.decodeFromJsonElement<PluginSearchPage>(value).let { page ->
            validateContentPage(page, pluginId, "browse")
            page.copy(filters = page.filters.filter { it.type in SUPPORTED_FEED_FILTER_TYPES })
        }

    fun actionOptions(value: JsonElement): PluginActionOptions =
        json.decodeFromJsonElement<PluginActionOptions>(value).also { options ->
            validateOptions(options.options, "actionOption")
            if (options.selected != null && options.options.none { it.id == options.selected }) {
                throw PluginContentValidationException("Selected action option is not offered")
            }
        }

    fun detail(value: JsonElement, pluginId: String): ComicDetail =
        json.decodeFromJsonElement<ComicDetail>(value).also { detail ->
            validateId(detail.sourceId, "detail.sourceId")
            validatePluginId(pluginId)
            detail.cover?.let { validateImage(it, "detail.cover") }
            validateOpaque(detail.opaqueContext)
        }

    fun chapters(value: JsonElement, pluginId: String): PluginChaptersResponse =
        json.decodeFromJsonElement<PluginChaptersResponse>(value).also { response ->
            validateId(response.sourceId, "chapters.sourceId")
            validatePluginId(pluginId)
            if (response.chapters.size > PluginContentLimits.MAX_CHAPTERS) {
                throw PluginContentValidationException("Plugin returned too many chapters")
            }
            if (response.chapters.map { it.chapterId }.toSet().size != response.chapters.size) {
                throw PluginContentValidationException("Chapter ids must be unique")
            }
            response.chapters.forEach { chapter ->
                validateId(chapter.chapterId, "chapter.chapterId")
                validateText(chapter.title, "chapter.title", 512)
                validateOpaque(chapter.opaqueContext)
            }
        }

    /**
     * Decodes a page response and validates host limits, contiguous indexes and image transforms.
     * Rejects invalid content with [PluginContentValidationException] before the reader consumes
     * it.
     */
    fun pages(value: JsonElement, pluginId: String): PluginPagesResponse =
        json.decodeFromJsonElement<PluginPagesResponse>(value).also { response ->
            validateId(response.sourceId, "pages.sourceId")
            validatePluginId(pluginId)
            validateId(response.chapterId, "pages.chapterId")
            response.accessScope?.let { validateId(it, "pages.accessScope") }
            if (response.pages.size > PluginContentLimits.MAX_PAGES) {
                throw PluginContentValidationException("Plugin returned too many pages")
            }
            val pageIds = HashSet<String>()
            response.pages.forEachIndexed { index, page ->
                if (page.index != index || page.index < 0) {
                    throw PluginContentValidationException("Page indexes must be contiguous")
                }
                page.pageId?.let { pageId ->
                    validateId(pageId, "page.pageId")
                    if (!pageIds.add(pageId)) {
                        throw PluginContentValidationException("Page ids must be unique")
                    }
                }
                validateUrl(page.url, "page.url")
                validateHeaders(page.headers, "page.headers")
                page.referer?.let { validateUrl(it, "page.referer") }
                validateOpaque(page.opaqueContext)
                page.imageTransform?.let { PageImageTransforms.validate(it, response.chapterId) }
            }
        }

    fun actionResult(value: JsonElement): JsonElement {
        if (
            value.toString().toByteArray(StandardCharsets.UTF_8).size >
                PluginContentLimits.MAX_ACTION_RESULT_BYTES
        ) {
            throw PluginContentValidationException("Action result exceeds the host limit")
        }
        return value
    }

    private fun normalizeDescribe(value: PluginDescribeResponse): PluginDescribeResponse {
        if (value.schemaVersion != 1)
            throw PluginContentValidationException("Unsupported descriptor schema")
        if (
            value.actions.size > PluginContentLimits.MAX_DESCRIPTORS ||
                value.feeds.size > PluginContentLimits.MAX_DESCRIPTORS ||
                value.filters.size > PluginContentLimits.MAX_DESCRIPTORS ||
                value.settings.size > PluginContentLimits.MAX_DESCRIPTORS
        ) {
            throw PluginContentValidationException("Descriptor contains too many entries")
        }
        val feedIds = HashSet<String>(value.feeds.size)
        value.feeds.forEach { feed ->
            validateId(feed.id, "feed.id")
            if (!feedIds.add(feed.id)) {
                throw PluginContentValidationException("Feed ids must be unique")
            }
            validateText(feed.title, "feed.title", 256)
            feed.emptyMessage?.let { validateText(it, "feed.emptyMessage", 512) }
            if (feed.filters.size > PluginContentLimits.MAX_DESCRIPTORS) {
                throw PluginContentValidationException("Feed contains too many filters")
            }
            validateFilters(feed.filters, "feed.filter")
            feed.filters
                .filter { it.type == "select" }
                .forEach { filter ->
                    if (filter.options.isEmpty()) {
                        throw PluginContentValidationException(
                            "Select feed filters require options"
                        )
                    }
                }
        }
        value.actions.forEach { action ->
            validateId(action.id, "action.id")
            validateText(action.title, "action.title", 256)
            action.section?.let { validateText(it, "action.section", 256) }
            action.pickerSettingId?.let { validateId(it, "action.pickerSettingId") }
            action.optionTitle?.let { validateText(it, "action.optionTitle", 256) }
        }
        validateFilters(value.filters, "filter")
        val settingIds = HashSet<String>(value.settings.size)
        value.settings.forEach { setting ->
            validateId(setting.id, "setting.id")
            // Values are keyed by id, so duplicates would silently overwrite one another.
            if (!settingIds.add(setting.id)) {
                throw PluginContentValidationException("Setting ids must be unique")
            }
            validateText(setting.title, "setting.title", 256)
            setting.section?.let { validateText(it, "setting.section", 256) }
            if (setting.options.size > PluginContentLimits.MAX_DESCRIPTORS) {
                throw PluginContentValidationException("Setting contains too many options")
            }
            val optionIds = HashSet<String>(setting.options.size)
            setting.options.forEach { option ->
                validateId(option.id, "setting.option.id")
                if (!optionIds.add(option.id)) {
                    throw PluginContentValidationException("Setting option ids must be unique")
                }
                validateText(option.title, "setting.option.title", 256)
            }
            if (setting.type in OPTION_SETTING_TYPES && setting.options.isEmpty()) {
                throw PluginContentValidationException(
                    "Settings of type '${setting.type}' require options"
                )
            }
        }
        return value.copy(
            feeds =
                value.feeds.map { feed ->
                    feed.copy(
                        filters = feed.filters.filter { it.type in SUPPORTED_FEED_FILTER_TYPES }
                    )
                },
            actions =
                value.actions
                    .filter { it.kind in SUPPORTED_ACTION_KINDS }
                    // An unrecognised scope is a newer host's business; keep it on the source screen
                    // rather than silently dropping the action.
                    .map { action ->
                        if (action.scope in PluginActionScope.supported) action
                        else action.copy(scope = PluginActionScope.SOURCE)
                    }
                    .map { action ->
                        if (
                            action.pickerSettingId == null ||
                                value.settings.any {
                                    it.id == action.pickerSettingId &&
                                        it.type in OPTION_SETTING_TYPES
                                }
                        )
                            action
                        else action.copy(pickerSettingId = null)
                    },
            filters = value.filters.filter { it.type in SUPPORTED_FILTER_TYPES },
            settings = value.settings.filter { it.type in SUPPORTED_SETTING_TYPES },
        )
    }

    private fun validateFilters(filters: List<PluginFilterDescriptor>, field: String) {
        val filterIds = HashSet<String>(filters.size)
        filters.forEach { filter ->
            validateId(filter.id, "$field.id")
            if (!filterIds.add(filter.id)) {
                throw PluginContentValidationException("Filter ids must be unique")
            }
            validateText(filter.title, "$field.title", 256)
            validateOptions(filter.options, "$field.option")
        }
    }

    private fun validateOptions(options: List<PluginFilterOption>, field: String) {
        if (options.size > PluginContentLimits.MAX_DESCRIPTORS) {
            throw PluginContentValidationException("Filter contains too many options")
        }
        val optionIds = HashSet<String>(options.size)
        options.forEach { option ->
            validateId(option.id, "$field.id")
            if (!optionIds.add(option.id)) {
                throw PluginContentValidationException("Filter option ids must be unique")
            }
            validateText(option.title, "$field.title", 256)
        }
    }

    private fun validateContentPage(page: PluginSearchPage, pluginId: String, field: String) {
        validatePluginId(pluginId)
        if (page.items.size > PluginContentLimits.MAX_SEARCH_ITEMS) {
            throw PluginContentValidationException("Plugin returned too many $field items")
        }
        if (page.filters.size > PluginContentLimits.MAX_DESCRIPTORS) {
            throw PluginContentValidationException("Plugin returned too many $field filters")
        }
        validateFilters(page.filters, "$field.filter")
        page.filters
            .filter { it.type == "select" }
            .forEach { filter ->
                if (filter.options.isEmpty()) {
                    throw PluginContentValidationException(
                        "Select $field filters require options"
                    )
                }
            }
        val sourceIds = HashSet<String>(page.items.size)
        page.items.forEach { item ->
            validateId(item.sourceId, "$field.item.sourceId")
            if (!sourceIds.add(item.sourceId)) {
                throw PluginContentValidationException(
                    "Plugin returned duplicate $field item sourceId: ${item.sourceId}"
                )
            }
            validateText(item.title, "$field.item.title", 512)
            item.cover?.let { image -> validateImage(image, "cover") }
            validateOpaque(item.opaqueContext)
        }
        page.nextCursor?.let { validateText(it, "$field.nextCursor", 4096) }
    }

    private fun validatePluginId(pluginId: String) {
        if (!PluginIds.isValid(pluginId))
            throw PluginContentValidationException("Invalid plugin id")
    }

    private fun validateId(value: String, field: String) {
        if (value.isBlank() || value.length > 512 || value.any(Char::isISOControl)) {
            throw PluginContentValidationException("Invalid $field")
        }
    }

    private fun validateText(value: String, field: String, maxLength: Int) {
        if (value.length > maxLength || value.any(Char::isISOControl)) {
            throw PluginContentValidationException("Invalid $field")
        }
    }

    private fun validateUrl(value: String, field: String) {
        val lower = value.lowercase()
        if (!(lower.startsWith("http://") || lower.startsWith("https://")) || value.length > 8192) {
            throw PluginContentValidationException("Invalid $field")
        }
    }

    private fun validateImage(value: PageImage, field: String) {
        validateUrl(value.url, "$field.url")
        value.referer?.let { validateUrl(it, "$field.referer") }
        validateHeaders(value.headers, "$field.headers")
    }

    private fun validateHeaders(headers: Map<String, String>, field: String) {
        if (!PluginNetworkPolicy.areValidHttpHeaders(headers)) {
            throw PluginContentValidationException("$field exceeds the host limit")
        }
    }

    private fun validateOpaque(value: JsonElement?) {
        if (
            value != null &&
                value.toString().toByteArray(StandardCharsets.UTF_8).size >
                    PluginContentLimits.MAX_OPAQUE_BYTES
        ) {
            throw PluginContentValidationException("Opaque context is too large")
        }
    }

    private val SUPPORTED_ACTION_KINDS =
        setOf(
            PluginActionKind.ACTION,
            PluginActionKind.LOGIN,
            PluginActionKind.LOGOUT,
            PluginActionKind.CLEAR_SESSION,
            PluginActionKind.VERIFY_CREDENTIALS,
            PluginActionKind.FAVORITE,
        )
    private val SUPPORTED_FEED_FILTER_TYPES = setOf("select")
    private val SUPPORTED_FILTER_TYPES = setOf("text", "select", "multiSelect", "boolean")
    private val SUPPORTED_SETTING_TYPES = setOf("text", "secret", "boolean", "select", "radio")

    private val OPTION_SETTING_TYPES = setOf("select", "radio")
}

object PluginContentLimits {
    const val MAX_SEARCH_ITEMS = 200
    const val MAX_CHAPTERS = 5_000
    const val MAX_PAGES = 2_000
    const val MAX_DESCRIPTORS = 128
    const val MAX_OPAQUE_BYTES = 64 * 1024
    const val MAX_ACTION_RESULT_BYTES = 512 * 1024
}

/** Small source-aware facade used by discovery/search UI and manual diagnostics. */
class PluginCatalog(
    private val runtimeManager: PluginRuntimeManager,
    private val describeCache: PluginDescribeCache? = null,
    private val sessionRevision: (pluginId: String) -> Long = { 0L },
    private val onAuthRequired: suspend (pluginId: String, revision: Long) -> Unit = { _, _ -> },
) {
    private suspend fun call(pluginId: String, method: String, params: JsonElement): JsonElement {
        val revision = sessionRevision(pluginId)
        return try {
            runtimeManager.invoke(pluginId, method, params)
        } catch (error: PluginRpcException) {
            if (error.error.code == PluginErrorCode.AUTH_REQUIRED) {
                try {
                    onAuthRequired(pluginId, revision)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (secondary: Exception) {
                    error.addSuppressed(secondary)
                }
            }
            throw error
        }
    }

    suspend fun describe(pluginId: String): PluginDescribeResponse {
        val result = runtimeManager.describe(pluginId)
        return withContext(Dispatchers.Default) { PluginContentCodec.describe(result) }
    }

    /**
     * Returns cached [PluginDescribeResponse] for [pluginVersion] when available to avoid starting
     * idle source isolates; refreshes and updates the cache on miss or when [forceRefresh] is true.
     */
    suspend fun describeCached(
        pluginId: String,
        pluginVersion: String,
        forceRefresh: Boolean = false,
    ): PluginDescribeResponse {
        if (!forceRefresh) {
            describeCache?.get(pluginId, pluginVersion)?.let { return it }
        }
        val response = describe(pluginId)
        describeCache?.put(pluginId, pluginVersion, response)
        return response
    }

    /** Best-effort session confirmation; plugins without the method answer with an RPC error. */
    suspend fun checkSession(pluginId: String): PluginSessionCheck {
        val result = runtimeManager.checkSession(pluginId)
        return withContext(Dispatchers.Default) { PluginContentCodec.sessionCheck(result) }
    }

    /**
     * Searches distinct requested plugins, or all usable plugins when [pluginIds] is null.
     * Bounds the result limit and returns per-plugin failures while propagating cancellation.
     */
    suspend fun search(
        request: PluginSearchRequest,
        pluginIds: List<String>? = null,
    ): List<PluginSearchResult> = request.run {
        require(query.length <= 512) { "Search query is too long" }
        val boundedLimit = limit.coerceIn(1, PluginContentLimits.MAX_SEARCH_ITEMS)
        val selectedPluginIds =
            pluginIds
                ?: withContext(Dispatchers.IO) {
                    runtimeManager
                        .installedPlugins()
                        .filter { it.isUsable }
                        .map { it.state.pluginId }
                }
        coroutineScope {
            selectedPluginIds
                .distinct()
                .map { pluginId ->
                    async {
                        try {
                            val params = copy(limit = boundedLimit)
                            val result =
                                call(
                                    pluginId,
                                    "search",
                                    PluginContentCodec.encode(params),
                                )
                            PluginSearchResult(
                                pluginId,
                                withContext(Dispatchers.Default) {
                                    PluginContentCodec.searchPage(result, pluginId)
                                },
                            )
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            val rpcError =
                                if (error is PluginRpcException) error.error
                                else
                                    PluginRpcError(
                                        PluginErrorCode.PLUGIN_PROTOCOL,
                                        error.message ?: "Search failed",
                                    )
                            PluginSearchResult(pluginId, error = rpcError)
                        }
                    }
                }
                .awaitAll()
        }
    }

    suspend fun browse(pluginId: String, request: PluginBrowseRequest): PluginSearchPage =
        request.run {
            require(
                feedId.isNotBlank() && feedId.length <= 512 && feedId.none(Char::isISOControl)
            ) {
                "Invalid feed id"
            }
            require(cursor == null || cursor.length <= 4096 && cursor.none(Char::isISOControl)) {
                "Invalid browse cursor"
            }
            require(filters.size <= PluginContentLimits.MAX_DESCRIPTORS) {
                "Too many browse filters"
            }
            require(
                filters.all { (key, value) ->
                    key.isNotBlank() &&
                        key.length <= 512 &&
                        key.none(Char::isISOControl) &&
                        value.length <= 4096 &&
                        value.none(Char::isISOControl)
                }
            ) {
                "Invalid browse filters"
            }
            val params = copy(limit = limit.coerceIn(1, PluginContentLimits.MAX_SEARCH_ITEMS))
            val result =
                call(pluginId, "browse", PluginContentCodec.encode(params))
            withContext(Dispatchers.Default) { PluginContentCodec.browsePage(result, pluginId) }
        }

    suspend fun detail(pluginId: String, request: PluginDetailRequest): ComicDetail {
        val result = call(pluginId, "detail", PluginContentCodec.encode(request))
        val detail =
            withContext(Dispatchers.Default) { PluginContentCodec.detail(result, pluginId) }
        if (detail.sourceId != request.sourceId) {
            throw PluginContentValidationException("Detail sourceId does not match the request")
        }
        return detail
    }

    suspend fun chapters(pluginId: String, request: PluginChapterRequest): PluginChaptersResponse {
        val result = call(pluginId, "chapters", PluginContentCodec.encode(request))
        val chapters =
            withContext(Dispatchers.Default) { PluginContentCodec.chapters(result, pluginId) }
        if (chapters.sourceId != request.sourceId) {
            throw PluginContentValidationException("Chapters sourceId does not match the request")
        }
        return chapters
    }

    suspend fun pages(pluginId: String, request: PluginPagesRequest): PluginPagesResponse {
        val result = call(pluginId, "pages", PluginContentCodec.encode(request))
        val pages =
            withContext(Dispatchers.Default) {
                PluginContentCodec.pages(result, pluginId).bindLegacyPageOrdinals(pluginId)
            }
        if (pages.sourceId != request.sourceId || pages.chapterId != request.chapterId) {
            throw PluginContentValidationException("Pages identity does not match the request")
        }
        return pages
    }

    suspend fun invokeAction(pluginId: String, request: PluginActionRequest): JsonElement =
        PluginContentCodec.actionResult(
            call(pluginId, "invokeAction", PluginContentCodec.encode(request))
        )

    suspend fun actionOptions(
        pluginId: String,
        request: PluginActionRequest,
    ): PluginActionOptions {
        val result =
            call(pluginId, "actionOptions", PluginContentCodec.encode(request))
        return withContext(Dispatchers.Default) { PluginContentCodec.actionOptions(result) }
    }
}

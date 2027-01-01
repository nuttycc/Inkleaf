package com.exio.inkleaf.ui

import com.exio.inkleaf.plugin.InstalledPlugin
import com.exio.inkleaf.plugin.PluginCapabilities
import com.exio.inkleaf.plugin.PluginEntryState
import com.exio.inkleaf.plugin.PluginHealth
import com.exio.inkleaf.plugin.PluginRepoEntry
import com.exio.inkleaf.plugin.PluginRepoIndex
import com.exio.inkleaf.plugin.PluginUpdatePlanner
import com.exio.inkleaf.plugin.hasOnlyIncompatiblePackages

/** The v1 index does not have a purpose flag. Search-only sources are normal reading sources. */
internal const val FIXTURE_SOURCE_ID = "io.inkleaf.fixture"

/** Login capability alone says nothing about whether an account is required. */
internal val PluginRepoEntry.usageCondition: String?
    get() = when {
        id == FIXTURE_SOURCE_ID -> null
        id == "io.inkleaf.source.picacg" && PluginCapabilities.LOGIN in capabilities -> "使用前需登录"
        PluginCapabilities.SEARCH in capabilities && PluginCapabilities.BROWSE !in capabilities -> "仅支持搜索"
        else -> null
    }

/** The install action offered alongside an existing source's detail entry. */
enum class SourceRowAction {
    /** Nothing installed for this id: the button installs it from the repository. */
    Install,

    /** The catalog describes a package incompatible with this host. */
    Inspect,

    /** The package is present, but activation did not complete. */
    Reinstall,

    /** Installed, and the repository advertises a strictly newer version. */
    Update,

    /** A newer compatible package is present but the previous version is still active. */
    RetryUpdate,

    /** Installed: the row opens the source's detail screen. */
    Manage,
}

/** Installed sources always open details; the trailing action may also change the package. */
data class SourceLifecycleRow(
    val pluginId: String,
    val name: String,
    val action: SourceRowAction,
    val statusText: String?,
    val activeVersion: String?,
    val entry: PluginRepoEntry?,
) {
    val installed: Boolean get() = action != SourceRowAction.Install && action != SourceRowAction.Inspect
}

/**
 * Turns a repository index and the installed set into rows. Which of the two the list shows is a
 * decision per screen — the source list is about the device, the repository screen is about the
 * index — but a plugin id means the same thing in both, so the join and the wording live here.
 */
object SourceLifecycleRows {

    /** Sources on the device, annotated with what the cached index says about them. */
    fun installedRows(
        index: PluginRepoIndex?,
        installed: List<InstalledPlugin>,
    ): List<SourceLifecycleRow> {
        // Keep the device list in the same order when a refresh or an address change completes.
        val byId = index?.plugins.orEmpty().associateBy { it.id }
        return installed.map { row(it, byId[it.state.pluginId]) }
    }

    /** Everything the index advertises, marked with local state. */
    fun catalogRows(
        index: PluginRepoIndex?,
        installed: List<InstalledPlugin>,
    ): List<SourceLifecycleRow> {
        val byId = installed.associateBy { it.state.pluginId }
        return index?.plugins.orEmpty().map { entry -> row(byId[entry.id], entry) }
    }

    private fun row(plugin: InstalledPlugin?, entry: PluginRepoEntry?): SourceLifecycleRow {
        val entryState = entry?.let { PluginUpdatePlanner.state(it, plugin) }
        val retryUpdate = plugin != null && entry != null && entryState == PluginEntryState.UpToDate &&
            PluginUpdatePlanner.canRetryUpdate(entry, plugin)
        return SourceLifecycleRow(
            pluginId = plugin?.state?.pluginId ?: entry!!.id,
            name = plugin?.manifest?.name ?: entry?.name ?: plugin?.state?.pluginId.orEmpty(),
            action =
                when {
                    plugin == null && entryState == PluginEntryState.Incompatible -> SourceRowAction.Inspect
                    plugin == null -> SourceRowAction.Install
                    entryState == PluginEntryState.Incompatible || entryState == PluginEntryState.VersionConflict ->
                        SourceRowAction.Manage
                    plugin.state.activeVersion == null && entry != null -> SourceRowAction.Reinstall
                    retryUpdate -> SourceRowAction.RetryUpdate
                    entryState is PluginEntryState.UpdateAvailable -> SourceRowAction.Update
                    else -> SourceRowAction.Manage
                },
            statusText = statusText(plugin, entryState, entry, retryUpdate),
            activeVersion = plugin?.state?.activeVersion,
            entry = entry,
        )
    }

    private fun statusText(
        plugin: InstalledPlugin?,
        entryState: PluginEntryState?,
        entry: PluginRepoEntry?,
        retryUpdate: Boolean,
    ): String? {
        if (plugin == null) {
            return if (entryState == PluginEntryState.Incompatible) "与当前 Inkleaf 不兼容" else entry?.usageCondition
        }
        val state = plugin.state
        val current = state.activeVersion?.let { "当前 v$it" } ?: "未激活"
        val lifecycle =
            when {
                entryState == PluginEntryState.VersionConflict -> "$current · 同版本安装包冲突，请换用新版"
                entryState == PluginEntryState.Incompatible -> "$current · 仓库版本不兼容，请换用兼容版本"
                state.hasOnlyIncompatiblePackages && entry == null -> "未激活 · 请导入兼容版本"
                retryUpdate && entry != null ->
                    "当前 v${state.activeVersion} · v${entry.version} 未激活"
                entryState is PluginEntryState.UpdateAvailable ->
                    "当前 v${entryState.installedVersion} · 仓库 v${entryState.repositoryVersion}"
                state.activeVersion == null ->
                    if (entry != null && state.versions.none { it.version == entry.version }) {
                        "未激活 · 仓库 v${entry.version}"
                    } else "已安装，未激活"
                else -> "已安装 · v${state.activeVersion}"
            }
        val condition =
            when (state.health) {
                PluginHealth.STORAGE_CORRUPT -> "状态损坏"
                PluginHealth.RUNTIME_UNHEALTHY -> "运行异常"
                PluginHealth.HEALTHY -> null
            }
        return if (condition == null) lifecycle else "$lifecycle · $condition"
    }
}

package com.exio.inkleaf.ui

import com.exio.inkleaf.plugin.InstalledPlugin
import com.exio.inkleaf.plugin.PluginEntryState
import com.exio.inkleaf.plugin.PluginHealth
import com.exio.inkleaf.plugin.PluginRepoEntry
import com.exio.inkleaf.plugin.PluginRepoIndex
import com.exio.inkleaf.plugin.PluginUpdatePlanner
import com.exio.inkleaf.plugin.hasOnlyIncompatiblePackages
import com.exio.inkleaf.plugin.isUsable

/** The install action offered alongside an existing source's detail entry. */
enum class SourceRowAction {
    /** Nothing installed for this id: the button installs it from the repository. */
    Install,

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
    val statusText: String,
    val description: String?,
    val activeVersion: String?,
    val entry: PluginRepoEntry?,
)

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
        val entries = index?.plugins.orEmpty()
        val advertisedIds = entries.mapTo(hashSetOf()) { it.id }
        val unlisted = installed.filterNot { it.state.pluginId in advertisedIds }
        val fromIndex =
            entries.filter { entry -> installed.any { it.state.pluginId == entry.id } }.map { entry ->
                val plugin = installed.first { it.state.pluginId == entry.id }
                row(plugin, entry)
            }
        return unlisted.map { row(it, entry = null) } + fromIndex
    }

    /** Everything the index advertises, marked with local state. */
    fun catalogRows(
        index: PluginRepoIndex?,
        installed: List<InstalledPlugin>,
    ): List<SourceLifecycleRow> {
        val byId = installed.associateBy { it.state.pluginId }
        return index?.plugins.orEmpty().map { entry -> row(byId[entry.id], entry) }
    }

    /** Counts the sources browsing can actually offer, matching the discover screen's filter. */
    fun usableCount(installed: List<InstalledPlugin>): Int = installed.count { it.isUsable }

    private fun row(plugin: InstalledPlugin?, entry: PluginRepoEntry?): SourceLifecycleRow {
        val entryState = if (plugin != null && entry != null) PluginUpdatePlanner.state(entry, plugin) else null
        val retryUpdate = plugin != null && entry != null && entryState == PluginEntryState.UpToDate &&
            PluginUpdatePlanner.canRetryUpdate(entry, plugin)
        return SourceLifecycleRow(
            pluginId = plugin?.state?.pluginId ?: entry!!.id,
            name = plugin?.manifest?.name ?: entry?.name ?: plugin?.state?.pluginId.orEmpty(),
            action =
                when {
                    plugin == null -> SourceRowAction.Install
                    entryState == PluginEntryState.Incompatible || entryState == PluginEntryState.VersionConflict ->
                        SourceRowAction.Manage
                    plugin.state.activeVersion == null && entry != null -> SourceRowAction.Reinstall
                    retryUpdate -> SourceRowAction.RetryUpdate
                    entryState is PluginEntryState.UpdateAvailable -> SourceRowAction.Update
                    else -> SourceRowAction.Manage
                },
            statusText = statusText(plugin, entryState, entry, retryUpdate),
            description = plugin?.manifest?.description ?: entry?.description,
            activeVersion = plugin?.state?.activeVersion,
            entry = entry,
        )
    }

    private fun statusText(
        plugin: InstalledPlugin?,
        entryState: PluginEntryState?,
        entry: PluginRepoEntry?,
        retryUpdate: Boolean,
    ): String {
        if (plugin == null) {
            return entry?.let { "未安装 · v${it.version}" } ?: "未安装"
        }
        val state = plugin.state
        val current = state.activeVersion?.let { "当前 v$it" } ?: "未激活"
        val lifecycle =
            when {
                entryState == PluginEntryState.VersionConflict -> "$current · 同版本安装包冲突，请换用新版"
                entryState == PluginEntryState.Incompatible -> "$current · 仓库版本不兼容"
                state.hasOnlyIncompatiblePackages && entry == null -> "未激活 · 请导入兼容版本"
                retryUpdate && entry != null ->
                    "当前 v${state.activeVersion} · v${entry.version} 未激活"
                entryState is PluginEntryState.UpdateAvailable ->
                    "有更新 · 当前 v${entryState.installedVersion}，仓库 v${entryState.repositoryVersion}"
                state.activeVersion == null ->
                    entry?.let { "已安装，未激活 · 仓库 v${it.version}" } ?: "已安装，未激活"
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

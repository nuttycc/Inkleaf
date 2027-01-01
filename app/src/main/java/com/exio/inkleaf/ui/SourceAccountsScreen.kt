package com.exio.inkleaf.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.exio.inkleaf.InkleafApplication
import com.exio.inkleaf.plugin.FavoritePreferences
import com.exio.inkleaf.plugin.PluginActionKind
import com.exio.inkleaf.plugin.PluginActionScope
import com.exio.inkleaf.plugin.PluginDescribeResponse
import com.exio.inkleaf.plugin.PluginSessionState
import com.exio.inkleaf.plugin.actionsInScope
import com.exio.inkleaf.plugin.isUsable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class AccountSource(
    val id: String,
    val name: String,
    val description: PluginDescribeResponse,
)

private data class AccountSourceLoadResult(
    val sources: List<AccountSource>,
    val hasInstalledSources: Boolean,
    val hasUsableSources: Boolean,
    val failures: Int,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceAccountsScreen(
    sourceRevision: Int,
    onBack: () -> Unit,
    onOpenSources: () -> Unit,
    onAccount: (String) -> Unit,
    onFavorites: (String) -> Unit,
) {
    val app = LocalContext.current.applicationContext as InkleafApplication
    val messages = remember { SnackbarHostState() }
    var sources by remember { mutableStateOf(emptyList<AccountSource>()) }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableStateOf(0) }
    var hasInstalledSources by remember { mutableStateOf(false) }
    var hasUsableSources by remember { mutableStateOf(false) }
    var failedSources by remember { mutableStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose {}
    }
    LaunchedEffect(refresh, sourceRevision) {
        loading = true
        var failures = 0
        try {
            val result =
                withContext(Dispatchers.IO) {
                    val installed = app.pluginManager.installed()
                    val usable = installed.filter { it.isUsable }
                    val accountSources =
                        usable.mapNotNull { plugin ->
                            val id = plugin.state.pluginId
                            try {
                                val description =
                                    app.pluginCatalog.describeCached(
                                        id,
                                        plugin.state.activeVersion ?: return@mapNotNull null,
                                    )
                                if (
                                    description.actions.none {
                                        it.isAccountAction() || it.kind == PluginActionKind.FAVORITE
                                    } && description.feeds.none { it.id == "favorites" }
                                )
                                    return@mapNotNull null
                                AccountSource(id, plugin.manifest?.name ?: id, description)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                failures++
                                null
                            }
                        }
                    AccountSourceLoadResult(
                        sources = accountSources,
                        hasInstalledSources = installed.isNotEmpty(),
                        hasUsableSources = usable.isNotEmpty(),
                        failures = failures,
                    )
                }
            sources = result.sources
            hasInstalledSources = result.hasInstalledSources
            hasUsableSources = result.hasUsableSources
            failures = result.failures
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failures++
        } finally {
            loading = false
            failedSources = failures
        }
        if (failures > 0 && sources.isNotEmpty()) {
            val result =
                messages.showSnackbar("部分漫画源暂时无法读取，请稍后刷新", actionLabel = "重试")
            if (result == SnackbarResult.ActionPerformed) refresh++
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("漫画源账号") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                },
                actions = { TextButton(onClick = { refresh++ }, enabled = !loading) { Text("刷新") } },
            )
        },
        snackbarHost = { SnackbarHost(messages) },
    ) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!loading && sources.isEmpty()) {
                when {
                    failedSources > 0 ->
                        InkleafActionListItem(
                            "重新读取漫画源账号",
                            { refresh++ },
                            supporting = "暂时无法读取漫画源信息，请稍后重试。",
                            enabled = !loading,
                        )
                    !hasUsableSources ->
                        InkleafActionListItem(
                            if (hasInstalledSources) "查看漫画源" else "添加漫画源",
                            onOpenSources,
                            supporting = if (hasInstalledSources) "已安装的漫画源暂不可用，请检查激活状态。"
                                else "添加支持登录或收藏的漫画源后，可在这里管理账号。",
                            trailingContent = { ForwardIcon() },
                        )
                    else ->
                        InkleafInfoListItem(
                            "暂无可管理的账号",
                            supporting = "支持登录或收藏的漫画源会显示在这里。无需登录也能加入书架。",
                        )
                }
            }
            sources.forEach { source ->
                key(source.id) {
                    val id = source.id
                    val session by
                        remember(id) { app.sourceSessionHint.observe(id) }
                            .collectAsStateWithLifecycle(PluginSessionState())
                    LaunchedEffect(id, refresh) { app.sourceSessionHint.reconcile(id) }
                    InkleafActionListItem(
                        source.name,
                        { onAccount(id) },
                        supporting = accountStatusText(session),
                        trailingContent = { ForwardIcon() },
                    )
                    if (session.signedIn) {
                        if (
                            source.description.actionsInScope(PluginActionScope.COMIC).any {
                                it.enabled &&
                                    !it.destructive &&
                                    it.kind == PluginActionKind.FAVORITE
                            }
                        ) {
                            key(session) { LinkPreference(app, id, session, refresh, messages) }
                        }
                        if (source.description.feeds.any { it.id == "favorites" }) {
                            InkleafActionListItem(
                                "网站收藏",
                                { onFavorites(id) },
                                supporting = "浏览收藏夹、批量加入书架或自动导入新增漫画",
                                trailingContent = { ForwardIcon() },
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                }
            }
        }
    }
}

@Composable
private fun LinkPreference(
    app: InkleafApplication,
    id: String,
    session: PluginSessionState,
    refresh: Int,
    messages: SnackbarHostState,
) {
    if (session.account == null) {
        InkleafInfoListItem("单次收藏", supporting = "网站未提供账号名称，每次加入书架时单独选择。")
        return
    }
    val scope = rememberCoroutineScope()
    var preferences by remember { mutableStateOf<FavoritePreferences?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        try {
            preferences = app.websiteFavorites.preferences(id, session)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            messages.showSnackbar("无法读取收藏偏好")
        }
    }
    val current = preferences ?: return
    InkleafInfoListItem(
        "加入书架时同时收藏到网站",
        supporting =
            when (current.linked) {
                null -> "加入书架时询问"
                false -> "仅加入本机书架"
                true -> current.defaultFolder?.let { "默认收藏夹：${it.title}" } ?: "需要选择收藏夹时会询问"
            },
        trailingContent = {
            Switch(
                checked = current.linked == true,
                enabled = !busy,
                onCheckedChange = { enabled ->
                    busy = true
                    scope.launch {
                        try {
                            app.websiteFavorites.edit(id, session) { it.copy(linked = enabled) }
                            preferences = app.websiteFavorites.preferences(id, session)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            messages.showSnackbar("未能保存收藏偏好")
                        } finally {
                            busy = false
                        }
                    }
                },
            )
        },
    )
}

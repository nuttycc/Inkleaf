package com.exio.inkleaf

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.composables.icons.materialsymbols.outlined.R as MaterialSymbolsOutlinedR
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.exio.inkleaf.ui.ComicImportDialog
import com.exio.inkleaf.ui.ComicImportViewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.exio.inkleaf.data.ThemeSettings
import com.exio.inkleaf.data.ThemeSettingsRepository
import com.exio.inkleaf.plugin.PluginContentCodec
import com.exio.inkleaf.ui.AlbumEditorScreen
import com.exio.inkleaf.ui.FavoriteViewerScreen
import com.exio.inkleaf.ui.HistoryScreen
import com.exio.inkleaf.ui.ImportFromFileScreen
import com.exio.inkleaf.ui.ImportFromUrlScreen
import com.exio.inkleaf.ui.OnlineComicScreen
import com.exio.inkleaf.ui.OnlineReaderScreen
import com.exio.inkleaf.ui.OnlineReaderTarget
import com.exio.inkleaf.ui.PluginDiscoverScreen
import com.exio.inkleaf.ui.PluginRepoState
import com.exio.inkleaf.ui.ReaderScreen
import com.exio.inkleaf.ui.SavedScreen
import com.exio.inkleaf.ui.SettingsScreen
import com.exio.inkleaf.ui.ShelfScreen
import com.exio.inkleaf.ui.SourceDetailScreen
import com.exio.inkleaf.ui.SourceAccountsScreen
import com.exio.inkleaf.ui.WebsiteFavoritesScreen
import com.exio.inkleaf.ui.SourceListMode
import com.exio.inkleaf.ui.SourceListScreen
import com.exio.inkleaf.ui.ThemeSettingsScreen
import com.exio.inkleaf.ui.theme.InkleafTheme
import com.exio.inkleaf.ui.toRouteSeed
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import timber.log.Timber

/** 类型安全路由：路由就是普通数据类（类比 react-router 的 path + params， 但参数有编译期类型保障）。@Serializable 让编译器生成参数的编解码器。 */
@Serializable data object ShellRoute

@Serializable data object ShelfRoute

@Serializable
data class ReaderRoute(
    val comicId: Long,
    val initialPage: Int? = null,
    val initialPageIdentity: String? = null,
)

@Serializable data class ComicPreviewRoute(val uri: String, val previewId: Long = 0)

@Serializable data class AlbumEditorRoute(val comicId: Long? = null)

@Serializable data object HistoryRoute

@Serializable data object FavoritesRoute

@Serializable data class FavoriteViewerRoute(val favoriteId: Long)

@Serializable data object SettingsRoute

@Serializable data object ThemeSettingsRoute

@Serializable data object PluginDiscoverRoute

@Serializable data object SourcesRoute

@Serializable data class SourceDetailRoute(val pluginId: String, val openAccount: Boolean = false)

@Serializable data object SourceAccountsRoute

@Serializable data class WebsiteFavoritesRoute(val pluginId: String)

@Serializable data object PluginRepoRoute

@Serializable data object ImportFromUrlRoute

@Serializable data object ImportFromFileRoute

@Serializable
data class OnlineComicRoute(
    val pluginId: String,
    val sourceId: String,
    val opaqueContextJson: String? = null,
    val summaryJson: String? = null,
)

@Serializable
data class OnlineReaderRoute(
    val pluginId: String,
    val sourceId: String,
    val chapterId: String,
    val chapterRevision: String? = null,
    val opaqueContextJson: String? = null,
    val initialPageId: String? = null,
    val initialPageIndex: Int? = null,
)

private fun OnlineReaderTarget.toRoute(): OnlineReaderRoute =
    OnlineReaderRoute(
        pluginId = pluginId,
        sourceId = sourceId,
        chapterId = chapterId,
        chapterRevision = chapterRevision,
        opaqueContextJson = opaqueContextJson,
        initialPageId = initialPageId,
        initialPageIndex = initialPageIndex,
    )

/** 外层壳↔二级：全宽滑动的运动量大，350~450ms 区间体感比较合适 */
private const val NAV_TRANSITION_MS = 400

/** Tab↔Tab：同时交叉淡化，短于外层，避免和外层滑推抢同一套运动语言 */
private const val TAB_TRANSITION_MS = 200
private const val FAVORITES_RESULT_MESSAGE_KEY = "favorites_result_message"

private enum class TopLevelDestination {
    SHELF,
    HISTORY,
    FAVORITES,
    DISCOVER,
}

private data class ExternalOpenRequest(val id: Long, val uris: List<Uri>)

/** M3 emphasized 缓动：起步快、减速段长，比默认 FastOutSlowIn 的收尾 更舒展——同样时长下动画"可见的部分"更多，不会显得一闪而过 */
private val NavEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

private fun <T> navSpec() = tween<T>(NAV_TRANSITION_MS, easing = NavEasing)

private fun <T> tabNavSpec() = tween<T>(TAB_TRANSITION_MS)

private fun <T : Any> NavHostController.navigateTopLevel(route: T) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
private fun InkleafBottomBar(
    selectedDestination: TopLevelDestination,
    onOpenShelf: () -> Unit,
    onOpenHistory: () -> Unit,
    onSelectFavorites: () -> Unit,
    onOpenDiscover: () -> Unit,
) {
    val shelfSelected = selectedDestination == TopLevelDestination.SHELF
    val historySelected = selectedDestination == TopLevelDestination.HISTORY
    val favoritesSelected = selectedDestination == TopLevelDestination.FAVORITES
    val discoverSelected = selectedDestination == TopLevelDestination.DISCOVER

    Box(
        modifier =
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompactBottomBarItem(
                selected = shelfSelected,
                onClick = {
                    if (!shelfSelected) onOpenShelf()
                },
            ) { tint ->
                Icon(
                    Icons.Filled.Home,
                    contentDescription = "书架",
                    tint = tint,
                )
            }
            CompactBottomBarItem(
                selected = historySelected,
                onClick = {
                    if (!historySelected) onOpenHistory()
                },
            ) { tint ->
                Icon(
                    painter = painterResource(R.drawable.ic_history),
                    contentDescription = "历史",
                    tint = tint,
                )
            }
            CompactBottomBarItem(
                selected = favoritesSelected,
                onClick = {
                    if (!favoritesSelected) onSelectFavorites()
                },
            ) { tint ->
                Icon(
                    painter =
                        painterResource(
                            if (favoritesSelected) {
                                R.drawable.ic_favorite
                            } else {
                                R.drawable.ic_favorite_border
                            }
                        ),
                    contentDescription = "已保存",
                    tint = tint,
                )
            }
            CompactBottomBarItem(
                selected = discoverSelected,
                onClick = {
                    if (!discoverSelected) onOpenDiscover()
                },
            ) { tint ->
                Icon(
                    painter =
                        painterResource(
                            MaterialSymbolsOutlinedR.drawable.materialsymbols_ic_extension_outlined
                        ),
                    contentDescription = "发现",
                    tint = tint,
                )
            }
        }
    }
}

@Composable
private fun TopLevelScaffold(
    selectedDestination: TopLevelDestination,
    onOpenShelf: () -> Unit,
    onOpenHistory: () -> Unit,
    onSelectFavorites: () -> Unit,
    onOpenDiscover: () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            InkleafBottomBar(
                selectedDestination = selectedDestination,
                onOpenShelf = onOpenShelf,
                onOpenHistory = onOpenHistory,
                onSelectFavorites = onSelectFavorites,
                onOpenDiscover = onOpenDiscover,
            )
        },
        content = content,
    )
}

@Composable
private fun RowScope.CompactBottomBarItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: @Composable (Color) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
    val indicatorColor = if (selected) colors.secondaryContainer else Color.Transparent

    Box(
        modifier =
            Modifier.weight(1f)
                .height(48.dp)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.Tab,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier.size(width = 56.dp, height = 32.dp)
                    .clip(CircleShape)
                    .background(indicatorColor),
            contentAlignment = Alignment.Center,
        ) {
            icon(tint)
        }
    }
}

@Composable
private fun RowScope.CompactBottomBarPlaceholder(iconRes: Int) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f)

    Box(
        modifier = Modifier.weight(1f).height(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
        )
    }
}

class MainActivity : AppCompatActivity() {
    private var externalOpenSequence = 0L
    private var externalOpenRequests by mutableStateOf(emptyList<ExternalOpenRequest>())

    // During preview → saved book both readers are composed. Only the foreground route owns
    // the system bar policy; the outgoing reader must not restore bars over the new page.
    @Composable
    private fun SystemBars(navController: NavHostController) {
        val entry by navController.currentBackStackEntryAsState()
        val destination = entry?.destination ?: return
        val reading =
            destination.hasRoute<ReaderRoute>() || destination.hasRoute<ComicPreviewRoute>() ||
                destination.hasRoute<OnlineReaderRoute>()
        val previewingTheme = destination.hasRoute<ThemeSettingsRoute>()
        val useDarkIcons = !isSystemInDarkTheme() && !reading && !destination.hasRoute<FavoriteViewerRoute>()
        SideEffect {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            // The theme editor owns icon contrast while its preview differs from the Activity.
            if (!previewingTheme) {
                controller.isAppearanceLightStatusBars = useDarkIcons
                controller.isAppearanceLightNavigationBars = useDarkIcons
            }
            controller.systemBarsBehavior =
                if (reading) WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                else WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            if (!reading) controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须在 super.onCreate 之前调用：它要接管系统启动画面（API 31+）
        // 或自己换主题（低版本），晚了启动画面就脱离控制了
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        externalOpenSequence = savedInstanceState?.getLong(STATE_EXTERNAL_OPEN_SEQUENCE) ?: 0L
        if (savedInstanceState == null) {
            queueExternalOpen(intent)
        } else {
            val first = savedInstanceState.getLong(STATE_FIRST_EXTERNAL_OPEN)
            if (first > 0) {
                externalOpenRequests = (first..externalOpenSequence).mapNotNull { id ->
                    savedInstanceState.getStringArrayList("$STATE_EXTERNAL_OPEN_URI:$id")?.let { uris ->
                        ExternalOpenRequest(id, uris.map(Uri::parse))
                    }
                }
            }
        }

        val themeRepo = ThemeSettingsRepository(this)
        // 异步读用户主题，启动画面保持到读取完成（null = 还没读到）。
        // 之前这里是 runBlocking 阻塞主线程换"首帧即用户主题"；现在启动
        // 画面盖住了首帧之前的空窗，同样不闪默认色，但主线程零阻塞
        var initialTheme by mutableStateOf<ThemeSettings?>(null)
        lifecycleScope.launch {
            val loadedTheme =
                try {
                    withTimeout(THEME_LOAD_TIMEOUT_MS.milliseconds) { themeRepo.settings.first() }
                } catch (error: TimeoutCancellationException) {
                    Timber.e(error, "Timed out while loading theme settings")
                    ThemeSettings()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.e(error, "Failed to load theme settings")
                    ThemeSettings()
                }
            val awaitingRecreation =
                ThemeNightModeController.synchronizeStartup(
                    activity = this@MainActivity,
                    darkMode = loadedTheme.darkMode,
                )
            if (!awaitingRecreation) {
                initialTheme = loadedTheme
            }
        }

        splashScreen.setKeepOnScreenCondition { initialTheme == null }

        setContent {
            // 主题没读到前不组合内容：此时启动画面还在屏上，用户看不到空窗
            // Freeze theme settings for this Activity instance. A committed theme is only observed
            // by the recreated Activity, so components never animate from an old global scheme.
            val themeSettings = initialTheme ?: return@setContent

            InkleafTheme(settings = themeSettings) {
                // 外层：壳 ↔ 二级；内层 Tab NavController 建在 Shell 目的地里
                val outerNavController = rememberNavController()
                SystemBars(outerNavController)
                val imports: ComicImportViewModel = viewModel()
                val sourceRepo: PluginRepoState = viewModel()
                ComicImportDialog(imports)
                // Navigate from the current composition, even if the Activity changed mid-copy.
                val savedComic = imports.pendingOpenId
                val pendingExternalOpen = externalOpenRequests.firstOrNull()
                val busy = imports.files.isNotEmpty()
                LaunchedEffect(savedComic, pendingExternalOpen, busy) {
                    if (savedComic != null) {
                        outerNavController.navigate(ReaderRoute(savedComic))
                        imports.opened(savedComic)
                        return@LaunchedEffect
                    }
                    if (busy) return@LaunchedEffect
                    val request = pendingExternalOpen ?: return@LaunchedEffect
                    if (request.uris.size == 1) {
                        outerNavController.navigate(
                            ComicPreviewRoute(request.uris.single().toString(), -request.id)
                        )
                    } else {
                        imports.offer(request.uris, canLink = false)
                    }
                    externalOpenRequests = externalOpenRequests.drop(1)
                }

                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(modifier = Modifier.fillMaxSize()) {
                    // 外层转场：全宽水平推入——前进时新页从右侧整页滑入，
                    // 旧页同步整页滑出；返回相反。刻意不加 fade。
                    // 底栏在壳内、内层 Tab NavHost 外，Tab 切换时不参与此外层动画；
                    // 进二级时整壳（含底栏）一起滑走。
                    NavHost(
                        navController = outerNavController,
                        startDestination = ShellRoute,
                        modifier = Modifier.fillMaxSize(),
                        enterTransition = {
                            slideIntoContainer(SlideDirection.Start, navSpec())
                        },
                        exitTransition = {
                            slideOutOfContainer(SlideDirection.Start, navSpec())
                        },
                        popEnterTransition = {
                            slideIntoContainer(SlideDirection.End, navSpec())
                        },
                        popExitTransition = {
                            slideOutOfContainer(SlideDirection.End, navSpec())
                        },
                    ) {
                        composable<ShellRoute> { shellEntry ->
                            val innerNavController = rememberNavController()
                            val innerBackStackEntry by
                                innerNavController.currentBackStackEntryAsState()
                            val innerDestination = innerBackStackEntry?.destination
                            val selectedDestination =
                                when {
                                    innerDestination?.hasRoute<HistoryRoute>() == true ->
                                        TopLevelDestination.HISTORY
                                    innerDestination?.hasRoute<FavoritesRoute>() == true ->
                                        TopLevelDestination.FAVORITES
                                    innerDestination?.hasRoute<PluginDiscoverRoute>() == true ->
                                        TopLevelDestination.DISCOVER
                                    else -> TopLevelDestination.SHELF
                                }
                            // 收藏查看结果写在外层 Shell entry 上，再桥进内层已保存页
                            val viewerMessage by
                                shellEntry.savedStateHandle
                                    .getStateFlow<String?>(FAVORITES_RESULT_MESSAGE_KEY, null)
                                    .collectAsStateWithLifecycle()

                            TopLevelScaffold(
                                selectedDestination = selectedDestination,
                                onOpenShelf = {
                                    innerNavController.navigateTopLevel(ShelfRoute)
                                },
                                onOpenHistory = {
                                    innerNavController.navigateTopLevel(HistoryRoute)
                                },
                                onSelectFavorites = {
                                    innerNavController.navigateTopLevel(FavoritesRoute)
                                },
                                onOpenDiscover = {
                                    innerNavController.navigateTopLevel(PluginDiscoverRoute)
                                },
                            ) { topLevelPadding ->
                                NavHost(
                                    navController = innerNavController,
                                    startDestination = ShelfRoute,
                                    modifier =
                                        Modifier.fillMaxSize()
                                            .padding(topLevelPadding)
                                            .consumeWindowInsets(topLevelPadding)
                                            .imePadding(),
                                    enterTransition = { fadeIn(tabNavSpec()) },
                                    exitTransition = { fadeOut(tabNavSpec()) },
                                    popEnterTransition = { fadeIn(tabNavSpec()) },
                                    popExitTransition = { fadeOut(tabNavSpec()) },
                                ) {
                                    composable<ShelfRoute> {
                                        ShelfScreen(
                                            onPickFiles = imports::offer,
                                            onOpenComic = { id, identity ->
                                                outerNavController.navigate(
                                                    ReaderRoute(id, initialPageIdentity = identity)
                                                )
                                            },
                                            onReadOnline = { outerNavController.navigate(it.toRoute()) },
                                            onOpenOnlineComic = { record ->
                                                outerNavController.navigate(
                                                    OnlineComicRoute(
                                                        pluginId = record.key.pluginId,
                                                        sourceId = record.key.sourceId,
                                                        opaqueContextJson =
                                                            record.detail?.opaqueContext?.toString(),
                                                    )
                                                )
                                            },
                                            onCreateAlbum = {
                                                outerNavController.navigate(AlbumEditorRoute())
                                            },
                                            onEditAlbum = { id ->
                                                outerNavController.navigate(AlbumEditorRoute(id))
                                            },
                                            onOpenSettings = {
                                                outerNavController.navigate(SettingsRoute)
                                            },
                                        )
                                    }
                                    composable<HistoryRoute> {
                                        HistoryScreen(
                                            onOpenSession = { comicId, page ->
                                                outerNavController.navigate(
                                                    ReaderRoute(comicId, page)
                                                )
                                            },
                                            onOpenOnlineComic = { outerNavController.navigate(it.toRoute()) },
                                        )
                                    }
                                    composable<FavoritesRoute> {
                                        SavedScreen(
                                            onOpenBookmark = { comicId, globalPage ->
                                                outerNavController.navigate(
                                                    ReaderRoute(comicId, globalPage)
                                                )
                                            },
                                            onOpenOnlinePage = { target ->
                                                outerNavController.navigate(target.toRoute())
                                            },
                                            onOpenFavorite = { id ->
                                                outerNavController.navigate(FavoriteViewerRoute(id))
                                            },
                                            viewerMessage = viewerMessage,
                                            onViewerMessageConsumed = {
                                                shellEntry.savedStateHandle.set<String?>(
                                                    FAVORITES_RESULT_MESSAGE_KEY,
                                                    null,
                                                )
                                            },
                                        )
                                    }
                                    composable<PluginDiscoverRoute> {
                                        PluginDiscoverScreen(
                                            sourceRevision = sourceRepo.sourceRevision,
                                            onOpenRepository = { outerNavController.navigate(PluginRepoRoute) },
                                            onOpenAccounts = { outerNavController.navigate(SourceAccountsRoute) },
                                            onOpenComic = { pluginId, comic ->
                                                outerNavController.navigate(
                                                    OnlineComicRoute(
                                                        pluginId = pluginId,
                                                        sourceId = comic.sourceId,
                                                        opaqueContextJson =
                                                            comic.opaqueContext?.toString(),
                                                        summaryJson =
                                                            PluginContentCodec.json.encodeToString(
                                                                comic.toRouteSeed()
                                                            ),
                                                    )
                                                )
                                            },
                                            onOpenSources = {
                                                outerNavController.navigate(SourcesRoute)
                                            },
                                            onOpenSource = { pluginId ->
                                                outerNavController.navigate(
                                                    SourceDetailRoute(pluginId)
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        composable<AlbumEditorRoute> { entry ->
                            val route = entry.toRoute<AlbumEditorRoute>()
                            AlbumEditorScreen(
                                comicId = route.comicId,
                                onBack = { outerNavController.popBackStack() },
                            )
                        }
                        composable<ComicPreviewRoute> { entry ->
                            val route = entry.toRoute<ComicPreviewRoute>()
                            ReaderScreen(
                                comicId = route.previewId,
                                previewUri = Uri.parse(route.uri),
                                onBack = { outerNavController.popBackStack() },
                                onImported = { comicId, page ->
                                    outerNavController.navigate(ReaderRoute(comicId, page)) {
                                        popUpTo(entry.destination.id) { inclusive = true }
                                        launchSingleTop = true
                                    }
                                },
                            )
                        }
                        composable<ReaderRoute> { entry ->
                            val route = entry.toRoute<ReaderRoute>()
                            val resumeFromPersistedPosition =
                                remember(entry) {
                                    entry.savedStateHandle.get<Boolean>(
                                        READER_PROGRESS_ROUTE_STATE_KEY
                                    ) == true
                                }
                            LaunchedEffect(entry) {
                                entry.savedStateHandle.set(READER_PROGRESS_ROUTE_STATE_KEY, true)
                            }
                            ReaderScreen(
                                comicId = route.comicId,
                                initialPage = route.initialPage,
                                initialPageIdentity = route.initialPageIdentity,
                                resumeFromPersistedPosition = resumeFromPersistedPosition,
                                onBack = { outerNavController.popBackStack() },
                            )
                        }
                        composable<FavoriteViewerRoute> { entry ->
                            val route = entry.toRoute<FavoriteViewerRoute>()
                            FavoriteViewerScreen(
                                favoriteId = route.favoriteId,
                                onBack = { outerNavController.popBackStack() },
                                onOpenComicPage = { id, page ->
                                    outerNavController.navigate(ReaderRoute(id, page))
                                },
                                onExitWithMessage = { message ->
                                    outerNavController.previousBackStackEntry
                                        ?.savedStateHandle
                                        ?.set(FAVORITES_RESULT_MESSAGE_KEY, message)
                                    outerNavController.popBackStack()
                                },
                            )
                        }
                        composable<SettingsRoute> {
                            SettingsScreen(
                                onOpenSources = { outerNavController.navigate(SourcesRoute) },
                                onOpenAccounts = { outerNavController.navigate(SourceAccountsRoute) },
                                themeSettings = themeSettings,
                                onBack = { outerNavController.popBackStack() },
                                onOpenThemeSettings = {
                                    outerNavController.navigate(ThemeSettingsRoute)
                                },
                            )
                        }
                        composable<ThemeSettingsRoute> {
                            ThemeSettingsScreen(
                                appliedSettings = themeSettings,
                                onBack = { outerNavController.popBackStack() },
                                onApplyTheme = { applied, committed ->
                                    outerNavController.popBackStack()
                                    ThemeNightModeController.applyCommittedTheme(
                                        activity = this@MainActivity,
                                        applied = applied,
                                        committed = committed,
                                    )
                                },
                            )
                        }
                        composable<SourcesRoute> {
                            SourceListScreen(
                                mode = SourceListMode.Device,
                                repo = sourceRepo,
                                onBack = { outerNavController.popBackStack() },
                                onOpenSource = { pluginId ->
                                    outerNavController.navigate(SourceDetailRoute(pluginId))
                                },
                                onImportFromFile = {
                                    outerNavController.navigate(ImportFromFileRoute)
                                },
                                onImportFromUrl = { outerNavController.navigate(ImportFromUrlRoute) },
                                onOpenRepository = { outerNavController.navigate(PluginRepoRoute) },
                            )
                        }
                        composable<ImportFromFileRoute> {
                            ImportFromFileScreen(
                                onBack = { outerNavController.popBackStack() },
                                onOpenSource = { pluginId ->
                                    outerNavController.navigate(SourceDetailRoute(pluginId))
                                },
                            )
                        }
                        composable<ImportFromUrlRoute> {
                            ImportFromUrlScreen(
                                onBack = { outerNavController.popBackStack() },
                                onOpenSource = { pluginId ->
                                    outerNavController.navigate(SourceDetailRoute(pluginId))
                                },
                            )
                        }
                        composable<PluginRepoRoute> {
                            SourceListScreen(
                                mode = SourceListMode.Repository,
                                repo = sourceRepo,
                                onBack = { outerNavController.popBackStack() },
                                onOpenSource = { pluginId ->
                                    outerNavController.navigate(SourceDetailRoute(pluginId))
                                },
                            )
                        }
                        composable<SourceAccountsRoute> {
                            SourceAccountsScreen(
                                sourceRevision = sourceRepo.sourceRevision,
                                onOpenSources = { outerNavController.navigate(SourcesRoute) },
                                onBack = { outerNavController.popBackStack() },
                                onAccount = { outerNavController.navigate(SourceDetailRoute(it, openAccount = true)) },
                                onFavorites = { outerNavController.navigate(WebsiteFavoritesRoute(it)) },
                            )
                        }
                        composable<WebsiteFavoritesRoute> { entry ->
                            val id = entry.toRoute<WebsiteFavoritesRoute>().pluginId
                            WebsiteFavoritesScreen(
                                pluginId = id,
                                onBack = { outerNavController.popBackStack() },
                                onAccount = { outerNavController.navigate(SourceDetailRoute(id, openAccount = true)) },
                                onOpen = { comic ->
                                    outerNavController.navigate(OnlineComicRoute(
                                        id, comic.sourceId, comic.opaqueContext?.toString(),
                                        PluginContentCodec.json.encodeToString(comic.toRouteSeed()),
                                    ))
                                },
                            )
                        }
                        composable<SourceDetailRoute> { entry ->
                            val route = entry.toRoute<SourceDetailRoute>()
                            SourceDetailScreen(
                                pluginId = route.pluginId,
                                repositoryEntry = sourceRepo.index?.plugins?.firstOrNull { it.id == route.pluginId },
                                openAccount = route.openAccount,
                                onBack = { outerNavController.popBackStack() },
                            )
                        }
                        composable<OnlineComicRoute> { entry ->
                            val route = entry.toRoute<OnlineComicRoute>()
                            OnlineComicScreen(
                                pluginId = route.pluginId,
                                sourceId = route.sourceId,
                                opaqueContextJson = route.opaqueContextJson,
                                summaryJson = route.summaryJson,
                                onBack = { outerNavController.popBackStack() },
                                onOpenChapter = { chapter, effectiveContext ->
                                    outerNavController.navigate(
                                        OnlineReaderRoute(
                                            pluginId = route.pluginId,
                                            sourceId = route.sourceId,
                                            chapterId = chapter.chapterId,
                                            chapterRevision = chapter.revision,
                                            opaqueContextJson = effectiveContext?.toString(),
                                        )
                                    )
                                },
                                onContinueReading = { position ->
                                    outerNavController.navigate(
                                        OnlineReaderRoute(
                                            pluginId = route.pluginId,
                                            sourceId = route.sourceId,
                                            chapterId = position.chapterId,
                                            chapterRevision = position.chapterRevision,
                                            initialPageId = position.pageId,
                                            initialPageIndex = position.pageIndex,
                                        )
                                    )
                                },
                                onOpenSource = {
                                    outerNavController.navigate(SourceDetailRoute(route.pluginId, openAccount = true))
                                },
                            )
                        }
                        composable<OnlineReaderRoute> { entry ->
                            val route = entry.toRoute<OnlineReaderRoute>()
                            val resumeFromPersistedPosition =
                                remember(entry) {
                                    entry.savedStateHandle.get<Boolean>(
                                        READER_PROGRESS_ROUTE_STATE_KEY
                                    ) == true
                                }
                            LaunchedEffect(entry) {
                                entry.savedStateHandle.set(READER_PROGRESS_ROUTE_STATE_KEY, true)
                            }
                            OnlineReaderScreen(
                                pluginId = route.pluginId,
                                sourceId = route.sourceId,
                                chapterId = route.chapterId,
                                chapterRevision = route.chapterRevision,
                                opaqueContextJson = route.opaqueContextJson,
                                initialPageId = route.initialPageId,
                                initialPageIndex = route.initialPageIndex,
                                resumeFromPersistedPosition = resumeFromPersistedPosition,
                                onBack = { outerNavController.popBackStack() },
                            )
                        }
                    }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        queueExternalOpen(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(STATE_EXTERNAL_OPEN_SEQUENCE, externalOpenSequence)
        externalOpenRequests.firstOrNull()?.let { outState.putLong(STATE_FIRST_EXTERNAL_OPEN, it.id) }
        for (request in externalOpenRequests) {
            outState.putStringArrayList(
                "$STATE_EXTERNAL_OPEN_URI:${request.id}",
                ArrayList(request.uris.map(Uri::toString)),
            )
        }
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    private fun queueExternalOpen(intent: Intent?) {
        if (intent == null) return
        val uris = runCatching {
            when (intent.action) {
                Intent.ACTION_VIEW -> listOfNotNull(intent.data).filter { it.scheme == "content" || it.scheme == "file" }
                Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> buildList<Uri> {
                    intent.clipData?.let { clip ->
                        repeat(clip.itemCount) { clip.getItemAt(it).uri?.let(::add) }
                    }
                    if (intent.action == Intent.ACTION_SEND) {
                        intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let(::add)
                    } else {
                        intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let(::addAll)
                    }
                }.filter { it.scheme == "content" }
                else -> emptyList()
            }.distinct()
        }.getOrDefault(emptyList())
        if (uris.isNotEmpty()) externalOpenRequests += ExternalOpenRequest(++externalOpenSequence, uris)
    }

    private companion object {
        const val THEME_LOAD_TIMEOUT_MS = 5_000L
        const val STATE_EXTERNAL_OPEN_SEQUENCE = "external_open_sequence"
        const val STATE_FIRST_EXTERNAL_OPEN = "first_external_open"
        const val STATE_EXTERNAL_OPEN_URI = "external_open_uri"
        const val READER_PROGRESS_ROUTE_STATE_KEY = "reader_progress_route_state_initialized"
    }
}

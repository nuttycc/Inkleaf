package com.exio.inkleaf.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.byValue
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.exio.inkleaf.data.CustomStyle
import com.exio.inkleaf.data.DarkMode
import com.exio.inkleaf.data.ThemeColorSpec
import com.exio.inkleaf.data.ThemeContrast
import com.exio.inkleaf.data.ThemeSeed
import com.exio.inkleaf.data.ThemeSettings
import com.exio.inkleaf.data.resolveDark
import com.exio.inkleaf.isSystemCurrentlyDark
import com.exio.inkleaf.ui.theme.rememberInkleafColorScheme
import com.exio.inkleaf.ui.theme.resolvedPaletteStyle
import com.materialkolor.hct.Hct
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeSettingsScreen(
    appliedSettings: ThemeSettings,
    onBack: () -> Unit,
    onApplyTheme: (applied: ThemeSettings, committed: ThemeSettings) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ThemeSettingsViewModel = viewModel(),
) {
    var baseline by
        rememberSaveable(stateSaver = ThemeSettingsSaver) {
            mutableStateOf(appliedSettings)
        }
    var draft by
        rememberSaveable(stateSaver = ThemeSettingsSaver) {
            mutableStateOf(appliedSettings)
        }
    var showCustomColorSheet by rememberSaveable { mutableStateOf(false) }
    var showAdvancedColorSheet by rememberSaveable { mutableStateOf(false) }
    var isClosing by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val saveError by viewModel.saveError.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val scrollState = rememberScrollState()
    val advancedSheetScrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val systemIsDark = isSystemCurrentlyDark()
    val previewIsDark = draft.darkMode.resolveDark(systemIsDark)
    val wallpaperActive = draft.wallpaperActive
    val typography = MaterialTheme.typography
    val previewColorScheme = rememberInkleafColorScheme(draft, previewIsDark)

    viewModel.initialize(appliedSettings)
    PreviewSystemBars(isDark = previewIsDark)

    // Saveable editor state survives configuration changes. Baseline tracks the Activity snapshot
    // so a recreated Activity can adopt a newer persisted theme without overwriting active edits.
    LaunchedEffect(appliedSettings) {
        if (baseline != appliedSettings) {
            if (draft == baseline || draft == appliedSettings) {
                draft = appliedSettings
            }
            baseline = appliedSettings
        }
    }
    val editingInSheet = showCustomColorSheet || (showAdvancedColorSheet && !wallpaperActive)
    LaunchedEffect(saveError, editingInSheet, isClosing) {
        val message = saveError ?: return@LaunchedEffect
        // Keep the sheet's input intact. Its Dialog covers the Snackbar until dismissed.
        if (editingInSheet || isClosing) return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.consumeSaveError()
    }
    LaunchedEffect(draft) {
        delay(THEME_AUTOSAVE_DEBOUNCE_MS.milliseconds)
        // Only debounce pending writes. A newer edit must not cancel a DataStore commit in flight
        // before persistTheme can update its last-persisted snapshot under the save mutex.
        if (!isClosing) scope.launch { viewModel.persistTheme(draft) }
    }

    fun finishWith(settings: ThemeSettings) {
        // An external open can put another destination on top during a suspended write.
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            isClosing = false
        } else if (settings != appliedSettings) {
            onApplyTheme(appliedSettings, settings)
        } else {
            onBack()
        }
    }

    fun requestBack() {
        if (isClosing) return
        isClosing = true
        scope.launch {
            var latestDraft = draft
            while (true) {
                val saved = viewModel.persistTheme(latestDraft)
                if (!saved && draft == latestDraft) {
                    viewModel.consumeSaveError()
                    confirmDiscard = true
                    return@launch
                }
                val currentDraft = draft
                if (currentDraft == latestDraft) break
                latestDraft = currentDraft
            }

            finishWith(latestDraft)
        }
    }

    BackHandler(onBack = { requestBack() })

    MaterialExpressiveTheme(colorScheme = previewColorScheme, typography = typography) {
        if (confirmDiscard) {
            ConfirmDialog(
                title = "无法保存主题",
                text = "继续编辑后可再次尝试保存。放弃未保存的修改将使用上次成功保存的主题。",
                confirmLabel = "放弃并退出",
                dismissLabel = "继续编辑",
                onConfirm = {
                    confirmDiscard = false
                    finishWith(viewModel.lastPersistedSettings ?: appliedSettings)
                },
                onDismiss = {
                    confirmDiscard = false
                    isClosing = false
                },
            )
        }
        key(draft, previewIsDark) {
            Scaffold(
                modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
                topBar = {
                    MediumFlexibleTopAppBar(
                        title = { Text("主题") },
                        navigationIcon = {
                            IconButton(onClick = { requestBack() }, enabled = !isClosing) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "返回",
                                )
                            }
                        },
                        colors =
                            TopAppBarDefaults.topAppBarColors(
                                containerColor = Color.Transparent,
                                scrolledContainerColor = Color.Transparent,
                            ),
                        scrollBehavior = scrollBehavior,
                    )
                },
                snackbarHost = { SnackbarHost(snackbarHostState) },
            ) { innerPadding ->
                Column(
                    modifier = Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding)
                ) {
                    CollapsedSpecimen(settings = draft, isDark = previewIsDark)

                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(scrollState)
                    ) {
                        ThemeSectionLabel("主题色")
                        FlowRow(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                                    .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ThemeSeed.entries.forEach { seed ->
                                SeedSwatch(
                                    seed = seed,
                                    selected =
                                        !wallpaperActive && !draft.customActive && draft.seed == seed,
                                    onClick = {
                                        draft =
                                            draft.copy(
                                                seed = seed,
                                                useWallpaper = false,
                                                useCustom = false,
                                            )
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            CustomSwatch(
                                customArgb = draft.customArgb,
                                selected = !wallpaperActive && draft.customActive,
                                onClick = { showCustomColorSheet = true },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            ThemeSwitchRow(
                                title = "动态配色",
                                supporting = "使用壁纸配色，暂停手动调色和 AMOLED 模式",
                                checked = wallpaperActive,
                                onCheckedChange = { draft = draft.copy(useWallpaper = it) },
                            )
                        }

                        InkleafActionListItem(
                            headline = "调色参数",
                            supporting =
                                if (wallpaperActive) "由系统控制"
                                else "风格：${draft.effectiveStyle.label} · 对比度：${draft.contrast.label}",
                            enabled = !wallpaperActive,
                            onClick = { showAdvancedColorSheet = true },
                            trailingContent = { ForwardIcon() },
                        )

                        ThemeSwitchRow(
                            title = "AMOLED 模式",
                            supporting = "深色模式下使用纯黑背景",
                            checked = !wallpaperActive && draft.useAmoled,
                            enabled = !wallpaperActive,
                            onCheckedChange = { draft = draft.copy(useAmoled = it) },
                        )

                        ThemeSectionLabel("明暗模式")
                        ThemeChoices(
                            options = DarkMode.entries,
                            selection = draft.darkMode,
                            label = { it.label },
                            onSelect = { draft = draft.copy(darkMode = it) },
                        )

                        ThemeSectionLabel("配色方案")
                        ThemeChoices(
                            options = ThemeColorSpec.entries,
                            selection = draft.colorSpec,
                            enabled = !wallpaperActive,
                            label = { it.label },
                            onSelect = { draft = draft.copy(colorSpec = it) },
                        )
                        Spacer(Modifier.size(16.dp))
                    }
                }
            }
        }

        if (showCustomColorSheet) {
            val customColorSheetState = rememberExpandOnlySheetState()
            ModalBottomSheet(
                onDismissRequest = { showCustomColorSheet = false },
                sheetState = customColorSheetState,
            ) {
                CustomColorSheetContent(
                    customArgb = draft.customArgb,
                    onPickColor = { argb ->
                        // Close before changing the preview theme so the stable input Dialog never
                        // contains Material components transitioning between two color schemes.
                        showCustomColorSheet = false
                        draft =
                            draft.copy(
                                customArgb = argb,
                                useCustom = true,
                                useWallpaper = false,
                            )
                    },
                )
            }
        }

        if (showAdvancedColorSheet && !wallpaperActive) {
            val advancedColorSheetState = rememberExpandOnlySheetState()
            ModalBottomSheet(
                onDismissRequest = { showAdvancedColorSheet = false },
                sheetState = advancedColorSheetState,
            ) {
                key(draft, previewIsDark) {
                    AdvancedColorSheetContent(
                        settings = draft,
                        scrollState = advancedSheetScrollState,
                        onPickStyle = { draft = draft.copy(customStyle = it) },
                        onPickContrast = { draft = draft.copy(contrast = it) },
                        onReset = {
                            draft =
                                draft.copy(
                                    customStyle = CustomStyle.STANDARD,
                                    contrast = ThemeContrast.DEFAULT,
                                )
                        },
                    )
                }
            }
        }
    }
}

private val ThemeSettings.wallpaperActive: Boolean
    get() = useWallpaper && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

private val ThemeSettings.customActive: Boolean
    get() = useCustom && customArgb != null

private val ThemeSettings.effectiveStyle: CustomStyle
    get() {
        val argb = if (useCustom) customArgb ?: seed.argb else seed.argb
        val style = resolvedPaletteStyle(argb, customStyle.style)
        return if (style == customStyle.style) customStyle else CustomStyle.MUTED
    }

private fun previewDescription(settings: ThemeSettings, isDark: Boolean): String {
    val source =
        when {
            settings.wallpaperActive -> "动态配色"
            settings.customActive -> "自定义色"
            else -> settings.seed.label
        }
    val appearance = if (isDark) "深色" else "浅色"
    return "$source · $appearance"
}

@Composable
private fun PreviewSystemBars(isDark: Boolean) {
    val window = LocalActivity.current?.window ?: return
    LifecycleResumeEffect(window, isDark) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
        // MainActivity.SystemBars handles the next destination, including an external reader.
        // A departing preview must not overwrite its icon colors at the end of the transition.
        onPauseOrDispose {}
    }
}

@Composable
private fun <T> ThemeChoices(
    options: List<T>,
    selection: T,
    enabled: Boolean = true,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    // Each segment also reserves room for the checkmark. Keep full labels at large text sizes.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 344.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Column(Modifier.selectableGroup()) {
                options.forEach { option ->
                    InkleafChoiceListItem(
                        headline = label(option),
                        selected = enabled && selection == option,
                        enabled = enabled,
                        onClick = { onSelect(option) },
                    )
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                options.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = enabled && selection == option,
                        enabled = enabled,
                        onClick = { onSelect(option) },
                        shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    ) { Text(label(option)) }
                }
            }
        }
    }
}

@Composable
private fun ThemeSwitchRow(
    title: String,
    supporting: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = Modifier.semantics { role = Role.Switch },
        supportingContent = { Text(supporting) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
    ) { Text(title) }
}

@Composable
private fun CollapsedSpecimen(settings: ThemeSettings, isDark: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val colors = MaterialTheme.colorScheme
        listOf(
                colors.primary,
                colors.secondary,
                colors.tertiary,
                colors.surfaceContainerHighest,
                colors.error,
            )
            .forEach { color ->
                Box(modifier = Modifier.size(12.dp).clip(CircleShape).background(color))
            }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = previewDescription(settings, isDark),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AdvancedColorSheetContent(
    settings: ThemeSettings,
    scrollState: ScrollState,
    onPickStyle: (CustomStyle) -> Unit,
    onPickContrast: (ThemeContrast) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetColumn(
        modifier = modifier,
        scrollable = true,
        scrollState = scrollState,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "调色参数",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onReset) {
                Icon(Icons.Filled.Refresh, contentDescription = "恢复推荐值")
            }
        }
        if (settings.effectiveStyle != settings.customStyle) {
            InkleafInfoListItem(
                headline = "当前主题色使用素雅风格",
                supporting = "切换到饱和度较高的颜色后，会使用所选风格。",
            )
        }
        ThemeSectionLabel("风格")
        Column(Modifier.selectableGroup()) {
            CustomStyle.entries.forEach { style ->
                InkleafChoiceListItem(
                    headline = style.label,
                    selected = settings.customStyle == style,
                    onClick = { onPickStyle(style) },
                    supportingContent = { Text(paletteStyleDescription(style)) },
                )
            }
        }
        ThemeSectionLabel("对比度")
        Column(Modifier.selectableGroup()) {
            ThemeContrast.entries.forEach { contrast ->
                InkleafChoiceListItem(
                    headline = contrast.label,
                    selected = settings.contrast == contrast,
                    onClick = { onPickContrast(contrast) },
                    supportingContent = { Text(contrast.description) },
                )
            }
        }
    }
}

@Composable
private fun ThemeSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
    )
}

@Composable
private fun Modifier.selectionRing(selected: Boolean): Modifier =
    if (selected) border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else this

@Composable
private fun SeedSwatch(
    seed: ThemeSeed,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 72.dp)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier =
                Modifier.size(44.dp)
                    .clip(CircleShape)
                    .background(Color(seed.argb))
                    .selectionRing(selected),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                ColorCheck(Color(seed.argb))
            }
        }
        Text(seed.label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun CustomSwatch(
    customArgb: Long?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 72.dp)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier =
                Modifier.size(44.dp)
                    .clip(CircleShape)
                    .then(
                        if (customArgb != null) {
                            Modifier.background(Color(customArgb))
                        } else {
                            Modifier.background(colors.surfaceVariant)
                                .border(
                                    width = 1.dp,
                                    color = colors.outline.copy(alpha = 0.45f),
                                    shape = CircleShape,
                                )
                        }
                    )
                    .selectionRing(selected),
            contentAlignment = Alignment.Center,
        ) {
            when {
                selected && customArgb != null -> ColorCheck(Color(customArgb))
                customArgb == null ->
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = null,
                        tint = colors.primary,
                    )
            }
        }
        Text("自定义", style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun CustomColorSheetContent(
    customArgb: Long?,
    onPickColor: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var submitted by rememberSaveable(customArgb) { mutableStateOf(false) }
    val hexInput = key(customArgb) {
        rememberTextFieldState(customArgb?.let(::hexOf).orEmpty()) { submitted = false }
    }
    val hexText = hexInput.text.toString()
    val parsedColor = parseHexColor(hexText)
    val invalid = parsedColor == null && (submitted || hexText.removePrefix("#").length >= 6)

    SheetColumn(modifier = modifier.imePadding(), scrollable = true) {
        StandardSheetTitle("自定义主题色")
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).selectableGroup(),
            maxItemsInEachRow = 6,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CUSTOM_COLORS.forEach { argb ->
                HueCell(
                    argb = argb,
                    selected = parsedColor == argb,
                    onClick = { onPickColor(argb) },
                )
            }
        }
        InkleafPrecisionField(
            state = hexInput,
            inputTransformation = InputTransformation.byValue { _, proposed ->
                // Keep an extra character so an overlong paste can never become a valid color.
                proposed.trim().take(8).toString().uppercase()
            },
            label = "十六进制颜色",
            isError = invalid,
            placeholder = "#RRGGBB",
            keyboardOptions =
                KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                ),
            onKeyboardAction = {
                submitted = true
                parseHexColor(hexInput.text.toString())?.let(onPickColor)
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 16.dp),
        )
        if (invalid) {
            Text(
                text = "请输入 6 位十六进制颜色，如 #1685A9",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Button(
            onClick = { parsedColor?.let(onPickColor) },
            enabled = parsedColor != null,
            modifier = Modifier.align(Alignment.End).padding(end = 16.dp, top = 8.dp),
        ) { Text("使用该颜色") }
    }
}

@Composable
private fun HueCell(
    argb: Long,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val color = Color(argb)
    Box(
        modifier =
            modifier.size(48.dp)
                .semantics { contentDescription = "主题色 ${hexOf(argb)}" }
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier.size(40.dp).clip(CircleShape).background(color).selectionRing(selected),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) ColorCheck(color)
        }
    }
}

@Composable
private fun ColorCheck(background: Color) {
    Icon(
        Icons.Filled.Check,
        contentDescription = null,
        tint = if (background.luminance() > 0.179f) Color.Black else Color.White,
    )
}

private fun paletteStyleDescription(style: CustomStyle): String =
    when (style) {
        CustomStyle.MUTED -> "低彩度、安静的中性色调"
        CustomStyle.STANDARD -> "平衡、熟悉的 Material 配色"
        CustomStyle.VIVID -> "提高主色与辅助色的鲜明度"
        CustomStyle.EXPRESSIVE -> "偏移种子色色相，获得更活跃的组合"
        CustomStyle.FIDELITY -> "尽量保留种子色在主要容器中的外观"
        CustomStyle.CONTENT -> "围绕内容色生成相邻与互补颜色"
        CustomStyle.MONOCHROME -> "只使用黑、白与灰阶角色"
    }

private val ThemeSettingsSaver =
    listSaver<ThemeSettings, Any>(
        save = {
            listOf(
                it.seed.name,
                it.darkMode.name,
                it.useWallpaper,
                it.customArgb ?: NO_CUSTOM_COLOR,
                it.useCustom,
                it.customStyle.name,
                it.colorSpec.name,
                it.contrast.name,
                it.useAmoled,
            )
        },
        restore = {
            ThemeSettings(
                seed = enumValueOf(it[0] as String),
                darkMode = enumValueOf(it[1] as String),
                useWallpaper = it[2] as Boolean,
                customArgb = (it[3] as Long).takeUnless { value -> value == NO_CUSTOM_COLOR },
                useCustom = it[4] as Boolean,
                customStyle = enumValueOf(it[5] as String),
                colorSpec = enumValueOf(it[6] as String),
                contrast = enumValueOf(it[7] as String),
                useAmoled = it[8] as Boolean,
            )
        },
    )

private val CUSTOM_COLORS by lazy { List(12) { seedArgbOf(it * 30.0) } }
private const val NO_CUSTOM_COLOR = Long.MIN_VALUE
private const val THEME_AUTOSAVE_DEBOUNCE_MS = 400L

private fun seedArgbOf(hue: Double): Long =
    Hct.from(hue, 48.0, 50.0).toInt().toLong() and 0xFFFFFFFFL

private fun hexOf(argb: Long): String = "#%06X".format(argb and 0xFFFFFF)

private fun parseHexColor(text: String): Long? {
    val body = text.removePrefix("#")
    if (body.length != 6 || body.any { it !in '0'..'9' && it !in 'A'..'F' }) return null
    return body.toLongOrNull(16)?.let { 0xFF000000L or it }
}

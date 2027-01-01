package com.exio.inkleaf.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.exio.inkleaf.data.Descreen
import com.exio.inkleaf.data.Downsampling
import com.exio.inkleaf.data.ImagePreset
import com.exio.inkleaf.data.PageProcessing
import com.exio.inkleaf.data.ReaderImageSettings
import com.exio.inkleaf.data.ReaderSettings
import com.exio.inkleaf.data.Sharpening
import com.exio.inkleaf.data.parameters
import kotlin.math.roundToInt

internal fun ImagePreset.label(): String = when (this) {
    ImagePreset.ORIGINAL -> "原始"
    ImagePreset.AUTO -> "自动"
    ImagePreset.SHARP -> "高清"
    ImagePreset.SOFT -> "柔和"
    ImagePreset.SMOOTH -> "平滑"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderImageSettingsPanel(
    settings: ReaderSettings,
    comparison: PageComparison?,
    onChange: ((ReaderImageSettings) -> ReaderImageSettings) -> Unit,
    onOverride: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val images = settings.images
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回阅读设置")
            }
            Text(
                "图片处理", modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            )
            if (comparison != null) CompareOriginalButton(comparison)
        }
        ReaderAttachedPanelDivider()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            val bookOnly = settings.bookImageOverride
            if (bookOnly == null) {
                InkleafInfoListItem("应用范围", trailingContent = { Text("全局") })
            } else {
                ProcessingMenu(
                    "应用范围", listOf(false, true), bookOnly,
                    label = { if (it) "仅本书" else "全局" },
                    onSelect = onOverride,
                )
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                for (index in 0..1) {
                    val advanced = index == 1
                    SegmentedButton(
                        selected = images.advanced == advanced,
                        onClick = { onChange { it.copy(advanced = advanced) } },
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                    ) { Text(if (advanced) "高级" else "简化") }
                }
            }
            if (images.advanced) {
                AdvancedProcessing(images.custom) { change ->
                    onChange { it.copy(custom = change(it.custom)) }
                }
            } else {
                Column(Modifier.selectableGroup()) {
                    ImagePreset.entries.forEach { preset ->
                        InkleafChoiceListItem(
                            headline = preset.label(),
                            selected = images.preset == preset,
                            onClick = { onChange { it.copy(preset = preset) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompareOriginalButton(comparison: PageComparison) {
    if (comparison.failed) {
        TextButton(onClick = comparison::retry) { Text("重试原图") }
        return
    }
    val interactions = remember { MutableInteractionSource() }
    val held by interactions.collectIsPressedAsState()
    val ready = comparison.original != null
    DisposableEffect(comparison, held, ready) {
        comparison.pressed = held && ready
        onDispose { comparison.pressed = false }
    }
    TextButton(
        enabled = ready,
        interactionSource = interactions,
        onClick = { comparison.pressed = false },
        // A screen reader can alternate the same two images without needing to hold a gesture.
        modifier = Modifier.clearAndSetSemantics {
            role = Role.Button
            contentDescription = "对比原图"
            stateDescription = if (comparison.pressed) "原图" else "处理后"
            if (!ready) disabled()
            onClick {
                if (ready) comparison.pressed = !comparison.pressed
                ready
            }
        },
    ) { Text("按住看原图") }
}

@Composable
private fun AdvancedProcessing(p: PageProcessing, update: ((PageProcessing) -> PageProcessing) -> Unit) {
    ProcessingMenu("从预设导入", ImagePreset.entries, null, ImagePreset::label) { preset ->
        update { preset.parameters() }
    }
    ProcessingMenu("缩小算法", Downsampling.entries, p.downsampling, { method ->
        when (method) {
            Downsampling.SYSTEM -> "系统默认"
            Downsampling.AUTO -> "按倍率"
            Downsampling.AREA -> "面积平均"
            Downsampling.LANCZOS_2 -> "Lanczos 2"
            Downsampling.LANCZOS_3 -> "Lanczos 3"
        }
    }) { method -> update { it.copy(downsampling = method) } }

    ReaderAttachedPanelDivider()
    ProcessingMenu("去网纹", Descreen.entries, p.descreen, { method ->
        when (method) {
            Descreen.OFF -> "关闭"
            Descreen.ADAPTIVE -> "自适应"
            Descreen.GUIDED -> "引导滤波"
        }
    }) { method -> update { it.copy(descreen = method) } }
    if (p.descreen != Descreen.OFF) {
        ProcessingSlider("去网纹强度", p.descreenStrength) { v -> update { it.copy(descreenStrength = v) } }
        val radiusLabel = if (p.descreen == Descreen.ADAPTIVE) "半径上限" else "滤波半径"
        ProcessingSlider(radiusLabel, p.radius, 1..5, { "$it px" }) { v -> update { it.copy(radius = v) } }
    }

    ReaderAttachedPanelDivider()
    ProcessingMenu("锐化", Sharpening.entries, p.sharpening, { method ->
        when (method) {
            Sharpening.OFF -> "关闭"
            Sharpening.UNSHARP_MASK -> "Unsharp Mask"
        }
    }) { method -> update { it.copy(sharpening = method) } }
    if (p.sharpening != Sharpening.OFF) {
        ProcessingSlider("锐化强度", p.sharpenStrength) { v -> update { it.copy(sharpenStrength = v) } }
        ProcessingSlider("锐化半径", p.sharpenTenths, 3..20, { "${it / 10}.${it % 10} px" }) { v ->
            update { it.copy(sharpenTenths = v) }
        }
    }
    if (p.descreen != Descreen.OFF || p.sharpening != Sharpening.OFF) {
        ReaderAttachedPanelDivider()
        ProcessingSlider("线稿与文字保护", p.protection) { v -> update { it.copy(protection = v) } }
        ListItem(
            checked = p.restoreTexture,
            onCheckedChange = { checked -> update { it.copy(restoreTexture = checked) } },
            modifier = Modifier.semantics { role = Role.Switch },
            trailingContent = { Switch(checked = p.restoreTexture, onCheckedChange = null) },
        ) { Text("放大恢复纹理") }
    }
}

@Composable
private fun <T : Any> ProcessingMenu(
    title: String,
    options: List<T>,
    current: T?,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        InkleafActionListItem(
            headline = title,
            onClick = { expanded = true },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (current != null) Text(label(current))
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                }
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(label(option), fontWeight = if (option == current) FontWeight.Bold else null) },
                    modifier = Modifier.semantics { if (current != null) selected = option == current },
                    onClick = {
                        expanded = false
                        if (current != option) onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun ProcessingSlider(
    title: String,
    value: Int,
    range: IntRange = 0..100,
    format: (Int) -> String = { "$it%" },
    onCommit: (Int) -> Unit,
) {
    // Only commit on release; a continuous drag must not enqueue dozens of full-page decodes.
    var shown by remember(value) { mutableIntStateOf(value) }
    val slider = remember(range) {
        SliderState(
            steps = if (range.last <= 20) range.last - range.first - 1 else 0,
            trackRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
    slider.value = shown.toFloat()
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(format(shown), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            state = slider,
            onValueChange = { shown = it.roundToInt() },
            onValueChangeFinished = { if (shown != value) onCommit(shown) },
            modifier = Modifier.semantics {
                contentDescription = title
                stateDescription = format(shown)
            },
        )
    }
}

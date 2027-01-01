package com.exio.inkleaf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.exio.inkleaf.data.ReaderPageDirection
import com.exio.inkleaf.data.ReaderPageStatusColor
import com.exio.inkleaf.data.ReaderPageStatusPosition
import com.exio.inkleaf.data.ReaderSettings
import com.exio.inkleaf.data.ReaderStageBackground

internal fun readerStageBackgroundColor(value: ReaderStageBackground): Color =
    when (value) {
        ReaderStageBackground.BLACK -> Color.Black
        ReaderStageBackground.DARK_GRAY -> Color(0xFF1F1F1F)
        ReaderStageBackground.BEIGE -> Color(0xFFF5EBDD)
    }

internal fun readerStageContentColor(value: ReaderStageBackground): Color =
    if (value == ReaderStageBackground.BEIGE) Color.Black else Color.White

/** Bundles the background/content pair so callers derive it once per recomposition. */
internal data class ReaderStagePalette(val background: Color, val content: Color)

private enum class ReaderSettingEditor {
    PAGE_DIRECTION,
    STAGE_BACKGROUND,
    PAGE_STATUS_POSITION,
    PAGE_STATUS_COLOR,
}

internal fun readerStagePalette(value: ReaderStageBackground): ReaderStagePalette =
    ReaderStagePalette(
        background = readerStageBackgroundColor(value),
        content = readerStageContentColor(value),
    )

internal fun readerPageStatusContentColor(tone: ReaderPageStatusTone): Color =
    when (tone) {
        ReaderPageStatusTone.LIGHT_CONTENT -> Color.White
        ReaderPageStatusTone.DARK_CONTENT -> Color.Black
    }

internal fun readerPageStatusContainerColor(tone: ReaderPageStatusTone): Color =
    when (tone) {
        ReaderPageStatusTone.LIGHT_CONTENT -> Color.Black.copy(alpha = 0.78f)
        ReaderPageStatusTone.DARK_CONTENT -> Color.White.copy(alpha = 0.88f)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderSettingsPanelContent(
    settings: ReaderSettings,
    onPageDirectionChanged: (ReaderPageDirection) -> Unit,
    onStageBackgroundChanged: (ReaderStageBackground) -> Unit,
    onPageStatusPositionChanged: (ReaderPageStatusPosition) -> Unit,
    onPageStatusColorChanged: (ReaderPageStatusColor) -> Unit,
    onOpenImages: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var expandedEditor by remember { mutableStateOf<ReaderSettingEditor?>(null) }

    fun toggleEditor(editor: ReaderSettingEditor) {
        expandedEditor = if (expandedEditor == editor) null else editor
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp)
    ) {
        ReaderAttachedPanelHeader(title = ReaderPanel.Settings.title())
        ReaderAttachedPanelDivider()

        if (onOpenImages != null) {
            ReaderSettingsSectionLabel("图像")
            InkleafActionListItem(
                headline = "图片处理",
                onClick = onOpenImages,
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (settings.images.advanced) "高级" else settings.images.preset.label(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge,
                        )
                        ForwardIcon()
                    }
                },
            )
        }

        ReaderSettingsSectionLabel("阅读")
        ReaderSettingsValueRow(
            title = "阅读方向",
            value = readerPageDirectionLabel(settings.pageDirection),
            expanded = expandedEditor == ReaderSettingEditor.PAGE_DIRECTION,
            onClick = { toggleEditor(ReaderSettingEditor.PAGE_DIRECTION) },
        )
        if (expandedEditor == ReaderSettingEditor.PAGE_DIRECTION) {
            ReaderTextChoices(
                choices = ReaderPageDirection.entries,
                selected = settings.pageDirection,
                onSelect = onPageDirectionChanged,
                label = ::readerPageDirectionLabel,
            )
        }

        ReaderSettingsValueRow(
            title = "阅读背景",
            value = readerStageBackgroundLabel(settings.stageBackground),
            expanded = expandedEditor == ReaderSettingEditor.STAGE_BACKGROUND,
            onClick = { toggleEditor(ReaderSettingEditor.STAGE_BACKGROUND) },
        )
        if (expandedEditor == ReaderSettingEditor.STAGE_BACKGROUND) {
            ReaderColorChoices(
                choices = ReaderStageBackground.entries,
                selected = settings.stageBackground,
                onSelect = onStageBackgroundChanged,
                color = ::readerStageBackgroundColor,
                label = ::readerStageBackgroundLabel,
            )
        }

        ReaderSettingsSectionLabel("页码")
        val positions = ReaderPageStatusPosition.entries
        val orderedPositions =
            if (LocalLayoutDirection.current == LayoutDirection.Rtl) positions.asReversed() else positions
        ReaderSettingsValueRow(
            title = "页码位置",
            value = readerPageStatusPositionLabel(settings.pageStatusPosition),
            expanded = expandedEditor == ReaderSettingEditor.PAGE_STATUS_POSITION,
            onClick = { toggleEditor(ReaderSettingEditor.PAGE_STATUS_POSITION) },
        )
        if (expandedEditor == ReaderSettingEditor.PAGE_STATUS_POSITION) {
            ReaderTextChoices(
                choices = orderedPositions,
                selected = settings.pageStatusPosition,
                onSelect = onPageStatusPositionChanged,
                label = ::readerPageStatusPositionLabel,
            )
        }

        ReaderSettingsValueRow(
            title = "页码颜色",
            value = readerPageStatusColorLabel(settings.pageStatusColor),
            expanded = expandedEditor == ReaderSettingEditor.PAGE_STATUS_COLOR,
            onClick = { toggleEditor(ReaderSettingEditor.PAGE_STATUS_COLOR) },
        )
        if (expandedEditor == ReaderSettingEditor.PAGE_STATUS_COLOR) {
            ReaderColorChoices(
                choices = ReaderPageStatusColor.entries,
                selected = settings.pageStatusColor,
                onSelect = onPageStatusColorChanged,
                color = {
                    when (it) {
                        ReaderPageStatusColor.AUTO -> null
                        ReaderPageStatusColor.WHITE -> Color.White
                        ReaderPageStatusColor.BLACK -> Color.Black
                    }
                },
                label = ::readerPageStatusColorLabel,
            )
        }
    }
}

private fun readerPageDirectionLabel(direction: ReaderPageDirection): String =
    when (direction) {
        ReaderPageDirection.LEFT_TO_RIGHT -> "左 → 右"
        ReaderPageDirection.RIGHT_TO_LEFT -> "右 → 左"
    }

private fun readerStageBackgroundLabel(background: ReaderStageBackground): String =
    when (background) {
        ReaderStageBackground.BLACK -> "黑色"
        ReaderStageBackground.DARK_GRAY -> "深灰"
        ReaderStageBackground.BEIGE -> "米白"
    }

private fun readerPageStatusPositionLabel(position: ReaderPageStatusPosition): String =
    when (position) {
        ReaderPageStatusPosition.START -> "左"
        ReaderPageStatusPosition.CENTER -> "居中"
        ReaderPageStatusPosition.END -> "右"
    }

private fun readerPageStatusColorLabel(color: ReaderPageStatusColor): String =
    when (color) {
        ReaderPageStatusColor.AUTO -> "自动"
        ReaderPageStatusColor.WHITE -> "白色"
        ReaderPageStatusColor.BLACK -> "黑色"
    }

@Composable
private fun ReaderSettingsValueRow(
    title: String,
    value: String,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    InkleafActionListItem(
        headline = title,
        onClick = onClick,
        modifier = Modifier.semantics {
            stateDescription = if (expanded) "已展开" else "已收起"
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = value,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.rotate(if (expanded) 180f else 0f),
                )
            }
        },
    )
}

@Composable
private fun ReaderSettingsSectionLabel(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 2.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ReaderTextChoices(
    choices: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
) {
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        choices.forEachIndexed { index, choice ->
            SegmentedButton(
                selected = selected == choice,
                onClick = { onSelect(choice) },
                shape = SegmentedButtonDefaults.itemShape(index, choices.size),
            ) {
                Text(label(choice))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ReaderColorChoices(
    choices: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    color: (T) -> Color?,
    label: (T) -> String,
) {
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        choices.forEachIndexed { index, choice ->
            val swatch = color(choice)
            SegmentedButton(
                selected = selected == choice,
                onClick = { onSelect(choice) },
                shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                icon = {
                    if (selected == choice || swatch == null) {
                        SegmentedButtonDefaults.Icon(selected == choice)
                    } else {
                        Box(
                            Modifier.size(16.dp)
                                .clip(CircleShape)
                                .background(swatch)
                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                        )
                    }
                },
            ) { Text(label(choice)) }
        }
    }
}

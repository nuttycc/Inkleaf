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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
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
            InkleafActionListItem(
                headline = "图片处理",
                onClick = onOpenImages,
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (settings.images.advanced) "高级" else settings.images.preset.label())
                        ForwardIcon()
                    }
                },
            )
        }

        ReaderSettingsSectionLabel("阅读方向")
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        ) {
            ReaderPageDirection.entries.forEachIndexed { index, direction ->
                SegmentedButton(
                    selected = settings.pageDirection == direction,
                    onClick = { onPageDirectionChanged(direction) },
                    shape =
                        SegmentedButtonDefaults.itemShape(
                            index,
                            ReaderPageDirection.entries.size,
                        ),
                ) {
                    Text(
                        when (direction) {
                            ReaderPageDirection.LEFT_TO_RIGHT -> "左 → 右"
                            ReaderPageDirection.RIGHT_TO_LEFT -> "右 → 左"
                        }
                    )
                }
            }
        }

        ReaderSettingsSectionLabel("阅读背景")
        ReaderColorChoices(
            choices = ReaderStageBackground.entries,
            selected = settings.stageBackground,
            onSelect = onStageBackgroundChanged,
            color = ::readerStageBackgroundColor,
        ) { background ->
            when (background) {
                ReaderStageBackground.BLACK -> "黑色"
                ReaderStageBackground.DARK_GRAY -> "深灰"
                ReaderStageBackground.BEIGE -> "米白"
            }
        }

        ReaderSettingsSectionLabel("页码位置")
        val positions = ReaderPageStatusPosition.entries
        val orderedPositions =
            if (LocalLayoutDirection.current == LayoutDirection.Rtl) positions.asReversed() else positions
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        ) {
            orderedPositions.forEachIndexed { index, position ->
                SegmentedButton(
                    selected = settings.pageStatusPosition == position,
                    onClick = { onPageStatusPositionChanged(position) },
                    shape =
                        SegmentedButtonDefaults.itemShape(
                            index,
                            orderedPositions.size,
                        ),
                ) {
                    Text(
                        when (position) {
                            ReaderPageStatusPosition.START -> "左"
                            ReaderPageStatusPosition.CENTER -> "居中"
                            ReaderPageStatusPosition.END -> "右"
                        }
                    )
                }
            }
        }

        ReaderSettingsSectionLabel("页码颜色")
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
        ) { color ->
            when (color) {
                ReaderPageStatusColor.AUTO -> "自动"
                ReaderPageStatusColor.WHITE -> "白色"
                ReaderPageStatusColor.BLACK -> "黑色"
            }
        }
    }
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
private fun <T> ReaderColorChoices(
    choices: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    color: (T) -> Color?,
    label: (T) -> String,
) {
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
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

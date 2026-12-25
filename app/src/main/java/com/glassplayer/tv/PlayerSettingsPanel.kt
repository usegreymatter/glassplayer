package com.glassplayer.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.hub.ui.HubShape
import com.glassplayer.tv.hub.ui.HubStroke
import com.glassplayer.tv.hub.ui.HubType
import kotlinx.coroutines.flow.first

/**
 * Index the settings list should scroll to so [focusItem] is on screen, or null when no scroll is needed:
 * empty list, invalid focus index, no measured rows yet, or the item is already visible.
 */
internal fun computeViewportScrollTarget(focusItem: Int, visibleIndices: List<Int>, totalItems: Int): Int? {
    if (totalItems <= 0) return null
    if (focusItem !in 0 until totalItems) return null
    if (visibleIndices.isEmpty()) return null
    if (focusItem in visibleIndices) return null
    val firstVisible = visibleIndices.min()
    val lastVisible = visibleIndices.max()
    return when {
        focusItem < firstVisible -> focusItem
        focusItem > lastVisible -> (focusItem - (visibleIndices.size - 1)).coerceAtLeast(0)
        else -> null
    }
}

/** What one rendered row shows. Built per row from existing state only (no new data, no saved-for-this-film claims). */
private data class PanelRowText(
    val title: String,
    val helper: String,
    val value: String = "",
    val icon: ImageVector,
    val checked: Boolean = false,
    val trailing: ImageVector? = null
)

/**
 * Player settings panel: "Settings" with two groups, "Something wrong?" and "Comfort". Each row has a plain title,
 * one helper line and (where it has one) the current value. Row actions live in the overlay's single
 * `activateSettingsRow`, shared by the remote's OK key and touch clicks ([onActivate] gets the row index).
 */
@Composable
internal fun PlayerSettingsPanel(
    state: PlayerUiState,
    rows: List<SettingsSheetRow>,
    focusIndex: Int,
    engineConfirmArmed: Boolean,
    otherVersionsCount: Int,
    chapterCount: Int,
    castCount: Int,
    sleepTimerMode: SleepTimerMode,
    sleepTimerRemainingMs: Long?,
    moreExpanded: Boolean,
    onActivate: (Int) -> Unit,
    onCloseSheet: (() -> Unit)?
) {
    val items = remember(rows) { PlayerSettingsSheetModel.layout(rows) }
    val valueLabels = rememberPlayerSettingValueLabels()
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.settings_title),
                color = Color.White,
                fontSize = HubType.SheetTitle,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onCloseSheet != null) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0x24FFFFFF))
                        .border(HubStroke.Hairline, Color(0x38FFFFFF), CircleShape)
                        .clickable(onClick = onCloseSheet),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.sheet_close),
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // The six default rows and both labels fit one TV screen; scrolling is only the safety net (More options open).
        val listState = rememberLazyListState()
        val focusItem = PlayerSettingsSheetModel.listItemIndex(items, focusIndex)
        LaunchedEffect(focusItem, items.size) {
            if (items.isEmpty()) return@LaunchedEffect
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
            val target = computeViewportScrollTarget(
                focusItem = focusItem,
                visibleIndices = listState.layoutInfo.visibleItemsInfo.map { it.index },
                totalItems = items.size
            )
            if (target != null) listState.animateScrollToItem(target)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            itemsIndexed(
                items = items,
                key = { _, item ->
                    when (item) {
                        is SheetItem.GroupLabel -> "group-${item.group.name}"
                        is SheetItem.RowItem -> PlayerSettingsSheetModel.rowKey(rows[item.index])
                    }
                }
            ) { _, item ->
                when (item) {
                    is SheetItem.GroupLabel -> GroupLabel(item.group)
                    is SheetItem.RowItem -> {
                        val row = rows[item.index]
                        val text = rowText(
                            row, state, engineConfirmArmed, otherVersionsCount, chapterCount, castCount,
                            sleepTimerMode, sleepTimerRemainingMs, moreExpanded, valueLabels
                        )
                        PanelRow(text, focused = item.index == focusIndex, onClick = { onActivate(item.index) })
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupLabel(group: SheetGroup) {
    Text(
        text = stringResource(
            if (group == SheetGroup.SOMETHING_WRONG) R.string.sheet_group_something_wrong else R.string.sheet_group_comfort
        ),
        color = Color.White.copy(alpha = 0.62f),
        fontSize = HubType.Label,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 8.dp, top = 2.dp)
    )
}

@Composable
private fun rowText(
    row: SettingsSheetRow,
    state: PlayerUiState,
    engineConfirmArmed: Boolean,
    otherVersionsCount: Int,
    chapterCount: Int,
    castCount: Int,
    sleepTimerMode: SleepTimerMode,
    sleepTimerRemainingMs: Long?,
    moreExpanded: Boolean,
    valueLabels: PlayerSettingValueLabels
): PanelRowText {
    val chevron = Icons.AutoMirrored.Rounded.KeyboardArrowRight
    return when (row) {
        SettingsSheetRow.QuickFixAudioDelay -> {
            val ms = PlayerSettingsSheetModel.audioDelayMs(state.audioDelaySec)
            PanelRowText(
                title = stringResource(R.string.sheet_sound_title),
                helper = stringResource(R.string.sheet_sound_helper),
                value = when {
                    ms > 0L -> String.format(stringResource(R.string.sheet_sound_value_later), ms)
                    ms < 0L -> String.format(stringResource(R.string.sheet_sound_value_earlier), -ms)
                    else -> ""
                },
                icon = Icons.Rounded.GraphicEq,
                trailing = chevron
            )
        }
        SettingsSheetRow.QuickFixEngine -> {
            // Plain words only: no engine names. [engineLabel] is left alone for its other callers.
            val isSafeMode = state.engineName == ENGINE_MPV
            PanelRowText(
                title = stringResource(R.string.sheet_picture_title),
                helper = stringResource(
                    when {
                        !engineConfirmArmed -> R.string.sheet_picture_helper
                        isSafeMode -> R.string.sheet_picture_confirm_normal
                        else -> R.string.sheet_picture_confirm_safe
                    }
                ),
                value = stringResource(if (isSafeMode) R.string.sheet_picture_value_safe else R.string.sheet_picture_value_normal),
                icon = Icons.Rounded.SwapHoriz,
                trailing = chevron
            )
        }
        SettingsSheetRow.QuickFixVersion -> PanelRowText(
            title = stringResource(R.string.sheet_version_title),
            helper = if (otherVersionsCount > 0) {
                String.format(stringResource(R.string.sheet_version_helper_some), otherVersionsCount)
            } else stringResource(R.string.sheet_version_helper_none),
            icon = Icons.Rounded.HighQuality,
            trailing = chevron
        )
        SettingsSheetRow.MoreOptions -> PanelRowText(
            title = stringResource(R.string.sheet_more_title),
            helper = stringResource(R.string.sheet_more_helper),
            icon = Icons.Rounded.MoreHoriz,
            trailing = if (moreExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore
        )
        SettingsSheetRow.Chapters -> PanelRowText(
            title = stringResource(R.string.sheet_chapters_title),
            helper = stringResource(if (chapterCount > 0) R.string.sheet_chapters_helper else R.string.sheet_chapters_helper_auto),
            value = if (chapterCount > 0) chapterCount.toString() else "",
            icon = Icons.Rounded.FormatListBulleted,
            trailing = chevron
        )
        SettingsSheetRow.Cast -> PanelRowText(
            title = stringResource(R.string.sheet_cast_title),
            helper = stringResource(R.string.sheet_cast_helper),
            value = castCount.toString(),
            icon = Icons.Rounded.Person,
            trailing = chevron
        )
        is SettingsSheetRow.Setting -> when (row.setting) {
            PlayerSetting.NIGHT_MODE -> PanelRowText(
                title = stringResource(R.string.sheet_night_title),
                helper = stringResource(R.string.sheet_night_helper),
                value = stringResource(if (state.nightMode) R.string.settings_value_on else R.string.settings_value_off),
                icon = Icons.Rounded.DarkMode,
                checked = state.nightMode
            )
            PlayerSetting.SLEEP_TIMER -> PanelRowText(
                title = stringResource(R.string.sheet_sleep_title),
                helper = stringResource(R.string.sheet_sleep_helper),
                value = when (sleepTimerMode) {
                    SleepTimerMode.OFF -> stringResource(R.string.settings_value_off)
                    SleepTimerMode.END_OF_EPISODE -> stringResource(R.string.sheet_sleep_end_of_episode)
                    else -> String.format(
                        stringResource(R.string.sheet_sleep_minutes),
                        PlayerSettingsSheetModel.sleepMinutesLeft(sleepTimerMode, sleepTimerRemainingMs)
                    )
                },
                icon = Icons.Rounded.Timer,
                checked = sleepTimerMode != SleepTimerMode.OFF
            )
            else -> {
                val (value, on) = playerSettingValue(state, row.setting, sleepTimerMode, valueLabels)
                PanelRowText(title = stringResource(playerSettingLabelRes(row.setting)), helper = value, icon = Icons.Rounded.Tune, checked = on)
            }
        }
    }
}

@Composable
private fun PanelRow(text: PanelRowText, focused: Boolean, onClick: () -> Unit) {
    val shape = HubShape.Card
    val focus = rememberPlayerFocus()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(glassRowFill(focus, focused))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = text.icon,
            contentDescription = null,
            tint = glassRowContent(focus, focused, alpha = 1f, restAlpha = 0.8f),
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = text.title,
                color = glassRowContent(focus, focused),
                fontSize = HubType.CompactRowTitle,
                fontWeight = if (focused || text.checked) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (text.helper.isNotBlank()) {
                Text(
                    text = text.helper,
                    color = glassRowContent(focus, focused, alpha = 0.85f, restAlpha = 0.68f),
                    fontSize = HubType.Caption,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (text.value.isNotBlank()) {
            Text(
                text = text.value,
                color = glassRowContent(focus, focused, alpha = 0.9f),
                fontSize = HubType.Caption,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 110.dp)
            )
        }
        if (text.checked && text.trailing == null) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = glassRowContent(focus, focused), modifier = Modifier.size(18.dp))
        }
        text.trailing?.let {
            Icon(
                imageVector = it,
                contentDescription = null,
                tint = glassRowContent(focus, focused, alpha = 0.95f, restAlpha = 0.55f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

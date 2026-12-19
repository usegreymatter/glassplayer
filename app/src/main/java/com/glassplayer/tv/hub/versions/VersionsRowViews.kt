package com.glassplayer.tv.hub.versions

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import com.glassplayer.tv.hub.ui.reach
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.focus.safeFocusTarget
import com.glassplayer.tv.hub.ui.HubThemePalette
import com.glassplayer.tv.hub.ui.HubTokens

/** Colours only, so the same rows read right on the hub theme (Detail) and on the dark player glass. */
@Immutable
class VersionsStyle(
    val strip: Color,
    val rowFill: Color,
    val selectedFill: Color,
    val focusFill: Color,
    val focusText: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val border: Color,
    val chipOnFill: Color,
    val chipOnText: Color,
    val success: Color,
    val warn: Color
) {
    companion object {
        fun glass() = VersionsStyle(
            strip = Color(0xF70D1119), rowFill = Color(0x12FFFFFF), selectedFill = Color(0x20FFFFFF),
            focusFill = Color(0x38FFFFFF), focusText = Color.White, textPrimary = Color.White,
            textSecondary = Color.White.copy(alpha = 0.82f), textMuted = Color.White.copy(alpha = 0.62f),
            border = Color.White.copy(alpha = 0.14f), chipOnFill = Color.White, chipOnText = Color(0xFF0D1119),
            success = Color(0xFF7CE8A8), warn = Color(0xFFFFCF7D)
        )

        fun hub(p: HubThemePalette) = VersionsStyle(
            strip = p.canvas, rowFill = p.surface.copy(alpha = 0.86f), selectedFill = p.pillSelectedFill,
            focusFill = p.focusFill, focusText = p.focusText, textPrimary = p.textPrimary,
            textSecondary = p.textSecondary, textMuted = p.textMuted, border = p.borderSubtle,
            chipOnFill = p.textPrimary, chipOnText = p.canvas,
            success = if (p.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess,
            warn = if (p.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
        )
    }
}

/** Emits the shared rows (sticky chips + body) into any host LazyColumn: Detail page or in-player sheet. */
@OptIn(ExperimentalFoundationApi::class)
fun LazyListScope.versionsPanelItems(panel: VersionsPanel) {
    val rows = panel.rows
    var body = rows
    if (rows.firstOrNull() is VersionsRow.Chips) {
        stickyHeader(key = VersionsPanel.LIST_KEY_PREFIX + VersionsRow.KEY_CHIPS, contentType = "vp-chips") {
            VersionsChipStrip(panel)
        }
        body = rows.drop(1)
    }
    items(body, key = { VersionsPanel.LIST_KEY_PREFIX + it.key }, contentType = { it::class }) { row ->
        VersionsRowView(row, panel)
    }
}

@Composable
private fun VersionsRowView(row: VersionsRow, panel: VersionsPanel) {
    when (row) {
        is VersionsRow.Pick -> PickCard(row, panel)
        is VersionsRow.SeeAll -> SeeAllRow(row, panel)
        is VersionsRow.Header -> HeaderRow(row, panel)
        is VersionsRow.Entry -> EntryRow(row, panel)
        VersionsRow.NoMatch -> Text(
            text = VersionsText.noMatchLabel(panel.env.lang),
            color = panel.style.textMuted,
            fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 14.dp, horizontal = 4.dp)
        )
        VersionsRow.Chips -> Unit
    }
}

/** One focus stop: fill/border follow focus, keys feed [VersionsPanel.onRowKey], OK runs [onClick]. */
@Composable
private fun FocusBox(
    panel: VersionsPanel,
    key: String,
    shape: Shape,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    handleKeys: Boolean = true,
    onClick: () -> Unit,
    content: @Composable ColumnScope.(focused: Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val st = panel.style
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (focused) st.focusFill else if (selected) st.selectedFill else st.rowFill)
            .border(if (focused) 2.dp else 1.dp, if (focused) st.focusFill else st.border, shape)
            .safeFocusTarget(panel.targetFor(key))
            .reach("version_" + key.replace(':', '_'))
            .onFocusChanged {
                focused = it.isFocused
                panel.onFocusChanged(key, it.isFocused)
            }
            .then(if (handleKeys) Modifier.onPreviewKeyEvent { panel.onRowKey(it, key) } else Modifier)
            .clickable(onClick = onClick),
        content = { content(focused) }
    )
}

@Composable
private fun Pill(text: String, color: Color) {
    val shape = RoundedCornerShape(6.dp)
    Text(
        text = text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier
            .background(color.copy(alpha = 0.16f), shape)
            .border(1.dp, color.copy(alpha = 0.45f), shape)
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
}

/** A secondary action beside a row (Details / Order): plain clickable, focused by normal D-pad movement. */
@Composable
private fun SideAction(panel: VersionsPanel, label: String, accent: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val st = panel.style
    val shape = RoundedCornerShape(10.dp)
    Text(
        text = label,
        color = if (focused) st.focusText else if (accent) st.success else st.textMuted,
        fontSize = 12.sp,
        fontWeight = if (accent) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 2,
        modifier = Modifier
            .clip(shape)
            .background(if (focused) st.focusFill else Color.Transparent)
            .border(if (focused) 2.dp else 1.dp, if (focused) st.focusFill else st.border, shape)
            .onFocusChanged { focused = it.isFocused }
            .reach(if (accent) "version_order" else "version_details")
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp)
    )
}

@Composable
private fun PickCard(row: VersionsRow.Pick, panel: VersionsPanel) {
    val item = row.item
    val env = panel.env
    val st = panel.style
    FocusBox(
        panel, row.key, RoundedCornerShape(14.dp), Modifier.fillMaxWidth().padding(vertical = 3.dp),
        selected = item.id == panel.playingId, onClick = { panel.onPlay(item) }
    ) { focused ->
        val primary = if (focused) st.focusText else st.textPrimary
        val muted = if (focused) st.focusText.copy(alpha = 0.78f) else st.textMuted
        Column(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    VersionLabels.pickTitle(row.kind, env.lang), color = primary, fontSize = 15.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                VersionLabels.deviceBadge(item, env.caps, env.lang)?.let { Pill(it, st.success) }
            }
            Text(VersionsText.pickLine(item, env.lang), color = if (focused) st.focusText else st.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    VersionLabels.scoreLine(item, env.lang),
                    if (item.id == panel.playingId) VersionsText.playingNowLabel(env.lang) else null,
                    VersionLabels.availabilityLabel(item.availability, env.lang)?.takeIf { item.availability == Availability.READY }
                ).joinToString(" · "),
                color = muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
    if (panel.canOrder(item)) {
        Row(Modifier.padding(start = 6.dp, bottom = 2.dp)) {
            SideAction(panel, VersionsText.orderLabel(env.lang), accent = true) { panel.onOrder(item) }
        }
    }
}

@Composable
private fun SeeAllRow(row: VersionsRow.SeeAll, panel: VersionsPanel) {
    val st = panel.style
    FocusBox(
        panel, row.key, RoundedCornerShape(14.dp), Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 3.dp),
        onClick = { panel.state.changeMode(VersionsViewMode.FULL) }
    ) { focused ->
        Text(
            text = VersionsText.seeAllLabel(row.total, panel.env.lang) + "  " + VersionsText.forwardChevron(panel.env.lang),
            color = if (focused) st.focusText else st.textPrimary,
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)
        )
    }
}

@Composable
private fun HeaderRow(row: VersionsRow.Header, panel: VersionsPanel) {
    val st = panel.style
    val g = row.group
    val action = VersionsText.headerAction(g, panel.env.lang)
    FocusBox(
        panel, row.key, RoundedCornerShape(10.dp), Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp),
        onClick = { if (action != null) panel.state.toggleGroup(g.key) }
    ) { focused ->
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                VersionLabels.groupHeader(g, panel.env.lang), color = if (focused) st.focusText else st.textPrimary,
                fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 2, modifier = Modifier.weight(1f)
            )
            if (action != null) {
                Text(action, color = if (focused) st.focusText else st.textMuted, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun EntryRow(row: VersionsRow.Entry, panel: VersionsPanel) {
    val item = row.item
    val env = panel.env
    val st = panel.style
    val open = item.id in panel.state.detailsOpen
    val playing = item.id == panel.playingId
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        FocusBox(
            panel, row.key, RoundedCornerShape(10.dp), Modifier.weight(1f),
            selected = playing, onClick = { panel.onPlay(item) }
        ) { focused ->
            val muted = if (focused) st.focusText.copy(alpha = 0.78f) else st.textMuted
            Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        VersionsText.rowTitle(item, env.lang), color = if (focused) st.focusText else st.textPrimary,
                        fontSize = 14.sp, fontWeight = if (focused || playing) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    VersionsText.sizeText(item, env.lang)?.let {
                        Spacer(Modifier.width(8.dp))
                        Text(it, color = if (focused) st.focusText else st.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
                Text(VersionsText.rowMeta(item, env, playing), color = muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (open) {
                    val d = remember(item, env.lang) { VersionLabels.details(item, env.lang) }
                    if (d.technical.isNotBlank()) Text(d.technical, color = muted, fontSize = 11.sp, maxLines = 2)
                    Text(d.filename, color = muted.copy(alpha = 0.7f), fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        SideAction(panel, VersionsText.detailsLabel(open, env.lang), accent = false) { panel.state.toggleDetails(item.id) }
        if (panel.canOrder(item)) {
            SideAction(panel, VersionsText.orderLabel(env.lang), accent = true) { panel.onOrder(item) }
        }
    }
}

/** The sticky filter/sort strip: one focus stop per chip, scrolls sideways with the D-pad. */
@Composable
internal fun VersionsChipStrip(panel: VersionsPanel) {
    val st = panel.style
    Row(
        Modifier.fillMaxWidth().background(st.strip).horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Chip(panel, "simple", VersionsText.backChevron(panel.env.lang) + " " + VersionsText.backToSimpleLabel(panel.env.lang), false) { panel.state.changeMode(VersionsViewMode.SIMPLE) }
        panel.chips.forEach { c -> Chip(panel, c.key, c.label, c.selected) { panel.state.toggleChip(c.key) } }
    }
}

@Composable
private fun Chip(panel: VersionsPanel, key: String, label: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val st = panel.style
    val focusKey = VersionsRow.CHIP_PREFIX + key
    val shape = RoundedCornerShape(50)
    Text(
        text = label,
        color = if (focused) st.focusText else if (selected) st.chipOnText else st.textPrimary,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(shape)
            .background(if (focused) st.focusFill else if (selected) st.chipOnFill else st.rowFill)
            .border(if (focused) 2.dp else 1.dp, if (focused) st.focusFill else st.border, shape)
            .safeFocusTarget(panel.targetFor(focusKey))
            .reach("version_chip_$key")
            .onFocusChanged {
                focused = it.isFocused
                panel.onFocusChanged(focusKey, it.isFocused)
            }
            .onPreviewKeyEvent { panel.onChipKey(it, focusKey) }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    )
}

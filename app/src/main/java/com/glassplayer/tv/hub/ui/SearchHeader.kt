package com.glassplayer.tv.hub.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.focus.SafeFocus
import kotlinx.coroutines.flow.first

/** Focus requesters of the header row, owned by the screen. */
internal class SearchHeaderFocus(
    val back: FocusRequester,
    val field: FocusRequester,
    val clear: FocusRequester,
    val mic: FocusRequester
)

/**
 * IME options of the search field. The on-screen keyboard must open only on OK/Enter/Clear (which set `editing`),
 * never on plain focus: otherwise D-pad Up/Down into the field pops the IME and traps the arrows.
 */
@OptIn(ExperimentalFoundationApi::class)
internal fun searchFieldKeyboardOptions(editing: Boolean = false): KeyboardOptions =
    KeyboardOptions(imeAction = ImeAction.Search, showKeyboardOnFocus = editing)

/** Non-Compose bridge state: last text seen on the field, and field edits the hoisted query has not echoed yet. */
private class QuerySync(var seen: String, val inflight: ArrayDeque<String> = ArrayDeque())

/** The one header row: Back, search field, mic. Down from any of them lands on [below]. */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun SearchTopRow(
    query: String,
    isSearching: Boolean,
    showClear: Boolean,
    isCompact: Boolean,
    focus: SearchHeaderFocus,
    below: FocusRequester,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onVoiceClick: (() -> Unit)?
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    // The state-based field starts its platform input session only on a tap or on focus when showKeyboardOnFocus is true;
    // an IME raised any other way (a platform show call) is bound to no editor and BACK falls through to the activity.
    // So the field is readOnly (no session, no keyboard on plain focus) until OK/Enter/Clear flips [editing], which makes
    // it writeable with showKeyboardOnFocus = true: the field then starts its OWN session and shows the IME.
    var editing by remember { mutableStateOf(false) }
    val startEditing = { editing = true }
    val imeVisible by rememberUpdatedState(WindowInsets.isImeVisible)
    LaunchedEffect(editing) {
        if (editing) {
            // Only drop back to readOnly after the IME has actually shown and then hidden (BACK), never before it showed.
            snapshotFlow { imeVisible }.first { it }
            snapshotFlow { imeVisible }.first { !it }
            editing = false
        }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val endward = rememberEndwardKey()
    val startward = startwardKey(rtl)
    var fieldFocused by remember { mutableStateOf(false) }
    var clearFocused by remember { mutableStateOf(false) }
    val shape = HubShape.Pill

    // State-based field (the legacy value overload ignores showKeyboardOnFocus). Two-way sync with the hoisted [query]:
    // field edits are pushed up once each; a query that is not the echo of a pending edit is external (clear, voice,
    // restore) and replaces the field text with the cursor at the end.
    val fieldState = rememberTextFieldState(query)
    val sync = remember { QuerySync(query) }
    val latestOnQueryChange by rememberUpdatedState(onQueryChange)
    LaunchedEffect(query) {
        val echo = sync.inflight.indexOf(query)
        if (echo >= 0) {
            repeat(echo + 1) { sync.inflight.removeFirst() }
        } else if (fieldState.text.toString() != query) {
            sync.inflight.clear()
            sync.seen = query
            fieldState.setTextAndPlaceCursorAtEnd(query)
        }
    }
    LaunchedEffect(fieldState) {
        snapshotFlow { fieldState.text.toString() }.collect { text ->
            if (text != sync.seen) {
                sync.seen = text
                sync.inflight.addLast(text)
                latestOnQueryChange(text)
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(SearchDimens.FIELD_ROW.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp)
    ) {
        SearchBackButton(
            isCompact = isCompact,
            onClick = onBack,
            modifier = Modifier
                .focusRequester(focus.back)
                .focusProperties { down = below }
                .reach("back")
        )

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(shape)
                .background(
                    when {
                        palette.isLight -> Color(0xF0FFFFFF)
                        fieldFocused -> Color(0xDC1B2232)
                        else -> Color(0xBD121620)
                    }
                )
                .border(
                    if (fieldFocused) HubFocus.OutlineWidth else HubStroke.Hairline,
                    if (fieldFocused) palette.focusFill else palette.borderSubtle,
                    shape
                )
                .padding(horizontal = if (isCompact) 14.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = stringResource(R.string.home_top_search),
                tint = if (fieldFocused) palette.textPrimary else palette.textSecondary,
                modifier = Modifier.size(18.dp)
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(if (isCompact) R.string.home_search_placeholder_short else R.string.home_search_placeholder),
                        color = palette.textMuted,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    state = fieldState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = TextStyle(color = palette.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(palette.textPrimary),
                    readOnly = !editing,
                    keyboardOptions = searchFieldKeyboardOptions(editing),
                    onKeyboardAction = KeyboardActionHandler { onSubmit() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus.field)
                        .focusProperties {
                            down = below
                            start = focus.back
                            if (showClear) end = focus.clear else if (onVoiceClick != null) end = focus.mic
                        }
                        .onFocusChanged {
                            fieldFocused = it.isFocused
                            if (!it.isFocused) editing = false
                        }
                        .reach("search_field")
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionCenter -> {
                                    startEditing()
                                    true
                                }
                                Key.Enter, Key.NumPadEnter -> {
                                    if (query.isNotBlank()) onSubmit() else startEditing()
                                    true
                                }
                                endward -> when {
                                    showClear -> SafeFocus.requestNow(focus.clear)
                                    onVoiceClick != null -> SafeFocus.requestNow(focus.mic)
                                    else -> false
                                }
                                // With text in the field the cursor keeps this key.
                                startward -> query.isEmpty() && SafeFocus.requestNow(focus.back)
                                Key.Escape, Key.Delete -> if (showClear) {
                                    onClear()
                                    true
                                } else {
                                    false
                                }
                                Key.DirectionDown -> SafeFocus.requestNow(below)
                                else -> false
                            }
                        }
                )
            }
            if (isSearching) {
                CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
            }
            if (showClear) {
                Row(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(shape)
                        .background(if (clearFocused) palette.focusFill else palette.pillFill)
                        .then(if (!clearFocused) Modifier.border(HubStroke.Hairline, palette.borderSubtle, shape) else Modifier)
                        .focusRequester(focus.clear)
                        .focusProperties {
                            start = focus.field
                            down = below
                            if (onVoiceClick != null) end = focus.mic
                        }
                        .onFocusChanged { clearFocused = it.isFocused }
                        .clickable {
                            onClear()
                            SafeFocus.requestNow(focus.field)
                            startEditing()
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.home_search_clear_cd),
                        tint = if (clearFocused) palette.focusText else palette.textSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(R.string.settings_clear),
                        color = if (clearFocused) palette.focusText else palette.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }

        if (onVoiceClick != null) {
            SearchVoiceMicOrb(
                onClick = onVoiceClick,
                modifier = Modifier
                    .focusRequester(focus.mic)
                    .focusProperties {
                        down = below
                        end = FocusRequester.Cancel
                    }
                    .reach("voice")
            )
        }
    }
}

@Composable
private fun SearchBackButton(isCompact: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val contentColor = if (focused) palette.focusText else palette.textPrimary
    val shape = HubShape.Pill

    Row(
        modifier = modifier
            .height(SearchDimens.FIELD_ROW.dp)
            .then(if (isCompact) Modifier.width(SearchDimens.FIELD_ROW.dp) else Modifier)
            .clip(shape)
            .background(if (focused) palette.focusFill else palette.pillFill)
            .then(if (!focused) Modifier.border(HubStroke.Hairline, palette.borderSubtle, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (isCompact) 0.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_cd_back),
            tint = contentColor,
            modifier = Modifier.size(18.dp)
        )
        if (!isCompact) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.settings_cd_back),
                color = contentColor,
                fontSize = 14.sp,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SearchVoiceMicOrb(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    var lastClickMs by remember { mutableStateOf(0L) }
    val contentColor = if (focused) palette.focusText else palette.textPrimary
    val shape = HubShape.Pill

    Row(
        modifier = modifier
            .height(SearchDimens.FIELD_ROW.dp)
            .defaultMinSize(minWidth = SearchDimens.FIELD_ROW.dp)
            .clip(shape)
            .background(if (focused) palette.focusFill else palette.pillFill)
            .then(if (!focused) Modifier.border(HubStroke.Hairline, palette.borderSubtle, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClickLabel = stringResource(R.string.home_search_voice_cd)) {
                val now = System.currentTimeMillis()
                if (now - lastClickMs >= 500L) {
                    lastClickMs = now
                    onClick()
                }
            }
            .padding(horizontal = if (focused) 14.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = stringResource(R.string.home_search_voice_cd),
            tint = contentColor,
            modifier = Modifier.size(20.dp)
        )
        AnimatedVisibility(
            visible = focused,
            enter = HubMotion.fadeIn() + expandHorizontally(HubMotion.spec()),
            exit = HubMotion.fadeOut() + shrinkHorizontally(HubMotion.spec())
        ) {
            Text(
                text = stringResource(R.string.home_search_speak),
                color = contentColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }
}

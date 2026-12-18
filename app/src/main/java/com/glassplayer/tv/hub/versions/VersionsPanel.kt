package com.glassplayer.tv.hub.versions

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.hub.data.TvProfile
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.ProfileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import androidx.compose.runtime.withFrameNanos

/** Which profile's remembered filters/sort/view the panel loads; bound once by the hub view model. */
object VersionProfileScope {
    @Volatile
    private var source: StateFlow<UserProfile>? = null

    fun bind(activeProfile: StateFlow<UserProfile>) {
        source = activeProfile
    }

    fun activeId(): String = source?.value?.id ?: ProfileStore.DEFAULT_PROFILE_ID
}

/** Everything the panel remembers between recompositions: view mode, filters, open groups/details, focus bookkeeping. */
@Stable
class VersionsPanelState internal constructor(
    private val store: VersionFilterStore?,
    private val profileId: String,
    caps: VersionDisplayCaps
) {
    var mode by mutableStateOf(store?.loadMode(profileId) ?: VersionsViewMode.DEFAULT)
        private set
    var filters by mutableStateOf((store?.load(profileId) ?: VersionFilterState.DEFAULT).withSupportedHdr(caps))
        private set
    var expanded by mutableStateOf<Set<GroupKey>>(emptySet())
        private set
    var detailsOpen by mutableStateOf<Set<String>>(emptySet())
        private set

    internal val requesters = HashMap<String, FocusRequester>()
    internal var lastFocusedKey: String? = null
    internal var hasFocus = false
    internal var lastOffset: Int? = null

    fun changeMode(next: VersionsViewMode) {
        mode = next
        store?.saveMode(profileId, next)
    }

    fun toggleChip(chipKey: String) {
        filters = VersionsChips.toggle(filters, chipKey)
        store?.save(profileId, filters)
    }

    fun toggleGroup(key: GroupKey) {
        expanded = if (key in expanded) expanded - key else expanded + key
    }

    fun toggleDetails(id: String) {
        detailsOpen = if (id in detailsOpen) detailsOpen - id else detailsOpen + id
    }
}

/**
 * The ONE versions UI model shared by the Detail page and the in-player sheet. It owns the rows, the chips and every
 * focus move; the host only supplies items, a list state, and what "play" and "order" do.
 */
@Stable
class VersionsPanel internal constructor(
    val items: List<VersionItem>,
    val env: VersionsEnv,
    val style: VersionsStyle,
    internal val state: VersionsPanelState,
    val rows: List<VersionsRow>,
    val chips: List<VersionChip>,
    private val listState: LazyListState,
    private val scope: CoroutineScope,
    private val stickyPx: Int,
    private val hostStartIndex: Int,
    private val entryKey: String?,
    private val entryFocus: FocusRequester?,
    val playingId: String?,
    val onPlay: (VersionItem) -> Unit,
    val onOrder: (VersionItem) -> Unit
) {
    val mode: VersionsViewMode get() = state.mode

    internal fun requesterFor(key: String): FocusRequester =
        if (entryFocus != null && key == entryKey) entryFocus else state.requesters.getOrPut(key) { FocusRequester() }

    internal fun onFocusChanged(key: String, focused: Boolean) {
        if (focused) {
            state.lastFocusedKey = key
            state.hasFocus = true
        } else if (state.lastFocusedKey == key) {
            state.hasFocus = false
        }
    }

    private fun hostOffset(): Int {
        for (info in listState.layoutInfo.visibleItemsInfo) {
            val k = (info.key as? String)?.takeIf { it.startsWith(LIST_KEY_PREFIX) } ?: continue
            val idx = rows.indexOfFirst { it.key == k.removePrefix(LIST_KEY_PREFIX) }
            if (idx >= 0) {
                state.lastOffset = info.index - idx
                return info.index - idx
            }
        }
        return state.lastOffset ?: hostStartIndex
    }

    private fun pageSize(): Int = (listState.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(1)

    /** Scrolls the row into the list if it is not composed yet, then moves focus to it (or to the chip). */
    suspend fun focusKey(key: String) {
        val target = if (key == VersionsRow.KEY_CHIPS) VersionsRow.FIRST_CHIP_KEY else key
        val rowKey = if (target.startsWith(VersionsRow.CHIP_PREFIX)) VersionsRow.KEY_CHIPS else target
        val idx = rows.indexOfFirst { it.key == rowKey }
        if (idx < 0) return
        val listKey = LIST_KEY_PREFIX + rowKey
        if (listState.layoutInfo.visibleItemsInfo.none { it.key == listKey }) {
            listState.scrollToItem(hostOffset() + idx, -stickyPx)
        }
        repeat(FOCUS_ATTEMPTS) {
            withFrameNanos { }
            if (runCatching { requesterFor(target).requestFocus(); true }.getOrDefault(false)) return
        }
    }

    fun launchFocus(key: String) {
        scope.launch { focusKey(key) }
    }

    /** DOWN / LEFT / paging keys on a row; true when consumed. Pure index math lives in [VersionsNav]. */
    internal fun onRowKey(ev: KeyEvent, key: String): Boolean {
        if (ev.type != KeyEventType.KeyDown) return false
        val index = rows.indexOfFirst { it.key == key }
        if (index < 0) return false
        if (state.mode == VersionsViewMode.FULL) {
            val dir = VersionsNav.pageDirection(ev.nativeKeyEvent.keyCode)
            if (dir != 0) {
                launchFocus(rows[VersionsNav.pageTarget(rows, index, dir, pageSize())].key)
                return true
            }
        }
        val target = when (ev.key) {
            Key.DirectionLeft -> VersionsNav.leftTarget(rows, index)
            Key.DirectionDown -> VersionsNav.downTarget(rows, index)
            else -> null
        } ?: return false
        launchFocus(rows[target].key)
        return true
    }

    internal fun chipFocusKeys(): Set<String> = chips.mapTo(HashSet()) { VersionsRow.CHIP_PREFIX + it.key } +
        (VersionsRow.CHIP_PREFIX + "simple")

    companion object {
        const val LIST_KEY_PREFIX = "vp:"
        private const val FOCUS_ATTEMPTS = 4
    }
}

/** Builds the panel for one host list. Call from the host's composition, then emit rows with [versionsPanelItems]. */
@Composable
fun rememberVersionsPanel(
    items: List<VersionItem>,
    env: VersionsEnv,
    style: VersionsStyle,
    listState: LazyListState,
    resetKey: Any? = null,
    playingId: String? = null,
    hostStartIndex: Int = 0,
    entryFocus: FocusRequester? = null,
    onPlay: (VersionItem) -> Unit,
    onOrder: (VersionItem) -> Unit
): VersionsPanel {
    val context = LocalContext.current
    val store = remember(context) { VersionFilterStore(context) }
    val profileId = VersionProfileScope.activeId()
    val state = remember(profileId, resetKey) { VersionsPanelState(store, profileId, env.caps) }
    val picks = remember(items) { VersionPicker.pick(items) }
    val rows = remember(items, picks, state.mode, state.filters, state.expanded) {
        VersionsRows.build(items, picks, state.mode, state.filters, state.expanded)
    }
    val chips = remember(state.filters, env) { VersionsChips.build(state.filters, env.caps, env.lang) }
    val scope = rememberCoroutineScope()
    val stickyPx = with(LocalDensity.current) { STICKY_CHIPS_HEIGHT_DP.dp.roundToPx() }
    val entryKey = remember(rows, playingId) { VersionsNav.initialKey(rows, playingId) }
    val panel = VersionsPanel(
        items, env, style, state, rows, chips, listState, scope, stickyPx, hostStartIndex,
        entryKey, entryFocus, playingId, onPlay, onOrder
    )
    // Focus is never lost when filtering / switching view: if the focused row vanished, land on the chips or first row.
    LaunchedEffect(rows, chips) {
        if (!state.hasFocus) return@LaunchedEffect
        val target = VersionsNav.restoreKey(state.lastFocusedKey, rows, panel.chipFocusKeys())
        if (target != null && target != state.lastFocusedKey) panel.focusKey(target)
    }
    return panel
}

/** Self-contained scrolling list for hosts that nest the panel inside another list (Detail page, in-player sheet). */
@Composable
fun VersionsPanelList(panel: VersionsPanel, listState: LazyListState, modifier: Modifier = Modifier) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) { versionsPanelItems(panel) }
}

private const val STICKY_CHIPS_HEIGHT_DP = 60

/** Device, display and language for the labels; read once per composition from the same sources the player uses. */
@Composable
fun rememberVersionsEnv(): VersionsEnv {
    val context = LocalContext.current
    val tag = LocalConfiguration.current.locales.get(0)?.toLanguageTag()
    return remember(context, tag) {
        val maker = Build.MANUFACTURER.orEmpty()
        VersionsEnv(
            caps = VersionDisplayCaps.current(
                supportsHdr10Plus = runCatching { TvProfile.current(context).supportsHdr10Plus }.getOrDefault(false),
                deviceLabel = maker
            ),
            device = DeviceInfo(maker, Build.MODEL.orEmpty()),
            lang = LabelLang.of(tag)
        )
    }
}

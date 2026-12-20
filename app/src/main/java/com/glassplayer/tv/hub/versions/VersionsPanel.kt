package com.glassplayer.tv.hub.versions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.hub.data.DeviceCaps
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.focus.FocusIntentOwner
import com.glassplayer.tv.hub.focus.FocusIntentScope
import com.glassplayer.tv.hub.focus.FocusMemory
import com.glassplayer.tv.hub.focus.SafeFocusTarget
import com.glassplayer.tv.hub.focus.rememberFocusIntentOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Which profile's remembered filters/sort/view the panel loads. HubViewModel binds its active-profile flow once at
 * construction; the panel reads it reactively so a profile switch loads that profile's own store.
 *
 * Root cause of the shared "default" store: this was never bound, so [activeId] always answered the default profile.
 */
object VersionProfileScope {
    private val UNBOUND = MutableStateFlow(UserProfile(id = ProfileStore.DEFAULT_PROFILE_ID, name = ""))

    @Volatile
    private var source: StateFlow<UserProfile>? = null

    fun bind(activeProfile: StateFlow<UserProfile>) {
        source = activeProfile
    }

    internal fun unbind() {
        source = null
    }

    fun activeId(): String = source?.value?.id ?: ProfileStore.DEFAULT_PROFILE_ID

    /** The active profile id, observed: recomposes the host when the viewer switches profile. */
    @Composable
    fun rememberActiveId(): String = (source ?: UNBOUND).collectAsState().value.id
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
    /** Bumped by each Back collapse; the panel then focuses the entry row of the view that is left. */
    internal var entryRequests by mutableIntStateOf(0)
        private set
    internal var entryRequestsHandled = 0

    internal val targets = HashMap<String, SafeFocusTarget>()
    internal val memory = FocusMemory()
    /** Focus keys mounted for the rows/chips of the latest composition (written during composition, read on focus loss). */
    @Volatile
    internal var live: Set<String> = emptySet()
    internal var prevRows: List<VersionsRow> = emptyList()
    internal var prevChipKeys: List<String> = emptyList()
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

    /** True while something is opened up that Back should close before it leaves the screen. */
    val canCollapse: Boolean
        get() = detailsOpen.isNotEmpty() || expanded.isNotEmpty() || mode == VersionsViewMode.FULL

    /** Closes one level, innermost first. Not saved: the remembered view choice stays. */
    fun collapseOneStep(): Boolean {
        when {
            detailsOpen.isNotEmpty() -> detailsOpen = emptySet()
            expanded.isNotEmpty() -> expanded = emptySet()
            mode == VersionsViewMode.FULL -> mode = VersionsViewMode.SIMPLE
            else -> return false
        }
        entryRequests++
        return true
    }

    /** Forgets open groups / details whose rows are gone, so Back never "closes" something invisible. */
    internal fun retainVisible(rows: List<VersionsRow>) {
        detailsOpen = detailsOpen intersect rows.mapNotNullTo(HashSet()) { (it as? VersionsRow.Entry)?.item?.id }
        expanded = expanded intersect rows.mapNotNullTo(HashSet()) { (it as? VersionsRow.Header)?.group?.key }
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
    private val hostStartIndex: Int,
    private val entryKey: String?,
    val playingId: String?,
    val layoutDirection: LayoutDirection,
    /** False where "Order" has no real action (the in-player sheet): the button is hidden, never a silent no-op. */
    val allowOrder: Boolean,
    val onPlay: (VersionItem) -> Unit,
    val onOrder: (VersionItem) -> Unit,
    /** The host screen's ONE focus owner (Detail passes its own); a standalone sheet gets one of its own. */
    private val focus: FocusIntentOwner = FocusIntentOwner(scope)
) {
    val mode: VersionsViewMode get() = state.mode

    val canCollapse: Boolean get() = state.canCollapse

    /** Back inside the panel: closes one level; focus then moves to the entry row once the new rows exist. */
    fun collapseOnBack(): Boolean = state.collapseOneStep()

    internal fun canOrder(item: VersionItem): Boolean = allowOrder && AvailabilityResolver.canOrder(item)

    /** One stable target per key: a target shared between rows would be left "detached" when it moved. */
    internal fun targetFor(key: String): SafeFocusTarget = state.targets.getOrPut(key) { SafeFocusTarget() }

    internal fun onFocusChanged(key: String, focused: Boolean) {
        if (focused) state.memory.onFocused(key) else state.memory.onFocusLost(key, state.live)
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

    /** Version rows on screen less one; a host list also holds items that are not versions. */
    private fun pageSize(): Int = (listState.layoutInfo.visibleItemsInfo.count {
        (it.key as? String)?.startsWith(LIST_KEY_PREFIX) == true
    } - 1).coerceAtLeast(1)

    /**
     * Where UP from the section below the panel lands: the last focusable row (the chip strip when filters hid every
     * copy). False when there is nothing to move to, so the caller must not consume the key.
     */
    fun focusLast(): Boolean {
        val last = rows.lastOrNull { it !is VersionsRow.NoMatch } ?: return false
        // The Order button under an orderable pick is the lowest stop: not consumed, so the default search lands on it.
        if (VersionsNav.hasOrderAction(last) { canOrder(it) }) return false
        launchFocus(last.key)
        return true
    }

    /**
     * Scrolls the row into the list if it is not composed yet, then moves focus to it (or to the chip). Runs inside an
     * intent of the host's [FocusIntentOwner]: when that intent is superseded it stops without touching focus.
     */
    internal suspend fun focusRowIn(intent: FocusIntentScope, key: String): Boolean {
        val target = if (key == VersionsRow.KEY_CHIPS) VersionsRow.FIRST_CHIP_KEY else key
        val rowKey = if (target.startsWith(VersionsRow.CHIP_PREFIX)) VersionsRow.KEY_CHIPS else target
        val idx = rows.indexOfFirst { it.key == rowKey }
        if (idx < 0) return false
        val listKey = LIST_KEY_PREFIX + rowKey
        if (listState.layoutInfo.visibleItemsInfo.none { it.key == listKey }) {
            listState.scrollToItem(hostOffset() + idx)
        }
        if (!intent.live) return false
        return intent.focus(targetFor(target), FOCUS_ATTEMPTS)
    }

    /** Key handlers: a new move supersedes the one still waiting for its row, so a stale move can never land. */
    fun launchFocus(key: String) {
        focus.request { focusRowIn(this, key) }
    }

    /** Waits for the entry row (the playing copy / first pick) to be placed, then focuses it. */
    suspend fun focusEntryIn(intent: FocusIntentScope): Boolean = entryKey?.let { focusRowIn(intent, it) } ?: false

    /** UP / DOWN / start-side / paging keys on a row; true when consumed. Pure index math lives in [VersionsNav]/[rowKeyAction]. */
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
        val step = when (ev.key) {
            Key.DirectionDown -> 1
            Key.DirectionUp -> -1
            else -> 0
        }
        if (step != 0) {
            // A pick card has its Order button underneath: DOWN must reach it, and UP from the next row must too.
            if (VersionsNav.orderBetween(rows, index, step) { canOrder(it) }) return false
            val neighbour = VersionsNav.stepTarget(rows, index, step) ?: return false
            launchFocus(rows[neighbour].key)
            return true
        }
        val header = VersionsNav.leftTarget(rows, index)
        if (header == null || rowKeyAction(ev.key, layoutDirection, true, false) != RowKeyAction.TO_GROUP_HEADER) return false
        launchFocus(rows[header].key)
        return true
    }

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
    allowOrder: Boolean = true,
    onPlay: (VersionItem) -> Unit,
    onOrder: (VersionItem) -> Unit = {},
    /** Row to enter on without marking it as playing (returning from the player). */
    focusId: String? = null,
    /** The host screen's focus owner, so the panel and the page never run two independent focus requests. */
    focusOwner: FocusIntentOwner? = null
): VersionsPanel {
    val context = LocalContext.current
    val store = remember(context) { VersionFilterStore(context) }
    val profileId = VersionProfileScope.rememberActiveId()
    val state = remember(profileId, resetKey) { VersionsPanelState(store, profileId, env.caps) }
    val picks = remember(items) { VersionPicker.pick(items) }
    val rows = remember(items, picks, state.mode, state.filters, state.expanded) {
        VersionsRows.build(items, picks, state.mode, state.filters, state.expanded)
    }
    val chips = remember(state.filters, env) { VersionsChips.build(state.filters, env.caps, env.lang) }
    val chipKeys = VersionsFocusPlan.chipFocusKeys(chips)
    state.live = VersionsFocusPlan.liveKeys(rows, chipKeys)
    val scope = rememberCoroutineScope()
    val ownOwner = rememberFocusIntentOwner()
    val owner = focusOwner ?: ownOwner
    val entryKey = remember(rows, playingId, focusId) { VersionsNav.initialKey(rows, playingId ?: focusId) }
    val panel = VersionsPanel(
        items, env, style, state, rows, chips, listState, scope, hostStartIndex,
        entryKey, playingId, LocalLayoutDirection.current, allowOrder, onPlay, onOrder, owner
    )
    // Focus is never lost when filtering / switching view: when the remembered key unmounts, land on its named fallback.
    LaunchedEffect(rows, chips, state.entryRequests) {
        state.retainVisible(rows)
        val oldRows = state.prevRows
        val oldChips = state.prevChipKeys
        state.prevRows = rows
        state.prevChipKeys = chipKeys
        if (state.entryRequestsHandled != state.entryRequests) {
            state.entryRequestsHandled = state.entryRequests
            owner.request { panel.focusEntryIn(this) }
            return@LaunchedEffect
        }
        val target = state.memory.restoreTarget(state.live) { last ->
            VersionsFocusPlan.resolve(last, oldRows, oldChips, rows, chipKeys)
        }
        if (target != null) owner.request { panel.focusRowIn(this, target) }
    }
    return panel
}

/** Self-contained scrolling list for the in-player sheet. A scrolling page uses [versionsPanelItems] instead. */
@Composable
fun VersionsPanelList(panel: VersionsPanel, listState: LazyListState, modifier: Modifier = Modifier) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) { versionsPanelItems(panel) }
}

/** Device, display and language for the labels; read once per composition from the same sources the player uses. */
@Composable
fun rememberVersionsEnv(): VersionsEnv {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val tag = config.locales.get(0)?.toLanguageTag()
    // The activity handles these changes itself (no recreate), so each one must be a key or the read goes stale.
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
    return remember(context, tag, config.fontScale, density, direction) {
        VersionsEnv(caps = VersionDisplayCaps.from(DeviceCaps.read(context)), lang = LabelLang.of(tag))
    }
}

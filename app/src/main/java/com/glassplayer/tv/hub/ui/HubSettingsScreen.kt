package com.glassplayer.tv.hub.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.AddonHealthStatus
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.RdAccountInfo
import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.data.ServiceHealthChecker
import com.glassplayer.tv.hub.data.SetupReadiness
import com.glassplayer.tv.hub.data.ServiceHealthResult
import com.glassplayer.tv.hub.data.UserProfile
import kotlinx.coroutines.launch

private enum class PinGate { CHANGE, REMOVE, DELETE, KIDS_OFF }

/** Description for the Real-Debrid card; null when Kids Mode hides the connect action and there is no account. */
internal fun rdCardDescriptionRes(hasRdAuth: Boolean, hideDeviceSettings: Boolean): Int? = when {
    hasRdAuth -> R.string.settings_rd_connected_desc
    hideDeviceSettings -> null
    else -> R.string.settings_rd_connect_desc
}

/** The share note explains how to connect from a phone, so it is dead text in Kids Mode with no account. */
internal fun showRdShareNote(hasRdAuth: Boolean, hideDeviceSettings: Boolean): Boolean =
    hasRdAuth || !hideDeviceSettings

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HubSettingsScreen(
    /** Category to land on; null = default (Picture & sound). Only the Finish-setup entry passes SETUP_QR. */
    initialCategory: SettingsCategory? = null,
    state: HubSettingsUiState,
    profiles: List<UserProfile> = emptyList(),
    activeProfile: UserProfile? = null,
    rdAccountInfo: RdAccountInfo? = null,
    addonHealth: List<AddonHealthStatus> = emptyList(),
    isCheckingAddons: Boolean = false,
    currentAppVersion: String = "3.4.2",
    availableUpdate: AppUpdateInfo? = null,
    isCheckingUpdate: Boolean = false,
    updateDownloadProgress: Int? = null,
    openAiKeyTestStatus: KeyTestStatus? = null,
    isTestingOpenAiKey: Boolean = false,
    measuredWifiMbps: Int = 0,
    isTestingWifiSpeed: Boolean = false,
    onTestWifiSpeed: (() -> Unit)? = null,
    onBack: () -> Unit,
    onStartLanServer: () -> Unit,
    onStopLanServer: () -> Unit,
    onResetPhoneLink: () -> Unit = {},
    onClearRecentSearches: () -> Unit = {},
    onTestOpenAiKey: () -> Unit = {},
    onStartRdAuth: () -> Unit,
    onDisconnectRd: () -> Unit,
    onStartTraktAuth: () -> Unit,
    onDisconnectTrakt: () -> Unit,
    onSyncTraktNow: (suspend () -> Unit)? = null,
    onSelectRegion: (String) -> Unit,
    onSelectSubtitleLang: (String) -> Unit,
    onSelectAudioLang: (String) -> Unit = {},
    onSelectDolbyVision: (Boolean) -> Unit,
    onSelectHideCamStreams: (Boolean) -> Unit = {},
    onSelectAlwaysChooseSource: (Boolean) -> Unit = {},
    onOpenCloud: () -> Unit = {},
    onSelectThemeMode: (String) -> Unit = {},
    onSelectHomeLayout: (String) -> Unit = {},
    onSelectAmbientScreensaver: (Boolean) -> Unit = {},
    onSelectAutoDayNightTheme: (Boolean) -> Unit = {},
    onSelectHdrMode: (String) -> Unit = {},
    detectedHdrLabel: String = "HDR10+",
    onSelectCinemaClarity: (String) -> Unit = {},
    watchPartyRoomCode: String? = null,
    onToggleWatchParty: () -> Unit = {},
    onOpenProfilePicker: () -> Unit = {},
    onCreateProfile: (name: String, avatarColorHex: Long, isKids: Boolean) -> Unit = { _, _, _ -> },
    /** [currentPin] is the verified PIN when Kids mode is turned off on a protected profile. */
    onToggleActiveKidsMode: (currentPin: String?) -> Unit = {},
    adultPin: AdultPinGate = AdultPinGate(),
    onSetActiveProfilePin: (newPin: String?, currentPin: String?) -> Unit = { _, _ -> },
    onVerifyActiveProfilePin: (String) -> Boolean = { false },
    activeProfilePinLockoutMs: () -> Long = { 0L },
    onDeleteActiveProfile: (currentPin: String?) -> Unit = {},
    pinGrace: PinGraceControls = PinGraceControls(),
    onRecheckAddons: () -> Unit = {},
    onCheckForUpdate: () -> Unit = {},
    onInstallUpdate: () -> Unit = {}
) {
    // Ensure LanConfigServer is running when Settings opens and bound to PlayerPrefs for Family Skip-List URL;
    // HubViewModel stops it on background/close so Phone Remote (/remote) and Send to TV (/play) stay reachable.
    val settingsAppContext = LocalContext.current.applicationContext
    LaunchedEffect(settingsAppContext) {
        val prefs = PlayerPrefs(settingsAppContext)
        LanConfigServer.bindFamilySkipListStorage(
            reader = { prefs.familySkipListUrl },
            writer = { url -> prefs.familySkipListUrl = url }
        )
        onStartLanServer()
    }

    val landingCategory = remember { takeReturnSettingsCategory().let { left -> resolveInitialSettingsCategory(initialCategory ?: left) } }
    var selectedCategory by remember { mutableStateOf(landingCategory) }
    val landing = remember { SettingsLanding(landingCategory) }
    val sidebarScrollState = rememberScrollState()
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val compactRowState = androidx.compose.foundation.lazy.rememberLazyListState() // compact chip row: off-screen chips have no focus target until scrolled in
    val sidebarRequesters = remember {
        SettingsCategory.entries.associateWith { FocusRequester() }
    }
    val sidebarChain = remember { paneChain(SettingsCategory.entries.map { sidebarRequesters.getValue(it) }) }
    val setupFirstFocus = remember { com.glassplayer.tv.hub.focus.SafeFocusTarget() }
    val addProfilePillFocus = remember { FocusRequester() }
    val pinPillFocus = remember { FocusRequester() }
    val accountsFirstFocus = remember { FocusRequester() }
    val playbackFirstFocus = remember { FocusRequester() }
    val orderQrPillFocus = remember { FocusRequester() }

    val activeSidebarFocus = sidebarRequesters.getValue(selectedCategory)
    fun paneFocusFor(category: SettingsCategory): FocusRequester = when (category) {
        SettingsCategory.SETUP_QR -> setupFirstFocus.requester
        SettingsCategory.PROFILES_PIN -> addProfilePillFocus
        SettingsCategory.ACCOUNTS_ADDONS -> accountsFirstFocus
        else -> playbackFirstFocus
    }
    val paneFocusScope = rememberCoroutineScope()

    var showOrderQrModal by remember(kidsHides(KidsFeature.MOVIE_NIGHT)) { mutableStateOf(false) }
    var hadOrderQrModal by remember { mutableStateOf(false) }
    var showCreateProfileModal by remember { mutableStateOf(false) }
    var hadCreateProfileModal by remember { mutableStateOf(false) }
    var showSetPinModal by remember { mutableStateOf(false) }
    var pinGate by remember { mutableStateOf<PinGate?>(null) }
    var pinGateError by remember { mutableStateOf<String?>(null) }
    var verifiedCurrentPin by remember { mutableStateOf<String?>(null) }
    var hadSetPinModal by remember { mutableStateOf(false) }
    val pinGraceState = remember(pinGrace) { PinGraceState(pinGrace) }
    val kidsExit = remember(activeProfile?.id) { KidsExitState(adultPin.kidsExit) }

    LaunchedEffect(Unit) {
        focusSettingsCategory(sidebarRequesters.getValue(landingCategory), compactRowState.takeIf { isCompact }, landingCategory)
        // A landing category near the end of the list must be fully visible above the pinned footer.
        if (landingCategory != SettingsCategory.PICTURE_SOUND) {
            withFrameNanos { }
            sidebarScrollState.animateScrollTo(sidebarScrollState.maxValue)
        }
    }

    LaunchedEffect(showOrderQrModal) {
        if (showOrderQrModal) hadOrderQrModal = true
        else if (hadOrderQrModal) {
            hadOrderQrModal = false
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(orderQrPillFocus)
        }
    }
    LaunchedEffect(showCreateProfileModal) {
        if (showCreateProfileModal) hadCreateProfileModal = true
        else if (hadCreateProfileModal) {
            hadCreateProfileModal = false
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(addProfilePillFocus)
        }
    }
    LaunchedEffect(showSetPinModal) {
        if (showSetPinModal) hadSetPinModal = true
        else if (hadSetPinModal) {
            hadSetPinModal = false
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(pinPillFocus)
        }
    }

    val creds = state.credentials
    val landingState = SettingsLandingState(creds.hdrMode, creds.preferredSubtitleLang, activeProfile?.name, currentAppVersion)
    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    val canvasColor = palette.canvas
    val ambientGlowColor = when (themeMode) {
        HubThemeMode.PURE_OLED -> Color(0xFF1E3A5F)
        HubThemeMode.MINIMAL_GLASS -> Color(0xFF1E3A5F)
        HubThemeMode.WARM_CINEMA -> Color(0xFF4A3219)
        HubThemeMode.DAYLIGHT_PAPER -> Color(0xFF93C5FD)
    }
    val ambientGlowAlpha = when (themeMode) {
        HubThemeMode.PURE_OLED -> 0.12f
        HubThemeMode.MINIMAL_GLASS -> 0.24f
        HubThemeMode.WARM_CINEMA -> 0.22f
        HubThemeMode.DAYLIGHT_PAPER -> 0.14f
    }
    val glassContainerBorder = remember(palette.isLight) {
        if (palette.isLight) {
            Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = 0.13f), Color.Black.copy(alpha = 0.05f))
            )
        } else {
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.06f))
            )
        }
    }
    val sidebarGlassFill = when {
        palette.isLight -> Color(0xF5FFFFFF)
        themeMode == HubThemeMode.PURE_OLED -> Color(0xE60B0E15)
        else -> palette.surface.copy(alpha = 0.88f)
    }
    val detailPaneGlassFill = when {
        palette.isLight -> Color(0xFAFFFFFF)
        themeMode == HubThemeMode.PURE_OLED -> Color(0xE60D1119)
        else -> palette.surface.copy(alpha = 0.90f)
    }

    val paneBody: @Composable () -> Unit = {
        when (selectedCategory) {
            SettingsCategory.SETUP_QR -> SetupQrPane(
                state = state,
                creds = creds,
                isCompact = isCompact,
                firstFocus = setupFirstFocus,
                onDone = onBack,
                onRefreshQr = onStartLanServer,
                onResetPhoneLink = onResetPhoneLink
            )

            SettingsCategory.PROFILES_PIN -> ProfilesPinPane(
                profiles = profiles,
                activeProfile = activeProfile,
                isCompact = isCompact,
                addProfileFocus = addProfilePillFocus,
                pinPillFocus = pinPillFocus,
                onOpenCreateProfile = { showCreateProfileModal = true },
                onOpenProfilePicker = { returnFocus.save("settings", selectedCategory.name); onOpenProfilePicker() },
                onOpenSetPin = {
                    if (activeProfile?.hasPin == true) pinGate = PinGate.CHANGE else showSetPinModal = true
                },
                onRemovePin = {
                    if (activeProfile?.hasPin == true) pinGate = PinGate.REMOVE else onSetActiveProfilePin(null, null)
                },
                onToggleActiveKidsMode = {
                    // An adult's PIN, when one guards this, comes instead of the Kids profile's own.
                    if (!kidsExit.ask(activeProfile, delete = false)) {
                        if (activeProfile?.let(ProfilePinPolicy::kidsOffNeedsPin) == true) pinGate = PinGate.KIDS_OFF else onToggleActiveKidsMode(null)
                    }
                },
                onDeleteActiveProfile = {
                    if (!kidsExit.ask(activeProfile, delete = true)) {
                        if (activeProfile?.hasPin == true) pinGate = PinGate.DELETE else onDeleteActiveProfile(null)
                    }
                },
                onClearRecentSearches = onClearRecentSearches,
                pinGraceRow = { PinGraceRow(pinGraceState) }
            )

            SettingsCategory.ACCOUNTS_ADDONS -> AccountsAddonsPane(
                state = state,
                creds = creds,
                rdAccountInfo = rdAccountInfo,
                addonHealth = addonHealth,
                isCheckingAddons = isCheckingAddons,
                openAiKeyTestStatus = openAiKeyTestStatus,
                isTestingOpenAiKey = isTestingOpenAiKey,
                isCompact = isCompact,
                firstFocusRequester = accountsFirstFocus,
                onStartRdAuth = onStartRdAuth,
                onDisconnectRd = onDisconnectRd,
                onOpenCloud = { returnFocus.save("settings", selectedCategory.name); onOpenCloud() },
                onStartTraktAuth = onStartTraktAuth,
                onDisconnectTrakt = onDisconnectTrakt,
                onSyncTraktNow = onSyncTraktNow,
                onRecheckAddons = onRecheckAddons,
                onTestOpenAiKey = onTestOpenAiKey
            )

            else -> key(selectedCategory) { PlaybackAppPane(
                part = selectedCategory.part ?: PlaybackPart.PICTURE_SOUND,
                creds = creds,
                currentAppVersion = currentAppVersion,
                availableUpdate = availableUpdate,
                isCheckingUpdate = isCheckingUpdate,
                updateDownloadProgress = updateDownloadProgress,
                measuredWifiMbps = measuredWifiMbps,
                isTestingWifiSpeed = isTestingWifiSpeed,
                onTestWifiSpeed = onTestWifiSpeed,
                isCompact = isCompact,
                firstFocusRequester = playbackFirstFocus,
                onSelectDolbyVision = onSelectDolbyVision,
                onSelectSubtitleLang = onSelectSubtitleLang,
                onSelectAudioLang = onSelectAudioLang,
                onSelectHideCamStreams = onSelectHideCamStreams,
                onSelectAlwaysChooseSource = onSelectAlwaysChooseSource,
                onSelectThemeMode = onSelectThemeMode,
                onSelectHomeLayout = onSelectHomeLayout,
                onSelectAmbientScreensaver = onSelectAmbientScreensaver,
                onSelectAutoDayNightTheme = onSelectAutoDayNightTheme,
                onSelectHdrMode = onSelectHdrMode,
                detectedHdrLabel = detectedHdrLabel,
                onSelectCinemaClarity = onSelectCinemaClarity,
                watchPartyRoomCode = watchPartyRoomCode,
                onToggleWatchParty = onToggleWatchParty,
                onSelectRegion = onSelectRegion,
                onCheckForUpdate = onCheckForUpdate,
                onInstallUpdate = onInstallUpdate
            ) }
        }
    }
    val activePaneContent: @Composable () -> Unit = { SettingsPaneHost(activeSidebarFocus, isCompact, paneBody) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) landing.onUserKey(it.nativeKeyEvent.repeatCount); false }
            .background(canvasColor)
            .drawBehind {
                val radius = maxOf(size.width, size.height) * 0.72f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ambientGlowColor.copy(alpha = ambientGlowAlpha),
                            ambientGlowColor.copy(alpha = ambientGlowAlpha * 0.42f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.22f, size.height * 0.18f),
                        radius = radius.coerceAtLeast(1f)
                    )
                )
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (isCompact) 16.dp else 48.dp,
                    vertical = if (isCompact) 16.dp else 28.dp
                ),
            verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 24.dp)
        ) {
            if (isCompact) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SettingsCompactGlassBackButton(onClick = onBack, modifier = Modifier.reach("back"))
                        HubSectionHeader(stringResource(R.string.settings_title), modifier = Modifier.weight(1f), sidePadding = HubSpace.None, bottomPadding = HubSpace.None)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val activeWp = watchPartyRoomCode?.takeIf { it.isNotBlank() }
                        if (!kidsHides(KidsFeature.WATCH_PARTY)) HubGlassPill(
                            label = if (activeWp != null) stringResource(R.string.settings_watch_party_room, activeWp) else stringResource(R.string.settings_watch_party),
                            icon = if (activeWp != null) Icons.Rounded.Close else Icons.Rounded.Groups,
                            selected = activeWp != null,
                            borderless = activeWp == null,
                            horizontalPadding = 12.dp,
                            verticalPadding = 8.dp,
                            onClick = onToggleWatchParty,
                            modifier = Modifier.reach("watch_party")
                        )
                        if (!kidsHides(KidsFeature.MOVIE_NIGHT)) HubGlassPill(
                            label = stringResource(R.string.settings_phone_movie_night),
                            icon = Icons.Rounded.QrCode2,
                            borderless = true,
                            horizontalPadding = 12.dp,
                            verticalPadding = 8.dp,
                            onClick = {
                                onStartLanServer()
                                showOrderQrModal = true
                            },
                            modifier = Modifier.focusRequester(orderQrPillFocus).reach("movie_night_qr")
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Weighted, so the pills are measured first and are never crushed at large font scales.
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        HubSectionHeader(stringResource(R.string.settings_title), sidePadding = HubSpace.None, bottomPadding = HubSpace.None)
                        Text(
                            text = stringResource(R.string.settings_screen_tagline),
                            color = palette.textMuted,
                            fontSize = HubType.Body,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val activeWp = watchPartyRoomCode?.takeIf { it.isNotBlank() }
                        if (!kidsHides(KidsFeature.WATCH_PARTY)) HubGlassPill(
                            label = if (activeWp != null) stringResource(R.string.settings_watch_party_room, activeWp) else stringResource(R.string.settings_watch_party),
                            icon = if (activeWp != null) Icons.Rounded.Close else Icons.Rounded.Groups,
                            selected = activeWp != null,
                            borderless = activeWp == null,
                            onClick = onToggleWatchParty,
                            modifier = Modifier.reach("watch_party")
                        )
                        if (!kidsHides(KidsFeature.MOVIE_NIGHT)) HubGlassPill(
                            label = stringResource(R.string.settings_phone_movie_night),
                            icon = Icons.Rounded.QrCode2,
                            borderless = true,
                            onClick = {
                                onStartLanServer()
                                showOrderQrModal = true
                            },
                            modifier = Modifier.focusRequester(orderQrPillFocus).reach("movie_night_qr")
                        )
                    }
                }
            }

            if (isCompact) {
                LazyRow(
                    state = compactRowState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(HubShape.Pill)
                        .background(sidebarGlassFill)
                        .border(HubStroke.Hairline, glassContainerBorder, HubShape.Pill),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(SettingsCategory.entries, key = { it.name }) { category ->
                        HubGlassPill(
                            label = stringResource(category.titleRes),
                            icon = category.icon,
                            selected = selectedCategory == category,
                            primary = selectedCategory == category,
                            horizontalPadding = 14.dp,
                            verticalPadding = 8.dp,
                            onClick = { selectedCategory = category },
                            modifier = Modifier.focusRequester(sidebarRequesters.getValue(category))
                                .reach("sidebar_${category.name.lowercase()}")
                        )
                    }
                }

                val compactPaneShape = HubShape.Sheet
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .shadow(
                            elevation = if (palette.isLight) 8.dp else 16.dp,
                            shape = compactPaneShape,
                            ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.08f else 0.40f),
                            spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.50f)
                        )
                        .clip(compactPaneShape)
                        .background(detailPaneGlassFill)
                        .border(HubStroke.Hairline, glassContainerBorder, compactPaneShape)
                ) {
                    activePaneContent()
                }
            } else {
                val sidebarShape = HubShape.Sheet
                val detailPaneShape = HubShape.Sheet
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(24.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .width(268.dp)
                            .fillMaxHeight()
                            .shadow(
                                elevation = if (palette.isLight) 10.dp else 20.dp,
                                shape = sidebarShape,
                                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.08f else 0.45f),
                                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.55f)
                            )
                            .clip(sidebarShape)
                            .background(sidebarGlassFill)
                            .border(HubStroke.Hairline, glassContainerBorder, sidebarShape)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Category list scrolls (focus brings the focused item into view); footer stays pinned.
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(sidebarScrollState)
                                // Inner padding keeps the scaled focus outline inside the scroll clip and lets the
                                // last item scroll fully above the pinned footer.
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                        val towardPaneKey = rememberEndwardKey()
                        SettingsCategory.entries.forEach { category ->
                            key(category.name) {
                                SidebarCategoryItem(
                                    category = category,
                                    selected = selectedCategory == category,
                                    value = settingsRowValueText(settingsRowValue(category, landingState)),
                                    modifier = Modifier
                                        .focusRequester(sidebarRequesters.getValue(category))
                                        // UP from the first entry still reaches the header pills.
                                        .paneChainItem(sidebarChain.getValue(sidebarRequesters.getValue(category)), exitTop = true)
                                        .reach("sidebar_${category.name.lowercase()}")
                                        .onPreviewKeyEvent { keyEvent ->
                                            if (selectedCategory == category &&
                                                keyEvent.type == KeyEventType.KeyDown && keyEvent.key == towardPaneKey
                                            ) {
                                                com.glassplayer.tv.hub.focus.SafeFocus.requestNow(paneFocusFor(category))
                                            } else {
                                                false
                                            }
                                        },
                                    onFocused = {
                                        if (landing.accepts(category)) selectedCategory = category
                                        else paneFocusScope.launch { // hand the ring back to the requested entry
                                            withFrameNanos { }
                                            if (!landing.accepts(category)) com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(sidebarRequesters.getValue(landingCategory)) // a key may have arrived meanwhile
                                        }
                                    },
                                    onClick = {
                                        landing.onUserKey() // a touch or mouse pick sends no key event
                                        val alreadyShown = selectedCategory == category
                                        selectedCategory = category
                                        if (!alreadyShown || !com.glassplayer.tv.hub.focus.SafeFocus.requestNow(paneFocusFor(category))) {
                                            paneFocusScope.launch {
                                                withFrameNanos { } // the newly selected pane composes first
                                                com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(paneFocusFor(category))
                                            }
                                        }
                                    }
                                )
                            }
                        }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "GlassPlayer",
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = stringResource(R.string.settings_version_short, currentAppVersion),
                                color = palette.textMuted,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .shadow(
                                elevation = if (palette.isLight) 10.dp else 20.dp,
                                shape = detailPaneShape,
                                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.08f else 0.45f),
                                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.55f)
                            )
                            .clip(detailPaneShape)
                            .background(detailPaneGlassFill)
                            .border(HubStroke.Hairline, glassContainerBorder, detailPaneShape)
                    ) {
                        activePaneContent()
                    }
                }
            }
        }

        if (showOrderQrModal && !kidsHides(KidsFeature.MOVIE_NIGHT)) {
            OrderMagnetQrModal(
                lanServerUrl = state.lanServerUrl,
                lanServerError = state.lanServerError,
                onDismiss = { showOrderQrModal = false }
            )
        }

        if (showCreateProfileModal) {
            CreateProfileFlow(adultPin, onCreateProfile) { showCreateProfileModal = false }
        }

        if (showSetPinModal && activeProfile != null) {
            PinEntryModal(
                title = stringResource(if (activeProfile.hasPin) R.string.settings_pin_change_title else R.string.settings_pin_set_title, activeProfile.name),
                subtitle = stringResource(R.string.settings_pin_choose_subtitle),
                onSubmitPin = { entered ->
                    onSetActiveProfilePin(entered, verifiedCurrentPin)
                    verifiedCurrentPin = null
                    showSetPinModal = false
                },
                onDismiss = {
                    verifiedCurrentPin = null
                    showSetPinModal = false
                }
            )
        }

        val gate = pinGate
        if (gate != null && activeProfile != null) {
            val gateContext = LocalContext.current
            PinEntryModal(
                title = when (gate) {
                    PinGate.CHANGE -> stringResource(R.string.settings_pin_current_change)
                    PinGate.REMOVE -> stringResource(R.string.settings_pin_current_remove)
                    PinGate.DELETE -> stringResource(R.string.settings_pin_delete, activeProfile.name)
                    PinGate.KIDS_OFF -> stringResource(R.string.settings_pin_current_kids_off)
                },
                subtitle = stringResource(R.string.settings_pin_current_for, activeProfile.name),
                errorMessage = pinGateError,
                onSubmitPin = { entered ->
                    if (!onVerifyActiveProfilePin(entered)) {
                        val lockMs = activeProfilePinLockoutMs()
                        pinGateError = if (lockMs > 0L) pinLockoutText(gateContext, lockMs) else gateContext.getString(R.string.settings_pin_incorrect)
                    } else {
                        pinGate = null
                        pinGateError = null
                        when (gate) {
                            PinGate.CHANGE -> {
                                verifiedCurrentPin = entered
                                showSetPinModal = true
                            }
                            PinGate.REMOVE -> onSetActiveProfilePin(null, entered)
                            PinGate.DELETE -> onDeleteActiveProfile(entered)
                            PinGate.KIDS_OFF -> onToggleActiveKidsMode(entered)
                        }
                    }
                },
                onDismiss = {
                    pinGate = null
                    pinGateError = null
                }
            )
        }

        PinGracePinGate(pinGraceState)
        KidsExitPinPad(kidsExit, pinPillFocus, adultPin.lockoutRemainingMs)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupQrPane(
    state: HubSettingsUiState,
    creds: HubCredentials,
    isCompact: Boolean = false,
    firstFocus: com.glassplayer.tv.hub.focus.SafeFocusTarget,
    onDone: () -> Unit,
    onRefreshQr: () -> Unit,
    onResetPhoneLink: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val context = LocalContext.current
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val lanUrl = state.lanServerUrl?.takeIf { it.isNotBlank() }

    PhonePaneFrame(
        hasLink = lanUrl != null,
        isCompact = isCompact,
        firstFocus = firstFocus,
        onOpenLink = {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(lanUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        },
        onRefreshQr = onRefreshQr,
        qrKey = lanUrl,
        qr = { short ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(settingsCardFill(palette))
                    .border(HubStroke.Hairline, settingsCardBorder(palette), HubShape.Card)
                    .padding(PhonePaneFit.cardPadDp(isCompact, short).dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(PhonePaneFit.gapDp(isCompact, short).dp)
            ) {
                if (lanUrl != null) QrCodeCard(content = lanUrl)
                Text(
                    text = stringResource(R.string.phone_scan_camera),
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = lanUrl ?: stringResource(
                        if (state.lanServerError != null) R.string.phone_server_error else R.string.phone_starting
                    ),
                    color = if (state.lanServerError != null) dangerColor else successColor,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    ) {
        val isReady = SetupReadiness.isReady(creds)
        var bannerFocused by remember { mutableStateOf(false) }
        val bannerShape = HubShape.Card
        val bannerBg = when {
            bannerFocused -> palette.focusFill
            isReady -> successColor.copy(alpha = 0.14f)
            else -> settingsCardFill(palette)
        }
        val bannerBorderModifier = when {
            bannerFocused -> Modifier
            isReady -> Modifier.border(HubStroke.Hairline, successColor.copy(alpha = 0.45f), bannerShape)
            else -> Modifier.border(HubStroke.Hairline, settingsCardBorder(palette), bannerShape)
        }
        val bannerContentColor = when {
            bannerFocused -> palette.focusText
            isReady -> successColor
            else -> palette.textPrimary
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(bannerShape)
                .background(bannerBg)
                .then(bannerBorderModifier)
                .onFocusChanged { bannerFocused = it.isFocused }
                .reach("phone_status")
                .clickable(onClick = if (isReady) onDone else onRefreshQr)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = if (isReady) Icons.Rounded.CheckCircle else Icons.Rounded.QrCodeScanner,
                contentDescription = null,
                tint = if (bannerFocused) palette.focusText else if (isReady) successColor else palette.textSecondary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = if (isReady) {
                    stringResource(R.string.phone_ready)
                } else {
                    stringResource(R.string.phone_scan_save)
                },
                color = bannerContentColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(if (isReady) R.string.phone_done else R.string.phone_refresh_qr),
                color = if (bannerFocused) palette.focusText else palette.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        // Above the last button on purpose: text below the last focus stop can never be scrolled to with a D-pad.
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CompactStatusPill(serviceName("Real-Debrid"), creds.hasRdAuth)
                CompactStatusPill(serviceName("TorBox"), creds.hasTorBoxKey)
                CompactStatusPill(serviceName("AllDebrid"), creds.hasAllDebridKey)
                CompactStatusPill(serviceName("Premiumize"), creds.hasPremiumizeKey)
                val addonCount = creds.scraperBaseUrls.size
                CompactStatusPill(label = addonChipLabel(addonCount), active = addonCount > 0)
                CompactStatusPill(tmdbChipText(creds), creds.hasTmdbKey)
                CompactStatusPill(stringResource(R.string.phone_chip_voice_optional), creds.hasOpenAiKey)
                CompactStatusPill(stringResource(R.string.phone_chip_subtitles_optional), creds.hasSubdlKey)
            }

            FilmSourcesReadyLine(creds, successColor)
            Text(
                text = stringResource(R.string.phone_failover),
                color = palette.textMuted,
                fontSize = 11.sp,
                lineHeight = scaledLineHeight(11, 15)
            )
        }

        ResetPhoneLinkRow(onResetPhoneLink)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfilesPinPane(
    profiles: List<UserProfile>,
    activeProfile: UserProfile?,
    isCompact: Boolean = false,
    addProfileFocus: FocusRequester,
    pinPillFocus: FocusRequester,
    onOpenCreateProfile: () -> Unit,
    onOpenProfilePicker: () -> Unit,
    onOpenSetPin: () -> Unit,
    onRemovePin: () -> Unit,
    onToggleActiveKidsMode: () -> Unit,
    onDeleteActiveProfile: () -> Unit,
    onClearRecentSearches: () -> Unit,
    pinGraceRow: @Composable () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val displayProfiles = remember(profiles, activeProfile) {
        if (profiles.isNotEmpty()) profiles else listOfNotNull(activeProfile)
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    FocusPivotScroll(listState) { LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(if (isCompact) 16.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 16.dp else 20.dp)
    ) {
        item(key = "profiles_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HubSectionHeader(stringResource(R.string.settings_profiles_title), sidePadding = HubSpace.None, bottomPadding = HubSpace.None)
                Text(
                    text = stringResource(R.string.settings_profiles_lead),
                    color = palette.textSecondary,
                    fontSize = 13.sp
                )
            }
        }

        // All Profiles Strip
        item(key = "profiles_list") {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(displayProfiles, key = { it.id }) { profile ->
                    val isActive = activeProfile?.id == profile.id
                    val chipShape = HubShape.Card
                    val chipBorderModifier = if (isActive) {
                        Modifier.border(HubStroke.Hairline, successColor.copy(alpha = 0.42f), chipShape)
                    } else {
                        Modifier.border(HubStroke.Hairline, settingsCardBorder(palette), chipShape)
                    }
                    Row(
                        modifier = Modifier
                            .clip(chipShape)
                            .background(
                                if (isActive) successColor.copy(alpha = 0.12f) else settingsCardFill(palette)
                            )
                            .then(chipBorderModifier)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(profile.avatarColorHex)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = profile.name.firstOrNull()?.uppercaseChar()?.toString() ?: "G",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = profile.name,
                                color = palette.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (isActive) {
                                    HubBadge(
                                        text = stringResource(R.string.settings_profile_active),
                                        tint = successColor.copy(alpha = 0.16f),
                                        borderTint = successColor.copy(alpha = 0.45f),
                                        textColor = successColor
                                    )
                                }
                                if (profile.isKids) {
                                    HubBadge(
                                        text = stringResource(R.string.profile_kids_badge).uppercase(),
                                        tint = successColor.copy(alpha = 0.16f),
                                        borderTint = successColor.copy(alpha = 0.45f),
                                        textColor = successColor
                                    )
                                }
                                if (profile.hasPin) {
                                    HubBadge(
                                        text = stringResource(R.string.settings_profile_pin_badge),
                                        tint = warnColor.copy(alpha = 0.16f),
                                        borderTint = warnColor.copy(alpha = 0.5f),
                                        textColor = warnColor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Direct 1-Click Profile Actions
        item(key = "profiles_primary_actions") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(settingsCardFill(palette))
                    .border(HubStroke.Hairline, settingsCardBorder(palette), HubShape.Card)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = if (activeProfile != null) stringResource(R.string.settings_manage_profile, activeProfile.name) else stringResource(R.string.settings_manage_profiles),
                    color = palette.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )

                // Row 1: Add & Switch
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HubGlassPill(
                        label = stringResource(R.string.settings_add_profile),
                        icon = Icons.Rounded.Add,
                        selected = true,
                        onClick = onOpenCreateProfile,
                        modifier = Modifier
                            .focusRequester(addProfileFocus)
                            .reach("profiles_add")
                    )
                    HubGlassPill(
                        label = stringResource(R.string.settings_switch_profile),
                        icon = Icons.Rounded.Groups,
                        onClick = onOpenProfilePicker,
                        modifier = Modifier.reach("profiles_switch")
                    )
                }

                // Row 2: PIN Controls
                if (activeProfile != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HubGlassPill(
                            label = stringResource(if (activeProfile.hasPin) R.string.settings_pin_change else R.string.settings_pin_set),
                            icon = Icons.Rounded.Lock,
                            onClick = onOpenSetPin,
                            modifier = Modifier
                                .focusRequester(pinPillFocus)
                                .reach("pin_set")
                        )
                        if (activeProfile.hasPin) {
                            HubGlassPill(
                                label = stringResource(R.string.settings_pin_remove),
                                icon = Icons.Rounded.LockOpen,
                                accentBorder = warnColor.copy(alpha = 0.65f),
                                onClick = onRemovePin,
                                modifier = Modifier.reach("pin_remove")
                            )
                        }
                    }

                    // Row 3: Kids Mode & Delete Profile
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HubGlassPill(
                            label = stringResource(if (activeProfile.isKids) R.string.settings_kids_mode_on else R.string.settings_kids_mode_off),
                            icon = Icons.Rounded.ChildCare,
                            selected = activeProfile.isKids,
                            accentBorder = if (activeProfile.isKids) successColor.copy(alpha = 0.75f) else null,
                            onClick = onToggleActiveKidsMode,
                            modifier = Modifier.reach("kids_toggle")
                        )
                        if (activeProfile.id != "default") {
                            HubGlassPill(
                                label = stringResource(R.string.settings_delete_profile),
                                icon = Icons.Rounded.DeleteOutline,
                                accentBorder = dangerColor.copy(alpha = 0.55f),
                                onClick = onDeleteActiveProfile,
                                modifier = Modifier.reach("profile_delete")
                            )
                        }
                    }
                }
            }
        }

        item(key = "pin_grace") { pinGraceRow() }

        item(key = "recent_searches") { RecentSearchesSettingsRow(onClearRecentSearches) }
    } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountsAddonsPane(
    state: HubSettingsUiState,
    creds: HubCredentials,
    rdAccountInfo: RdAccountInfo?,
    addonHealth: List<AddonHealthStatus>,
    isCheckingAddons: Boolean,
    openAiKeyTestStatus: KeyTestStatus? = null,
    isTestingOpenAiKey: Boolean = false,
    isCompact: Boolean = false,
    firstFocusRequester: FocusRequester,
    onStartRdAuth: () -> Unit,
    onDisconnectRd: () -> Unit,
    onOpenCloud: () -> Unit = {},
    onStartTraktAuth: () -> Unit,
    onDisconnectTrakt: () -> Unit,
    onSyncTraktNow: (suspend () -> Unit)? = null,
    onRecheckAddons: () -> Unit,
    onTestOpenAiKey: () -> Unit = {}
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    FocusPivotScroll(listState) { LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(if (isCompact) 16.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 18.dp)
    ) {
        item(key = "accounts_header") {
            HubSectionHeader(stringResource(R.string.settings_accounts_title), sidePadding = HubSpace.None, bottomPadding = HubSpace.None)
        }

        // Real-Debrid Card
        item(key = "rd_card") {
            val hideDeviceSettings = kidsHides(KidsFeature.DEVICE_SETTINGS)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(settingsCardFill(palette))
                    .border(HubStroke.Hairline, settingsCardBorder(palette), HubShape.Card)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubSectionHeader(serviceName("Real-Debrid"), modifier = Modifier.weight(1f), sidePadding = HubSpace.None, bottomPadding = HubSpace.None)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (rdAccountInfo != null) {
                            val isLow = !rdAccountInfo.isPremium || rdAccountInfo.daysRemaining <= 5
                            HubBadge(
                                text = if (!rdAccountInfo.isPremium || rdAccountInfo.daysRemaining <= 0) stringResource(R.string.settings_rd_expired) else stringResource(R.string.settings_rd_days_left, rdAccountInfo.daysRemaining),
                                tint = if (isLow) warnColor.copy(alpha = 0.16f) else successColor.copy(alpha = 0.16f),
                                borderTint = if (isLow) warnColor.copy(alpha = 0.45f) else successColor.copy(alpha = 0.45f),
                                textColor = if (isLow) warnColor else successColor
                            )
                        }
                        if (creds.hasBackupRdKey) {
                            HubBadge(
                                text = stringResource(R.string.settings_backup_key),
                                tint = successColor.copy(alpha = 0.16f),
                                borderTint = successColor.copy(alpha = 0.45f),
                                textColor = successColor
                            )
                        }
                        CompactStatusPill(
                            label = stringResource(if (creds.hasRdAuth && creds.rdRefreshToken.isNullOrBlank()) R.string.settings_api_key else R.string.settings_oauth2),
                            active = creds.hasRdAuth
                        )
                    }
                }

                val rdCode = state.rdDeviceCode
                if (rdCode != null) {
                    QrInfoLayout(spacing = 16.dp, qr = { QrCodeCard(content = rdCode.directVerificationUrl ?: rdCode.verificationUrl) }) { infoModifier ->
                        Column(modifier = infoModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.settings_device_code), color = palette.textMuted, fontSize = 12.sp)
                            Text(
                                text = rdCode.userCode,
                                color = palette.textPrimary,
                                fontSize = 24.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = rdCode.verificationUrl,
                                color = palette.textSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                } else {
                    val descriptionRes = rdCardDescriptionRes(creds.hasRdAuth, hideDeviceSettings)
                    if (descriptionRes != null) {
                        Text(
                            text = stringResource(descriptionRes),
                            color = palette.textSecondary,
                            fontSize = 13.sp
                        )
                    }
                }

                if (!state.rdStatusMessage.isNullOrBlank()) {
                    Text(
                        text = state.rdStatusMessage,
                        color = warnColor,
                        fontSize = 12.sp
                    )
                }

                if (showRdShareNote(creds.hasRdAuth, hideDeviceSettings)) {
                    Text(
                        text = stringResource(R.string.settings_rd_share_note),
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        lineHeight = scaledLineHeight(12, 16)
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (creds.hasRdAuth) {
                        if (!kidsHides(KidsFeature.CLOUD)) HubGlassPill(
                            label = stringResource(R.string.settings_rd_cloud_open),
                            icon = Icons.Rounded.CloudQueue,
                            selected = true,
                            onClick = onOpenCloud,
                            modifier = Modifier
                                .focusRequester(firstFocusRequester)
                                .reach("rd_cloud")
                        )
                        if (!kidsHides(KidsFeature.DEVICE_SETTINGS)) HubGlassPill(
                            label = stringResource(R.string.settings_disconnect),
                            icon = Icons.Rounded.LinkOff,
                            accentBorder = dangerColor.copy(alpha = 0.55f),
                            onClick = onDisconnectRd,
                            modifier = Modifier.reach("rd_disconnect")
                        )
                    } else {
                        if (!kidsHides(KidsFeature.DEVICE_SETTINGS)) HubGlassPill(
                            label = stringResource(if (state.isPollingRd) R.string.settings_rd_waiting else R.string.setup_card_rd_title),
                            icon = Icons.Rounded.QrCode2,
                            selected = true,
                            onClick = onStartRdAuth,
                            modifier = Modifier
                                .focusRequester(firstFocusRequester)
                                .reach("rd_connect")
                        )
                        if (!kidsHides(KidsFeature.CLOUD)) HubGlassPill(
                            label = stringResource(R.string.settings_rd_cloud_open),
                            icon = Icons.Rounded.CloudQueue,
                            onClick = onOpenCloud,
                            modifier = Modifier.reach("rd_cloud")
                        )
                    }
                }
            }
        }

        // Multi-Debrid Failover Status Card
        item(key = "multi_debrid_card") {
            val connectedCount = listOf(
                creds.hasRdAuth,
                creds.hasTorBoxKey,
                creds.hasAllDebridKey,
                creds.hasPremiumizeKey
            ).count { it }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(settingsCardFill(palette))
                    .border(HubStroke.Hairline, settingsCardBorder(palette), HubShape.Card)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubSectionHeader(stringResource(R.string.settings_debrid_title), modifier = Modifier.weight(1f), sidePadding = HubSpace.None, bottomPadding = HubSpace.None)
                    CompactStatusPill(
                        label = if (connectedCount > 0) stringResource(R.string.settings_debrid_connected, connectedCount) else stringResource(R.string.settings_debrid_none),
                        active = connectedCount > 0
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CompactStatusPill(serviceName("Real-Debrid"), creds.hasRdAuth)
                    CompactStatusPill(serviceName("TorBox"), creds.hasTorBoxKey)
                    CompactStatusPill(serviceName("AllDebrid"), creds.hasAllDebridKey)
                    CompactStatusPill(serviceName("Premiumize"), creds.hasPremiumizeKey)
                }

                Text(
                    text = stringResource(R.string.settings_debrid_desc),
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = scaledLineHeight(12, 16)
                )

                var healthResults by remember { mutableStateOf<List<ServiceHealthResult>>(emptyList()) }
                var isCheckingHealth by remember { mutableStateOf(false) }
                val healthScope = rememberCoroutineScope()

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubGlassPill(
                        label = stringResource(if (isCheckingHealth) R.string.settings_testing else R.string.settings_health_test),
                        icon = Icons.Rounded.Speed,
                        selected = isCheckingHealth,
                        // Takes the pane's first focus when the Real-Debrid controls above are hidden.
                        modifier = (if (kidsHides(KidsFeature.DEVICE_SETTINGS)) Modifier.focusRequester(firstFocusRequester) else Modifier).reach("health_test"),
                        onClick = {
                            if (!isCheckingHealth) {
                                isCheckingHealth = true
                                healthScope.launch {
                                    healthResults = ServiceHealthChecker.runAllChecks(creds)
                                    isCheckingHealth = false
                                }
                            }
                        }
                    )
                    if (creds.scraperBaseUrls.size == 1) {
                        Text(
                            text = stringResource(R.string.settings_addon_tip),
                            color = palette.textMuted,
                            fontSize = 11.sp
                        )
                    }
                }

                if (healthResults.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        healthResults.forEach { res ->
                            CompactStatusPill(
                                label = healthPillText(res),
                                active = res.ok
                            )
                        }
                    }
                }
            }
        }

        // Local Flight Recorder Summary Card
        item(key = "flight_recorder_card") {
            val noDetails = kidsHides(KidsFeature.DIAGNOSTICS)
            var flightSummary by remember(noDetails) { mutableStateOf(viewerFlightSummary(noDetails)) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(settingsCardFill(palette))
                    .border(HubStroke.Hairline, settingsCardBorder(palette), HubShape.Card)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubSectionHeader(stringResource(R.string.settings_flight_title), modifier = Modifier.weight(1f), sidePadding = HubSpace.None, bottomPadding = HubSpace.None)
                    CompactStatusPill(
                        label = stringResource(R.string.settings_flight_events, flightSummary.totalEvents, FlightRecorder.MAX_ENTRIES),
                        active = flightSummary.errorCount == 0 && flightSummary.crashCount == 0
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    flightSummary.lastEngine?.let { eng ->
                        CompactStatusPill(stringResource(R.string.settings_flight_engine, eng), true)
                    }
                    flightSummary.lastTtffMs?.let { ttff ->
                        CompactStatusPill(stringResource(R.string.settings_flight_start, ttff), ttff < 4_000L)
                    }
                    CompactStatusPill(stringResource(R.string.settings_flight_warnings, flightSummary.warnCount), flightSummary.warnCount == 0)
                    CompactStatusPill(stringResource(R.string.settings_flight_errors, flightSummary.errorCount), flightSummary.errorCount == 0)
                }

                flightSummary.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                    Text(
                        text = stringResource(R.string.settings_flight_last_error, err),
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 2
                    )
                }

                Text(
                    text = stringResource(R.string.settings_flight_note),
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = scaledLineHeight(12, 16)
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = stringResource(R.string.settings_refresh),
                        selected = false,
                        onClick = { flightSummary = viewerFlightSummary(noDetails) },
                        modifier = Modifier.reach("flight_refresh")
                    )
                    // Clearing would erase the adults' history.
                    if (!noDetails) HubGlassPill(
                        label = stringResource(R.string.settings_clear_log),
                        selected = false,
                        modifier = Modifier.reach("flight_clear"),
                        onClick = {
                            FlightRecorder.clear()
                            flightSummary = viewerFlightSummary(noDetails)
                        }
                    )
                }
            }
        }

        // Trakt Sync Card
        item(key = "trakt_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(settingsCardFill(palette))
                    .border(HubStroke.Hairline, settingsCardBorder(palette), HubShape.Card)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubSectionHeader(stringResource(R.string.settings_trakt_title), modifier = Modifier.weight(1f), sidePadding = HubSpace.None, bottomPadding = HubSpace.None)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CompactStatusPill(stringResource(R.string.settings_trakt_app_keys), creds.hasTraktClientCreds)
                        CompactStatusPill(stringResource(R.string.settings_trakt_sync), creds.hasTraktAuth)
                    }
                }

                val traktCode = state.traktDeviceCode
                if (traktCode != null) {
                    QrInfoLayout(spacing = 16.dp, qr = { QrCodeCard(content = traktCode.verificationUrl) }) { infoModifier ->
                        Column(modifier = infoModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.settings_trakt_code), color = palette.textMuted, fontSize = 12.sp)
                            Text(
                                text = traktCode.userCode,
                                color = palette.textPrimary,
                                fontSize = 24.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = traktCode.verificationUrl,
                                color = palette.textSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                } else {
                    Text(
                        text = when {
                            creds.hasTraktAuth -> stringResource(R.string.settings_trakt_active)
                            creds.hasTraktClientCreds -> stringResource(R.string.settings_trakt_ready)
                            else -> stringResource(R.string.settings_trakt_setup)
                        },
                        color = palette.textSecondary,
                        fontSize = 13.sp
                    )
                }

                if (!state.traktStatusMessage.isNullOrBlank()) {
                    Text(
                        text = state.traktStatusMessage,
                        color = warnColor,
                        fontSize = 12.sp
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (creds.hasTraktAuth) {
                        var isSyncingTrakt by remember { mutableStateOf(false) }
                        val traktSyncScope = rememberCoroutineScope()
                        if (onSyncTraktNow != null) {
                            HubGlassPill(
                                label = stringResource(if (isSyncingTrakt) R.string.settings_syncing else R.string.settings_sync_now),
                                icon = Icons.Rounded.Sync,
                                selected = isSyncingTrakt,
                                onClick = {
                                    if (!isSyncingTrakt) {
                                        isSyncingTrakt = true
                                        traktSyncScope.launch {
                                            try {
                                                onSyncTraktNow()
                                            } finally {
                                                isSyncingTrakt = false
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.reach("trakt_sync")
                            )
                        }
                        if (!kidsHides(KidsFeature.DEVICE_SETTINGS)) HubGlassPill(
                            label = stringResource(R.string.settings_disconnect),
                            icon = Icons.Rounded.LinkOff,
                            accentBorder = dangerColor.copy(alpha = 0.55f),
                            onClick = onDisconnectTrakt,
                            modifier = Modifier.reach("trakt_disconnect")
                        )
                    } else if (!kidsHides(KidsFeature.DEVICE_SETTINGS)) {
                        HubGlassPill(
                            label = stringResource(if (state.isPollingTrakt) R.string.settings_waiting else R.string.settings_trakt_connect),
                            icon = Icons.Rounded.Sync,
                            onClick = onStartTraktAuth,
                            modifier = Modifier.reach("trakt_connect")
                        )
                    }
                }
            }
        }

        // Connected Addons Card
        item(key = "addons_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(settingsCardFill(palette))
                    .border(HubStroke.Hairline, settingsCardBorder(palette), HubShape.Card)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubSectionHeader(stringResource(R.string.settings_addons_connected, creds.scraperBaseUrls.size), modifier = Modifier.weight(1f), sidePadding = HubSpace.None, bottomPadding = HubSpace.None)
                    HubGlassPill(
                        label = stringResource(if (isCheckingAddons) R.string.settings_checking else R.string.settings_refresh_health),
                        icon = Icons.Rounded.Refresh,
                        onClick = onRecheckAddons,
                        modifier = Modifier.reach("addons_refresh")
                    )
                }

                if (creds.scraperBaseUrls.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_addons_empty),
                        color = palette.textSecondary,
                        fontSize = 13.sp
                    )
                } else {
                    creds.scraperBaseUrls.forEachIndexed { index, url ->
                        key(url) {
                            val status = addonHealth.firstOrNull {
                                it.baseUrl.trimEnd('/').equals(url.trimEnd('/'), ignoreCase = true)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                status == null -> palette.textMuted
                                                status.isHealthy -> successColor
                                                else -> dangerColor
                                            }
                                        )
                                )
                                Text(
                                    text = addonRowTitle(index, url, status?.name, creds.autoFilmSources, stringResource(R.string.settings_film_source_auto, index + 1)),
                                    color = palette.textPrimary,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                val latencyLabel = when {
                                    status == null -> if (isCheckingAddons) stringResource(R.string.settings_checking_row) else "—"
                                    status.isHealthy -> stringResource(R.string.settings_latency_ms, status.latencyMs)
                                    else -> stringResource(R.string.settings_addon_offline, status.latencyMs)
                                }
                                Text(
                                    text = latencyLabel,
                                    color = when {
                                        status == null -> palette.textMuted
                                        status.isHealthy -> successColor
                                        else -> dangerColor
                                    },
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }

        // Home Cache Server Status Row
        item(key = "home_cache_card") {
            val homeCacheUrl = creds.homeCacheServerUrl.trim()
            val isConfigured = homeCacheUrl.isNotEmpty()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(settingsCardFill(palette))
                    .border(HubStroke.Hairline, settingsCardBorder(palette), HubShape.Card)
                    .padding(20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = if (isConfigured) successColor else palette.textMuted,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.settings_home_cache),
                            color = palette.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (isConfigured) homeCacheUrl else stringResource(R.string.settings_home_cache_none),
                            color = if (isConfigured) successColor else palette.textSecondary,
                            fontSize = 13.sp,
                            fontFamily = if (isConfigured) FontFamily.Monospace else FontFamily.Default,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                CompactStatusPill(
                    label = stringResource(if (isConfigured) R.string.settings_lan_ready else R.string.settings_optional),
                    active = isConfigured
                )
            }
        }

        // Optional OpenAI Voice & AI Diagnostics (kept out of beginner Quick Setup)
        item(key = "openai_key_diagnostics") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(settingsCardFill(palette))
                    .border(HubStroke.Hairline, settingsCardBorder(palette), HubShape.Card)
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                        Text(
                            text = stringResource(R.string.settings_voice_key_title),
                            color = palette.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(if (creds.hasOpenAiKey) R.string.settings_openai_connected else R.string.settings_openai_missing),
                            color = palette.textSecondary,
                            fontSize = 12.sp
                        )
                    }
                    HubGlassPill(
                        label = stringResource(if (isTestingOpenAiKey) R.string.settings_testing else R.string.settings_test_openai),
                        icon = Icons.Rounded.VpnKey,
                        onClick = onTestOpenAiKey,
                        modifier = Modifier.reach("openai_test")
                    )
                }
                if (openAiKeyTestStatus != null && openAiKeyTestStatus.message.isNotBlank()) {
                    Text(
                        text = openAiKeyTestStatus.message,
                        color = openAiKeyTestStatus.color(successColor, palette.textSecondary),
                        fontSize = 13.sp
                    )
                }
            }
        }
    } }
}


private fun settingsCardFill(palette: HubThemePalette): Color =
    if (palette.isLight) Color(0xFFF6F5F0) else palette.pillFill

private fun settingsCardBorder(palette: HubThemePalette): Brush =
    if (palette.isLight) {
        Brush.verticalGradient(
            listOf(Color.Black.copy(alpha = 0.11f), Color.Black.copy(alpha = 0.05f))
        )
    } else {
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.05f))
        )
    }

@Composable
private fun CompactStatusPill(label: String, active: Boolean) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    HubBadge(
        text = if (active) "$label ✓" else label,
        tint = if (active) successColor.copy(alpha = 0.16f) else palette.pillSelectedFill,
        borderTint = if (active) successColor.copy(alpha = 0.45f) else palette.borderSubtle,
        textColor = if (active) successColor else palette.textMuted
    )
}

@Composable
private fun SettingsCompactGlassBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val fill = when {
        focused -> palette.focusFill
        palette.isLight -> Color(0xD9FFFFFF)
        else -> Color(0xB312151E)
    }
    val contentColor = if (focused) palette.focusText else palette.textPrimary

    Box(
        modifier = modifier
            .size(44.dp)
            .shadow(
                elevation = if (focused) 12.dp else 8.dp,
                shape = CircleShape,
                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.38f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.46f)
            )
            .clip(CircleShape)
            .background(fill)
            .then(if (!focused) Modifier.border(HubStroke.Hairline, palette.borderSubtle, CircleShape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_cd_back),
            tint = contentColor,
            modifier = Modifier.size(19.dp)
        )
    }
}

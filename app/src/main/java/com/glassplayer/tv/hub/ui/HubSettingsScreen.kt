package com.glassplayer.tv.hub.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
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
import com.glassplayer.tv.hub.data.AddonHealthStatus
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.CinemaClarity
import com.glassplayer.tv.hub.data.HdrMode
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.RdAccountInfo
import com.glassplayer.tv.hub.data.UserProfile

private val WATCH_REGIONS = listOf("US", "GB", "CA", "AE", "SA", "KW", "DE", "FR", "AU", "JP")

private val AUTO_SUBTITLE_PILLS = listOf(
    "off" to "Off",
    "en" to "English",
    "ar" to "Arabic",
    "es" to "Spanish",
    "fr" to "French"
)

private val PANIC_SKIP_OPTIONS = listOf(30, 45, 60)

private val TV_SAFE_MARGIN_OPTIONS = listOf(
    0 to "Off",
    16 to "Medium",
    28 to "Wide"
)

private val AUDIO_LANGS = listOf(
    "en" to "English",
    "ar" to "Arabic",
    "es" to "Spanish",
    "fr" to "French",
    "de" to "German",
    "ja" to "Japanese",
    "ko" to "Korean"
)

private enum class SettingsCategory(
    val title: String,
    val subtitle: String,
    val icon: ImageVector
) {
    SETUP_QR("Quick Setup", "Scan QR from phone", Icons.Rounded.QrCode2),
    PLAYBACK_APP("Look & Playback", "Theme, picture, subtitles & updates", Icons.Rounded.Tune),
    PROFILES_PIN("Profiles & Kids", "Who's watching & PIN lock", Icons.Rounded.People),
    ACCOUNTS_ADDONS("Services & Addons", "Real-Debrid, Trakt & sources", Icons.Rounded.CloudQueue)
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun HubSettingsScreen(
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
    openAiKeyTestStatus: String? = null,
    isTestingOpenAiKey: Boolean = false,
    measuredWifiMbps: Int = 0,
    isTestingWifiSpeed: Boolean = false,
    onTestWifiSpeed: (() -> Unit)? = null,
    onBack: () -> Unit,
    onStartLanServer: () -> Unit,
    onStopLanServer: () -> Unit,
    onTestOpenAiKey: () -> Unit = {},
    onStartRdAuth: () -> Unit,
    onDisconnectRd: () -> Unit,
    onStartTraktAuth: () -> Unit,
    onDisconnectTrakt: () -> Unit,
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
    onToggleActiveKidsMode: () -> Unit = {},
    onSetActiveProfilePin: (String?) -> Unit = {},
    onDeleteActiveProfile: () -> Unit = {},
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

    var selectedCategory by remember { mutableStateOf(SettingsCategory.SETUP_QR) }

    val sidebarRequesters = remember {
        SettingsCategory.entries.associateWith { FocusRequester() }
    }
    val setupFirstFocus = remember { FocusRequester() }
    val addProfilePillFocus = remember { FocusRequester() }
    val pinPillFocus = remember { FocusRequester() }
    val accountsFirstFocus = remember { FocusRequester() }
    val playbackFirstFocus = remember { FocusRequester() }
    val orderQrPillFocus = remember { FocusRequester() }

    val activeSidebarFocus = sidebarRequesters.getValue(selectedCategory)
    val activeRightPaneFocus = when (selectedCategory) {
        SettingsCategory.SETUP_QR -> setupFirstFocus
        SettingsCategory.PROFILES_PIN -> addProfilePillFocus
        SettingsCategory.ACCOUNTS_ADDONS -> accountsFirstFocus
        SettingsCategory.PLAYBACK_APP -> playbackFirstFocus
    }

    var showOrderQrModal by remember { mutableStateOf(false) }
    var hadOrderQrModal by remember { mutableStateOf(false) }
    var showCreateProfileModal by remember { mutableStateOf(false) }
    var hadCreateProfileModal by remember { mutableStateOf(false) }
    var showSetPinModal by remember { mutableStateOf(false) }
    var hadSetPinModal by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        runCatching { sidebarRequesters.getValue(SettingsCategory.SETUP_QR).requestFocus() }
    }

    LaunchedEffect(showOrderQrModal) {
        if (showOrderQrModal) hadOrderQrModal = true
        else if (hadOrderQrModal) {
            hadOrderQrModal = false
            runCatching { orderQrPillFocus.requestFocus() }
        }
    }
    LaunchedEffect(showCreateProfileModal) {
        if (showCreateProfileModal) hadCreateProfileModal = true
        else if (hadCreateProfileModal) {
            hadCreateProfileModal = false
            runCatching { addProfilePillFocus.requestFocus() }
        }
    }
    LaunchedEffect(showSetPinModal) {
        if (showSetPinModal) hadSetPinModal = true
        else if (hadSetPinModal) {
            hadSetPinModal = false
            runCatching { pinPillFocus.requestFocus() }
        }
    }

    val creds = state.credentials
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val canvasColor = palette.canvas
    val isCompact = LocalConfiguration.current.screenWidthDp < 600

    val activePaneContent: @Composable () -> Unit = {
        when (selectedCategory) {
            SettingsCategory.SETUP_QR -> SetupQrPane(
                state = state,
                creds = creds,
                isCompact = isCompact,
                firstFocusRequester = setupFirstFocus,
                leftSidebarFocus = activeSidebarFocus,
                onDone = onBack,
                onRefreshQr = onStartLanServer
            )

            SettingsCategory.PROFILES_PIN -> ProfilesPinPane(
                profiles = profiles,
                activeProfile = activeProfile,
                isCompact = isCompact,
                addProfileFocus = addProfilePillFocus,
                pinPillFocus = pinPillFocus,
                leftSidebarFocus = activeSidebarFocus,
                onOpenCreateProfile = { showCreateProfileModal = true },
                onOpenProfilePicker = onOpenProfilePicker,
                onOpenSetPin = { showSetPinModal = true },
                onRemovePin = { onSetActiveProfilePin(null) },
                onToggleActiveKidsMode = onToggleActiveKidsMode,
                onDeleteActiveProfile = onDeleteActiveProfile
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
                leftSidebarFocus = activeSidebarFocus,
                onStartRdAuth = onStartRdAuth,
                onDisconnectRd = onDisconnectRd,
                onOpenCloud = onOpenCloud,
                onStartTraktAuth = onStartTraktAuth,
                onDisconnectTrakt = onDisconnectTrakt,
                onRecheckAddons = onRecheckAddons,
                onTestOpenAiKey = onTestOpenAiKey
            )

            SettingsCategory.PLAYBACK_APP -> PlaybackAppPane(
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
                leftSidebarFocus = activeSidebarFocus,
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
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (isCompact) 16.dp else 48.dp,
                    vertical = if (isCompact) 16.dp else 28.dp
                ),
            verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 22.dp)
        ) {
            // Ultra-clean minimalist Header (uses physical TV Back; no Back pill clutter)
            if (isCompact) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Settings",
                        color = palette.textPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.3).sp
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val activeWp = watchPartyRoomCode?.takeIf { it.isNotBlank() }
                        HubGlassPill(
                            label = if (activeWp != null) "Watch Party · $activeWp" else "Watch Party",
                            icon = if (activeWp != null) Icons.Rounded.Close else Icons.Rounded.Groups,
                            selected = activeWp != null,
                            borderless = activeWp == null,
                            horizontalPadding = 12.dp,
                            verticalPadding = 8.dp,
                            onClick = onToggleWatchParty
                        )
                        HubGlassPill(
                            label = "Phone Setup & Movie Night",
                            icon = Icons.Rounded.QrCode2,
                            borderless = true,
                            horizontalPadding = 12.dp,
                            verticalPadding = 8.dp,
                            onClick = {
                                onStartLanServer()
                                showOrderQrModal = true
                            },
                            modifier = Modifier.focusRequester(orderQrPillFocus)
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Settings",
                        color = palette.textPrimary,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.3).sp
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val activeWp = watchPartyRoomCode?.takeIf { it.isNotBlank() }
                        HubGlassPill(
                            label = if (activeWp != null) "Watch Party · $activeWp" else "Watch Party",
                            icon = if (activeWp != null) Icons.Rounded.Close else Icons.Rounded.Groups,
                            selected = activeWp != null,
                            borderless = activeWp == null,
                            onClick = onToggleWatchParty
                        )
                        HubGlassPill(
                            label = "Phone Setup & Movie Night",
                            icon = Icons.Rounded.QrCode2,
                            borderless = true,
                            onClick = {
                                onStartLanServer()
                                showOrderQrModal = true
                            },
                            modifier = Modifier.focusRequester(orderQrPillFocus)
                        )
                    }
                }
            }

            if (isCompact) {
                // Portrait Phone (<600dp): Horizontal category pills + full-width active pane below
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(SettingsCategory.entries, key = { it.name }) { category ->
                        HubGlassPill(
                            label = category.title,
                            icon = category.icon,
                            selected = selectedCategory == category,
                            primary = selectedCategory == category,
                            horizontalPadding = 14.dp,
                            verticalPadding = 8.dp,
                            onClick = { selectedCategory = category },
                            modifier = Modifier.focusRequester(sidebarRequesters.getValue(category))
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.surface)
                        .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
                ) {
                    activePaneContent()
                }
            } else {
                // 2-Column TV Settings Layout: Left Sidebar (240.dp) + Right Obsidian Glass Pane
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(24.dp)
                ) {
                    // Left Sidebar (4 focused category pills — zero endless scrolling)
                    Column(
                        modifier = Modifier
                            .width(240.dp)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SettingsCategory.entries.forEach { category ->
                            key(category.name) {
                                SidebarCategoryItem(
                                    category = category,
                                    selected = selectedCategory == category,
                                    modifier = Modifier
                                        .focusRequester(sidebarRequesters.getValue(category))
                                        .onPreviewKeyEvent { keyEvent ->
                                            if (selectedCategory == category &&
                                                keyEvent.type == KeyEventType.KeyDown &&
                                                keyEvent.key == Key.DirectionRight
                                            ) {
                                                runCatching { activeRightPaneFocus.requestFocus() }.isSuccess
                                            } else {
                                                false
                                            }
                                        },
                                    onFocused = { selectedCategory = category },
                                    onClick = {
                                        selectedCategory = category
                                        runCatching { activeRightPaneFocus.requestFocus() }
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        // Subtle version watermark at bottom of sidebar
                        Text(
                            text = "GlassPlayer v$currentAppVersion",
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(start = 14.dp, bottom = 6.dp)
                        )
                    }

                    // Right Detail Pane
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(22.dp))
                            .background(palette.surface)
                            .border(1.dp, palette.borderSubtle, RoundedCornerShape(22.dp))
                    ) {
                        activePaneContent()
                    }
                }
            }
        }

        if (showOrderQrModal) {
            OrderMagnetQrModal(
                lanServerUrl = state.lanServerUrl,
                lanServerError = state.lanServerError,
                onDismiss = { showOrderQrModal = false }
            )
        }

        if (showCreateProfileModal) {
            CreateProfileModal(
                onCreate = { name, colorHex, isKids ->
                    onCreateProfile(name, colorHex, isKids)
                    showCreateProfileModal = false
                },
                onDismiss = { showCreateProfileModal = false }
            )
        }

        if (showSetPinModal && activeProfile != null) {
            PinEntryModal(
                title = if (activeProfile.hasPin) {
                    "Change 4-Digit PIN for ${activeProfile.name}"
                } else {
                    "Set 4-Digit PIN for ${activeProfile.name}"
                },
                subtitle = "Choose a 4-digit PIN to lock this profile.",
                onSubmitPin = { entered ->
                    onSetActiveProfilePin(entered)
                    showSetPinModal = false
                },
                onDismiss = { showSetPinModal = false }
            )
        }
    }
}

@Composable
private fun SidebarCategoryItem(
    category: SettingsCategory,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> palette.focusFill
        selected -> palette.pillSelectedFill
        else -> palette.pillFill
    }
    val borderColor = when {
        focused -> palette.focusFill
        selected -> palette.textPrimary.copy(alpha = 0.45f)
        else -> palette.borderSubtle
    }
    val contentColor = when {
        focused -> palette.focusText
        selected -> palette.textPrimary
        else -> palette.textSecondary
    }
    val subtitleColor = if (focused) palette.focusText.copy(alpha = 0.78f) else palette.textMuted

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, borderColor, RoundedCornerShape(16.dp))
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = category.icon,
            contentDescription = category.title,
            tint = contentColor,
            modifier = Modifier.size(22.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = category.title,
                color = contentColor,
                fontSize = 15.sp,
                fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = category.subtitle,
                color = subtitleColor,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SetupQrPane(
    state: HubSettingsUiState,
    creds: HubCredentials,
    isCompact: Boolean = false,
    firstFocusRequester: FocusRequester,
    leftSidebarFocus: FocusRequester,
    onDone: () -> Unit,
    onRefreshQr: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val context = LocalContext.current
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val lanUrl = state.lanServerUrl?.takeIf { it.isNotBlank() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(if (isCompact) 16.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 16.dp else 22.dp)
    ) {
        item(key = "setup_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Quick Setup",
                    color = palette.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Scan the QR code with your phone (same Wi-Fi) — paste your Real-Debrid key and addon link with zero TV typing.",
                    color = palette.textSecondary,
                    fontSize = 13.sp
                )
            }
        }

        item(key = "setup_qr_row") {
            val qrInfoContent: @Composable (Modifier) -> Unit = { colMod ->
                Column(
                    modifier = colMod,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Scan with your phone camera (same Wi-Fi)",
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = lanUrl
                            ?: state.lanServerError
                            ?: "Starting phone setup...",
                        color = if (state.lanServerError != null) dangerColor else successColor,
                        fontSize = 15.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (lanUrl != null) {
                        HubGlassPill(
                            label = "Open Setup in Browser",
                            icon = Icons.Rounded.OpenInBrowser,
                            primary = true,
                            onClick = {
                                runCatching {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(lanUrl)).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                }
                            },
                            modifier = Modifier.focusProperties { left = leftSidebarFocus }
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CompactStatusPill("Real-Debrid", creds.hasRdAuth)
                        val addonCount = creds.scraperBaseUrls.size
                        CompactStatusPill(
                            label = when (addonCount) {
                                0 -> "Addon Link"
                                1 -> "1 Addon"
                                else -> "$addonCount Addons"
                            },
                            active = addonCount > 0
                        )
                        CompactStatusPill("TMDB (Optional)", creds.hasTmdbKey)
                        CompactStatusPill("Voice AI (Optional)", creds.hasOpenAiKey)
                        CompactStatusPill("Subtitles (Optional)", creds.hasSubdlKey)
                    }

                    Text(
                        text = "Required to play: Real-Debrid + Addon Link. Everything else is optional and explained on the phone page.",
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
            }

            if (isCompact) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.pillFill)
                        .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (lanUrl != null) {
                        QrCodeCard(content = lanUrl, size = 148.dp)
                    }
                    qrInfoContent(Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(palette.pillFill)
                        .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
                        .padding(22.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (lanUrl != null) {
                        QrCodeCard(content = lanUrl, size = 160.dp)
                    }
                    qrInfoContent(Modifier.weight(1f))
                }
            }
        }

        item(key = "ready_status_banner") {
            val isReady = creds.hasRdAuth && creds.scraperBaseUrls.isNotEmpty()
            var bannerFocused by remember { mutableStateOf(false) }
            val bannerBg = when {
                bannerFocused -> palette.focusFill
                isReady -> successColor.copy(alpha = 0.14f)
                else -> palette.pillFill
            }
            val bannerBorderColor = when {
                bannerFocused -> palette.focusFill
                isReady -> successColor.copy(alpha = 0.45f)
                else -> palette.borderSubtle
            }
            val bannerContentColor = when {
                bannerFocused -> palette.focusText
                isReady -> successColor
                else -> palette.textPrimary
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(bannerBg)
                    .border(
                        width = if (bannerFocused) 2.dp else 1.dp,
                        color = bannerBorderColor,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .focusRequester(firstFocusRequester)
                    .focusProperties { left = leftSidebarFocus }
                    .onFocusChanged { bannerFocused = it.isFocused }
                    .clickable(onClick = if (isReady) onDone else onRefreshQr)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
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
                        "Ready to watch! Press Back to browse and play movies in 4K HDR."
                    } else {
                        "Scan the QR code above on your phone and save your Real-Debrid key + Addon Link."
                    },
                    color = bannerContentColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (isReady) "Done" else "Refresh QR",
                    color = if (bannerFocused) palette.focusText else palette.textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ProfilesPinPane(
    profiles: List<UserProfile>,
    activeProfile: UserProfile?,
    isCompact: Boolean = false,
    addProfileFocus: FocusRequester,
    pinPillFocus: FocusRequester,
    leftSidebarFocus: FocusRequester,
    onOpenCreateProfile: () -> Unit,
    onOpenProfilePicker: () -> Unit,
    onOpenSetPin: () -> Unit,
    onRemovePin: () -> Unit,
    onToggleActiveKidsMode: () -> Unit,
    onDeleteActiveProfile: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val displayProfiles = remember(profiles, activeProfile) {
        if (profiles.isNotEmpty()) profiles else listOfNotNull(activeProfile)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(if (isCompact) 16.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 16.dp else 20.dp)
    ) {
        item(key = "profiles_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Profiles & PIN",
                    color = palette.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "All profiles on this home Wi-Fi share your Household RD key safely.",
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
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isActive) successColor.copy(alpha = 0.10f) else Color.Transparent
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp),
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
                                        text = "Active",
                                        tint = successColor.copy(alpha = 0.16f),
                                        borderTint = successColor.copy(alpha = 0.45f),
                                        textColor = successColor
                                    )
                                }
                                if (profile.isKids) {
                                    HubBadge(
                                        text = "KIDS",
                                        tint = successColor.copy(alpha = 0.16f),
                                        borderTint = successColor.copy(alpha = 0.45f),
                                        textColor = successColor
                                    )
                                }
                                if (profile.hasPin) {
                                    HubBadge(
                                        text = "🔒 PIN",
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
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.pillFill)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = if (activeProfile != null) "Manage ${activeProfile.name}" else "Manage Profiles",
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
                        label = "+ Add Profile",
                        icon = Icons.Rounded.Add,
                        selected = true,
                        onClick = onOpenCreateProfile,
                        modifier = Modifier
                            .focusRequester(addProfileFocus)
                            .focusProperties { left = leftSidebarFocus }
                    )
                    HubGlassPill(
                        label = "Switch Profile",
                        icon = Icons.Rounded.Groups,
                        onClick = onOpenProfilePicker
                    )
                }

                // Row 2: PIN Controls
                if (activeProfile != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HubGlassPill(
                            label = if (activeProfile.hasPin) "Change 4-Digit PIN" else "Set 4-Digit PIN",
                            icon = Icons.Rounded.Lock,
                            onClick = onOpenSetPin,
                            modifier = Modifier
                                .focusRequester(pinPillFocus)
                                .focusProperties { left = leftSidebarFocus }
                        )
                        if (activeProfile.hasPin) {
                            HubGlassPill(
                                label = "Remove PIN",
                                icon = Icons.Rounded.LockOpen,
                                accentBorder = warnColor.copy(alpha = 0.65f),
                                onClick = onRemovePin
                            )
                        }
                    }

                    // Row 3: Kids Mode & Delete Profile
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HubGlassPill(
                            label = if (activeProfile.isKids) "Kids Mode: On" else "Kids Mode: Off",
                            icon = Icons.Rounded.ChildCare,
                            selected = activeProfile.isKids,
                            accentBorder = if (activeProfile.isKids) successColor.copy(alpha = 0.75f) else null,
                            onClick = onToggleActiveKidsMode,
                            modifier = Modifier.focusProperties { left = leftSidebarFocus }
                        )
                        if (activeProfile.id != "default") {
                            HubGlassPill(
                                label = "Delete Profile",
                                icon = Icons.Rounded.DeleteOutline,
                                accentBorder = dangerColor.copy(alpha = 0.55f),
                                onClick = onDeleteActiveProfile
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
private fun AccountsAddonsPane(
    state: HubSettingsUiState,
    creds: HubCredentials,
    rdAccountInfo: RdAccountInfo?,
    addonHealth: List<AddonHealthStatus>,
    isCheckingAddons: Boolean,
    openAiKeyTestStatus: String? = null,
    isTestingOpenAiKey: Boolean = false,
    isCompact: Boolean = false,
    firstFocusRequester: FocusRequester,
    leftSidebarFocus: FocusRequester,
    onStartRdAuth: () -> Unit,
    onDisconnectRd: () -> Unit,
    onOpenCloud: () -> Unit = {},
    onStartTraktAuth: () -> Unit,
    onDisconnectTrakt: () -> Unit,
    onRecheckAddons: () -> Unit,
    onTestOpenAiKey: () -> Unit = {}
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(if (isCompact) 16.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 18.dp)
    ) {
        item(key = "accounts_header") {
            Text(
                text = "Accounts & Addons",
                color = palette.textPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        // Real-Debrid Card
        item(key = "rd_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.pillFill)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Real-Debrid",
                        color = palette.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (rdAccountInfo != null) {
                            val isLow = !rdAccountInfo.isPremium || rdAccountInfo.daysRemaining <= 5
                            HubBadge(
                                text = if (!rdAccountInfo.isPremium || rdAccountInfo.daysRemaining <= 0) "Expired" else "${rdAccountInfo.daysRemaining}d left",
                                tint = if (isLow) warnColor.copy(alpha = 0.16f) else successColor.copy(alpha = 0.16f),
                                borderTint = if (isLow) warnColor.copy(alpha = 0.45f) else successColor.copy(alpha = 0.45f),
                                textColor = if (isLow) warnColor else successColor
                            )
                        }
                        if (creds.hasBackupRdKey) {
                            HubBadge(
                                text = "Backup Key",
                                tint = successColor.copy(alpha = 0.16f),
                                borderTint = successColor.copy(alpha = 0.45f),
                                textColor = successColor
                            )
                        }
                        CompactStatusPill(
                            label = if (creds.hasRdAuth && creds.rdRefreshToken.isNullOrBlank()) "API Key" else "OAuth2",
                            active = creds.hasRdAuth
                        )
                    }
                }

                val rdCode = state.rdDeviceCode
                if (rdCode != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        QrCodeCard(
                            content = rdCode.directVerificationUrl ?: rdCode.verificationUrl,
                            size = 116.dp
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Device Code", color = palette.textMuted, fontSize = 12.sp)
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
                    Text(
                        text = if (creds.hasRdAuth) {
                            "Connected for instant cached 4K streaming & RD Cloud."
                        } else {
                            "Connect via Device Code QR below, or paste your API Key in Setup & QR."
                        },
                        color = palette.textSecondary,
                        fontSize = 13.sp
                    )
                }

                if (!state.rdStatusMessage.isNullOrBlank()) {
                    Text(
                        text = state.rdStatusMessage,
                        color = warnColor,
                        fontSize = 12.sp
                    )
                }

                Text(
                    text = "All profiles on your home Wi-Fi can share one key. Avoid streaming from two different networks (like home Wi-Fi + cellular/VPN) at the same time.",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (creds.hasRdAuth) {
                        HubGlassPill(
                            label = "Open RD Cloud Library",
                            icon = Icons.Rounded.CloudQueue,
                            selected = true,
                            onClick = onOpenCloud,
                            modifier = Modifier
                                .focusRequester(firstFocusRequester)
                                .focusProperties { left = leftSidebarFocus }
                        )
                        HubGlassPill(
                            label = "Disconnect",
                            icon = Icons.Rounded.LinkOff,
                            accentBorder = dangerColor.copy(alpha = 0.55f),
                            onClick = onDisconnectRd
                        )
                    } else {
                        HubGlassPill(
                            label = if (state.isPollingRd) "Waiting for Approval..." else "Connect Real-Debrid",
                            icon = Icons.Rounded.QrCode2,
                            selected = true,
                            onClick = onStartRdAuth,
                            modifier = Modifier
                                .focusRequester(firstFocusRequester)
                                .focusProperties { left = leftSidebarFocus }
                        )
                        HubGlassPill(
                            label = "Open RD Cloud Library",
                            icon = Icons.Rounded.CloudQueue,
                            onClick = onOpenCloud
                        )
                    }
                }
            }
        }

        // Trakt Sync Card
        item(key = "trakt_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.pillFill)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Trakt Sync",
                        color = palette.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CompactStatusPill("App Keys", creds.hasTraktClientCreds)
                        CompactStatusPill("Sync", creds.hasTraktAuth)
                    }
                }

                val traktCode = state.traktDeviceCode
                if (traktCode != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        QrCodeCard(content = traktCode.verificationUrl, size = 116.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Activate Code", color = palette.textMuted, fontSize = 12.sp)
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
                            creds.hasTraktAuth -> "Scrobbling & Continue Watching sync active."
                            creds.hasTraktClientCreds -> "Trakt App keys configured. Connect to pair."
                            else -> "Add Trakt Client ID & Secret via Setup & QR first, then pair here."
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
                        HubGlassPill(
                            label = "Disconnect",
                            icon = Icons.Rounded.LinkOff,
                            accentBorder = dangerColor.copy(alpha = 0.55f),
                            onClick = onDisconnectTrakt,
                            modifier = Modifier.focusProperties { left = leftSidebarFocus }
                        )
                    } else {
                        HubGlassPill(
                            label = if (state.isPollingTrakt) "Waiting..." else "Connect Trakt",
                            icon = Icons.Rounded.Sync,
                            onClick = onStartTraktAuth,
                            modifier = Modifier.focusProperties { left = leftSidebarFocus }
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
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.pillFill)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Connected Addons (${creds.scraperBaseUrls.size})",
                        color = palette.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    HubGlassPill(
                        label = if (isCheckingAddons) "Checking..." else "Refresh Health",
                        icon = Icons.Rounded.Refresh,
                        onClick = onRecheckAddons,
                        modifier = Modifier.focusProperties { left = leftSidebarFocus }
                    )
                }

                if (creds.scraperBaseUrls.isEmpty()) {
                    Text(
                        text = "No addons configured yet. Add Stremio-compatible addon URLs via Setup & QR.",
                        color = palette.textSecondary,
                        fontSize = 13.sp
                    )
                } else {
                    creds.scraperBaseUrls.forEach { url ->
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
                                    text = status?.name?.takeIf { it.isNotBlank() } ?: url,
                                    color = palette.textPrimary,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                val latencyLabel = when {
                                    status == null -> if (isCheckingAddons) "checking..." else "—"
                                    status.isHealthy -> "${status.latencyMs}ms"
                                    else -> "offline (${status.latencyMs}ms)"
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
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.pillFill)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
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
                            text = "Home Cache Server",
                            color = palette.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (isConfigured) homeCacheUrl else "Not configured — set via Setup & QR",
                            color = if (isConfigured) successColor else palette.textSecondary,
                            fontSize = 13.sp,
                            fontFamily = if (isConfigured) FontFamily.Monospace else FontFamily.Default,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                CompactStatusPill(
                    label = if (isConfigured) "LAN Ready" else "Optional",
                    active = isConfigured
                )
            }
        }

        // Optional OpenAI Voice & AI Diagnostics (kept out of beginner Quick Setup)
        item(key = "openai_key_diagnostics") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.pillFill)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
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
                            text = "Voice AI Key (Optional)",
                            color = palette.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (creds.hasOpenAiKey) "Connected · Tap Test to verify your OpenAI key." else "Not set · Add via Phone Setup for Voice AI & zero-spoiler Q&A.",
                            color = palette.textSecondary,
                            fontSize = 12.sp
                        )
                    }
                    HubGlassPill(
                        label = if (isTestingOpenAiKey) "Testing..." else "Test OpenAI",
                        icon = Icons.Rounded.VpnKey,
                        onClick = onTestOpenAiKey,
                        modifier = Modifier.focusProperties { left = leftSidebarFocus }
                    )
                }
                if (!openAiKeyTestStatus.isNullOrBlank()) {
                    Text(
                        text = openAiKeyTestStatus,
                        color = if (openAiKeyTestStatus.contains("verified", ignoreCase = true)) successColor else palette.textSecondary,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
private fun PlaybackAppPane(
    creds: HubCredentials,
    currentAppVersion: String,
    availableUpdate: AppUpdateInfo?,
    isCheckingUpdate: Boolean,
    updateDownloadProgress: Int?,
    measuredWifiMbps: Int = 0,
    isTestingWifiSpeed: Boolean = false,
    onTestWifiSpeed: (() -> Unit)? = null,
    isCompact: Boolean = false,
    firstFocusRequester: FocusRequester,
    leftSidebarFocus: FocusRequester,
    onSelectDolbyVision: (Boolean) -> Unit,
    onSelectSubtitleLang: (String) -> Unit,
    onSelectAudioLang: (String) -> Unit = {},
    onSelectHideCamStreams: (Boolean) -> Unit,
    onSelectAlwaysChooseSource: (Boolean) -> Unit = {},
    onSelectThemeMode: (String) -> Unit = {},
    onSelectHomeLayout: (String) -> Unit = {},
    onSelectAmbientScreensaver: (Boolean) -> Unit = {},
    onSelectAutoDayNightTheme: (Boolean) -> Unit = {},
    onSelectHdrMode: (String) -> Unit = {},
    detectedHdrLabel: String = "HDR10+",
    onSelectCinemaClarity: (String) -> Unit = {},
    watchPartyRoomCode: String? = null,
    onToggleWatchParty: () -> Unit = {},
    onSelectRegion: (String) -> Unit,
    onCheckForUpdate: () -> Unit,
    onInstallUpdate: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val context = LocalContext.current
    val playerPrefs = remember(context) { PlayerPrefs(context) }
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    var showMoreOptions by remember { mutableStateOf(false) }

    // 0ms optimistic local state backed immediately by PlayerPrefs
    var preferredSubLang by remember(playerPrefs) { mutableStateOf(playerPrefs.preferredSubtitleLanguage) }
    var autoDownloadSubs by remember(playerPrefs) { mutableStateOf(playerPrefs.autoDownloadSubtitles) }
    var familyAutoSkipExplicit by remember(playerPrefs) { mutableStateOf(playerPrefs.familyAutoSkipExplicit) }
    var familyMuteProfanity by remember(playerPrefs) { mutableStateOf(playerPrefs.familyMuteProfanity) }
    var panicSkipSeconds by remember(playerPrefs) { mutableStateOf(playerPrefs.panicSkipSeconds) }
    val skipListUpdateTick by LanConfigServer.familySkipListUpdateTick.collectAsState()
    var familySkipListUrl by remember(playerPrefs) { mutableStateOf(playerPrefs.familySkipListUrl) }
    LaunchedEffect(playerPrefs, skipListUpdateTick) {
        familySkipListUrl = playerPrefs.familySkipListUrl
    }
    var autoFrameRateMatch by remember(playerPrefs) { mutableStateOf(playerPrefs.autoFrameRateMatch) }
    var tvSafeAreaDp by remember(playerPrefs) { mutableStateOf(playerPrefs.tvSafeAreaDp) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(if (isCompact) 16.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 18.dp)
    ) {
        item(key = "playback_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Look & Playback",
                    color = palette.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Customize themes, picture quality, languages, Watch Party, and 1-click app updates.",
                    color = palette.textSecondary,
                    fontSize = 13.sp
                )
            }
        }

        // TV HDR Profile
        // Appearance / 4 Minimalist Themes + Home Layout
        item(key = "theme_mode") {
            val activeTheme = HubThemeMode.fromKey(creds.themeMode)
            SettingsRowSection(
                title = "Theme · ${activeTheme.label}",
                subtitle = "Pure OLED, Minimal Glass, Warm Cinema, or Daylight Paper for bright rooms."
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubThemeMode.entries.forEachIndexed { idx, mode ->
                        val isSelected = activeTheme == mode
                        HubGlassPill(
                            label = mode.label,
                            icon = when (mode) {
                                HubThemeMode.PURE_OLED -> Icons.Rounded.DarkMode
                                HubThemeMode.MINIMAL_GLASS -> Icons.Rounded.NightsStay
                                HubThemeMode.WARM_CINEMA -> Icons.Rounded.LocalMovies
                                HubThemeMode.DAYLIGHT_PAPER -> Icons.Rounded.WbSunny
                            },
                            selected = isSelected,
                            primary = isSelected,
                            onClick = { onSelectThemeMode(mode.key) },
                            modifier = if (idx == 0) {
                                Modifier
                                    .focusRequester(firstFocusRequester)
                                    .focusProperties { left = leftSidebarFocus }
                            } else {
                                Modifier
                            }
                        )
                    }
                }
            }
        }

        item(key = "home_layout") {
            val activeLayout = HubHomeLayout.fromKey(creds.homeLayout)
            SettingsRowSection(
                title = "Home Style · ${activeLayout.label}",
                subtitle = when (activeLayout) {
                    HubHomeLayout.SPATIAL_STAGE -> "Full-screen cinema backdrop with bottom carousel."
                    HubHomeLayout.LEFT_RAIL -> "Classic grid with 1-click Left Rail navigation · Try Spatial Stage for a full-screen cinema backdrop."
                    HubHomeLayout.TOP_BAR -> "Classic grid with borderless Top Bar tabs · Try Spatial Stage for a full-screen cinema backdrop."
                }
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubHomeLayout.entries.forEachIndexed { idx, layout ->
                        val isSelected = activeLayout == layout
                        HubGlassPill(
                            label = layout.label,
                            icon = when (layout) {
                                HubHomeLayout.LEFT_RAIL -> Icons.Rounded.ViewSidebar
                                HubHomeLayout.TOP_BAR -> Icons.Rounded.ViewStream
                                HubHomeLayout.SPATIAL_STAGE -> Icons.Rounded.ViewCarousel
                            },
                            selected = isSelected,
                            primary = isSelected,
                            onClick = { onSelectHomeLayout(layout.key) },
                            modifier = if (idx == 0) {
                                Modifier.focusProperties { left = leftSidebarFocus }
                            } else {
                                Modifier
                            }
                        )
                    }
                }
            }
        }

        // Auto Subtitles (1-click language pills + Auto-Download toggle)
        item(key = "subtitle_lang") {
            val activeSubLabel = AUTO_SUBTITLE_PILLS.firstOrNull {
                it.first.equals(preferredSubLang, ignoreCase = true)
            }?.second ?: preferredSubLang.uppercase()
            SettingsRowSection(
                title = "Auto Subtitles · $activeSubLabel",
                subtitle = "Pick your subtitle language once — Arabic, English, and other languages load automatically and are remembered."
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AUTO_SUBTITLE_PILLS.forEachIndexed { idx, (code, label) ->
                            val isSelected = preferredSubLang.equals(code, ignoreCase = true)
                            HubGlassPill(
                                label = label,
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    preferredSubLang = code
                                    playerPrefs.preferredSubtitleLanguage = code
                                    if (code != "off") {
                                        onSelectSubtitleLang(code)
                                    }
                                },
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp,
                                modifier = if (idx == 0) {
                                    Modifier.focusProperties { left = leftSidebarFocus }
                                } else {
                                    Modifier
                                }
                            )
                        }
                    }

                    HubGlassPill(
                        label = if (autoDownloadSubs) {
                            "Auto-Download Matching Subtitles: On"
                        } else {
                            "Auto-Download Matching Subtitles: Off"
                        },
                        icon = Icons.Rounded.Subtitles,
                        selected = autoDownloadSubs,
                        accentBorder = if (autoDownloadSubs) successColor.copy(alpha = 0.7f) else null,
                        onClick = {
                            val next = !autoDownloadSubs
                            autoDownloadSubs = next
                            playerPrefs.autoDownloadSubtitles = next
                        },
                        modifier = Modifier.focusProperties { left = leftSidebarFocus }
                    )
                }
            }
        }

        // Family Safe Mode
        item(key = "family_safe_mode") {
            SettingsRowSection(
                title = "Family Safe Mode",
                subtitle = "Automatically skip marked explicit scenes, mute profanity offline using subtitles, or jump ahead with Panic Skip."
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HubGlassPill(
                            label = if (familyAutoSkipExplicit) {
                                "Auto-Skip Marked Explicit Scenes: On"
                            } else {
                                "Auto-Skip Marked Explicit Scenes: Off"
                            },
                            icon = Icons.Rounded.Shield,
                            selected = familyAutoSkipExplicit,
                            accentBorder = if (familyAutoSkipExplicit) successColor.copy(alpha = 0.7f) else null,
                            onClick = {
                                val next = !familyAutoSkipExplicit
                                familyAutoSkipExplicit = next
                                playerPrefs.familyAutoSkipExplicit = next
                            },
                            modifier = Modifier.focusProperties { left = leftSidebarFocus }
                        )
                        HubGlassPill(
                            label = if (familyMuteProfanity) {
                                "Mute Profanity in Subtitles (Offline): On"
                            } else {
                                "Mute Profanity in Subtitles (Offline): Off"
                            },
                            icon = Icons.Rounded.VolumeOff,
                            selected = familyMuteProfanity,
                            accentBorder = if (familyMuteProfanity) successColor.copy(alpha = 0.7f) else null,
                            onClick = {
                                val next = !familyMuteProfanity
                                familyMuteProfanity = next
                                playerPrefs.familyMuteProfanity = next
                            }
                        )
                    }

                    Text(
                        text = "Panic Skip Jump (${panicSkipSeconds}s)",
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PANIC_SKIP_OPTIONS.forEachIndexed { idx, seconds ->
                            val isSelected = panicSkipSeconds == seconds
                            HubGlassPill(
                                label = "${seconds}s",
                                icon = Icons.Rounded.FastForward,
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    panicSkipSeconds = seconds
                                    playerPrefs.panicSkipSeconds = seconds
                                },
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp,
                                modifier = if (idx == 0) {
                                    Modifier.focusProperties { left = leftSidebarFocus }
                                } else {
                                    Modifier
                                }
                            )
                        }
                    }

                    if (familySkipListUrl.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            HubBadge(
                                text = "Custom Skip-List Connected",
                                tint = successColor.copy(alpha = 0.16f),
                                borderTint = successColor.copy(alpha = 0.45f),
                                textColor = successColor
                            )
                            HubGlassPill(
                                label = "Clear",
                                icon = Icons.Rounded.Close,
                                horizontalPadding = 12.dp,
                                verticalPadding = 6.dp,
                                onClick = {
                                    playerPrefs.familySkipListUrl = ""
                                    familySkipListUrl = ""
                                },
                                modifier = Modifier.focusProperties { left = leftSidebarFocus }
                            )
                        }
                    } else {
                        Text(
                            text = "Paste an .edl or .json skip-list URL via Phone Setup (QR).",
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
        }

        // Cinema Display (24Hz Match + TV Edge Safe Margin)
        item(key = "cinema_display") {
            val activeMarginLabel = TV_SAFE_MARGIN_OPTIONS.firstOrNull { it.first == tvSafeAreaDp }?.second ?: "Off"
            SettingsRowSection(
                title = "Cinema Display",
                subtitle = "Keep movies smooth at 24Hz cinema cadence and prevent TV edges from clipping subtitles or menus."
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = if (autoFrameRateMatch) {
                            "Match 24Hz Cinema Frame Rate: On"
                        } else {
                            "Match 24Hz Cinema Frame Rate: Off"
                        },
                        icon = Icons.Rounded.Movie,
                        selected = autoFrameRateMatch,
                        accentBorder = if (autoFrameRateMatch) successColor.copy(alpha = 0.7f) else null,
                        onClick = {
                            val next = !autoFrameRateMatch
                            autoFrameRateMatch = next
                            playerPrefs.autoFrameRateMatch = next
                        },
                        modifier = Modifier.focusProperties { left = leftSidebarFocus }
                    )

                    Text(
                        text = "TV Edge Safe Margin · $activeMarginLabel",
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TV_SAFE_MARGIN_OPTIONS.forEachIndexed { idx, (dpValue, label) ->
                            val isSelected = tvSafeAreaDp == dpValue
                            HubGlassPill(
                                label = label,
                                icon = Icons.Rounded.AspectRatio,
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    tvSafeAreaDp = dpValue
                                    playerPrefs.tvSafeAreaDp = dpValue
                                },
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp,
                                modifier = if (idx == 0) {
                                    Modifier.focusProperties { left = leftSidebarFocus }
                                } else {
                                    Modifier
                                }
                            )
                        }
                    }
                }
            }
        }

        // Preferred Audio Language
        item(key = "audio_lang") {
            SettingsRowSection(
                title = "Preferred Audio Language (${creds.preferredAudioLang.uppercase()})",
                subtitle = "Boosts matching & multi-audio streams and penalizes foreign-dub-only releases."
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(AUDIO_LANGS, key = { _, item -> item.first }) { idx, (code, name) ->
                        HubGlassPill(
                            label = "$name (${code.uppercase()})",
                            selected = creds.preferredAudioLang.equals(code, ignoreCase = true),
                            onClick = {
                                if (code in PlayerPrefs.AUDIO_LANGUAGE_CODES) {
                                    playerPrefs.preferredAudioLanguage = code
                                }
                                onSelectAudioLang(code)
                            },
                            horizontalPadding = 14.dp,
                            verticalPadding = 8.dp,
                            modifier = if (idx == 0) {
                                Modifier.focusProperties { left = leftSidebarFocus }
                            } else {
                                Modifier
                            }
                        )
                    }
                }
            }
        }

        // 1-Click Wi-Fi Speed Check (for plain-English quality card recommendations)
        if (onTestWifiSpeed != null) {
            item(key = "wifi_speed_check") {
                SettingsRowSection(
                    title = if (measuredWifiMbps > 0) "Wi-Fi: $measuredWifiMbps Mbps" else "Wi-Fi Speed Check",
                    subtitle = "Measures your download speed so GlassPlayer can mark which 4K or HD version streams smoothly on this Wi-Fi."
                ) {
                    val wifiLabel = when {
                        isTestingWifiSpeed -> "Testing..."
                        measuredWifiMbps > 0 -> "Wi-Fi: $measuredWifiMbps Mbps"
                        else -> "Test My Wi-Fi"
                    }
                    HubGlassPill(
                        label = wifiLabel,
                        icon = Icons.Rounded.Wifi,
                        selected = measuredWifiMbps > 0 && !isTestingWifiSpeed,
                        accentBorder = if (measuredWifiMbps > 0 && !isTestingWifiSpeed) successColor.copy(alpha = 0.7f) else null,
                        onClick = { if (!isTestingWifiSpeed) onTestWifiSpeed() },
                        modifier = Modifier.focusProperties { left = leftSidebarFocus }
                    )
                }
            }
        }

        // Collapsible More Options (keeps Look & Playback clean with 5 everyday rows)
        item(key = "more_playback_options_toggle") {
            HubGlassPill(
                label = if (showMoreOptions) "Hide More Options" else "More Options (HDR, Clarity, Screensaver, Region)",
                icon = if (showMoreOptions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                selected = showMoreOptions,
                onClick = { showMoreOptions = !showMoreOptions },
                modifier = Modifier.focusProperties { left = leftSidebarFocus }
            )
        }

        if (showMoreOptions) {
        item(key = "ambient_screensaver") {
            SettingsRowSection(
                title = "4K Ambient Screensaver",
                subtitle = "After 2 minutes idle on Home, turns your TV into a full-screen 4K movie art gallery."
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = "On",
                        icon = Icons.Rounded.PhotoLibrary,
                        selected = creds.ambientScreensaverEnabled,
                        primary = creds.ambientScreensaverEnabled,
                        onClick = { onSelectAmbientScreensaver(true) },
                        modifier = Modifier.focusProperties { left = leftSidebarFocus }
                    )
                    HubGlassPill(
                        label = "Off",
                        selected = !creds.ambientScreensaverEnabled,
                        primary = !creds.ambientScreensaverEnabled,
                        onClick = { onSelectAmbientScreensaver(false) }
                    )
                }
            }
        }

        item(key = "auto_day_night") {
            SettingsRowSection(
                title = "Auto Day / Night Theme",
                subtitle = "Uses Daylight Paper during daytime (7 AM – 6 PM) and your dark theme at night."
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = "Auto",
                        icon = Icons.Rounded.BrightnessAuto,
                        selected = creds.autoDayNightTheme,
                        primary = creds.autoDayNightTheme,
                        onClick = { onSelectAutoDayNightTheme(true) },
                        modifier = Modifier.focusProperties { left = leftSidebarFocus }
                    )
                    HubGlassPill(
                        label = "Manual",
                        selected = !creds.autoDayNightTheme,
                        primary = !creds.autoDayNightTheme,
                        onClick = { onSelectAutoDayNightTheme(false) }
                    )
                }
            }
        }

        item(key = "hdr_profile") {
            val activeHdr = HdrMode.fromKey(creds.hdrMode)
            SettingsRowSection(
                title = if (activeHdr == HdrMode.AUTO) "Display HDR Profile · Auto ($detectedHdrLabel)" else "Display HDR Profile · ${activeHdr.label}",
                subtitle = "Auto-detects Dolby Vision, HDR10+, or SDR on any TV, monitor, or tablet."
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HdrMode.entries.forEachIndexed { idx, mode ->
                        val isSelected = activeHdr == mode
                        HubGlassPill(
                            label = mode.label,
                            selected = isSelected,
                            primary = isSelected,
                            onClick = { onSelectHdrMode(mode.key) },
                            modifier = if (idx == 0) Modifier.focusProperties { left = leftSidebarFocus } else Modifier
                        )
                    }
                }
            }
        }

        item(key = "cinema_clarity") {
            val activeClarity = CinemaClarity.fromKey(creds.cinemaClarity)
            SettingsRowSection(
                title = "Cinema Clarity & Debanding · ${activeClarity.label}",
                subtitle = "Reduces dark-scene banding and adds subtle sharpness on 1080p & 4K screens."
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CinemaClarity.entries.forEachIndexed { idx, clarity ->
                        val isSelected = activeClarity == clarity
                        HubGlassPill(
                            label = clarity.label,
                            selected = isSelected,
                            primary = isSelected,
                            onClick = { onSelectCinemaClarity(clarity.key) },
                            modifier = if (idx == 0) Modifier.focusProperties { left = leftSidebarFocus } else Modifier
                        )
                    }
                }
            }
        }

        // Hide CAM / Screener Streams
        item(key = "hide_cam_streams") {
            SettingsRowSection(
                title = "Hide Low-Quality CAM Releases (${if (creds.hideCamStreams) "On" else "Off"})",
                subtitle = "Automatically hides theater-recorded CAM / screener copies."
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = "Hide CAMs",
                        icon = Icons.Rounded.VisibilityOff,
                        selected = creds.hideCamStreams,
                        accentBorder = if (creds.hideCamStreams) successColor.copy(alpha = 0.7f) else null,
                        onClick = { onSelectHideCamStreams(true) },
                        modifier = Modifier.focusProperties { left = leftSidebarFocus }
                    )
                    HubGlassPill(
                        label = "Show with ⚠ Warning",
                        icon = Icons.Rounded.Warning,
                        selected = !creds.hideCamStreams,
                        onClick = { onSelectHideCamStreams(false) }
                    )
                }
            }
        }

        // Play Button Behavior
        item(key = "play_button_behavior") {
            SettingsRowSection(
                title = "Play Button (${if (creds.alwaysChooseSource) "Choose Version" else "Instant Best"})",
                subtitle = "Instant Best starts the highest-quality 4K stream immediately. Choose Version shows the file list first."
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = "Instant Best",
                        icon = Icons.Rounded.PlayArrow,
                        selected = !creds.alwaysChooseSource,
                        accentBorder = if (!creds.alwaysChooseSource) successColor.copy(alpha = 0.7f) else null,
                        onClick = { onSelectAlwaysChooseSource(false) },
                        modifier = Modifier.focusProperties { left = leftSidebarFocus }
                    )
                    HubGlassPill(
                        label = "Choose Version",
                        icon = Icons.Rounded.HighQuality,
                        selected = creds.alwaysChooseSource,
                        accentBorder = if (creds.alwaysChooseSource) successColor.copy(alpha = 0.7f) else null,
                        onClick = { onSelectAlwaysChooseSource(true) }
                    )
                }
            }
        }

        // Watch Region
        item(key = "watch_region") {
            SettingsRowSection(
                title = "Watch Region (${creds.watchRegion})",
                subtitle = "Streaming catalogs for Netflix, Disney+, Apple TV+, Max & Prime Video."
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(WATCH_REGIONS, key = { _, region -> region }) { idx, region ->
                        HubGlassPill(
                            label = region,
                            selected = creds.watchRegion.equals(region, ignoreCase = true),
                            onClick = { onSelectRegion(region) },
                            horizontalPadding = 14.dp,
                            verticalPadding = 8.dp,
                            modifier = if (idx == 0) {
                                Modifier.focusProperties { left = leftSidebarFocus }
                            } else {
                                Modifier
                            }
                        )
                    }
                }
            }
        }
        }

        // App Updates
        item(key = "app_updates") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(palette.pillFill)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "App Updates (v$currentAppVersion)",
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (availableUpdate != null) {
                        HubBadge(
                            text = "v${availableUpdate.versionName} Available",
                            tint = successColor.copy(alpha = 0.16f),
                            borderTint = successColor.copy(alpha = 0.45f),
                            textColor = successColor
                        )
                    }
                }

                Text(
                    text = when {
                        updateDownloadProgress != null -> "Downloading GlassPlayer v${availableUpdate?.versionName}... $updateDownloadProgress%"
                        availableUpdate != null -> availableUpdate.releaseNotes.takeIf { it.isNotBlank() }?.take(160)
                            ?: "GlassPlayer v${availableUpdate.versionName} is ready to install."
                        isCheckingUpdate -> "Checking GitHub Releases..."
                        else -> "Check GitHub Releases for the latest GlassPlayer APK."
                    },
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )

                if (updateDownloadProgress != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.borderSubtle)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth((updateDownloadProgress / 100f).coerceIn(0.03f, 1f))
                                .clip(RoundedCornerShape(999.dp))
                                .background(successColor)
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val hasInstall = availableUpdate != null && updateDownloadProgress == null
                    if (hasInstall) {
                        HubGlassPill(
                            label = "Install Update (v${availableUpdate!!.versionName})",
                            icon = Icons.Rounded.SystemUpdate,
                            selected = true,
                            accentBorder = successColor.copy(alpha = 0.8f),
                            onClick = onInstallUpdate,
                            modifier = Modifier.focusProperties { left = leftSidebarFocus }
                        )
                    }
                    HubGlassPill(
                        label = if (isCheckingUpdate) "Checking..." else "Check for Updates",
                        icon = Icons.Rounded.Refresh,
                        onClick = onCheckForUpdate,
                        modifier = if (!hasInstall) {
                            Modifier.focusProperties { left = leftSidebarFocus }
                        } else {
                            Modifier
                        }
                    )
                }
            }
        }

        // Muted BYO-source & TMDB Attribution Footer
        item(key = "legal_footer") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "GlassPlayer is a BYO-source media player and does not host or provide content. Users are responsible for the accounts and addons they connect.",
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
                Text(
                    text = "This product uses the TMDB API but is not endorsed or certified by TMDB.",
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
        }
    }
}

@Composable
private fun SettingsRowSection(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(palette.pillFill)
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(18.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = subtitle,
            color = palette.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        content()
    }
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

package com.glassplayer.tv.hub.ui

import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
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
import com.glassplayer.tv.hub.data.ServiceHealthResult
import com.glassplayer.tv.hub.data.UserProfile
import kotlinx.coroutines.launch

private enum class SettingsCategory(
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
    val icon: ImageVector,
    val part: PlaybackPart? = null
) {
    PICTURE_SOUND(R.string.settings_cat_picture_sound, R.string.settings_cat_picture_sound_sub, Icons.Rounded.Tune, PlaybackPart.PICTURE_SOUND),
    SUBTITLES_LANG(R.string.settings_cat_subtitles, R.string.settings_cat_subtitles_sub, Icons.Rounded.Subtitles, PlaybackPart.SUBTITLES_LANGUAGE),
    PROFILES_PIN(R.string.settings_cat_profiles, R.string.settings_cat_profiles_sub, Icons.Rounded.People),
    ACCOUNTS_ADDONS(R.string.settings_cat_sources, R.string.settings_cat_sources_sub, Icons.Rounded.CloudQueue),
    HELP(R.string.settings_cat_help, R.string.settings_cat_help_sub, Icons.Rounded.Info,PlaybackPart.HELP),
    SETUP_QR(R.string.settings_cat_phone, R.string.settings_cat_phone_sub, Icons.Rounded.QrCode2)
}

private enum class PinGate { CHANGE, REMOVE, DELETE }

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
    onToggleActiveKidsMode: () -> Unit = {},
    onSetActiveProfilePin: (newPin: String?, currentPin: String?) -> Unit = { _, _ -> },
    onVerifyActiveProfilePin: (String) -> Boolean = { false },
    activeProfilePinLockoutMs: () -> Long = { 0L },
    onDeleteActiveProfile: (currentPin: String?) -> Unit = {},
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

    var selectedCategory by remember { mutableStateOf(SettingsCategory.PICTURE_SOUND) }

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
        else -> playbackFirstFocus
    }

    var showOrderQrModal by remember { mutableStateOf(false) }
    var hadOrderQrModal by remember { mutableStateOf(false) }
    var showCreateProfileModal by remember { mutableStateOf(false) }
    var hadCreateProfileModal by remember { mutableStateOf(false) }
    var showSetPinModal by remember { mutableStateOf(false) }
    var pinGate by remember { mutableStateOf<PinGate?>(null) }
    var pinGateError by remember { mutableStateOf<String?>(null) }
    var verifiedCurrentPin by remember { mutableStateOf<String?>(null) }
    var hadSetPinModal by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        runCatching { sidebarRequesters.getValue(SettingsCategory.PICTURE_SOUND).requestFocus() }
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
    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    val canvasColor = palette.canvas
    val isCompact = LocalConfiguration.current.screenWidthDp < 600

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
                onOpenSetPin = {
                    if (activeProfile?.hasPin == true) pinGate = PinGate.CHANGE else showSetPinModal = true
                },
                onRemovePin = {
                    if (activeProfile?.hasPin == true) pinGate = PinGate.REMOVE else onSetActiveProfilePin(null, null)
                },
                onToggleActiveKidsMode = onToggleActiveKidsMode,
                onDeleteActiveProfile = {
                    if (activeProfile?.hasPin == true) pinGate = PinGate.DELETE else onDeleteActiveProfile(null)
                }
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
            ) }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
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
                        SettingsCompactGlassBackButton(onClick = onBack)
                        Text(
                            text = stringResource(R.string.settings_title),
                            color = palette.textPrimary,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.3).sp
                        )
                    }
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
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.settings_title),
                            color = palette.textPrimary,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.4).sp
                        )
                        Text(
                            text = stringResource(R.string.settings_screen_tagline),
                            color = palette.textMuted,
                            fontSize = 14.sp
                        )
                    }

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
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(999.dp))
                        .background(sidebarGlassFill)
                        .border(1.dp, glassContainerBorder, RoundedCornerShape(999.dp)),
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
                        )
                    }
                }

                val compactPaneShape = RoundedCornerShape(20.dp)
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
                        .border(1.dp, glassContainerBorder, compactPaneShape)
                ) {
                    activePaneContent()
                }
            } else {
                val sidebarShape = RoundedCornerShape(22.dp)
                val detailPaneShape = RoundedCornerShape(24.dp)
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
                            .border(1.dp, glassContainerBorder, sidebarShape)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Category list scrolls (focus brings the focused item into view); footer stays pinned.
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                text = "v$currentAppVersion",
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
                            .border(1.dp, glassContainerBorder, detailPaneShape)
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
            PinEntryModal(
                title = when (gate) {
                    PinGate.CHANGE -> "Enter current PIN to change it"
                    PinGate.REMOVE -> "Enter current PIN to remove it"
                    PinGate.DELETE -> "Enter PIN to delete ${activeProfile.name}"
                },
                subtitle = "Current 4-digit PIN for ${activeProfile.name}.",
                errorMessage = pinGateError,
                onSubmitPin = { entered ->
                    if (!onVerifyActiveProfilePin(entered)) {
                        val lockMs = activeProfilePinLockoutMs()
                        pinGateError = if (lockMs > 0L) PinAttemptLimiter.message(lockMs) else "Incorrect PIN"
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
                        }
                    }
                },
                onDismiss = {
                    pinGate = null
                    pinGateError = null
                }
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
    val itemShape = RoundedCornerShape(16.dp)
    val bg = when {
        focused -> palette.focusFill
        selected -> if (palette.isLight) Color(0xFFEBE9E2) else Color(0x28FFFFFF)
        else -> Color.Transparent
    }
    val borderModifier = when {
        focused -> Modifier.border(2.dp, palette.focusFill, itemShape)
        selected -> Modifier.border(
            width = 1.dp,
            brush = if (palette.isLight) {
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.16f), Color.Black.copy(alpha = 0.06f)))
            } else {
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.08f)))
            },
            shape = itemShape
        )
        else -> Modifier.border(1.dp, Color.Transparent, itemShape)
    }
    val contentColor = when {
        focused -> palette.focusText
        selected -> palette.textPrimary
        else -> palette.textSecondary
    }
    val subtitleColor = when {
        focused -> palette.focusText.copy(alpha = 0.78f)
        selected -> palette.textSecondary
        else -> palette.textMuted
    }
    val indicatorColor = when {
        focused -> palette.focusText
        selected -> if (palette.isLight) palette.textPrimary else palette.accent
        else -> Color.Transparent
    }
    val iconContainerBg = when {
        focused -> palette.focusText.copy(alpha = 0.14f)
        selected -> if (palette.isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.14f)
        else -> if (palette.isLight) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.07f)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(itemShape)
            .background(bg)
            .then(borderModifier)
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .width(3.5.dp)
                .height(24.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(indicatorColor)
        )
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconContainerBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = category.icon,
                contentDescription = stringResource(category.titleRes),
                tint = contentColor,
                modifier = Modifier.size(19.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(category.titleRes),
                color = contentColor,
                fontSize = 15.sp,
                fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(category.subtitleRes),
                color = subtitleColor,
                fontSize = 12.sp,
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
                        CompactStatusPill("TorBox", creds.hasTorBoxKey)
                        CompactStatusPill("AllDebrid", creds.hasAllDebridKey)
                        CompactStatusPill("Premiumize", creds.hasPremiumizeKey)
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
                        text = "Add 1 or more Debrid keys via Phone QR Setup — GlassPlayer automatically fails over to find instant 4K streams.",
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
            }

            val cardFill = settingsCardFill(palette)
            val cardBorder = settingsCardBorder(palette)
            if (isCompact) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(cardFill)
                        .border(1.dp, cardBorder, RoundedCornerShape(18.dp))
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
                        .background(cardFill)
                        .border(1.dp, cardBorder, RoundedCornerShape(18.dp))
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
            val isReady = creds.hasAnyDebridAuth && creds.scraperBaseUrls.isNotEmpty()
            var bannerFocused by remember { mutableStateOf(false) }
            val bannerShape = RoundedCornerShape(18.dp)
            val bannerBg = when {
                bannerFocused -> palette.focusFill
                isReady -> successColor.copy(alpha = 0.14f)
                else -> settingsCardFill(palette)
            }
            val bannerBorderModifier = when {
                bannerFocused -> Modifier.border(2.dp, palette.focusFill, bannerShape)
                isReady -> Modifier.border(1.dp, successColor.copy(alpha = 0.45f), bannerShape)
                else -> Modifier.border(1.dp, settingsCardBorder(palette), bannerShape)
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
                    .focusRequester(firstFocusRequester)
                    .focusProperties { left = leftSidebarFocus }
                    .onFocusChanged { bannerFocused = it.isFocused }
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
                        "Ready to watch! Press Back to browse and play movies in 4K HDR."
                    } else {
                        "Scan the QR code above on your phone and save a Debrid key + Addon Link."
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
                    val chipShape = RoundedCornerShape(16.dp)
                    val chipBorderModifier = if (isActive) {
                        Modifier.border(1.dp, successColor.copy(alpha = 0.42f), chipShape)
                    } else {
                        Modifier.border(1.dp, settingsCardBorder(palette), chipShape)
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
                    .background(settingsCardFill(palette))
                    .border(1.dp, settingsCardBorder(palette), RoundedCornerShape(18.dp))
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
    onSyncTraktNow: (suspend () -> Unit)? = null,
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
                    .background(settingsCardFill(palette))
                    .border(1.dp, settingsCardBorder(palette), RoundedCornerShape(18.dp))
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
                    .clip(RoundedCornerShape(18.dp))
                    .background(settingsCardFill(palette))
                    .border(1.dp, settingsCardBorder(palette), RoundedCornerShape(18.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Multi-Debrid Failover",
                        color = palette.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    CompactStatusPill(
                        label = if (connectedCount > 0) "$connectedCount Connected" else "None Set",
                        active = connectedCount > 0
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CompactStatusPill("Real-Debrid", creds.hasRdAuth)
                    CompactStatusPill("TorBox", creds.hasTorBoxKey)
                    CompactStatusPill("AllDebrid", creds.hasAllDebridKey)
                    CompactStatusPill("Premiumize", creds.hasPremiumizeKey)
                }

                Text(
                    text = "Add 1 or more Debrid keys and 2–3 Addon links via Phone QR Setup — GlassPlayer automatically merges and fails over to find instant 4K streams.",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )

                var healthResults by remember { mutableStateOf<List<ServiceHealthResult>>(emptyList()) }
                var isCheckingHealth by remember { mutableStateOf(false) }
                val healthScope = rememberCoroutineScope()

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubGlassPill(
                        label = if (isCheckingHealth) "Testing..." else "Test Services & Addons",
                        icon = Icons.Rounded.Speed,
                        selected = isCheckingHealth,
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
                            text = "Tip: Add a 2nd addon link in Phone QR for backup",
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
                                label = "${res.label} · ${res.detail}",
                                active = res.ok
                            )
                        }
                    }
                }
            }
        }

        // Local Flight Recorder Summary Card
        item(key = "flight_recorder_card") {
            var flightSummary by remember { mutableStateOf(FlightRecorder.summary()) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(settingsCardFill(palette))
                    .border(1.dp, settingsCardBorder(palette), RoundedCornerShape(18.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Flight Recorder (Local Logs)",
                        color = palette.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    CompactStatusPill(
                        label = "${flightSummary.totalEvents} / ${FlightRecorder.MAX_ENTRIES} events",
                        active = flightSummary.errorCount == 0 && flightSummary.crashCount == 0
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    flightSummary.lastEngine?.let { eng ->
                        CompactStatusPill("Engine · $eng", true)
                    }
                    flightSummary.lastTtffMs?.let { ttff ->
                        CompactStatusPill("Start · ${ttff}ms", ttff < 4_000L)
                    }
                    CompactStatusPill("Warnings · ${flightSummary.warnCount}", flightSummary.warnCount == 0)
                    CompactStatusPill("Errors · ${flightSummary.errorCount}", flightSummary.errorCount == 0)
                }

                flightSummary.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                    Text(
                        text = "Last error: $err",
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 2
                    )
                }

                Text(
                    text = "100% local & secret-redacted. Open the Logs tab in Phone QR Setup to view or download the full timeline.",
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = "Refresh",
                        selected = false,
                        onClick = { flightSummary = FlightRecorder.summary() }
                    )
                    HubGlassPill(
                        label = "Clear Log",
                        selected = false,
                        onClick = {
                            FlightRecorder.clear()
                            flightSummary = FlightRecorder.summary()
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
                    .clip(RoundedCornerShape(18.dp))
                    .background(settingsCardFill(palette))
                    .border(1.dp, settingsCardBorder(palette), RoundedCornerShape(18.dp))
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
                        var isSyncingTrakt by remember { mutableStateOf(false) }
                        val traktSyncScope = rememberCoroutineScope()
                        if (onSyncTraktNow != null) {
                            HubGlassPill(
                                label = if (isSyncingTrakt) "Syncing..." else "Sync Now",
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
                                modifier = Modifier.focusProperties { left = leftSidebarFocus }
                            )
                        }
                        HubGlassPill(
                            label = "Disconnect",
                            icon = Icons.Rounded.LinkOff,
                            accentBorder = dangerColor.copy(alpha = 0.55f),
                            onClick = onDisconnectTrakt,
                            modifier = if (onSyncTraktNow == null) Modifier.focusProperties { left = leftSidebarFocus } else Modifier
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
                    .background(settingsCardFill(palette))
                    .border(1.dp, settingsCardBorder(palette), RoundedCornerShape(18.dp))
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
                        text = "No addons configured yet. Add Stremio-compatible addon URLs via Quick Setup (QR).",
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
                    .background(settingsCardFill(palette))
                    .border(1.dp, settingsCardBorder(palette), RoundedCornerShape(18.dp))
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
                    .background(settingsCardFill(palette))
                    .border(1.dp, settingsCardBorder(palette), RoundedCornerShape(18.dp))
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
    val specularBorder = if (palette.isLight) {
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.14f), Color.Black.copy(alpha = 0.06f)))
    } else {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.10f)))
    }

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
            .then(
                if (focused) {
                    Modifier.border(2.dp, palette.focusFill, CircleShape)
                } else {
                    Modifier.border(1.dp, specularBorder, CircleShape)
                }
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            tint = contentColor,
            modifier = Modifier.size(19.dp)
        )
    }
}

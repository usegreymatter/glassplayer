package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.HdrSwitchOwner
import com.glassplayer.tv.MatchFrameRateMode
import com.glassplayer.tv.currentDisplayKey
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.CinemaClarity
import com.glassplayer.tv.hub.data.HdrMode
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer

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

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackAppPane(
    creds: HubCredentials,
    currentAppVersion: String,
    availableUpdate: AppUpdateInfo?,
    isCheckingUpdate: Boolean,
    updateDownloadProgress: Int?,
    measuredWifiMbps: Int = 0,
    isTestingWifiSpeed: Boolean = false,
    onTestWifiSpeed: (() -> Unit)? = null,
    isCompact: Boolean = false,
    part: PlaybackPart = PlaybackPart.PICTURE_SOUND,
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
    var frameRateMode by remember(playerPrefs) { mutableStateOf(playerPrefs.frameRateMode) }
    var tvSafeAreaDp by remember(playerPrefs) { mutableStateOf(playerPrefs.tvSafeAreaDp) }
    val displayKey = remember(context) { currentDisplayKey(context) }
    var hdrOwner by remember(playerPrefs) { mutableStateOf(playerPrefs.hdrSwitchPrefs.getHdrSwitchOwner(displayKey)) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(if (isCompact) 16.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 18.dp)
    ) {
        partItem(part, "playback_header") {
            // Non-mutating initial focus target: entering this pane lands on the title, never on a
            // toggle/pill, so a stray OK cannot change a persisted setting. D-pad Down reaches the first row.
            var headerFocused by remember { mutableStateOf(false) }
            Column(
                modifier = Modifier
                    .focusRequester(firstFocusRequester)
                    .focusProperties { left = leftSidebarFocus }
                    .onFocusChanged { headerFocused = it.isFocused }
                    .then(
                        if (headerFocused) {
                            Modifier.border(2.dp, palette.textSecondary, RoundedCornerShape(10.dp))
                        } else {
                            Modifier
                        }
                    )
                    .focusable()
                    .padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(playbackPartTitleRes(part)),
                    color = palette.textPrimary,
                    fontSize = HubType.SheetTitle,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(playbackPartLeadRes(part)),
                    color = palette.textSecondary,
                    fontSize = HubType.Body
                )
            }
        }

        partItem(part, "theme_mode") {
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
                                Modifier.focusProperties { left = leftSidebarFocus }
                            } else {
                                Modifier
                            }
                        )
                    }
                }
            }
        }

        partItem(part, "home_layout") {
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
        partItem(part, "subtitle_lang") {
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
                                    onSelectSubtitleLang(code)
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
        partItem(part, "family_safe_mode") {
            SettingsRowSection(
                title = stringResource(R.string.settings_row_family_value, stringResource(onOffRes(familyAutoSkipExplicit || familyMuteProfanity))),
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

                    ResumeAndBingeRows(playerPrefs)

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
                            text = "Add a custom skip-list link via Quick Setup (QR).",
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
        }

        // Cinema Display (24Hz Match + TV Edge Safe Margin)
        partItem(part, "cinema_display") {
            val activeMarginLabel = TV_SAFE_MARGIN_OPTIONS.firstOrNull { it.first == tvSafeAreaDp }?.second ?: "Off"
            SettingsRowSection(
                title = stringResource(R.string.settings_row_picture_motion, frameRateMode.label),
                subtitle = "Match Frame Rate: Movies switches the TV to the film's cadence for features (20+ min); Seamless only never blanks the screen. Also prevents TV edges from clipping subtitles or menus."
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Match Frame Rate · ${frameRateMode.label}",
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MatchFrameRateMode.entries.forEachIndexed { idx, mode ->
                            val isSelected = frameRateMode == mode
                            HubGlassPill(
                                label = mode.label,
                                icon = Icons.Rounded.Movie,
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    frameRateMode = mode
                                    playerPrefs.frameRateMode = mode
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

                    Text(
                        text = "Smooth film motion for HDR on this TV · ${hdrOwner.label}",
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HdrSwitchOwner.entries.forEachIndexed { idx, owner ->
                            val isSelected = hdrOwner == owner
                            HubGlassPill(
                                label = owner.label,
                                icon = Icons.Rounded.Movie,
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    hdrOwner = owner
                                    playerPrefs.hdrSwitchPrefs.setHdrSwitchOwner(displayKey, owner)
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
        partItem(part, "audio_lang") {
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
                                playerPrefs.preferredAudioLanguage = code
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
            partItem(part, "wifi_speed_check") {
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

        partItem(part, "more_playback_options_toggle") {
            HubGlassPill(
                label = stringResource(playbackMoreLabelRes(part, showMoreOptions)),
                icon = if (showMoreOptions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                selected = showMoreOptions,
                onClick = { showMoreOptions = !showMoreOptions },
                modifier = Modifier.focusProperties { left = leftSidebarFocus }
            )
        }

        if (showMoreOptions) {
        partItem(part, "ambient_screensaver") {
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

        partItem(part, "auto_day_night") {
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

        partItem(part, "hdr_profile") {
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

        partItem(part, "cinema_clarity") {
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
        partItem(part, "hide_cam_streams") {
            SettingsRowSection(
                title = "Hide Low-Quality CAM Releases (${if (creds.hideCamStreams) "On" else "Off"})",
                subtitle = "Automatically hides theater-recorded CAM / screener copies."
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
        partItem(part, "play_button_behavior") {
            SettingsRowSection(
                title = "Play Button (${if (creds.alwaysChooseSource) "Choose Version" else "Instant Best"})",
                subtitle = "Instant Best starts the highest-quality 4K stream immediately. Choose Version shows the file list first."
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
        partItem(part, "watch_region") {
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
        partItem(part, "app_updates") {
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

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
        partItem(part, "legal_footer") {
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

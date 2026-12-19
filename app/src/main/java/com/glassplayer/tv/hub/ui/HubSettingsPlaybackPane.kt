package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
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
    "off" to R.string.settings_value_off,
    "en" to R.string.settings_lang_english,
    "ar" to R.string.settings_lang_arabic,
    "es" to R.string.settings_lang_spanish,
    "fr" to R.string.settings_lang_french
)

private val PANIC_SKIP_OPTIONS = listOf(30, 45, 60)

private val TV_SAFE_MARGIN_OPTIONS = listOf(
    0 to R.string.settings_value_off,
    16 to R.string.settings_margin_medium,
    28 to R.string.settings_margin_wide
)

private val AUDIO_LANGS = listOf(
    "en" to R.string.settings_lang_english,
    "ar" to R.string.settings_lang_arabic,
    "es" to R.string.settings_lang_spanish,
    "fr" to R.string.settings_lang_french,
    "de" to R.string.settings_lang_german,
    "ja" to R.string.settings_lang_japanese,
    "ko" to R.string.settings_lang_korean
)

@OptIn(ExperimentalLayoutApi::class)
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
    var showLook by remember { mutableStateOf(false) }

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

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    FocusPivotScroll(listState) { LazyColumn(
        state = listState,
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

        // Everyday automatic rows lead the pane; each shows its current value (existing prefs only).
        partItem(part, "everyday_picture") {
            EverydayPictureRow(creds.hdrMode, detectedHdrLabel, onSelectHdrMode)
        }
        partItem(part, "everyday_sound") { EverydaySoundRow(playerPrefs) }
        partItem(part, "everyday_voices") {
            EverydayToggleRow(R.string.settings_row_voices, R.string.settings_row_voices_sub, playerPrefs.dialogueBoost) {
                playerPrefs.dialogueBoost = it
            }
        }
        partItem(part, "everyday_night") {
            EverydayToggleRow(R.string.settings_row_night, R.string.settings_row_night_sub, playerPrefs.nightMode) {
                playerPrefs.nightMode = it
            }
        }
        partItem(part, "everyday_engine") { EverydayEngineRow(playerPrefs) }

        // Auto Subtitles (1-click language pills + Auto-Download toggle)
        partItem(part, "subtitle_lang") {
            val activeSubLabel = AUTO_SUBTITLE_PILLS.firstOrNull {
                it.first.equals(preferredSubLang, ignoreCase = true)
            }?.second?.let { stringResource(it) } ?: preferredSubLang.uppercase()
            SettingsRowSection(
                title = stringResource(R.string.settings_subs_title, activeSubLabel),
                subtitle = stringResource(R.string.settings_subs_sub)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AUTO_SUBTITLE_PILLS.forEach { (code, label) ->
                            val isSelected = preferredSubLang.equals(code, ignoreCase = true)
                            HubGlassPill(
                                label = stringResource(label),
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    preferredSubLang = code
                                    playerPrefs.preferredSubtitleLanguage = code
                                    onSelectSubtitleLang(code)
                                },
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp
                            )
                        }
                    }

                    HubGlassPill(
                        label = stringResource(if (autoDownloadSubs) R.string.settings_subs_download_on else R.string.settings_subs_download_off),
                        icon = Icons.Rounded.Subtitles,
                        selected = autoDownloadSubs,
                        accentBorder = if (autoDownloadSubs) successColor.copy(alpha = 0.7f) else null,
                        onClick = {
                            val next = !autoDownloadSubs
                            autoDownloadSubs = next
                            playerPrefs.autoDownloadSubtitles = next
                        }
                    )
                }
            }
        }

        // Family Safe Mode
        partItem(part, "family_safe_mode") {
            SettingsRowSection(
                title = stringResource(R.string.settings_row_family_value, stringResource(onOffRes(familyAutoSkipExplicit || familyMuteProfanity))),
                subtitle = stringResource(R.string.settings_family_sub)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HubGlassPill(
                            label = stringResource(if (familyAutoSkipExplicit) R.string.settings_skip_explicit_on else R.string.settings_skip_explicit_off),
                            icon = Icons.Rounded.Shield,
                            selected = familyAutoSkipExplicit,
                            accentBorder = if (familyAutoSkipExplicit) successColor.copy(alpha = 0.7f) else null,
                            onClick = {
                                val next = !familyAutoSkipExplicit
                                familyAutoSkipExplicit = next
                                playerPrefs.familyAutoSkipExplicit = next
                            }
                        )
                        HubGlassPill(
                            label = stringResource(if (familyMuteProfanity) R.string.settings_mute_profanity_on else R.string.settings_mute_profanity_off),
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
                        text = stringResource(R.string.settings_panic_skip, panicSkipSeconds),
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PANIC_SKIP_OPTIONS.forEach { seconds ->
                            val isSelected = panicSkipSeconds == seconds
                            HubGlassPill(
                                label = stringResource(R.string.settings_seconds, seconds),
                                icon = Icons.Rounded.FastForward,
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    panicSkipSeconds = seconds
                                    playerPrefs.panicSkipSeconds = seconds
                                },
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp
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
                                text = stringResource(R.string.settings_skiplist_connected),
                                tint = successColor.copy(alpha = 0.16f),
                                borderTint = successColor.copy(alpha = 0.45f),
                                textColor = successColor
                            )
                            HubGlassPill(
                                label = stringResource(R.string.settings_clear),
                                icon = Icons.Rounded.Close,
                                horizontalPadding = 12.dp,
                                verticalPadding = 6.dp,
                                onClick = {
                                    playerPrefs.familySkipListUrl = ""
                                    familySkipListUrl = ""
                                }
                            )
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.settings_skiplist_hint),
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            lineHeight = scaledLineHeight(12, 17)
                        )
                    }
                }
            }
        }

        // Cinema Display (24Hz Match + TV Edge Safe Margin)
        partItem(part, "cinema_display") {
            val activeMarginLabel = stringResource(TV_SAFE_MARGIN_OPTIONS.firstOrNull { it.first == tvSafeAreaDp }?.second ?: R.string.settings_value_off)
            SettingsRowSection(
                title = stringResource(R.string.settings_row_picture_motion, stringResource(frameRateModeRes(frameRateMode))),
                subtitle = stringResource(R.string.settings_picture_motion_sub)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.settings_match_rate, stringResource(frameRateModeRes(frameRateMode))),
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MatchFrameRateMode.entries.forEach { mode ->
                            val isSelected = frameRateMode == mode
                            HubGlassPill(
                                label = stringResource(frameRateModeRes(mode)),
                                icon = Icons.Rounded.Movie,
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    frameRateMode = mode
                                    playerPrefs.frameRateMode = mode
                                },
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.settings_hdr_motion, stringResource(hdrSwitchOwnerRes(hdrOwner))),
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HdrSwitchOwner.entries.forEach { owner ->
                            val isSelected = hdrOwner == owner
                            HubGlassPill(
                                label = stringResource(hdrSwitchOwnerRes(owner)),
                                icon = Icons.Rounded.Movie,
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    hdrOwner = owner
                                    playerPrefs.hdrSwitchPrefs.setHdrSwitchOwner(displayKey, owner)
                                },
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.settings_margin_title, activeMarginLabel),
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TV_SAFE_MARGIN_OPTIONS.forEach { (dpValue, label) ->
                            val isSelected = tvSafeAreaDp == dpValue
                            HubGlassPill(
                                label = stringResource(label),
                                icon = Icons.Rounded.AspectRatio,
                                selected = isSelected,
                                primary = isSelected,
                                onClick = {
                                    tvSafeAreaDp = dpValue
                                    playerPrefs.tvSafeAreaDp = dpValue
                                },
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp
                            )
                        }
                    }
                }
            }
        }

        // Preferred Audio Language
        partItem(part, "audio_lang") {
            SettingsRowSection(
                title = stringResource(R.string.settings_audio_lang_title, creds.preferredAudioLang.uppercase()),
                subtitle = stringResource(R.string.settings_audio_lang_sub)
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(AUDIO_LANGS, key = { it.first }) { (code, name) ->
                        HubGlassPill(
                            label = "${stringResource(name)} (${code.uppercase()})",
                            selected = creds.preferredAudioLang.equals(code, ignoreCase = true),
                            onClick = {
                                playerPrefs.preferredAudioLanguage = code
                                onSelectAudioLang(code)
                            },
                            horizontalPadding = 14.dp,
                            verticalPadding = 8.dp
                        )
                    }
                }
            }
        }

        // 1-Click Wi-Fi Speed Check (for plain-English quality card recommendations)
        if (onTestWifiSpeed != null) {
            partItem(part, "wifi_speed_check") {
                SettingsRowSection(
                    title = if (measuredWifiMbps > 0) stringResource(R.string.settings_wifi_result, measuredWifiMbps) else stringResource(R.string.settings_wifi_title),
                    subtitle = stringResource(R.string.settings_wifi_sub)
                ) {
                    val wifiLabel = when {
                        isTestingWifiSpeed -> stringResource(R.string.settings_testing)
                        measuredWifiMbps > 0 -> stringResource(R.string.settings_wifi_result, measuredWifiMbps)
                        else -> stringResource(R.string.settings_wifi_test)
                    }
                    HubGlassPill(
                        label = wifiLabel,
                        icon = Icons.Rounded.Wifi,
                        selected = measuredWifiMbps > 0 && !isTestingWifiSpeed,
                        accentBorder = if (measuredWifiMbps > 0 && !isTestingWifiSpeed) successColor.copy(alpha = 0.7f) else null,
                        onClick = { if (!isTestingWifiSpeed) onTestWifiSpeed() }
                    )
                }
            }
        }

        partItem(part, "more_playback_options_toggle") {
            HubGlassPill(
                label = stringResource(playbackMoreLabelRes(part, showMoreOptions)),
                icon = if (showMoreOptions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                selected = showMoreOptions,
                onClick = { showMoreOptions = !showMoreOptions }
            )
        }

        if (showMoreOptions) {
        partItem(part, "ambient_screensaver") {
            SettingsRowSection(
                title = stringResource(R.string.settings_screensaver_title),
                subtitle = stringResource(R.string.settings_screensaver_sub)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = stringResource(R.string.settings_value_on),
                        icon = Icons.Rounded.PhotoLibrary,
                        selected = creds.ambientScreensaverEnabled,
                        primary = creds.ambientScreensaverEnabled,
                        onClick = { onSelectAmbientScreensaver(true) }
                    )
                    HubGlassPill(
                        label = stringResource(R.string.settings_value_off),
                        selected = !creds.ambientScreensaverEnabled,
                        primary = !creds.ambientScreensaverEnabled,
                        onClick = { onSelectAmbientScreensaver(false) }
                    )
                }
            }
        }

        partItem(part, "auto_day_night") {
            SettingsRowSection(
                title = stringResource(R.string.settings_day_night_title),
                subtitle = stringResource(R.string.settings_day_night_sub)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = stringResource(R.string.settings_auto),
                        icon = Icons.Rounded.BrightnessAuto,
                        selected = creds.autoDayNightTheme,
                        primary = creds.autoDayNightTheme,
                        onClick = { onSelectAutoDayNightTheme(true) }
                    )
                    HubGlassPill(
                        label = stringResource(R.string.settings_manual),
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
                title = if (activeHdr == HdrMode.AUTO) stringResource(R.string.settings_hdr_profile_auto, detectedHdrLabel) else stringResource(R.string.settings_hdr_profile, activeHdr.label),
                subtitle = stringResource(R.string.settings_hdr_profile_sub)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HdrMode.entries.forEach { mode ->
                        val isSelected = activeHdr == mode
                        HubGlassPill(
                            label = if (mode == HdrMode.AUTO) stringResource(R.string.settings_auto) else mode.label,
                            selected = isSelected,
                            primary = isSelected,
                            onClick = { onSelectHdrMode(mode.key) }
                        )
                    }
                }
            }
        }

        partItem(part, "cinema_clarity") {
            val activeClarity = CinemaClarity.fromKey(creds.cinemaClarity)
            SettingsRowSection(
                title = stringResource(R.string.settings_clarity_title, stringResource(cinemaClarityRes(activeClarity))),
                subtitle = stringResource(R.string.settings_clarity_sub)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CinemaClarity.entries.forEach { clarity ->
                        val isSelected = activeClarity == clarity
                        HubGlassPill(
                            label = stringResource(cinemaClarityRes(clarity)),
                            selected = isSelected,
                            primary = isSelected,
                            onClick = { onSelectCinemaClarity(clarity.key) }
                        )
                    }
                }
            }
        }

        // Hide CAM / Screener Streams
        partItem(part, "hide_cam_streams") {
            SettingsRowSection(
                title = stringResource(R.string.settings_hide_cam_title, stringResource(onOffRes(creds.hideCamStreams))),
                subtitle = stringResource(R.string.settings_hide_cam_sub)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubGlassPill(
                        label = stringResource(R.string.settings_hide_cams),
                        icon = Icons.Rounded.VisibilityOff,
                        selected = creds.hideCamStreams,
                        accentBorder = if (creds.hideCamStreams) successColor.copy(alpha = 0.7f) else null,
                        onClick = { onSelectHideCamStreams(true) }
                    )
                    HubGlassPill(
                        label = stringResource(R.string.settings_show_warning),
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
                title = stringResource(R.string.settings_play_button_title, stringResource(if (creds.alwaysChooseSource) R.string.settings_choose_version else R.string.settings_instant_best)),
                subtitle = stringResource(R.string.settings_play_button_sub)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubGlassPill(
                        label = stringResource(R.string.settings_instant_best),
                        icon = Icons.Rounded.PlayArrow,
                        selected = !creds.alwaysChooseSource,
                        accentBorder = if (!creds.alwaysChooseSource) successColor.copy(alpha = 0.7f) else null,
                        onClick = { onSelectAlwaysChooseSource(false) }
                    )
                    HubGlassPill(
                        label = stringResource(R.string.settings_choose_version),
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
                title = stringResource(R.string.settings_region_title, creds.watchRegion),
                subtitle = stringResource(R.string.settings_region_sub)
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(WATCH_REGIONS, key = { it }) { region ->
                        HubGlassPill(
                            label = region,
                            selected = creds.watchRegion.equals(region, ignoreCase = true),
                            onClick = { onSelectRegion(region) },
                            horizontalPadding = 14.dp,
                            verticalPadding = 8.dp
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
                        text = stringResource(R.string.settings_updates_title, currentAppVersion),
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (availableUpdate != null) {
                        HubBadge(
                            text = stringResource(R.string.settings_update_available, availableUpdate.versionName),
                            tint = successColor.copy(alpha = 0.16f),
                            borderTint = successColor.copy(alpha = 0.45f),
                            textColor = successColor
                        )
                    }
                }

                Text(
                    text = when {
                        updateDownloadProgress != null -> stringResource(R.string.settings_update_downloading, availableUpdate?.versionName.toString(), updateDownloadProgress)
                        availableUpdate != null -> availableUpdate.releaseNotes.takeIf { it.isNotBlank() }?.take(160)
                            ?: stringResource(R.string.settings_update_ready, availableUpdate.versionName)
                        isCheckingUpdate -> stringResource(R.string.settings_update_checking)
                        else -> stringResource(R.string.settings_update_check_hint)
                    },
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = scaledLineHeight(12, 17)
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
                            label = stringResource(R.string.settings_update_install, availableUpdate!!.versionName),
                            icon = Icons.Rounded.SystemUpdate,
                            selected = true,
                            accentBorder = successColor.copy(alpha = 0.8f),
                            onClick = onInstallUpdate
                        )
                    }
                    HubGlassPill(
                        label = stringResource(if (isCheckingUpdate) R.string.settings_checking else R.string.settings_update_check),
                        icon = Icons.Rounded.Refresh,
                        onClick = onCheckForUpdate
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
                    text = stringResource(R.string.settings_legal_byo),
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    lineHeight = scaledLineHeight(11, 16)
                )
                Text(
                    text = stringResource(R.string.settings_legal_tmdb),
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    lineHeight = scaledLineHeight(11, 16)
                )
            }
        }

        // "Look" (Theme + Home Style): collapsed section at the very bottom of the pane.
        partItem(part, "look_toggle") {
            HubGlassPill(
                label = stringResource(if (showLook) R.string.settings_look_hide else R.string.settings_look_title),
                icon = if (showLook) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                selected = showLook,
                onClick = { showLook = !showLook }
            )
        }
        if (showLook) {
            partItem(part, "theme_mode") { ThemeModeRow(creds.themeMode, onSelectThemeMode) }
            partItem(part, "home_layout") { HomeStyleRow(creds.homeLayout, onSelectHomeLayout) }
        }
    } }
}

@Composable
internal fun SettingsRowSection(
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
            lineHeight = scaledLineHeight(12, 17)
        )
        content()
    }
}

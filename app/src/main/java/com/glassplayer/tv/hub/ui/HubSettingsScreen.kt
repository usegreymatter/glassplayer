package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.data.AddonHealthStatus
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.RdAccountInfo
import com.glassplayer.tv.hub.data.UserProfile

private val WATCH_REGIONS = listOf("US", "GB", "CA", "AE", "SA", "KW", "DE", "FR", "AU", "JP")
private val SUBTITLE_LANGS = listOf(
    "en" to "English",
    "ar" to "Arabic",
    "es" to "Spanish",
    "fr" to "French",
    "de" to "German",
    "pt" to "Portuguese",
    "it" to "Italian",
    "ja" to "Japanese",
    "ko" to "Korean"
)

@Composable
fun HubSettingsScreen(
    state: HubSettingsUiState,
    activeProfile: UserProfile? = null,
    profileCount: Int = 1,
    rdAccountInfo: RdAccountInfo? = null,
    addonHealth: List<AddonHealthStatus> = emptyList(),
    isCheckingAddons: Boolean = false,
    currentAppVersion: String = "3.4.0",
    availableUpdate: AppUpdateInfo? = null,
    isCheckingUpdate: Boolean = false,
    updateDownloadProgress: Int? = null,
    onBack: () -> Unit,
    onStartLanServer: () -> Unit,
    onStopLanServer: () -> Unit,
    onStartRdAuth: () -> Unit,
    onDisconnectRd: () -> Unit,
    onStartTraktAuth: () -> Unit,
    onDisconnectTrakt: () -> Unit,
    onSelectRegion: (String) -> Unit,
    onSelectSubtitleLang: (String) -> Unit,
    onSelectDolbyVision: (Boolean) -> Unit,
    onSelectHideCamStreams: (Boolean) -> Unit = {},
    onOpenProfilePicker: () -> Unit = {},
    onToggleActiveKidsMode: () -> Unit = {},
    onSetActiveProfilePin: (String?) -> Unit = {},
    onDeleteActiveProfile: () -> Unit = {},
    onRecheckAddons: () -> Unit = {},
    onCheckForUpdate: () -> Unit = {},
    onInstallUpdate: () -> Unit = {}
) {
    // Automatically run LanConfigServer while Settings is open, stopping cleanly on exit
    DisposableEffect(Unit) {
        onStartLanServer()
        onDispose { onStopLanServer() }
    }

    val initialFocus = remember { FocusRequester() }
    val orderQrPillFocus = remember { FocusRequester() }
    val pinPillFocus = remember { FocusRequester() }
    var showOrderQrModal by remember { mutableStateOf(false) }
    var hadOrderQrModal by remember { mutableStateOf(false) }
    var showSetPinModal by remember { mutableStateOf(false) }
    var hadSetPinModal by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { initialFocus.requestFocus() } }
    LaunchedEffect(showOrderQrModal) {
        if (showOrderQrModal) hadOrderQrModal = true
        else if (hadOrderQrModal) {
            hadOrderQrModal = false
            runCatching { orderQrPillFocus.requestFocus() }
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HubTokens.BackgroundBrush)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 26.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Header
            item(key = "settings_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        HubGlassPill(
                            label = "Back",
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            onClick = onBack,
                            modifier = Modifier.focusRequester(initialFocus)
                        )
                        Column {
                            Text(
                                text = "Settings & QR Onboarding",
                                color = Color.White,
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Zero-typing TV setup · Scan QR codes from your phone",
                                color = HubTokens.TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }

                    HubGlassPill(
                        label = "Order Magnet (QR)",
                        icon = Icons.Rounded.QrCode2,
                        accentBorder = Color(0x88FFFFFF),
                        onClick = {
                            onStartLanServer()
                            showOrderQrModal = true
                        },
                        modifier = Modifier.focusRequester(orderQrPillFocus)
                    )
                }
            }

            // 1. LAN Config QR Card (OpenAI, TMDB, SubDL, OpenSubtitles, Trakt Client, Scrapers)
            item(key = "lan_qr_card") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(HubTokens.GlassFill)
                        .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(20.dp))
                        .padding(24.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!state.lanServerUrl.isNullOrBlank()) {
                        QrCodeCard(content = state.lanServerUrl, size = 152.dp)
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Phone LAN Config (Real-Debrid, API Keys & Addons)",
                            color = Color.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Scan with your phone on the same Wi-Fi to paste Real-Debrid API Key, TMDB, OpenAI, SubDL, OpenSubtitles, Trakt Client ID/Secret, and addon URLs.",
                            color = HubTokens.TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Text(
                            text = state.lanServerUrl
                                ?: state.lanServerError
                                ?: "Starting local server on port 8765...",
                            color = if (state.lanServerError != null) HubTokens.AccentDanger else HubTokens.AccentSuccess,
                            fontSize = 15.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusBadge("TMDB", creds.hasTmdbKey)
                            StatusBadge("OpenAI", creds.hasOpenAiKey)
                            StatusBadge("SubDL", creds.hasSubdlKey)
                            if (creds.scraperBaseUrls.isEmpty()) {
                                StatusBadge("Addons", active = false)
                            } else {
                                HubBadge(text = "${creds.scraperBaseUrls.size} Addon(s)")
                            }
                        }

                        // Live Addon Health Dots + Latency
                        if (creds.scraperBaseUrls.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = if (isCheckingAddons) "Checking Addon Health..." else "Configured Addons",
                                        color = HubTokens.TextMuted,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    HubGlassPill(
                                        label = "Re-check",
                                        icon = Icons.Rounded.Refresh,
                                        onClick = onRecheckAddons
                                    )
                                }
                                creds.scraperBaseUrls.forEach { url ->
                                    val status = addonHealth.firstOrNull {
                                        it.baseUrl.trimEnd('/').equals(url.trimEnd('/'), ignoreCase = true)
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(9.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    when {
                                                        status == null -> HubTokens.TextMuted
                                                        status.isHealthy -> HubTokens.AccentSuccess
                                                        else -> HubTokens.AccentDanger
                                                    }
                                                )
                                        )
                                        Text(
                                            text = status?.name?.takeIf { it.isNotBlank() } ?: url,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        val latencyLabel = when {
                                            status == null -> if (isCheckingAddons) "checking..." else ""
                                            status.isHealthy -> "${status.latencyMs}ms"
                                            else -> "unreachable (${status.latencyMs}ms)"
                                        }
                                        if (latencyLabel.isNotBlank()) {
                                            Text(
                                                text = latencyLabel,
                                                color = if (status?.isHealthy == true) HubTokens.AccentSuccess else HubTokens.AccentDanger,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Real-Debrid & Trakt OAuth2 Device Flow Cards side-by-side
            item(key = "oauth_cards") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    // Real-Debrid Card
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .background(HubTokens.GlassFill)
                            .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(20.dp))
                            .padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Real-Debrid",
                                color = Color.White,
                                fontSize = 18.sp,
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
                                        tint = if (isLow) Color(0x33FFCF7D) else Color(0x337CE8A8),
                                        borderTint = if (isLow) Color(0x88FFCF7D) else Color(0x667CE8A8),
                                        textColor = if (isLow) HubTokens.AccentWarn else HubTokens.AccentSuccess
                                    )
                                }
                                if (creds.hasBackupRdKey) {
                                    HubBadge(
                                        text = "Backup Key: Set",
                                        tint = Color(0x337CE8A8),
                                        borderTint = Color(0x667CE8A8),
                                        textColor = HubTokens.AccentSuccess
                                    )
                                }
                                StatusBadge(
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
                                    size = 128.dp
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "Device Code",
                                        color = HubTokens.TextMuted,
                                        fontSize = 12.sp
                                    )
                                    Text(
                                        text = rdCode.userCode,
                                        color = Color.White,
                                        fontSize = 26.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = rdCode.verificationUrl,
                                        color = HubTokens.TextSecondary,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = if (creds.hasRdAuth) {
                                    "Connected for instant cached 4K streaming, Paste Magnet & RD Cloud."
                                } else {
                                    "Link your Real-Debrid account with a one-tap Device Code QR, or paste your Real-Debrid API Key via Phone LAN Config above."
                                },
                                color = HubTokens.TextSecondary,
                                fontSize = 13.sp
                            )
                        }

                        if (!state.rdStatusMessage.isNullOrBlank()) {
                            Text(
                                text = state.rdStatusMessage,
                                color = HubTokens.AccentWarn,
                                fontSize = 12.sp
                            )
                        }

                        Text(
                            text = "All profiles on your home Wi-Fi can share one key. Just don't stream from two different networks (like home Wi-Fi + cellular/VPN) at the same time.",
                            color = HubTokens.TextMuted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (creds.hasRdAuth) {
                                HubGlassPill(
                                    label = "Disconnect RD",
                                    icon = Icons.Rounded.LinkOff,
                                    accentBorder = HubTokens.AccentDanger.copy(alpha = 0.5f),
                                    onClick = onDisconnectRd
                                )
                            } else {
                                HubGlassPill(
                                    label = if (state.isPollingRd) "Waiting for Approval..." else "Connect Real-Debrid",
                                    icon = Icons.Rounded.QrCode2,
                                    selected = true,
                                    onClick = onStartRdAuth
                                )
                            }
                        }
                    }

                    // Trakt Card
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .background(HubTokens.GlassFill)
                            .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(20.dp))
                            .padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Trakt Sync",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StatusBadge("App Keys", creds.hasTraktClientCreds)
                                StatusBadge("Sync", creds.hasTraktAuth)
                            }
                        }

                        val traktCode = state.traktDeviceCode
                        if (traktCode != null) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                QrCodeCard(content = traktCode.verificationUrl, size = 128.dp)
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Activate Code", color = HubTokens.TextMuted, fontSize = 12.sp)
                                    Text(
                                        text = traktCode.userCode,
                                        color = Color.White,
                                        fontSize = 26.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = traktCode.verificationUrl,
                                        color = HubTokens.TextSecondary,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = when {
                                    creds.hasTraktAuth -> "Scrobbling & Continue Watching sync active."
                                    creds.hasTraktClientCreds -> "Trakt App keys configured. Tap Connect Trakt to pair."
                                    else -> "Add Trakt Client ID & Secret via Phone LAN Config QR above, then pair here."
                                },
                                color = HubTokens.TextSecondary,
                                fontSize = 13.sp
                            )
                        }

                        if (!state.traktStatusMessage.isNullOrBlank()) {
                            Text(
                                text = state.traktStatusMessage,
                                color = HubTokens.AccentWarn,
                                fontSize = 12.sp
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (creds.hasTraktAuth) {
                                HubGlassPill(
                                    label = "Disconnect Trakt",
                                    icon = Icons.Rounded.LinkOff,
                                    accentBorder = HubTokens.AccentDanger.copy(alpha = 0.5f),
                                    onClick = onDisconnectTrakt
                                )
                            } else {
                                HubGlassPill(
                                    label = if (state.isPollingTrakt) "Waiting..." else "Connect Trakt",
                                    icon = Icons.Rounded.Sync,
                                    onClick = onStartTraktAuth
                                )
                            }
                        }
                    }
                }
            }

            // 2b. Profiles & PIN Lock Card
            if (activeProfile != null) {
                item(key = "profiles_pin_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(HubTokens.GlassFill)
                            .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(20.dp))
                            .padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Color(activeProfile.avatarColorHex)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = activeProfile.name.firstOrNull()?.uppercaseChar()?.toString() ?: "G",
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    text = "Profiles & PIN Lock · ${activeProfile.name} ($profileCount total)",
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (activeProfile.isKids) {
                                    HubBadge(
                                        text = "KIDS MODE",
                                        tint = Color(0x337CE8A8),
                                        borderTint = Color(0x777CE8A8),
                                        textColor = HubTokens.AccentSuccess
                                    )
                                }
                                HubBadge(
                                    text = if (activeProfile.hasPin) "PIN Locked" else "No PIN",
                                    tint = if (activeProfile.hasPin) Color(0x33FFCF7D) else Color(0x28FFFFFF),
                                    borderTint = if (activeProfile.hasPin) Color(0x88FFCF7D) else Color(0x44FFFFFF),
                                    textColor = if (activeProfile.hasPin) HubTokens.AccentWarn else HubTokens.TextMuted
                                )
                            }
                        }

                        Text(
                            text = if (activeProfile.hasOwnRdKey) {
                                "Using Personal Key for this profile · Optional personal key per profile"
                            } else {
                                "Using Household Key (safe on this Wi-Fi) · Optional personal key per profile"
                            },
                            color = HubTokens.TextSecondary,
                            fontSize = 13.sp
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            HubGlassPill(
                                label = "Switch / Add Profile",
                                icon = Icons.Rounded.Groups,
                                selected = true,
                                onClick = onOpenProfilePicker
                            )
                            HubGlassPill(
                                label = if (activeProfile.isKids) "Kids Mode: ON" else "Kids Mode: OFF",
                                icon = Icons.Rounded.ChildCare,
                                selected = activeProfile.isKids,
                                accentBorder = if (activeProfile.isKids) HubTokens.AccentSuccess.copy(alpha = 0.7f) else null,
                                onClick = onToggleActiveKidsMode
                            )
                            if (activeProfile.hasPin) {
                                HubGlassPill(
                                    label = "Clear PIN",
                                    icon = Icons.Rounded.LockOpen,
                                    accentBorder = HubTokens.AccentWarn.copy(alpha = 0.65f),
                                    onClick = { onSetActiveProfilePin(null) },
                                    modifier = Modifier.focusRequester(pinPillFocus)
                                )
                            } else {
                                HubGlassPill(
                                    label = "Set 4-Digit PIN",
                                    icon = Icons.Rounded.Lock,
                                    onClick = { showSetPinModal = true },
                                    modifier = Modifier.focusRequester(pinPillFocus)
                                )
                            }
                            if (activeProfile.id != "default") {
                                HubGlassPill(
                                    label = "Delete Profile",
                                    icon = Icons.Rounded.DeleteOutline,
                                    accentBorder = HubTokens.AccentDanger.copy(alpha = 0.55f),
                                    onClick = onDeleteActiveProfile
                                )
                            }
                        }
                    }
                }
            }

            // 3. TV HDR Profile Selector (Samsung HDR10+ vs Dolby Vision TV)
            item(key = "hdr_profile") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(HubTokens.GlassFill)
                        .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(20.dp))
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "TV HDR Profile (${if (creds.tvSupportsDolbyVision) "Dolby Vision TV" else "Samsung HDR10+"})",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Samsung TVs prioritize HDR10+ / HDR10+DV hybrid streams and avoid DV-only releases (no green/purple tint). Enable Dolby Vision TV if your display natively supports DV.",
                        color = HubTokens.TextSecondary,
                        fontSize = 13.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        HubGlassPill(
                            label = "Samsung HDR10+",
                            icon = Icons.Rounded.Tv,
                            selected = !creds.tvSupportsDolbyVision,
                            onClick = { onSelectDolbyVision(false) }
                        )
                        HubGlassPill(
                            label = "Dolby Vision TV",
                            icon = Icons.Rounded.HighQuality,
                            selected = creds.tvSupportsDolbyVision,
                            onClick = { onSelectDolbyVision(true) }
                        )
                    }
                }
            }

            // 3b. Hide CAM / Screener Streams Toggle
            item(key = "hide_cam_streams") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(HubTokens.GlassFill)
                        .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(20.dp))
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Hide CAM / Screener Streams (${if (creds.hideCamStreams) "On" else "Off"})",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Filters out low-quality CAM, HDCAM, Telesync (TS), and Telecine (TC) releases from Smart Play and stream lists. When Off, CAM streams are still pushed to the bottom and labeled with a warning.",
                        color = HubTokens.TextSecondary,
                        fontSize = 13.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        HubGlassPill(
                            label = "Hide CAMs",
                            icon = Icons.Rounded.VisibilityOff,
                            selected = creds.hideCamStreams,
                            accentBorder = if (creds.hideCamStreams) HubTokens.AccentSuccess.copy(alpha = 0.7f) else null,
                            onClick = { onSelectHideCamStreams(true) }
                        )
                        HubGlassPill(
                            label = "Show with ⚠ CAM Warning",
                            icon = Icons.Rounded.Warning,
                            selected = !creds.hideCamStreams,
                            onClick = { onSelectHideCamStreams(false) }
                        )
                    }
                }
            }

            // 4. Preferred Subtitle Language Selector
            item(key = "subtitle_lang") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(HubTokens.GlassFill)
                        .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(20.dp))
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Preferred Subtitle Language (${creds.preferredSubtitleLang.uppercase()})",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Used automatically by SubDL & OpenSubtitles when starting Smart Play.",
                        color = HubTokens.TextSecondary,
                        fontSize = 13.sp
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(SUBTITLE_LANGS, key = { it.first }) { (code, name) ->
                            HubGlassPill(
                                label = "$name (${code.uppercase()})",
                                selected = creds.preferredSubtitleLang.equals(code, ignoreCase = true),
                                onClick = { onSelectSubtitleLang(code) }
                            )
                        }
                    }
                }
            }

            // 5. Watch Region Selector
            item(key = "watch_region") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(HubTokens.GlassFill)
                        .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(20.dp))
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Streaming Provider Region (${creds.watchRegion})",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Used for Netflix, Disney+, Apple TV+, Max, Hulu, Prime Video & Paramount+ catalogs.",
                        color = HubTokens.TextSecondary,
                        fontSize = 13.sp
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(WATCH_REGIONS, key = { it }) { region ->
                            HubGlassPill(
                                label = region,
                                selected = creds.watchRegion.equals(region, ignoreCase = true),
                                onClick = { onSelectRegion(region) }
                            )
                        }
                    }
                }
            }

            // 5b. App Updates Card (GitHub Releases 1-Click Auto-Updater)
            item(key = "app_updates_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(HubTokens.GlassFill)
                        .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(20.dp))
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "App Updates (v$currentAppVersion)",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (availableUpdate != null) {
                            HubBadge(
                                text = "v${availableUpdate.versionName} Available",
                                tint = Color(0x337CE8A8),
                                borderTint = Color(0x777CE8A8),
                                textColor = HubTokens.AccentSuccess
                            )
                        }
                    }

                    Text(
                        text = when {
                            updateDownloadProgress != null -> "Downloading GlassPlayer v${availableUpdate?.versionName}... $updateDownloadProgress%"
                            availableUpdate != null -> availableUpdate.releaseNotes.takeIf { it.isNotBlank() }?.take(180)
                                ?: "A newer GlassPlayer release (v${availableUpdate.versionName}) is ready to install."
                            isCheckingUpdate -> "Checking GitHub Releases for updates..."
                            else -> "Check GitHub Releases for the latest GlassPlayer APK update."
                        },
                        color = HubTokens.TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )

                    if (updateDownloadProgress != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White.copy(alpha = 0.2f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth((updateDownloadProgress / 100f).coerceIn(0.03f, 1f))
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(HubTokens.AccentSuccess)
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (availableUpdate != null && updateDownloadProgress == null) {
                            HubGlassPill(
                                label = "Update to v${availableUpdate.versionName}",
                                icon = Icons.Rounded.SystemUpdate,
                                selected = true,
                                accentBorder = HubTokens.AccentSuccess.copy(alpha = 0.8f),
                                onClick = onInstallUpdate
                            )
                        }
                        HubGlassPill(
                            label = if (isCheckingUpdate) "Checking..." else "Check for Update",
                            icon = Icons.Rounded.Refresh,
                            onClick = onCheckForUpdate
                        )
                    }
                }
            }

            // 6. Legal & TMDB Attribution Footer
            item(key = "legal_attribution_footer") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "GlassPlayer is a clean media player and does not host or provide content. Users are solely responsible for the cloud accounts and third-party addons they connect.",
                        color = HubTokens.TextMuted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Text(
                        text = "This product uses the TMDB API but is not endorsed or certified by TMDB.",
                        color = HubTokens.TextMuted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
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

        if (showSetPinModal && activeProfile != null) {
            PinEntryModal(
                title = "Set 4-Digit PIN for ${activeProfile.name}",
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
private fun StatusBadge(label: String, active: Boolean) {
    HubBadge(
        text = if (active) "$label: Connected" else "$label: Not Set",
        tint = if (active) Color(0x337CE8A8) else Color(0x28FFFFFF),
        borderTint = if (active) Color(0x667CE8A8) else Color(0x44FFFFFF),
        textColor = if (active) HubTokens.AccentSuccess else HubTokens.TextMuted
    )
}

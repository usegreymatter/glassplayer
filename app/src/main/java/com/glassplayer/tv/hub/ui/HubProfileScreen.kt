package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.UserProfile

private val PROFILE_AVATAR_COLORS = listOf(
    0xFF4A90E2L, // Sky Blue
    0xFF7CE8A8L, // Mint
    0xFFE57373L, // Coral
    0xFFFFB74DL, // Amber
    0xFFBA68C8L, // Violet
    0xFF4DD0E1L  // Cyan
)

private val QUICK_PROFILE_NAMES = listOf("Kids", "Guest", "Living Room", "Bedroom", "Movies")

@Composable
fun HubProfileScreen(
    profiles: List<UserProfile>,
    activeProfile: UserProfile,
    onSelectProfile: (profileId: String, pinAttempt: String?) -> Boolean,
    onCreateProfile: (name: String, avatarColorHex: Long, isKids: Boolean) -> Unit,
    onClose: () -> Unit,
    /** True when "Continue as <active>" must first collect the active profile's PIN. */
    continueRequiresPin: () -> Boolean = { false },
    /** Verifies the active profile's PIN and, on success, closes the picker. */
    onUnlockActive: (pin: String) -> Boolean = { false },
    /** Remaining PIN lockout (ms) for a profile; 0 when not locked. */
    pinLockoutRemainingMs: (profileId: String) -> Long = { 0L }
) {
    var pinTargetProfile by remember { mutableStateOf<UserProfile?>(null) }
    var pinTargetIsContinue by remember { mutableStateOf(false) }
    var pinError by remember { mutableStateOf<String?>(null) }
    var showCreateModal by remember { mutableStateOf(false) }

    // Focus starts on the last-used (active) profile, falling back to the first one.
    val initialFocusProfileId = remember(profiles, activeProfile.id) {
        initialProfileFocusId(profiles.map { it.id }, activeProfile.id)
    }
    val firstProfileFocus = remember { FocusRequester() }
    val addProfileFocus = remember { FocusRequester() }

    val profileRowState = rememberLazyListState()
    // Root cause: a lazy item off-screen is not composed, so its FocusRequester is unattached and requestFocus fails.
    // Scroll the active profile into the composed window first.
    suspend fun focusInitialProfile() {
        val idx = profiles.indexOfFirst { it.id == initialFocusProfileId }
        if (idx >= 0) runCatching { profileRowState.scrollToItem(idx) }
        runCatching { firstProfileFocus.requestFocus() }
    }

    LaunchedEffect(Unit) {
        focusInitialProfile()
    }

    var hadPinModal by remember { mutableStateOf(false) }
    LaunchedEffect(pinTargetProfile != null) {
        if (pinTargetProfile != null) {
            hadPinModal = true
        } else if (hadPinModal) {
            hadPinModal = false
            focusInitialProfile()
        }
    }

    var hadCreateModal by remember { mutableStateOf(false) }
    LaunchedEffect(showCreateModal) {
        if (showCreateModal) {
            hadCreateModal = true
        } else if (hadCreateModal) {
            hadCreateModal = false
            runCatching { addProfileFocus.requestFocus() }
        }
    }

    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    val isCompact = LocalConfiguration.current.screenWidthDp < 600

    var focusedGlowTarget by remember(activeProfile.id, activeProfile.avatarColorHex) {
        mutableStateOf(Color(activeProfile.avatarColorHex))
    }
    val ambientGlowColor by animateColorAsState(
        targetValue = focusedGlowTarget,
        animationSpec = tween(380),
        label = "profile_ambient_glow"
    )
    val ambientGlowAlpha = when (themeMode) {
        HubThemeMode.PURE_OLED -> 0.12f
        HubThemeMode.MINIMAL_GLASS -> 0.22f
        HubThemeMode.WARM_CINEMA -> 0.20f
        HubThemeMode.DAYLIGHT_PAPER -> 0.13f
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .drawBehind {
                val radius = maxOf(size.width, size.height) * 0.72f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ambientGlowColor.copy(alpha = ambientGlowAlpha),
                            ambientGlowColor.copy(alpha = ambientGlowAlpha * 0.38f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.34f),
                        radius = radius.coerceAtLeast(1f)
                    )
                )
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isCompact) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(
                    horizontal = if (isCompact) 16.dp else 56.dp,
                    vertical = if (isCompact) 24.dp else 28.dp
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "GLASSPLAYER",
                color = palette.textMuted,
                fontSize = if (isCompact) 12.sp else 13.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 2.0.sp
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Who's Watching?",
                color = palette.textPrimary,
                fontSize = if (isCompact) 28.sp else 38.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Each profile keeps its own Continue Watching, My List, Quality Radar & Kids filter.",
                color = palette.textSecondary,
                fontSize = if (isCompact) 13.sp else 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = if (isCompact) 560.dp else 820.dp)
            )

            Spacer(modifier = Modifier.height(if (isCompact) 28.dp else 16.dp))

            LazyRow(
                state = profileRowState,
                horizontalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 22.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                contentPadding = PaddingValues(
                    horizontal = if (isCompact) 8.dp else 24.dp,
                    vertical = if (isCompact) 12.dp else 8.dp
                )
            ) {
                items(
                    items = profiles,
                    key = { it.id },
                    contentType = { "profile_card" }
                ) { profile ->
                    val isFirst = profile.id == initialFocusProfileId
                    ProfileAvatarTile(
                        profile = profile,
                        isActive = profile.id == activeProfile.id,
                        isCompact = isCompact,
                        modifier = if (isFirst) Modifier.focusRequester(firstProfileFocus) else Modifier,
                        onFocused = { focusedGlowTarget = Color(profile.avatarColorHex) },
                        onClick = {
                            if (profile.hasPin) {
                                pinError = null
                                pinTargetIsContinue = false
                                pinTargetProfile = profile
                            } else {
                                onSelectProfile(profile.id, null)
                            }
                        }
                    )
                }

                item(key = "add_profile_tile", contentType = "add_profile_card") {
                    AddProfileTile(
                        isCompact = isCompact,
                        modifier = Modifier.focusRequester(addProfileFocus),
                        onFocused = { focusedGlowTarget = palette.accent },
                        onClick = { showCreateModal = true }
                    )
                }
            }

            Spacer(modifier = Modifier.height(if (isCompact) 28.dp else 18.dp))

            HubGlassPill(
                label = "Continue as ${activeProfile.name}",
                icon = Icons.Rounded.PlayArrow,
                onClick = {
                    if (activeProfile.hasPin && continueRequiresPin()) {
                        pinError = null
                        pinTargetIsContinue = true
                        pinTargetProfile = activeProfile
                    } else {
                        onClose()
                    }
                }
            )
        }

        pinTargetProfile?.let { target ->
            PinEntryModal(
                title = "Enter PIN for ${target.name}",
                subtitle = "Enter the 4-digit PIN using your TV remote.",
                errorMessage = pinError,
                onSubmitPin = { entered ->
                    val ok = if (pinTargetIsContinue) onUnlockActive(entered) else onSelectProfile(target.id, entered)
                    if (ok) {
                        pinTargetProfile = null
                        pinTargetIsContinue = false
                        pinError = null
                    } else {
                        val lockMs = pinLockoutRemainingMs(target.id)
                        pinError = if (lockMs > 0L) PinAttemptLimiter.message(lockMs) else "Incorrect PIN. Try again."
                    }
                },
                onDismiss = {
                    pinTargetProfile = null
                    pinError = null
                }
            )
        }

        if (showCreateModal) {
            CreateProfileModal(
                onCreate = { name, colorHex, isKids ->
                    onCreateProfile(name, colorHex, isKids)
                    showCreateModal = false
                },
                onDismiss = { showCreateModal = false }
            )
        }
    }
}

@Composable
private fun ProfileAvatarTile(
    profile: UserProfile,
    isActive: Boolean,
    isCompact: Boolean = false,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1.0f,
        animationSpec = tween(110),
        label = "profile_card_scale"
    )
    val avatarColor = remember(profile.avatarColorHex) { Color(profile.avatarColorHex) }
    val initial = remember(profile.name) {
        profile.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "G"
    }

    val cardShape = RoundedCornerShape(24.dp)
    val cardFill = when {
        palette.isLight && focused -> Color(0xFCFFFFFF)
        palette.isLight -> Color(0xE8FFFFFF)
        themeMode == HubThemeMode.PURE_OLED && focused -> Color(0xEB151822)
        themeMode == HubThemeMode.PURE_OLED -> Color(0xCC0D1017)
        focused -> palette.surface.copy(alpha = 0.94f)
        else -> Color(0xBD121620)
    }
    val specularBorder = remember(palette.isLight, isActive, successColor) {
        when {
            isActive -> Brush.verticalGradient(
                listOf(successColor.copy(alpha = 0.72f), successColor.copy(alpha = 0.22f))
            )
            palette.isLight -> Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = 0.15f), Color.Black.copy(alpha = 0.05f))
            )
            else -> Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.07f))
            )
        }
    }
    val cardWidth = if (isCompact) 156.dp else 184.dp
    val avatarSize = if (isCompact) 96.dp else 120.dp

    Column(
        modifier = modifier
            .width(cardWidth)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = if (focused) 18.dp else 10.dp,
                shape = cardShape,
                ambientColor = if (palette.isLight) Color.Black.copy(alpha = 0.14f) else avatarColor.copy(alpha = if (focused) 0.48f else 0.22f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.50f)
            )
            .clip(cardShape)
            .background(cardFill)
            .then(
                if (focused) {
                    Modifier.border(2.dp, palette.focusFill, cardShape)
                } else {
                    Modifier.border(1.2.dp, specularBorder, cardShape)
                }
            )
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .padding(horizontal = if (isCompact) 12.dp else 16.dp, vertical = if (isCompact) 16.dp else 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(avatarSize)
                .shadow(
                    elevation = if (focused) 12.dp else 6.dp,
                    shape = CircleShape,
                    ambientColor = avatarColor.copy(alpha = 0.50f),
                    spotColor = Color.Black.copy(alpha = 0.35f)
                )
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            avatarColor.copy(alpha = if (focused) 1.0f else if (palette.isLight) 0.92f else 0.84f),
                            avatarColor.copy(alpha = if (focused) 0.82f else if (palette.isLight) 0.78f else 0.60f)
                        )
                    )
                )
                .border(
                    width = if (focused) 2.5.dp else if (isActive) 2.dp else 1.dp,
                    color = when {
                        focused -> Color.White.copy(alpha = 0.90f)
                        isActive -> successColor
                        else -> Color.White.copy(alpha = 0.32f)
                    },
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initial,
                color = Color.White,
                fontSize = if (isCompact) 40.sp else 54.sp,
                fontWeight = FontWeight.Bold
            )

            if (profile.hasPin) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(if (isCompact) 4.dp else 6.dp)
                        .size(if (isCompact) 30.dp else 38.dp)
                        .clip(CircleShape)
                        .background(palette.surface)
                        .border(1.dp, palette.borderSubtle, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = stringResource(R.string.profile_pin_protected),
                        tint = warnColor,
                        modifier = Modifier.size(if (isCompact) 17.dp else 22.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = profile.name,
            color = if (focused || isActive) palette.textPrimary else palette.textSecondary,
            fontSize = if (isCompact) 16.sp else 20.sp,
            fontWeight = if (focused || isActive) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.heightIn(min = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (profile.isKids) {
                HubBadge(
                    text = stringResource(R.string.profile_kids_badge),
                    tint = successColor.copy(alpha = 0.16f),
                    borderTint = successColor.copy(alpha = 0.45f),
                    textColor = successColor
                )
            }
        }
    }
}

@Composable
private fun AddProfileTile(
    isCompact: Boolean = false,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1.0f,
        animationSpec = tween(110),
        label = "add_profile_card_scale"
    )
    val cardShape = RoundedCornerShape(24.dp)
    val cardFill = when {
        palette.isLight && focused -> Color(0xFCFFFFFF)
        palette.isLight -> Color(0xDEFFFFFF)
        themeMode == HubThemeMode.PURE_OLED && focused -> Color(0xEB151822)
        themeMode == HubThemeMode.PURE_OLED -> Color(0xBD0D1017)
        focused -> palette.surface.copy(alpha = 0.94f)
        else -> Color(0xB3121620)
    }
    val specularBorder = remember(palette.isLight) {
        if (palette.isLight) {
            Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.15f), Color.Black.copy(alpha = 0.05f)))
        } else {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.07f)))
        }
    }
    val cardWidth = if (isCompact) 156.dp else 184.dp
    val avatarSize = if (isCompact) 96.dp else 120.dp

    Column(
        modifier = modifier
            .width(cardWidth)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = if (focused) 16.dp else 10.dp,
                shape = cardShape,
                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.40f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.48f)
            )
            .clip(cardShape)
            .background(cardFill)
            .then(
                if (focused) {
                    Modifier.border(2.dp, palette.focusFill, cardShape)
                } else {
                    Modifier.border(1.2.dp, specularBorder, cardShape)
                }
            )
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .padding(horizontal = if (isCompact) 12.dp else 16.dp, vertical = if (isCompact) 16.dp else 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(avatarSize)
                .clip(CircleShape)
                .background(if (focused) palette.focusFill else palette.pillFill)
                .border(
                    width = if (focused) 2.5.dp else 1.2.dp,
                    color = if (focused) palette.focusFill else palette.borderSubtle,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = "Add Profile",
                tint = if (focused) palette.focusText else palette.textPrimary,
                modifier = Modifier.size(if (isCompact) 34.dp else 40.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "Add Profile",
            color = if (focused) palette.textPrimary else palette.textSecondary,
            fontSize = if (isCompact) 15.sp else 16.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(8.dp))
        Spacer(modifier = Modifier.height(22.dp))
    }
}

/**
 * TV-remote-friendly 4-digit PIN Modal used both for unlocking a profile and setting a new PIN.
 * Enforces strict focus trapping while mounted.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun PinEntryModal(
    title: String,
    subtitle: String,
    errorMessage: String? = null,
    onSubmitPin: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    var digits by remember { mutableStateOf("") }
    var localError by remember(errorMessage) { mutableStateOf(errorMessage) }
    val firstDigitFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { firstDigitFocus.requestFocus() }
    }
    BackHandler(onBack = onDismiss)

    fun appendDigit(d: String) {
        if (digits.length >= 4) return
        localError = null
        val next = digits + d
        digits = next
        if (next.length == 4) {
            onSubmitPin(next)
            digits = ""
        }
    }

    val modalBorder = remember(palette.isLight) {
        if (palette.isLight) {
            Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.16f), Color.Black.copy(alpha = 0.06f)))
        } else {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.08f)))
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (palette.isLight) 0.46f else 0.76f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(if (isCompact) 16.dp else 40.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = if (isCompact) 280.dp else 480.dp, max = 640.dp)
                .shadow(
                    elevation = 20.dp,
                    shape = RoundedCornerShape(24.dp),
                    ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.18f else 0.55f),
                    spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.22f else 0.65f)
                )
                .clip(RoundedCornerShape(24.dp))
                .background(palette.surface.copy(alpha = 0.96f))
                .border(1.2.dp, modalBorder, RoundedCornerShape(24.dp))
                .padding(if (isCompact) 20.dp else 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = warnColor,
                modifier = Modifier.size(30.dp)
            )
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                color = palette.textSecondary,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )

            // 4 PIN dot indicators
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 6.dp)
            ) {
                for (i in 0 until 4) {
                    val filled = i < digits.length
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(if (filled) palette.textPrimary else Color.Transparent)
                            .border(2.dp, if (filled) palette.textPrimary else palette.borderSubtle, CircleShape)
                    )
                }
            }

            if (!localError.isNullOrBlank()) {
                Text(
                    text = localError.orEmpty(),
                    color = dangerColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            // 0-9 D-pad friendly row (wraps cleanly on compact portrait phones)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (n in 0..9) {
                    val digitStr = n.toString()
                    PinDigitKey(
                        label = digitStr,
                        modifier = if (n == 1) Modifier.focusRequester(firstDigitFocus) else Modifier,
                        onClick = { appendDigit(digitStr) }
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HubGlassPill(
                    label = "Backspace",
                    icon = Icons.Rounded.Backspace,
                    onClick = {
                        if (digits.isNotEmpty()) digits = digits.dropLast(1)
                    }
                )
                HubGlassPill(
                    label = "Cancel",
                    icon = Icons.Rounded.Close,
                    onClick = onDismiss
                )
            }
        }
    }
}

@Composable
private fun PinDigitKey(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .size(46.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (focused) palette.focusFill else palette.pillFill)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) palette.focusFill else palette.borderSubtle,
                shape = RoundedCornerShape(12.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (focused) palette.focusText else palette.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CreateProfileModal(
    onCreate: (name: String, avatarColorHex: Long, isKids: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    var name by remember { mutableStateOf("") }
    var selectedColor by remember { mutableStateOf(PROFILE_AVATAR_COLORS.first()) }
    var isKids by remember { mutableStateOf(false) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val nameFieldFocus = remember { FocusRequester() }
    val firstChipFocus = remember { FocusRequester() }
    var nameContainerFocused by remember { mutableStateOf(false) }
    var nameFieldFocused by remember { mutableStateOf(false) }
    val nameBoxFocused = nameContainerFocused || nameFieldFocused

    fun activateNameKeyboard() {
        runCatching { nameFieldFocus.requestFocus() }
        keyboardController?.show()
    }

    LaunchedEffect(Unit) {
        runCatching { firstChipFocus.requestFocus() }
    }
    BackHandler(onBack = onDismiss)

    val createModalBorder = remember(palette.isLight) {
        if (palette.isLight) {
            Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.16f), Color.Black.copy(alpha = 0.06f)))
        } else {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.08f)))
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (palette.isLight) 0.46f else 0.76f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(if (isCompact) 16.dp else 40.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = if (isCompact) 280.dp else 520.dp, max = 680.dp)
                .shadow(
                    elevation = 20.dp,
                    shape = RoundedCornerShape(24.dp),
                    ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.18f else 0.55f),
                    spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.22f else 0.65f)
                )
                .clip(RoundedCornerShape(24.dp))
                .background(palette.surface.copy(alpha = 0.96f))
                .border(1.2.dp, createModalBorder, RoundedCornerShape(24.dp))
                .then(if (isCompact) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(if (isCompact) 20.dp else 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Create Profile",
                color = palette.textPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )

            // Name input box
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (nameBoxFocused) palette.pillSelectedFill else palette.pillFill)
                    .border(
                        width = if (nameBoxFocused) 2.dp else 1.dp,
                        color = if (nameBoxFocused) palette.focusFill else palette.borderSubtle,
                        shape = RoundedCornerShape(12.dp)
                    )
                    .onFocusChanged { nameContainerFocused = it.isFocused }
                    .clickable { activateNameKeyboard() }
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyDown &&
                            (keyEvent.key == Key.DirectionCenter || keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter)
                        ) {
                            activateNameKeyboard()
                            true
                        } else {
                            false
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                if (name.isEmpty()) {
                    Text(
                        text = "Press OK to type name or pick a quick preset below...",
                        color = palette.textMuted,
                        fontSize = 15.sp
                    )
                }
                BasicTextField(
                    value = name,
                    onValueChange = { if (it.length <= 20) name = it },
                    singleLine = true,
                    textStyle = TextStyle(color = palette.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(palette.textPrimary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { keyboardController?.hide() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(nameFieldFocus)
                        .onFocusChanged { nameFieldFocused = it.isFocused }
                        .onPreviewKeyEvent { keyEvent ->
                            if (keyEvent.type == KeyEventType.KeyDown &&
                                (keyEvent.key == Key.DirectionCenter || keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter)
                            ) {
                                keyboardController?.show()
                                true
                            } else {
                                false
                            }
                        }
                )
            }

            // Quick TV-remote name presets
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(QUICK_PROFILE_NAMES, key = { it }) { preset ->
                    val isFirst = preset == QUICK_PROFILE_NAMES.first()
                    HubGlassPill(
                        label = preset,
                        selected = name.equals(preset, ignoreCase = true),
                        modifier = if (isFirst) Modifier.focusRequester(firstChipFocus) else Modifier,
                        onClick = {
                            name = preset
                            if (preset.equals("Kids", ignoreCase = true)) {
                                isKids = true
                            }
                        }
                    )
                }
            }

            // Avatar Color Chips
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Avatar Color",
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                PROFILE_AVATAR_COLORS.forEach { hex ->
                    var focused by remember { mutableStateOf(false) }
                    val selected = selectedColor == hex
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(hex))
                            .border(
                                width = if (focused || selected) 3.dp else 1.dp,
                                color = if (focused) palette.focusFill else if (selected) palette.textPrimary else palette.borderSubtle,
                                shape = CircleShape
                            )
                            .onFocusChanged { focused = it.isFocused }
                            .clickable { selectedColor = hex }
                    )
                }
            }

            // Kids Mode Toggle
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                HubGlassPill(
                    label = stringResource(if (isKids) R.string.profile_kids_on else R.string.profile_kids_off),
                    icon = Icons.Rounded.ChildCare,
                    selected = isKids,
                    accentBorder = if (isKids) successColor.copy(alpha = 0.8f) else null,
                    onClick = { isKids = !isKids }
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HubGlassPill(
                    label = "Create Profile",
                    icon = Icons.Rounded.Check,
                    selected = true,
                    accentBorder = successColor.copy(alpha = 0.8f),
                    onClick = {
                        val finalName = name.trim().ifEmpty { if (isKids) "Kids" else "Profile" }
                        onCreate(finalName, selectedColor, isKids)
                    }
                )
                HubGlassPill(
                    label = "Cancel",
                    icon = Icons.Rounded.Close,
                    onClick = onDismiss
                )
            }
        }
    }
}

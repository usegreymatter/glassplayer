package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import com.glassplayer.tv.hub.focus.SafeFocus
import com.glassplayer.tv.hub.data.UserProfile

private val PROFILE_AVATAR_COLORS = listOf(
    0xFF4A90E2L, // Sky Blue
    0xFF7CE8A8L, // Mint
    0xFFE57373L, // Coral
    0xFFFFB74DL, // Amber
    0xFFBA68C8L, // Violet
    0xFF4DD0E1L  // Cyan
)

private val QUICK_PROFILE_NAMES = listOf(
    R.string.profile_preset_kids, R.string.profile_preset_guest, R.string.profile_preset_living_room,
    R.string.profile_preset_bedroom, R.string.profile_preset_movies
)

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
    // Root cause: an off-screen lazy item has an unattached FocusRequester and a 2nd requestFocus failure escaped the
    // LaunchedEffect. focusInitialProfileTile guards every attempt and falls back to the first visible tile.
    val fallbackProfileFocus = remember { FocusRequester() }
    var fallbackProfileIndex by remember { mutableIntStateOf(-1) }
    var openedFrom by remember { mutableStateOf<String?>(null) } // tile id or "continue": closing the PIN pad returns there
    suspend fun focusInitialProfile() {
        if (openedFrom == "continue") SafeFocus.requestWhenAttached(firstProfileFocus)
        else focusInitialProfileTile(
            profileRowState, profiles.map { it.id }, openedFrom ?: initialFocusProfileId, firstProfileFocus, fallbackProfileFocus
        ) { fallbackProfileIndex = it }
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
            SafeFocus.requestWhenAttached(addProfileFocus)
        }
    }

    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val context = LocalContext.current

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
                .verticalScroll(rememberScrollState()) // large font / Arabic overflows 540dp: Continue must stay reachable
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
                text = stringResource(R.string.profile_who_watching),
                color = palette.textPrimary,
                fontSize = if (isCompact) 28.sp else 38.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.profile_who_watching_lead),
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
                    vertical = 14.dp // room for the scaled focus outline inside the lazy clip
                )
            ) {
                itemsIndexed(
                    items = profiles,
                    key = { _, p -> p.id },
                    contentType = { _, _ -> "profile_card" }
                ) { index, profile ->
                    val isFirst = profile.id == (openedFrom ?: initialFocusProfileId)
                    ProfileAvatarTile(
                        profile = profile,
                        isActive = profile.id == activeProfile.id,
                        isCompact = isCompact,
                        modifier = when {
                            isFirst -> Modifier.focusRequester(firstProfileFocus)
                            index == fallbackProfileIndex -> Modifier.focusRequester(fallbackProfileFocus)
                            else -> Modifier
                        }.reach("profile_$index"),
                        onFocused = { focusedGlowTarget = Color(profile.avatarColorHex) },
                        onClick = {
                            if (profile.hasPin) {
                                openedFrom = profile.id
                                pinError = null
                                pinTargetIsContinue = false
                                pinTargetProfile = profile
                            } else {
                                onSelectProfile(profile.id, null)
                            }
                        }
                    )
                }

                if (canAddProfileAtLaunch(launchAuthenticated = !continueRequiresPin(), anyProfileHasPin = profiles.any { it.hasPin })) {
                    item(key = "add_profile_tile", contentType = "add_profile_card") {
                        AddProfileTile(
                            isCompact = isCompact,
                            modifier = Modifier.focusRequester(addProfileFocus).reach("profile_add"),
                            onFocused = { focusedGlowTarget = palette.accent },
                            onClick = { showCreateModal = true }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(if (isCompact) 28.dp else 18.dp))

            HubGlassPill(
                label = stringResource(R.string.profile_continue_as, activeProfile.name),
                icon = Icons.Rounded.PlayArrow,
                modifier = (if (openedFrom == "continue") Modifier.focusRequester(firstProfileFocus) else Modifier).reach("profile_continue"),
                onClick = {
                    if (activeProfile.hasPin && continueRequiresPin()) {
                        openedFrom = "continue"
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
                title = stringResource(R.string.profile_pin_enter_title, target.name),
                subtitle = stringResource(R.string.profile_pin_enter_subtitle),
                errorMessage = pinError,
                onSubmitPin = { entered ->
                    val ok = if (pinTargetIsContinue) onUnlockActive(entered) else onSelectProfile(target.id, entered)
                    if (ok) {
                        pinTargetProfile = null
                        pinTargetIsContinue = false
                        pinError = null
                    } else {
                        val lockMs = pinLockoutRemainingMs(target.id)
                        pinError = if (lockMs > 0L) pinLockoutText(context, lockMs) else context.getString(R.string.profile_pin_incorrect)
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

/** PIN error text to render: the caller's message, hidden only while the user types a new attempt. */
internal fun pinErrorToShow(errorMessage: String?, typingNewAttempt: Boolean): String? =
    if (typingNewAttempt) null else errorMessage?.takeIf { it.isNotBlank() }

/**
 * The launch picker (unauthenticated, PIN-locked) must not offer "Add profile": the new PIN-less profile would be
 * switched to with launchAuthenticated = true and unlock Home. Authenticated pickers (Settings) and PIN-less setups keep it.
 */
internal fun canAddProfileAtLaunch(launchAuthenticated: Boolean, anyProfileHasPin: Boolean): Boolean =
    launchAuthenticated || !anyProfileHasPin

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
    // Root cause: a remember(errorMessage)-keyed copy never recomputed when the caller re-emitted the SAME message, so
    // attempts 2-4 showed nothing. The caller's message is shown directly; typing a new attempt only hides it.
    var typingNewAttempt by remember { mutableStateOf(false) }
    val shownError = pinErrorToShow(errorMessage, typingNewAttempt)
    val firstDigitFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        SafeFocus.requestWhenAttached(firstDigitFocus)
    }
    BackHandler(onBack = onDismiss)

    fun appendDigit(d: String) {
        if (digits.length >= 4) return
        val next = digits + d
        digits = next
        if (next.length == 4) {
            typingNewAttempt = false // a finished attempt re-shows the caller's (possibly identical) error
            onSubmitPin(next)
            digits = ""
        } else {
            typingNewAttempt = true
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
                    shape = HubShape.Sheet,
                    ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.18f else 0.55f),
                    spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.22f else 0.65f)
                )
                .clip(HubShape.Sheet)
                .background(palette.surface.copy(alpha = 0.96f))
                .border(HubStroke.Hairline, modalBorder, HubShape.Sheet)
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
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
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
                            .border(HubFocus.OutlineWidth, if (filled) palette.textPrimary else palette.borderSubtle, CircleShape)
                    )
                }
            }

            if (shownError != null) {
                Text(
                    text = shownError,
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
                    label = stringResource(R.string.profile_pin_backspace),
                    icon = Icons.AutoMirrored.Rounded.Backspace,
                    onClick = {
                        if (digits.isNotEmpty()) digits = digits.dropLast(1)
                    }
                )
                HubGlassPill(
                    label = stringResource(R.string.profile_cancel),
                    icon = Icons.Rounded.Close,
                    onClick = onDismiss
                )
            }
        }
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
        SafeFocus.requestNow(nameFieldFocus)
        keyboardController?.show()
    }

    LaunchedEffect(Unit) {
        SafeFocus.requestWhenAttached(firstChipFocus)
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
                    shape = HubShape.Sheet,
                    ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.18f else 0.55f),
                    spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.22f else 0.65f)
                )
                .clip(HubShape.Sheet)
                .background(palette.surface.copy(alpha = 0.96f))
                .border(HubStroke.Hairline, createModalBorder, HubShape.Sheet)
                .then(if (isCompact) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(if (isCompact) 20.dp else 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.profile_create),
                color = palette.textPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )

            // Name input box
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(HubShape.Card)
                    .background(if (nameBoxFocused) palette.pillSelectedFill else palette.pillFill)
                    .border(
                        width = if (nameBoxFocused) HubFocus.OutlineWidth else HubStroke.Hairline,
                        color = if (nameBoxFocused) palette.focusFill else palette.borderSubtle,
                        shape = HubShape.Card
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
                        text = stringResource(R.string.profile_name_hint),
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
                items(QUICK_PROFILE_NAMES, key = { it }) { presetRes ->
                    val preset = stringResource(presetRes)
                    val isFirst = presetRes == QUICK_PROFILE_NAMES.first()
                    HubGlassPill(
                        label = preset,
                        selected = name.equals(preset, ignoreCase = true),
                        modifier = if (isFirst) Modifier.focusRequester(firstChipFocus) else Modifier,
                        onClick = {
                            name = preset
                            if (presetRes == R.string.profile_preset_kids) {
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
                    text = stringResource(R.string.profile_avatar_color),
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
                            .hubFocus(focused, CircleShape)
                            .clip(CircleShape)
                            .background(Color(hex))
                            .then(if (!focused) Modifier.border(HubStroke.Hairline, palette.borderSubtle, CircleShape) else Modifier)
                            .onFocusChanged { focused = it.isFocused }
                            .clickable { selectedColor = hex },
                        contentAlignment = Alignment.Center
                    ) {
                        // The chosen colour carries a check, so it never reads as the focus ring.
                        if (selected) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                        }
                    }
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

            val defaultName = stringResource(if (isKids) R.string.profile_preset_kids else R.string.profile_default_name)
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HubGlassPill(
                    label = stringResource(R.string.profile_create),
                    icon = Icons.Rounded.Check,
                    selected = true,
                    accentBorder = successColor.copy(alpha = 0.8f),
                    onClick = {
                        val finalName = name.trim().ifEmpty { defaultName }
                        onCreate(finalName, selectedColor, isKids)
                    }
                )
                HubGlassPill(
                    label = stringResource(R.string.profile_cancel),
                    icon = Icons.Rounded.Close,
                    onClick = onDismiss
                )
            }
        }
    }
}

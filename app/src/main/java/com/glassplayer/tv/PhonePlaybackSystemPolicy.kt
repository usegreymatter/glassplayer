package com.glassplayer.tv

import android.app.UiModeManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.ui.HubSafeArea
import com.glassplayer.tv.hub.ui.HubShape
import com.glassplayer.tv.hub.ui.HubStroke
import com.glassplayer.tv.hub.ui.HubThemeMode
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.hubThemePalette
import com.glassplayer.tv.hub.ui.resolveEffectiveThemeMode
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class SystemBarMode { NORMAL_EDGE_TO_EDGE, IMMERSIVE_HIDDEN }

enum class PlaybackOrientationMode { UNSPECIFIED, SENSOR_LANDSCAPE, LOCKED_LANDSCAPE }

fun resolveSystemBarMode(isTv: Boolean, isPlaybackActive: Boolean, isInPipMode: Boolean): SystemBarMode =
    if (isTv || (isPlaybackActive && !isInPipMode)) {
        SystemBarMode.IMMERSIVE_HIDDEN
    } else {
        SystemBarMode.NORMAL_EDGE_TO_EDGE
    }

fun resolveOrientationMode(
    isTv: Boolean,
    isPlaybackActive: Boolean,
    isOrientationLocked: Boolean
): PlaybackOrientationMode = when {
    isTv || !isPlaybackActive -> PlaybackOrientationMode.UNSPECIFIED
    isOrientationLocked -> PlaybackOrientationMode.LOCKED_LANDSCAPE
    else -> PlaybackOrientationMode.SENSOR_LANDSCAPE
}

fun toActivityOrientation(mode: PlaybackOrientationMode): Int = when (mode) {
    PlaybackOrientationMode.UNSPECIFIED -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    PlaybackOrientationMode.SENSOR_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    PlaybackOrientationMode.LOCKED_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
}

/** Immersive playback always uses light (white) transient bar icons over video; Hub/PiP follows theme contrast. */
fun shouldUseLightSystemBarIcons(mode: SystemBarMode, lightStatusIcons: Boolean): Boolean =
    mode == SystemBarMode.IMMERSIVE_HIDDEN || lightStatusIcons

fun applySystemBarMode(window: Window, mode: SystemBarMode, lightStatusIcons: Boolean = true) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    val controller = WindowInsetsControllerCompat(window, window.decorView)
    val useLightIcons = shouldUseLightSystemBarIcons(mode, lightStatusIcons)
    controller.isAppearanceLightStatusBars = !useLightIcons
    controller.isAppearanceLightNavigationBars = !useLightIcons
    when (mode) {
        SystemBarMode.NORMAL_EDGE_TO_EDGE -> {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }
        SystemBarMode.IMMERSIVE_HIDDEN -> {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

/** Light status/navigation icons for dark Hub themes, dark icons for Daylight Paper. */
fun resolveHubLightStatusIcons(themeModeKey: String?, autoDayNight: Boolean, hourOfDay: Int): Boolean {
    val effective = resolveEffectiveThemeMode(
        HubThemeMode.fromKey(themeModeKey),
        autoDayNight,
        hourOfDay
    )
    return !hubThemePalette(effective).isLight
}

fun hubLightStatusIcons(themeModeKey: String?, autoDayNight: Boolean): Boolean =
    resolveHubLightStatusIcons(
        themeModeKey,
        autoDayNight,
        java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    )

internal fun isAndroidTv(context: Context): Boolean {
    if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
    val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    return uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
}

internal fun ComponentActivity.applyPhonePlaybackSystemPolicy(
    isPlaybackActive: Boolean,
    isInPipMode: Boolean,
    isOrientationLocked: Boolean,
    credentials: HubCredentials?
) {
    val isTv = isAndroidTv(this)
    val light = credentials?.let { hubLightStatusIcons(it.themeMode, it.autoDayNightTheme) } ?: true
    applySystemBarMode(window, resolveSystemBarMode(isTv, isPlaybackActive, isInPipMode), light)
    requestedOrientation = toActivityOrientation(resolveOrientationMode(isTv, isPlaybackActive, isOrientationLocked))
}

@Composable
internal fun ObserveHubSystemBarTheme(viewModel: HubViewModel, onThemeChanged: () -> Unit) {
    LaunchedEffect(viewModel) {
        viewModel.settingsState
            .map { it.credentials.themeMode to it.credentials.autoDayNightTheme }
            .distinctUntilChanged()
            .collect { onThemeChanged() }
    }
}

/** Keeps [PhoneOrientationLockButton] below the 3-line compact title/year/facts block or landscape facts row. */
fun phoneOrientationLockTopPadding(isCompactWidth: Boolean): Dp =
    if (isCompactWidth) 88.dp else HubSafeArea.Vertical + 44.dp

fun phoneOrientationLockEndPadding(isCompactWidth: Boolean): Dp =
    if (isCompactWidth) 16.dp else HubSafeArea.Horizontal

@Composable
fun PhoneOrientationLockButton(
    locked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = HubShape.Pill
    val description = stringResource(if (locked) R.string.player_unlock else R.string.player_lock)
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .background(GlassFill)
            .border(HubStroke.Hairline, GlassBorder, shape)
            .clickable(onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (locked) Icons.Rounded.Lock else Icons.Rounded.ScreenRotation,
            contentDescription = description,
            tint = if (locked) Color(0xFFFFC857) else Color.White,
            modifier = Modifier.size(20.dp)
        )
    }
}

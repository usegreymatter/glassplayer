package com.glassplayer.tv.hub.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import kotlinx.coroutines.flow.StateFlow

/** Bottom content inset that keeps Home rails and Library posters clear of [PhoneBottomNavBar]. */
internal val PhoneBottomNavInset = 88.dp

@Composable
internal fun phoneBottomNavContentInset(): Dp {
    val navBars = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    return PhoneBottomNavInset + navBars
}

enum class PhoneNavTab { HOME, SEARCH, LIBRARY, SETTINGS }

fun shouldShowPhoneBottomNav(screenWidthDp: Int, isTv: Boolean): Boolean = !isTv && screenWidthDp < 600

fun phoneNavTabs(): List<PhoneNavTab> = listOf(
    PhoneNavTab.HOME,
    PhoneNavTab.SEARCH,
    PhoneNavTab.LIBRARY,
    PhoneNavTab.SETTINGS
)

fun shouldEnablePullToRefresh(screenWidthDp: Int, isTv: Boolean): Boolean = !isTv && screenWidthDp < 600

@Composable
internal fun rememberIsTvDevice(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val pm = context.packageManager
        pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)
                ?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    }
}

@Composable
fun PhoneBottomNavBar(
    selected: PhoneNavTab,
    palette: HubThemePalette,
    onSelect: (PhoneNavTab) -> Unit,
    modifier: Modifier = Modifier
) {
    NavigationBar(
        modifier = modifier.fillMaxWidth(),
        containerColor = palette.surface,
        contentColor = palette.textPrimary,
        tonalElevation = 0.dp,
        windowInsets = NavigationBarDefaults.windowInsets
    ) {
        phoneNavTabs().forEach { tab ->
            val selectedTab = tab == selected
            val icon: ImageVector = when (tab) {
                PhoneNavTab.HOME -> Icons.Rounded.Home
                PhoneNavTab.SEARCH -> Icons.Rounded.Search
                PhoneNavTab.LIBRARY -> Icons.Rounded.VideoLibrary
                PhoneNavTab.SETTINGS -> Icons.Rounded.Settings
            }
            val labelRes = when (tab) {
                PhoneNavTab.HOME -> R.string.home_nav_home
                PhoneNavTab.SEARCH -> R.string.home_top_search
                PhoneNavTab.LIBRARY -> R.string.home_top_library
                PhoneNavTab.SETTINGS -> R.string.settings_title
            }
            val label = stringResource(labelRes)
            NavigationBarItem(
                selected = selectedTab,
                onClick = { onSelect(tab) },
                icon = { Icon(icon, contentDescription = label, modifier = Modifier.size(24.dp)) },
                label = { Text(label, maxLines = 1, fontSize = 12.sp, overflow = TextOverflow.Ellipsis) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = palette.textPrimary,
                    selectedTextColor = palette.textPrimary,
                    indicatorColor = palette.pillSelectedFill,
                    unselectedIconColor = palette.textMuted,
                    unselectedTextColor = palette.textMuted
                ),
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhonePullRefreshContainer(
    enabled: Boolean,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    if (enabled) {
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            modifier = modifier,
            content = content
        )
    } else {
        Box(modifier = modifier, content = content)
    }
}

/**
 * Isolated leaf composable for APK download progress in the Home update banner so
 * download progress ticks never recompose [HubHomeScreen] or its [LazyColumn].
 */
@Composable
internal fun HomeUpdateBannerActions(
    updateDownloadProgress: Int?,
    updateDownloadProgressFlow: StateFlow<Int?>?,
    successColor: Color,
    onInstallUpdate: (() -> Unit)?,
    onNavigateSettings: () -> Unit,
    onDismissUpdateBanner: () -> Unit
) {
    val progress = if (updateDownloadProgressFlow != null) {
        updateDownloadProgressFlow.collectAsState().value
    } else {
        updateDownloadProgress
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val isDownloading = progress != null
        HubGlassPill(
            label = if (isDownloading) {
                stringResource(R.string.home_update_downloading, progress ?: 0)
            } else {
                stringResource(R.string.home_update_now)
            },
            icon = Icons.Rounded.Download,
            accentBorder = successColor.copy(alpha = 0.7f),
            onClick = {
                if (!isDownloading) {
                    onInstallUpdate?.invoke() ?: onNavigateSettings()
                }
            }
        )
        if (!isDownloading) {
            HubGlassPill(
                label = stringResource(R.string.home_update_dismiss),
                icon = Icons.Rounded.Close,
                onClick = onDismissUpdateBanner
            )
        }
    }
}

@Composable
internal fun QuickMenuActionRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = Color.Unspecified
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val resolvedAccent = if (accentColor != Color.Unspecified) accentColor else palette.textPrimary
    var focused by remember { mutableStateOf(false) }
    val bg = if (focused) palette.focusFill else palette.pillFill
    val contentColor = if (focused) palette.focusText else resolvedAccent

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(HubShape.Card)
            .background(bg)
            .then(if (!focused) Modifier.border(HubStroke.Hairline, palette.borderSubtle, HubShape.Card) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(19.dp)
        )
        Text(
            text = label,
            color = contentColor,
            fontSize = 14.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.ParsedReleaseFilename
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.RdTorrentFile
import com.glassplayer.tv.hub.data.parseReleaseFilename
import java.util.Locale

private fun formatCleanReleaseTitle(context: android.content.Context, parsed: ParsedReleaseFilename, fallback: String): String {
    val base = parsed.title.ifBlank { fallback }
    val epPart = if (parsed.season != null && parsed.episode != null) {
        String.format(Locale.US, " · S%02dE%02d", parsed.season, parsed.episode)
    } else if (parsed.season != null) {
        " · " + context.getString(R.string.home_season_number, parsed.season)
    } else ""
    val yearPart = if (epPart.isEmpty() && parsed.year != null) " (${parsed.year})" else ""
    return "$base$yearPart$epPart"
}

@Composable
fun RdCloudScreen(
    state: RdCloudUiState,
    lanServerUrl: String?,
    lanServerError: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onEnsureLanServer: () -> Unit,
    onPlayTorrent: (RdTorrent) -> Unit,
    onOpenTorrentFiles: (RdTorrent) -> Unit,
    onPlayTorrentFile: (RdTorrent, RdTorrentFile, RdTorrentDetails) -> Unit,
    onDismissTorrentDetails: () -> Unit,
    onDeleteTorrent: (RdTorrent) -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val context = LocalContext.current
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val initialFocus = remember { FocusRequester() }
    val orderQrPillFocus = remember { FocusRequester() }
    var restoreModalFocus by remember { mutableStateOf<FocusRequester?>(null) }
    var showOrderQrModal by remember { mutableStateOf(false) }
    var pendingDeleteTorrent by remember { mutableStateOf<RdTorrent?>(null) }

    val showSeasonPicker = state.activeDetailsTorrent != null && (state.isLoadingDetails || state.activeTorrentDetails != null)
    val anyModalOpen = showOrderQrModal || pendingDeleteTorrent != null || showSeasonPicker
    // Target first torrent card when non-empty (fallback Refresh pill)
    LaunchedEffect(state.isLoading, state.torrents.isNotEmpty()) {
        if (!state.isLoading && !anyModalOpen) {
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(initialFocus)
        }
    }

    // Restore focus to triggering pill after any modal unmounts
    var hadModalOpen by remember { mutableStateOf(false) }
    LaunchedEffect(anyModalOpen) {
        if (anyModalOpen) {
            hadModalOpen = true
        } else if (hadModalOpen) {
            hadModalOpen = false
            val target = restoreModalFocus ?: initialFocus
            restoreModalFocus = null
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(target)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 48.dp, vertical = 26.dp)
        ) {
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
                        label = stringResource(R.string.settings_cd_back),
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        onClick = onBack
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.home_rd_cloud_title),
                            color = palette.textPrimary,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.home_rd_cloud_summary, state.torrents.size),
                            color = palette.textSecondary,
                            fontSize = 13.sp
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = stringResource(R.string.home_rd_order_magnet),
                        icon = Icons.Rounded.QrCode2,
                        accentBorder = palette.textPrimary.copy(alpha = 0.45f),
                        onClick = {
                            restoreModalFocus = orderQrPillFocus
                            onEnsureLanServer()
                            showOrderQrModal = true
                        },
                        modifier = Modifier.focusRequester(orderQrPillFocus)
                    )
                    HubGlassPill(
                        label = stringResource(R.string.settings_refresh),
                        icon = Icons.Rounded.Refresh,
                        onClick = onRefresh,
                        modifier = if (state.torrents.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier
                    )
                }
            }
            Spacer(modifier = Modifier.height(20.dp))

            if (state.isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.5.dp)
                }
            } else if (!state.errorMessage.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.surface)
                        .border(1.dp, HubTokens.AccentDanger.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                        .padding(24.dp)
                ) {
                    Text(text = state.errorMessage, color = palette.textPrimary, fontSize = 15.sp)
                }
            } else if (state.torrents.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.home_rd_empty),
                        color = palette.textMuted,
                        fontSize = 15.sp
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 28.dp)
                ) {
                    itemsIndexed(state.torrents, key = { _, it -> it.id }) { idx, torrent ->
                        val isResolving = state.resolvingTorrentId == torrent.id
                        val ready = torrent.status.equals("downloaded", ignoreCase = true)
                        val inProgress = !ready && (
                            torrent.status.equals("downloading", true) ||
                                torrent.status.equals("queued", true) ||
                                torrent.status.equals("magnet_conversion", true) ||
                                torrent.status.equals("compressing", true) ||
                                torrent.status.equals("uploading", true)
                            )
                        val progressPct = torrent.progress.toInt().coerceIn(0, 100)
                        val isMultiFile = torrent.links.size > 1
                        val rawName = torrent.filename.ifBlank { torrent.hash }
                        val parsed = remember(rawName) { parseReleaseFilename(rawName) }
                        val cleanTitle = remember(parsed, rawName) { formatCleanReleaseTitle(context, parsed, rawName) }
                        val primaryPillFocus = remember(torrent.id) { FocusRequester() }
                        val deletePillFocus = remember(torrent.id) { FocusRequester() }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(palette.surface)
                                .border(1.dp, palette.borderSubtle, RoundedCornerShape(16.dp))
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = cleanTitle,
                                        color = palette.textPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        val statusName = rdStatusRes(torrent.status)?.let { stringResource(it) } ?: torrent.status.uppercase()
                                        val statusLabel = when {
                                            ready -> stringResource(R.string.home_rd_ready)
                                            inProgress -> "$statusName · $progressPct%"
                                            else -> statusName
                                        }
                                        HubBadge(
                                            text = statusLabel,
                                            tint = if (ready) successColor.copy(alpha = 0.16f) else warnColor.copy(alpha = 0.16f),
                                            borderTint = if (ready) successColor.copy(alpha = 0.45f) else warnColor.copy(alpha = 0.45f),
                                            textColor = if (ready) successColor else warnColor
                                        )
                                        parsed.resolution?.let { res ->
                                            HubBadge(
                                                text = res,
                                                tint = if (res == "4K") successColor.copy(alpha = 0.16f) else palette.pillSelectedFill,
                                                borderTint = if (res == "4K") successColor.copy(alpha = 0.45f) else palette.borderSubtle,
                                                textColor = if (res == "4K") successColor else palette.textPrimary
                                            )
                                        }
                                        parsed.hdrTag?.let { hdr ->
                                            HubBadge(
                                                text = hdr,
                                                tint = if (hdr.contains("HDR10+", true)) successColor.copy(alpha = 0.16f) else palette.pillSelectedFill,
                                                borderTint = if (hdr.contains("HDR10+", true)) successColor.copy(alpha = 0.45f) else palette.borderSubtle,
                                                textColor = if (hdr.contains("HDR10+", true)) successColor else palette.textPrimary
                                            )
                                        }
                                        parsed.audioTag?.let { audio -> HubBadge(text = audio) }
                                        val sizeStr = formatFileSize(torrent.bytes)
                                        if (sizeStr.isNotBlank()) HubBadge(text = sizeStr)
                                        if (torrent.links.size > 1) {
                                            HubBadge(text = pluralStringResource(R.plurals.home_rd_files, torrent.links.size, torrent.links.size))
                                        }
                                    }
                                    Text(
                                        text = rawName,
                                        color = palette.textMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Spacer(modifier = Modifier.width(16.dp))

                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    val firstCardMod = if (idx == 0) {
                                        Modifier.focusRequester(initialFocus).focusRequester(primaryPillFocus)
                                    } else {
                                        Modifier.focusRequester(primaryPillFocus)
                                    }
                                    if (ready) {
                                        if (isMultiFile) {
                                            HubGlassPill(
                                                label = if (isResolving) stringResource(R.string.home_rd_opening) else stringResource(R.string.home_rd_episodes, torrent.links.size),
                                                icon = Icons.Rounded.FolderOpen,
                                                selected = isResolving,
                                                onClick = {
                                                    if (!isResolving) {
                                                        restoreModalFocus = primaryPillFocus
                                                        onOpenTorrentFiles(torrent)
                                                    }
                                                },
                                                modifier = firstCardMod
                                            )
                                        } else {
                                            HubGlassPill(
                                                label = stringResource(if (isResolving) R.string.home_rd_opening else R.string.hud_pill_play),
                                                icon = Icons.Rounded.PlayArrow,
                                                selected = isResolving,
                                                onClick = { if (!isResolving) onPlayTorrent(torrent) },
                                                modifier = firstCardMod
                                            )
                                        }
                                    }
                                    HubGlassPill(
                                        label = stringResource(R.string.home_rd_delete),
                                        icon = Icons.Rounded.Delete,
                                        accentBorder = HubTokens.AccentDanger.copy(alpha = 0.55f),
                                        onClick = {
                                            restoreModalFocus = deletePillFocus
                                            pendingDeleteTorrent = torrent
                                        },
                                        modifier = if (!ready && idx == 0) {
                                            Modifier.focusRequester(initialFocus).focusRequester(deletePillFocus)
                                        } else {
                                            Modifier.focusRequester(deletePillFocus)
                                        }
                                    )
                                }
                            }

                            // Live download progress bar (0% -> 100%)
                            if (inProgress) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.borderSubtle)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .fillMaxWidth((progressPct / 100f).coerceIn(0.03f, 1f))
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(warnColor)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        // Season-Pack File Picker Glass Dialog
        val detailsTorrent = state.activeDetailsTorrent
        if (detailsTorrent != null && (state.isLoadingDetails || state.activeTorrentDetails != null)) {
            SeasonPackFilePickerModal(
                torrent = detailsTorrent,
                details = state.activeTorrentDetails,
                isLoading = state.isLoadingDetails,
                onSelectFile = { file ->
                    state.activeTorrentDetails?.let { d -> onPlayTorrentFile(detailsTorrent, file, d) }
                },
                onDismiss = onDismissTorrentDetails
            )
        }
        // Delete Confirmation Glass Dialog
        pendingDeleteTorrent?.let { target ->
            DeleteTorrentConfirmModal(
                torrent = target,
                onConfirm = {
                    pendingDeleteTorrent = null
                    onDeleteTorrent(target)
                },
                onCancel = { pendingDeleteTorrent = null }
            )
        }
        // Order Magnet QR Modal
        if (showOrderQrModal) {
            OrderMagnetQrModal(
                lanServerUrl = lanServerUrl,
                lanServerError = lanServerError,
                onDismiss = { showOrderQrModal = false }
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SeasonPackFilePickerModal(
    torrent: RdTorrent,
    details: RdTorrentDetails?,
    isLoading: Boolean,
    onSelectFile: (RdTorrentFile) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val context = LocalContext.current
    val firstFocus = remember { FocusRequester() }
    val files = details?.files.orEmpty()
    val firstPlayableId = remember(files, details?.links?.size) {
        files.firstOrNull { it.linkIndex != null || (details?.links?.size == 1) }?.id
    }
    LaunchedEffect(details, isLoading, firstPlayableId) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(firstFocus) }
    BackHandler(onBack = onDismiss)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.78f)
                .heightIn(max = 540.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(palette.surface)
                .border(1.5.dp, palette.borderSubtle, RoundedCornerShape(22.dp))
                .padding(26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.home_rd_picker_title),
                        color = palette.textPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = torrent.filename.ifBlank { torrent.hash },
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                HubGlassPill(
                    label = stringResource(R.string.sheet_close),
                    onClick = onDismiss,
                    modifier = if (isLoading || firstPlayableId == null) Modifier.focusRequester(firstFocus) else Modifier
                )
            }

            if (isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.5.dp)
                }
            } else {
                if (files.isEmpty()) {
                    Text(
                        text = stringResource(R.string.home_rd_no_files),
                        color = palette.textMuted,
                        fontSize = 14.sp
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(files, key = { it.id }) { file ->
                            val isFirstPlayable = firstPlayableId == file.id
                            var focused by remember { mutableStateOf(false) }
                            val fileName = file.path.substringAfterLast('/').ifBlank { file.path }
                            val parsedFile = remember(fileName) { parseReleaseFilename(fileName) }
                            val cleanFileTitle = remember(parsedFile, fileName) { formatCleanReleaseTitle(context, parsedFile, fileName) }
                            val playable = file.linkIndex != null || (details?.links?.size == 1)

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (focused) palette.focusFill else palette.pillFill)
                                    .border(
                                        width = if (focused) 2.dp else 1.dp,
                                        color = if (focused) palette.focusFill else palette.borderSubtle,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .then(if (isFirstPlayable) Modifier.focusRequester(firstFocus) else Modifier)
                                    .onFocusChanged { focused = it.isFocused }
                                    .clickable(enabled = playable) { onSelectFile(file) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = cleanFileTitle,
                                        color = when {
                                            focused -> palette.focusText
                                            playable -> palette.textPrimary
                                            else -> palette.textMuted
                                        },
                                        fontSize = 14.sp,
                                        fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = fileName,
                                        color = if (focused) palette.focusText.copy(alpha = 0.78f) else palette.textMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    parsedFile.resolution?.let { HubBadge(text = it) }
                                    parsedFile.hdrTag?.let { HubBadge(text = it) }
                                    val sizeStr = formatFileSize(file.bytes)
                                    if (sizeStr.isNotBlank()) HubBadge(text = sizeStr)
                                    HubBadge(
                                        text = stringResource(if (playable) R.string.home_rd_badge_play else R.string.home_rd_badge_unselected),
                                        tint = if (playable) successColor.copy(alpha = 0.16f) else palette.pillSelectedFill,
                                        borderTint = if (playable) successColor.copy(alpha = 0.45f) else palette.borderSubtle,
                                        textColor = if (playable) successColor else palette.textMuted
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DeleteTorrentConfirmModal(
    torrent: RdTorrent,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(cancelFocus) }
    BackHandler(onBack = onCancel)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(palette.surface)
                .border(1.5.dp, HubTokens.AccentDanger.copy(alpha = 0.75f), RoundedCornerShape(22.dp))
                .padding(26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.home_rd_delete_title),
                color = palette.textPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = torrent.filename.ifBlank { torrent.hash },
                color = palette.textSecondary,
                fontSize = 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HubGlassPill(
                    label = stringResource(R.string.profile_cancel),
                    selected = true,
                    onClick = onCancel,
                    modifier = Modifier.focusRequester(cancelFocus)
                )
                HubGlassPill(
                    label = stringResource(R.string.home_rd_delete_forever),
                    icon = Icons.Rounded.Delete,
                    accentBorder = HubTokens.AccentDanger.copy(alpha = 0.85f),
                    onClick = onConfirm
                )
            }
        }
    }
}

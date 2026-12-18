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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.data.ParsedReleaseFilename
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.RdTorrentFile
import com.glassplayer.tv.hub.data.parseReleaseFilename
import java.util.Locale

private fun formatCleanReleaseTitle(parsed: ParsedReleaseFilename, fallback: String): String {
    val base = parsed.title.ifBlank { fallback }
    val epPart = if (parsed.season != null && parsed.episode != null) {
        String.format(Locale.US, " · S%02dE%02d", parsed.season, parsed.episode)
    } else if (parsed.season != null) {
        String.format(Locale.US, " · Season %d", parsed.season)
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
                        label = "Back",
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        onClick = onBack
                    )
                    Column {
                        Text(
                            text = "Real-Debrid Cloud",
                            color = palette.textPrimary,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${state.torrents.size} cloud items · Season-pack picker, live progress & QR ordering",
                            color = palette.textSecondary,
                            fontSize = 13.sp
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HubGlassPill(
                        label = "Order Magnet (QR)",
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
                        label = "Refresh",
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
                        text = "Your Real-Debrid cloud is empty. Tap \"Order Magnet (QR)\" to send one from your phone.",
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
                        val cleanTitle = remember(parsed, rawName) { formatCleanReleaseTitle(parsed, rawName) }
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
                                        val statusLabel = when {
                                            ready -> "Ready"
                                            inProgress -> "${torrent.status.uppercase()} · $progressPct%"
                                            else -> torrent.status.uppercase()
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
                                            HubBadge(text = "${torrent.links.size} files")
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
                                                label = if (isResolving) "Opening..." else "Episodes (${torrent.links.size})",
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
                                                label = if (isResolving) "Opening..." else "Play",
                                                icon = Icons.Rounded.PlayArrow,
                                                selected = isResolving,
                                                onClick = { if (!isResolving) onPlayTorrent(torrent) },
                                                modifier = firstCardMod
                                            )
                                        }
                                    }
                                    HubGlassPill(
                                        label = "Delete",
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
                        text = "Season-Pack File Picker",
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
                    label = "Close",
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
                        text = "No playable video files found in this torrent.",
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
                            val cleanFileTitle = remember(parsedFile, fileName) { formatCleanReleaseTitle(parsedFile, fileName) }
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
                                        text = if (playable) "PLAY" else "UNSELECTED",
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
                text = "Delete from Real-Debrid Cloud?",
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
                    label = "Cancel",
                    selected = true,
                    onClick = onCancel,
                    modifier = Modifier.focusRequester(cancelFocus)
                )
                HubGlassPill(
                    label = "Delete Permanently",
                    icon = Icons.Rounded.Delete,
                    accentBorder = HubTokens.AccentDanger.copy(alpha = 0.85f),
                    onClick = onConfirm
                )
            }
        }
    }
}

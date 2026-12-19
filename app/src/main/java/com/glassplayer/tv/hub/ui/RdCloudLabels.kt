package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import java.util.Locale

/** Localised label for a Real-Debrid torrent status code; null for codes we don't know. */
internal fun rdStatusRes(status: String): Int? = when (status.lowercase(Locale.US)) {
    "downloading" -> R.string.home_rd_status_downloading
    "queued" -> R.string.home_rd_status_queued
    "magnet_conversion" -> R.string.home_rd_status_magnet
    "compressing" -> R.string.home_rd_status_compressing
    "uploading" -> R.string.home_rd_status_uploading
    "waiting_files_selection" -> R.string.home_rd_status_select_files
    "error", "magnet_error", "virus", "dead" -> R.string.home_rd_status_failed
    else -> null
}

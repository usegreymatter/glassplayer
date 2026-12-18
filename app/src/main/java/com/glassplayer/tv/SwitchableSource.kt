package com.glassplayer.tv

import com.glassplayer.tv.hub.data.ScraperStream

/**
 * A selectable stream source shown in the in-player Switch Version sheet for zero-interruption hot-swapping.
 *
 * The badges are the legacy display strings. [stream] is the REAL ranked stream behind the source (title, filename,
 * size, HDR/audio tags, languages, seeders, cached markers), so the sheet maps it with exactly the same code as the
 * Detail page instead of re-parsing display badges. Hand-built sources (no [stream]) still work from the badges.
 */
data class SwitchableSource(
    val id: String,
    val label: String,
    val qualityBadge: String,
    val sizeBadge: String,
    val audioBadge: String,
    val stream: ScraperStream? = null,
    val rankScore: Int = 0,
    val isCam: Boolean = false,
    /** The local LAN cache copy: always ready to play. */
    val isLocal: Boolean = false,
    /** Runtime of the title in minutes (drives the bitrate part of the picture score); null when unknown. */
    val runtimeMin: Int? = null
)

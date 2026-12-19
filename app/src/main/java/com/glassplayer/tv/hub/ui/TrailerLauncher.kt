package com.glassplayer.tv.hub.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import com.glassplayer.tv.R
import java.net.URLEncoder

/** Where a trailer opens. Always a named package, so Android never shows its app chooser. */
internal data class TrailerTarget(val packageName: String, val url: String)

private val SMARTTUBE_PACKAGES = listOf(
    "org.smarttube.stable",
    "org.smarttube.beta",
    "com.teamsmart.videomanager.tv",
    "com.liskovsoft.smarttubetv.beta"
)
private val YOUTUBE_PACKAGES = listOf("com.google.android.youtube.tv", "com.google.android.youtube")

private val YOUTUBE_KEY = Regex("^[A-Za-z0-9_-]{6,20}$")

/**
 * Exact known packages only, best first: SmartTube, YouTube TV, YouTube. Empty when the key is not a YouTube id
 * or none is installed.
 */
internal fun trailerTargets(youtubeKey: String, installed: Set<String>): List<TrailerTarget> {
    if (!YOUTUBE_KEY.matches(youtubeKey)) return emptyList()
    val url = "https://www.youtube.com/watch?v=" + URLEncoder.encode(youtubeKey, "UTF-8")
    return (SMARTTUBE_PACKAGES + YOUTUBE_PACKAGES).filter { it in installed }.map { TrailerTarget(it, url) }
}

/** Tries [targets] in order until one [start]s; a player with no activity for the link passes to the next. */
internal fun startFirstTrailer(targets: List<TrailerTarget>, start: (TrailerTarget) -> Unit): Boolean =
    targets.any { target ->
        try {
            start(target)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

private fun installedTrailerPlayers(pm: PackageManager): Set<String> =
    (SMARTTUBE_PACKAGES + YOUTUBE_PACKAGES).filter {
        runCatching { pm.getApplicationInfo(it, 0).enabled }.getOrDefault(false)
    }.toSet()

/** Opens the trailer in an installed YouTube player, or says calmly that there is none. */
internal fun openTrailer(context: Context, youtubeKey: String) {
    val targets = trailerTargets(youtubeKey, installedTrailerPlayers(context.packageManager))
    val opened = startFirstTrailer(targets) { target ->
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(target.url))
                .setPackage(target.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
    if (!opened) Toast.makeText(context, R.string.detail_trailer_no_player, Toast.LENGTH_LONG).show()
}

package com.glassplayer.tv.hub.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import com.glassplayer.tv.R

/** Where a trailer opens. Always a named package, so Android never shows its app chooser. */
internal data class TrailerTarget(val packageName: String, val url: String)

private val SMARTTUBE_PACKAGES = listOf(
    "org.smarttube.stable",
    "org.smarttube.beta",
    "com.teamsmart.videomanager.tv",
    "com.liskovsoft.smarttubetv.beta"
)
private val YOUTUBE_PACKAGES = listOf("com.google.android.youtube.tv", "com.google.android.youtube")

/** SmartTube first (known ids, then any `org.smarttube*`), then YouTube TV, then YouTube; null when none is installed. */
internal fun trailerTarget(youtubeKey: String, installed: Set<String>): TrailerTarget? {
    if (youtubeKey.isBlank()) return null
    val packageName = SMARTTUBE_PACKAGES.firstOrNull { it in installed }
        ?: installed.filter { it.startsWith("org.smarttube") }.minOrNull()
        ?: YOUTUBE_PACKAGES.firstOrNull { it in installed }
        ?: return null
    return TrailerTarget(packageName, "https://www.youtube.com/watch?v=$youtubeKey")
}

/** Known players that are enabled, plus video-link handlers (finds renamed `org.smarttube*` builds). */
private fun installedTrailerPlayers(pm: PackageManager): Set<String> {
    val handlers = runCatching {
        pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:x")), 0)
            .map { it.activityInfo.packageName }
    }.getOrDefault(emptyList())
    val known = (SMARTTUBE_PACKAGES + YOUTUBE_PACKAGES).filter {
        runCatching { pm.getApplicationInfo(it, 0).enabled }.getOrDefault(false)
    }
    return (handlers + known).toSet()
}

/** Opens the trailer in an installed YouTube player, or says calmly that there is none. */
internal fun openTrailer(context: Context, youtubeKey: String) {
    val opened = trailerTarget(youtubeKey, installedTrailerPlayers(context.packageManager))?.let { target ->
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(target.url))
                    .setPackage(target.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.isSuccess
    } ?: false
    if (!opened) Toast.makeText(context, R.string.detail_trailer_no_player, Toast.LENGTH_LONG).show()
}

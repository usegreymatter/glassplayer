package com.glassplayer.tv.hub.ui

/**
 * Returns `true` when [HubViewModel.smartPlay] should immediately auto-play the #1 Best stream
 * rather than opening the source picker. Any request with a non-blank [pendingSceneQuery] or
 * [forceInstant] always bypasses `alwaysChooseSource` for hands-free playback.
 */
fun shouldAutoChooseBestStream(
    alwaysChooseSource: Boolean,
    forceInstant: Boolean,
    pendingSceneQuery: String?
): Boolean {
    if (forceInstant) return true
    if (!pendingSceneQuery.isNullOrBlank()) return true
    return !alwaysChooseSource
}

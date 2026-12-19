package com.glassplayer.tv.hub.voice

/** User-facing wording for deterministic time jumps; the app passes localized resources. */
data class SceneTimeLabels(
    val start: () -> String = { "Start of movie" },
    val halfway: (String) -> String = { "Halfway ($it)" },
    val jumpTo: (String) -> String = { "Jump to $it" }
)

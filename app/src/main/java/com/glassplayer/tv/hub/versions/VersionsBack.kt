package com.glassplayer.tv.hub.versions

/** What Back does to the Detail page's Versions section. */
internal enum class VersionsBack { COLLAPSE, CLOSE_AND_FOCUS_PILL, NOT_HANDLED }

/**
 * [showSources]: opened from the Versions pill. [alwaysShown]: no add-ons, so the section cannot be closed.
 * [canCollapse]: something visible inside it is opened up.
 */
internal fun versionsBack(showSources: Boolean, alwaysShown: Boolean, canCollapse: Boolean): VersionsBack = when {
    canCollapse && (showSources || alwaysShown) -> VersionsBack.COLLAPSE
    showSources && !alwaysShown -> VersionsBack.CLOSE_AND_FOCUS_PILL
    else -> VersionsBack.NOT_HANDLED
}

package com.glassplayer.tv.hub.ui

/** Who's Watching opens focused on the last-used (active) profile; falls back to the first profile. */
internal fun initialProfileFocusId(profileIds: List<String>, activeId: String): String? =
    if (activeId in profileIds) activeId else profileIds.firstOrNull()

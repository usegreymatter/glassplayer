package com.glassplayer.tv.hub.ui

/** Who's Watching opens focused on the last-used (active) profile; falls back to the first profile. */
internal fun initialProfileFocusId(profileIds: List<String>, activeId: String): String? =
    if (activeId in profileIds) activeId else profileIds.firstOrNull()

/** Where the initial-focus target sits in the lazy row and whether it must be scrolled into the composed window first. */
internal data class ProfileFocusPlan(val index: Int, val needsScroll: Boolean)

/**
 * Root cause it encodes: a lazy item outside the composed window has no attached FocusRequester, so focus can only be
 * requested after the target index is visible. Null when the target is not in [profileIds].
 */
internal fun profileFocusPlan(profileIds: List<String>, targetId: String?, visibleIndices: List<Int>): ProfileFocusPlan? {
    if (targetId == null) return null
    val index = profileIds.indexOf(targetId)
    if (index < 0) return null
    return ProfileFocusPlan(index, needsScroll = index !in visibleIndices)
}

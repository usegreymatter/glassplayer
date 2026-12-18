package com.glassplayer.tv.hub.focus

/**
 * Remembers which focus key the viewer was on, independent of any "has focus" flag.
 *
 * Root cause of the lost focus after See all / Simple / Reset / a filtered-out row: restoration was gated on a
 * `hasFocus` flag that flips to false the moment the focused node detaches, so the very case that needs restoring
 * (the focused element unmounted) disabled the restore. Here the last key is kept until the viewer deliberately
 * leaves (focus lost while that key is still on screen), and an unmounted key always resolves to a named fallback.
 */
class FocusMemory {
    var lastKey: String? = null
        private set

    fun onFocused(key: String) {
        lastKey = key
    }

    /** Focus moved away from [key]. Forget it only if it is still mounted: an unmounted key must survive to be restored. */
    fun onFocusLost(key: String, live: Set<String>) {
        if (lastKey == key && key in live) lastKey = null
    }

    /**
     * Key to move focus to after the visible set changed to [live], or null when nothing is to be done
     * (nothing remembered, or the remembered key is still mounted). [fallback] names the replacement. The memory is
     * not rewritten here: it moves to the new key only when focus really lands there ([onFocused]), so a cancelled or
     * failed request is simply re-resolved, deterministically, on the next change.
     */
    fun restoreTarget(live: Set<String>, fallback: (String) -> String?): String? {
        val last = lastKey ?: return null
        if (last in live) return null
        return fallback(last)?.takeIf { it in live }
    }
}

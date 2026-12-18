package com.glassplayer.tv

/**
 * How the player applies the resume position before prepare().
 *
 * SeekParameters do not govern the start position given to setMediaItem(item, startPos); only a real seek
 * (a pending initial seek resolved through the seek path before prepare) honours PREVIOUS_SYNC. So with a
 * resume position the item is set without a start position and seekTo(positionMs) is issued before prepare.
 */
data class StartSeekPlan(
    /** Pass the position to setMediaItem (only when there is nothing to resume). */
    val startPositionInMediaItem: Long?,
    /** Position for player.seekTo before prepare(), or null for none. */
    val seekBeforePrepareMs: Long?,
    /** Set SeekParameters.PREVIOUS_SYNC before that seek. */
    val previousSync: Boolean
) {
    companion object {
        fun of(resumePositionMs: Long): StartSeekPlan =
            if (resumePositionMs > 0L) {
                StartSeekPlan(startPositionInMediaItem = null, seekBeforePrepareMs = resumePositionMs, previousSync = true)
            } else {
                StartSeekPlan(startPositionInMediaItem = 0L, seekBeforePrepareMs = null, previousSync = false)
            }
    }
}

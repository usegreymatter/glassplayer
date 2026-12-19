package com.glassplayer.tv.hub.ui

/** Detail action row, in display order. */
internal enum class DetailAction { PLAY, VERSIONS, MY_LIST, TRAILER, MORE, START_OVER }

internal data class DetailActionSlot(val action: DetailAction, val enabled: Boolean = true)

/**
 * The row's slots. The first five exist from the first frame and never move: PLAY becomes Cancel in place,
 * TRAILER stays disabled until a key is known. START_OVER is only known once saved progress has loaded, so it
 * is last, where appearing or leaving cannot shift another button.
 */
internal fun detailActionSlots(
    trailerKey: String?,
    canStartOver: Boolean,
    isResolving: Boolean
): List<DetailActionSlot> = buildList {
    add(DetailActionSlot(DetailAction.PLAY))
    add(DetailActionSlot(DetailAction.VERSIONS))
    add(DetailActionSlot(DetailAction.MY_LIST))
    add(DetailActionSlot(DetailAction.TRAILER, enabled = !trailerKey.isNullOrBlank()))
    add(DetailActionSlot(DetailAction.MORE))
    if (canStartOver && !isResolving) add(DetailActionSlot(DetailAction.START_OVER))
}

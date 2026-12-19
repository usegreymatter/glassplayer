package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.browse.BrowseTile

/** The Browse tab's routes. Each carries its own transition key, so the nav host needs one branch for all of them. */
sealed interface BrowseRoute : HubRoute {
    val transitionKey: String

    data object Main : BrowseRoute {
        override val transitionKey = "browse"
    }

    data class Grid(val tile: BrowseTile) : BrowseRoute {
        override val transitionKey get() = "browse_grid_${tile.id}"
    }

    data object Pick : BrowseRoute {
        override val transitionKey = "browse_pick"
    }
}

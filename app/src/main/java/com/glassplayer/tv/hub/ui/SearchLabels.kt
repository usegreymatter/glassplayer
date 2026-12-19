package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.TmdbClient

/**
 * Localised name of a mood vibe. The Search screen and the view model both resolve headings through
 * this, so the selected chip still matches the active heading in every language.
 */
internal val TmdbClient.DiscoveryVibe.labelRes: Int
    get() = when (this) {
        TmdbClient.DiscoveryVibe.HIDDEN_GEMS -> R.string.home_vibe_hidden_gems
        TmdbClient.DiscoveryVibe.QUICK_WATCH -> R.string.home_vibe_quick_watch
        TmdbClient.DiscoveryVibe.CRITICS_8_PLUS -> R.string.home_vibe_critics
        TmdbClient.DiscoveryVibe.MIND_BENDING -> R.string.home_vibe_mind_bending
        TmdbClient.DiscoveryVibe.FEEL_GOOD -> R.string.home_vibe_feel_good
        TmdbClient.DiscoveryVibe.EDGE_OF_SEAT -> R.string.home_vibe_edge_of_seat
    }

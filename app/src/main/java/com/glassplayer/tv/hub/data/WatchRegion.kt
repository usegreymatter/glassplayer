package com.glassplayer.tv.hub.data

/**
 * Watch region for provider availability. A stored (user-set) region always wins; the device country is used only
 * when nothing valid is stored; anything unusable falls back to US. Pure: never writes the pref.
 * (The age-rating country stays "US" elsewhere.)
 */
fun resolveWatchRegion(stored: String?, deviceCountry: String?): String {
    fun valid(v: String?): String? = v?.trim()?.uppercase()?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }
    return valid(stored) ?: valid(deviceCountry) ?: "US"
}

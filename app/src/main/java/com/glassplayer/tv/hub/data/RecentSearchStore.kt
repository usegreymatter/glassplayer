package com.glassplayer.tv.hub.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/** How many recent searches each profile keeps. */
internal const val RECENT_SEARCH_LIMIT = 20

/** Most recent first; the same words in another case move to the front instead of appearing twice. */
internal fun addRecentSearch(current: List<String>, query: String): List<String> {
    val clean = query.trim()
    if (clean.isEmpty()) return current
    return (listOf(clean) + current.filterNot { it.equals(clean, ignoreCase = true) }).take(RECENT_SEARCH_LIMIT)
}

/**
 * Local recent searches, one list per profile. Every call names the profile, so a Kids profile can never read
 * another profile's list. [recents] is the list of the profile last passed to [show].
 */
class RecentSearchStore(
    private val read: (key: String) -> String?,
    private val write: (key: String, value: String?) -> Unit
) {
    private var shownProfileId: String? = null
    private val _recents = MutableStateFlow<List<String>>(emptyList())
    val recents: StateFlow<List<String>> = _recents.asStateFlow()

    fun list(profileId: String): List<String> = runCatching {
        val stored = JSONArray(read(key(profileId)) ?: return emptyList())
        List(stored.length()) { stored.getString(it) }
    }.getOrDefault(emptyList())

    private var shownHidden = false

    /** [hidden] (Kids): the list stays stored, is not shown, and takes no new words. */
    fun show(profileId: String, hidden: Boolean = false) {
        shownProfileId = profileId
        shownHidden = hidden
        _recents.value = if (hidden) emptyList() else list(profileId)
    }

    fun add(profileId: String, query: String) {
        if (profileId == shownProfileId && shownHidden) return
        write(key(profileId), JSONArray(addRecentSearch(list(profileId), query)).toString())
        if (profileId == shownProfileId) show(profileId)
    }

    fun clear(profileId: String) {
        write(key(profileId), null)
        if (profileId == shownProfileId) show(profileId, shownHidden)
    }

    private fun key(profileId: String) = "recent_$profileId"

    companion object {
        fun from(context: Context): RecentSearchStore {
            val prefs by lazy { context.getSharedPreferences("glassplayer_recent_searches", Context.MODE_PRIVATE) }
            return RecentSearchStore(
                read = { prefs.getString(it, null) },
                write = { key, value -> prefs.edit().putString(key, value).apply() }
            )
        }
    }
}

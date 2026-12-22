package com.glassplayer.tv.hub.data

import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Keeps the default profile's list on the TV in step with Trakt. Holds no state: the store and [dir]
 * are the only memory. A removal reaches Trakt only through [toggle]. Every check, read and change of
 * the store happens under the store's own lock, which is never held during a network call.
 */
class TvWatchlistSync(
    private val store: WatchProgressStore,
    private val dir: File,
    private val trakt: TraktClient,
    private val session: TraktCaller,
    private val loginGeneration: () -> Long = { 0L },
    private val clientId: () -> String
) {
    private val main = ProfileStore.DEFAULT_PROFILE_ID
    private val backup: File get() = File(dir, "watchlist_before_sync.json")

    /** New state of the title (true = saved), or null when [profileId] is no longer active. */
    fun toggle(item: WatchlistItem, profileId: String): Boolean? {
        synchronized(store) {
            if (store.getActiveProfileId() != profileId) return null
            val saved = !store.isInWatchlist(item.tmdbId, item.mediaType)
            val applied = if (saved) store.addToWatchlist(item, profileId)
            else store.removeFromWatchlist(item.tmdbId, item.mediaType, profileId)
            if (!applied) return null
            if (profileId == main) record(library(), item, saved)
            return saved
        }
    }

    /** Runs [save], which stores a new login, after forgetting what the previous one left behind. */
    fun <T> newSignIn(save: () -> T): T = synchronized(store) {
        val folder = File(dir, "profile-$main")
        for (file in listOf(File(folder, "taps.json"), File(folder, "watchlist.json"))) {
            if (!file.delete() && file.exists()) throw IOException("Could not delete ${file.path}")
        }
        if (backup.exists()) {
            val kept = generateSequence(System.currentTimeMillis()) { it + 1 } // a free name
                .map { File(dir, "watchlist_before_sync.$it.json") }.first { !it.exists() }
            if (!backup.renameTo(kept)) throw IOException("Could not rename ${backup.path}")
        }
        save()
    }

    /** Number of titles added to or removed from the TV's list, or null when it could not finish. */
    suspend fun run(): Int? {
        if (!mainActive()) return null
        val login = loginGeneration() // the TV's list is left alone once this moves
        return try {
            val pulled = HashMap<String, MediaItemMeta>()
            val library = library { list -> list.forEach { pulled[key(it.mediaType, it.tmdbId)] = it } }
            if (!backup.exists() && !firstRun(library, login)) return null
            if (!library.sync()) return null
            follow(library, pulled, login)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Queues the titles saved only on the TV. The backup is written last and marks this step as done. */
    private suspend fun firstRun(library: LibrarySync, login: Long): Boolean {
        val onTrakt = session.authedCall { trakt.pullWatchlist(clientId(), it, failOnError = true) }
            .mapTo(HashSet()) { key(it.mediaType, it.tmdbId) }
        synchronized(store) {
            if (!mainActive() || loginGeneration() != login) return false
            // Asked again under the lock: another run may have finished the first sync during the pull.
            if (backup.exists()) return true
            val saved = store.getWatchlist()
            saved.filter { key(it.mediaType, it.tmdbId) !in onTrakt }.forEach { record(library, it, true) }
            writeBackup(saved)
        }
        return true
    }

    /** Makes the TV's list match the synced one. Items that stay are left as they are. */
    private fun follow(library: LibrarySync, pulled: Map<String, MediaItemMeta>, login: Long): Int? {
        synchronized(store) {
            if (!mainActive() || loginGeneration() != login) return null
            val wanted = library.watchlist()
            val kept = HashSet<String>()
            var changed = 0
            for (item in store.getWatchlist()) {
                val key = key(item.mediaType, item.tmdbId)
                if (key in wanted) kept += key
                else if (store.removeFromWatchlist(item.tmdbId, item.mediaType, main)) changed++
            }
            for (key in wanted - kept) {
                val meta = pulled[key] ?: continue
                val item = WatchlistItem(
                    tmdbId = meta.tmdbId,
                    mediaType = meta.mediaType,
                    title = meta.title,
                    posterPath = meta.posterPath,
                    year = meta.year?.toString()
                )
                if (store.addToWatchlist(item, main)) changed++
            }
            return changed
        }
    }

    private fun library(onPulled: (List<MediaItemMeta>) -> Unit = {}) =
        LibrarySync(main, main, dir, trakt, session, clientId(), onPulled)

    /** A title Trakt cannot hold (other type, or no id) stays out of the taps. */
    private fun record(library: LibrarySync, item: WatchlistItem, saved: Boolean) {
        val type = item.mediaType.lowercase()
        if (item.tmdbId <= 0 || (type != "movie" && type != "tv")) return
        if (saved) library.tapAdd(type, item.tmdbId) else library.tapRemove(type, item.tmdbId)
    }

    private fun writeBackup(items: List<WatchlistItem>) {
        dir.mkdirs()
        val temp = File(dir, "${backup.name}.${System.nanoTime()}.tmp")
        temp.writeText(WatchProgressStore.encodeWatchlistJson(items))
        if (!temp.renameTo(backup)) throw IOException("Could not write ${backup.path}")
    }

    private fun mainActive(): Boolean = store.getActiveProfileId() == main

    private fun key(mediaType: String, tmdbId: Int): String = "${mediaType.lowercase()}:$tmdbId"
}

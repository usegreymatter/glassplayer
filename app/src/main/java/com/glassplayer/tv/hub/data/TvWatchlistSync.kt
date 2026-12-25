package com.glassplayer.tv.hub.data

import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Keeps the default profile's list on the TV in step with Trakt. Holds no state: the store and [dir]
 * are the only memory. One login, one folder: each sign-in gets a new one, and a run keeps the folder
 * and the login it started with, so one account's sync state never reaches the next one. A removal
 * reaches Trakt only through [toggle]. Every check, read and change of the store or the folders
 * happens under one lock of the process, then the store's own; neither is held during a network call.
 */
class TvWatchlistSync(
    private val store: WatchProgressStore,
    private val dir: File,
    private val trakt: TraktClient,
    private val session: TraktCaller,
    private val loginGeneration: () -> Long = { 0L },
    /** Runs a memory change of the TV's list unless the login moved on; atomic with a disconnect in the hub. */
    private val ifLogin: (Long, () -> Unit) -> Boolean = { login, change ->
        (loginGeneration() == login).also { if (it) change() }
    },
    /** Best-effort TMDB `(posterPath, backdropPath)` lookup; failures leave the pulled entry intact. */
    private val enrichArt: suspend (mediaType: String, tmdbId: Int) -> Pair<String?, String?>? = { _, _ -> null },
    private val clientId: () -> String
) {
    private val main = ProfileStore.DEFAULT_PROFILE_ID

    /**
     * New state of the title (true = saved), or null when nothing changed: [profileId] is no longer active,
     * an add was overtaken by another login, [mayWrite] refused, or the save failed. [login] is the login at
     * the time of the tap. An overtaken removal changes the TV and is not recorded; an overtaken add is
     * dropped, because the next account's first sync would send it from the TV's list.
     *
     * A Kids tap carries [WatchlistItem.localOnly] and is never recorded, so it never reaches Trakt.
     * [mayWrite] is asked at the write itself, under the store's lock: it must only compare values that
     * were captured at tap time.
     */
    fun toggle(
        item: WatchlistItem,
        profileId: String,
        login: Long = loginGeneration(),
        mayWrite: (adding: Boolean) -> Boolean = { true }
    ): Boolean? {
        locked {
            if (store.getActiveProfileId() != profileId) return null
            val saved = !store.isInWatchlist(item.tmdbId, item.mediaType)
            if (saved && profileId == main && loginGeneration() != login) return null
            // The default profile's add also passes the login gate: a disconnect does not wait for this lock.
            val gate: (() -> Unit) -> Boolean = { change ->
                if (!mayWrite(saved)) false
                else if (saved && profileId == main) ifLogin(login, change)
                else { change(); true }
            }
            val applied = if (saved) store.addToWatchlist(item, profileId, gate)
            // A Kids removal is never sent, so the default profile marks it to stop a sync undoing it.
            else store.removeFromWatchlist(item.tmdbId, item.mediaType, profileId, item.localOnly && profileId == main, gate)
            if (!applied) return null
            if (!item.localOnly && profileId == main && loginGeneration() == login) {
                record(library(folder(latestLink())), item, saved)
            }
            return saved
        }
    }

    /** Runs [save], which stores a new login, in a fresh folder. A refused or failed save leaves none. */
    fun newSignIn(save: () -> Boolean): Boolean = locked {
        val next = folder(latestLink() + 1)
        if (!next.mkdirs()) throw IOException("Could not create ${next.path}")
        var saved = false
        try { saved = save() } finally { if (!saved) next.delete() }
        saved
    }

    /** Number of titles added to or removed from the TV's list, or null when it could not finish. */
    suspend fun run(login: Long = loginGeneration()): Int? {
        // [login] is the one the work was asked under: a dead one stops here, before any request.
        val folder = locked {
            if (!mainActive() || loginGeneration() != login) return null
            folder(latestLink())
        }
        return try {
            val pulled = HashMap<String, MediaItemMeta>()
            val caller = callerFor(login)
            val library = library(folder, caller) { list -> list.forEach { pulled[key(it.mediaType, it.tmdbId)] = it } }
            if (!backup(folder).exists() && !firstRun(library, caller, folder, login)) return null
            if (!library.sync()) return null
            val enriched = enrichPulledArt(pulled, login) ?: return null
            follow(library, enriched, login)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Fills missing posters for newly pulled titles outside every lock; lookup failures never fail the sync. */
    private suspend fun enrichPulledArt(
        pulled: Map<String, MediaItemMeta>,
        login: Long
    ): Map<String, MediaItemMeta>? {
        if (pulled.isEmpty()) return pulled
        val skipKeys = locked {
            if (!mainActive() || loginGeneration() != login) return null
            store.getWatchlist().mapNotNullTo(HashSet()) { item ->
                if (!item.posterPath.isNullOrBlank()) key(item.mediaType, item.tmdbId) else null
            }
        }
        val out = HashMap<String, MediaItemMeta>(pulled.size)
        for ((itemKey, meta) in pulled) {
            if (!meta.posterPath.isNullOrBlank() || meta.tmdbId <= 0 || itemKey in skipKeys) {
                out[itemKey] = meta
                continue
            }
            val type = meta.mediaType.lowercase()
            val art = try {
                enrichArt(type, meta.tmdbId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            out[itemKey] = if (art == null) meta else meta.copy(
                posterPath = art.first?.takeIf { it.isNotBlank() } ?: meta.posterPath,
                backdropPath = meta.backdropPath?.takeIf { it.isNotBlank() }
                    ?: art.second?.takeIf { it.isNotBlank() } ?: meta.backdropPath
            )
        }
        return out
    }

    /** Queues the titles saved only on the TV. The backup is written last and marks this step as done. */
    private suspend fun firstRun(library: LibrarySync, caller: TraktCaller, folder: File, login: Long): Boolean {
        val onTrakt = caller.authedCall { trakt.pullWatchlist(clientId(), it, failOnError = true) }
            .mapTo(HashSet()) { key(it.mediaType, it.tmdbId) }
        locked {
            if (!mainActive() || loginGeneration() != login) return false
            // Asked again under the lock: another run may have finished the first sync during the pull.
            if (backup(folder).exists()) return true
            val saved = store.getWatchlist()
            saved.filter { !it.localOnly && key(it.mediaType, it.tmdbId) !in onTrakt }.forEach { record(library, it, true) }
            writeBackup(folder, saved)
        }
        return true
    }

    /** Makes the TV's list match the synced one. Items that stay are left as they are. */
    private fun follow(library: LibrarySync, pulled: Map<String, MediaItemMeta>, login: Long): Int? {
        locked {
            if (!mainActive() || loginGeneration() != login) return null
            val wanted = library.watchlist()
            val kept = HashSet<String>()
            var changed = 0
            for (item in store.getWatchlist()) {
                val key = key(item.mediaType, item.tmdbId)
                if (key in wanted || item.localOnly || !traktHolds(item)) {
                    kept += key
                    val freshPoster = pulled[key]?.posterPath?.takeIf { it.isNotBlank() }
                    if (!item.localOnly && key in wanted && item.posterPath.isNullOrBlank() && freshPoster != null &&
                        store.addToWatchlist(item.copy(posterPath = freshPoster), main) { ifLogin(login, it) }
                    ) changed++
                } else if (store.removeFromWatchlist(item.tmdbId, item.mediaType, main) { ifLogin(login, it) }) changed++
            }
            for (key in wanted - kept) {
                val meta = pulled[key] ?: continue
                if (store.isKeptOut(meta.tmdbId, meta.mediaType)) continue
                val item = WatchlistItem(tmdbId = meta.tmdbId, mediaType = meta.mediaType,
                    title = meta.title, posterPath = meta.posterPath, year = meta.year?.toString())
                if (store.addToWatchlist(item, main) { ifLogin(login, it) }) changed++
            }
            return changed
        }
    }

    /** [session], refusing to send anything once the login has moved on from [login]. */
    private fun callerFor(login: Long): TraktCaller = object : TraktCaller {
        override suspend fun <T> authedCall(block: suspend (String) -> T): T {
            val guarded: suspend (String) -> T = {
                // The lock waits out a sign-in being saved: its token is readable before the generation moves.
                if (!locked { loginGeneration() == login }) throw TraktSignedOutException()
                block(it)
            }
            // Bound to [login], the TV's session refuses before it looks up or renews a token.
            return if (session is TvTraktSession) session.call(login) { guarded(it.traktAccessToken.orEmpty()) }
            else session.authedCall(guarded)
        }
    }

    /** The process lock first: every ViewModel has its own store, and all of them share [dir]. */
    private inline fun <T> locked(block: () -> T): T = synchronized(OWNER) { synchronized(store) { block() } }

    private fun library(folder: File, caller: TraktCaller = session, onPulled: (List<MediaItemMeta>) -> Unit = {}) =
        LibrarySync(main, main, folder, trakt, caller, clientId(), onPulled)

    /** The number of the newest sign-in folder; 0 stands for [dir] itself. */
    private fun latestLink(): Int =
        dir.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("link-") }
            .mapNotNull { it.name.removePrefix("link-").toIntOrNull() }.maxOrNull() ?: 0

    private fun folder(link: Int): File = if (link == 0) dir else File(dir, "link-$link")

    private fun backup(folder: File): File = File(folder, "watchlist_before_sync.json")

    /** A title of another type, or with no id, cannot be on Trakt: it stays on the TV, out of the taps. */
    private fun traktHolds(item: WatchlistItem): Boolean =
        item.tmdbId > 0 && item.mediaType.lowercase().let { it == "movie" || it == "tv" }

    private fun record(library: LibrarySync, item: WatchlistItem, saved: Boolean) {
        if (!traktHolds(item)) return
        val type = item.mediaType.lowercase()
        if (saved) library.tapAdd(type, item.tmdbId) else library.tapRemove(type, item.tmdbId)
    }

    private fun writeBackup(folder: File, items: List<WatchlistItem>) {
        folder.mkdirs()
        val backup = backup(folder)
        val temp = File(folder, "${backup.name}.${System.nanoTime()}.tmp")
        temp.writeText(WatchProgressStore.encodeWatchlistJson(items))
        if (!temp.renameTo(backup)) throw IOException("Could not write ${backup.path}")
    }

    private fun mainActive(): Boolean = store.getActiveProfileId() == main

    private fun key(mediaType: String, tmdbId: Int): String = "${mediaType.lowercase()}:$tmdbId"

    private companion object {
        /** A plain monitor: holds no store and no Context. */
        val OWNER = Any()
    }
}

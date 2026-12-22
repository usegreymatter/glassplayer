package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Watchlist and position sync for one profile. Trakt is the master: this device keeps a copy, plus the
 * owner's own taps that Trakt has not confirmed yet. A removal can only come from a tap.
 */
class LibrarySync(
    private val profileId: String,
    private val linkedProfileId: String?,
    private val dir: File,
    private val trakt: TraktClient,
    private val session: TraktCaller,
    private val clientId: String,
    private val onPulled: (List<MediaItemMeta>) -> Unit = {}
) {
    init {
        require(profileId.isNotBlank() && profileId != "." && profileId != ".." &&
            '/' !in profileId && '\\' !in profileId) { "Bad profile name: $profileId" }
    }

    private val folder: File get() = File(dir, "profile-$profileId")
    private val copyFile: File get() = File(folder, "watchlist.json")
    private val tapsFile: File get() = File(folder, "taps.json")
    private val linked: Boolean get() = profileId.isNotBlank() && profileId == linkedProfileId

    fun tapAdd(mediaType: String, tmdbId: Int): Unit = tap(mediaType, tmdbId, "add")
    fun tapRemove(mediaType: String, tmdbId: Int): Unit = tap(mediaType, tmdbId, "remove")

    /** Keys such as `movie:603` or `tv:1399`: the saved copy with the waiting taps on top. */
    fun watchlist(): Set<String> = synchronized(lock) {
        val keys = readCopy().toMutableSet()
        for ((key, word) in readTaps()) when (word) {
            "add" -> keys += key
            "remove" -> keys -= key
        }
        keys
    }

    /** Position only; history is Trakt's own business. False when it could not be sent. */
    suspend fun reportPosition(entry: WatchProgressEntry, stopped: Boolean): Boolean {
        if (!linked) return false // an unlinked profile never reaches Trakt
        val key = "${folder.absolutePath}|${entry.storageKey}"
        val always = stopped && entry.durationMs > 0L && entry.progressPercent >= 80f
        if (!always && sentPositions[key] == entry.positionMs) return true
        val ok = attempt {
            session.authedCall { trakt.scrobble(if (stopped) "stop" else "pause", entry, clientId, it) }
        }
        if (ok) sentPositions[key] = entry.positionMs
        return ok
    }

    /** False when anything failed. A failure keeps the unsent taps; a failed pull keeps the copy. */
    suspend fun sync(): Boolean {
        if (!linked) return false
        return syncMutex.withLock { attempt { sendTaps() && pull() } }
    }

    /** A failure of any kind is `false`; cancellation is not a failure. */
    private suspend fun attempt(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /** The file lock is never held during a network call. A temporary failure throws and keeps the tap. */
    private suspend fun sendTaps(): Boolean {
        for (key in synchronized(lock) { readTaps().keys.toList() }) {
            // Read again just before sending: the owner may have changed this tap meanwhile.
            val word = synchronized(lock) { readTaps()[key] } ?: continue
            val (type, idText) = key.split(':')
            val id = idText.toInt()
            val accepted = session.authedCall {
                // Caught around the request alone: a failed token refresh says nothing about this tap.
                try {
                    if (word == "add") trakt.addToWatchlist(clientId, it, id, type)
                    else trakt.removeFromWatchlist(clientId, it, id, type)
                    true
                } catch (e: TraktException) {
                    // Only 400, 404 and 422 are a refusal for good; a 401 goes on to be refreshed and retried.
                    if (e.httpCode !in listOf(400, 404, 422)) throw e
                    false
                }
            }
            // Success: the copy follows first, then the tap is dropped. A refusal leaves the copy alone.
            // A tap cancelled meanwhile by a newer unlinked one must not overwrite the copy.
            if (accepted) synchronized(lock) {
                if (key !in readTaps()) return@synchronized
                val keys = readCopy()
                writeCopy(if (word == "add") keys + key else keys - key)
            }
            dropTap(key, word)
        }
        return true
    }

    /** The copy becomes exactly the master list; watchlist() lays any waiting taps on top. */
    private suspend fun pull(): Boolean {
        val pulled = session.authedCall { trakt.pullWatchlist(clientId, it, failOnError = true) }
        synchronized(lock) { writeCopy(pulled.mapTo(mutableSetOf()) { "${it.mediaType}:${it.tmdbId}" }) }
        onPulled(pulled)
        return true
    }

    private fun tap(mediaType: String, tmdbId: Int, word: String) {
        require(tmdbId > 0 && (mediaType == "movie" || mediaType == "tv")) { "Bad key: $mediaType:$tmdbId" }
        val key = "$mediaType:$tmdbId"
        synchronized(lock) {
            if (linked) {
                val taps = readTaps().toMutableMap()
                taps[key] = word // a newer tap replaces the older one
                writeJson(tapsFile, JSONObject(taps))
            } else {
                // Unlinked: never saves a waiting tap, but cancels an older one for this title.
                // Cancel first, so a crash between the two writes cannot leave the old tap behind.
                val taps = readTaps()
                if (key in taps) writeJson(tapsFile, JSONObject(taps - key))
                val keys = readCopy().toMutableSet()
                if (word == "add") keys += key else keys -= key
                writeCopy(keys)
            }
        }
    }

    private fun writeCopy(keys: Set<String>) = writeJson(copyFile, JSONObject().apply { keys.forEach { put(it, true) } })

    /** Drops the tap only while it is still the same word; a tap changed meanwhile stays. */
    private fun dropTap(key: String, word: String) = synchronized(lock) {
        val taps = readTaps().toMutableMap()
        if (taps[key] == word) {
            taps.remove(key)
            writeJson(tapsFile, JSONObject(taps))
        }
    }

    private fun readCopy(): Set<String> = readJson(copyFile).keys.filterTo(mutableSetOf()) { isValidKey(it) }

    private fun readTaps(): Map<String, String> = readJson(tapsFile)
        .filterKeys { isValidKey(it) }
        .filterValues { it == "add" || it == "remove" }

    /** A missing, blank, damaged or wrongly shaped file means "nothing saved". */
    private fun readJson(file: File): Map<String, String> = try {
        val text = file.readText()
        if (text.isBlank()) emptyMap() else {
            val json = JSONObject(text)
            json.keys().asSequence().toList().associateWith { json.opt(it) as? String ?: "" }
        }
    } catch (e: Exception) {
        emptyMap()
    }

    /** Temporary file next to the target, then rename over it. Fails loudly when the rename fails. */
    private fun writeJson(target: File, json: JSONObject) {
        folder.mkdirs()
        val temp = File(folder, "${target.name}.${System.nanoTime()}.tmp")
        temp.writeText(json.toString(2))
        if (!temp.renameTo(target)) throw java.io.IOException("Could not rename ${temp.path} over ${target.path}")
    }

    private fun isValidKey(key: String): Boolean {
        val parts = key.split(':')
        if (parts.size != 2) return false
        val (type, id) = parts
        if (type != "movie" && type != "tv") return false
        return id.toIntOrNull()?.let { it > 0 } == true
    }

    private companion object {
        /** One plain lock for every instance; never held during a network call. */
        val lock = Any()

        /** One sync at a time in the whole process. */
        val syncMutex = Mutex()

        /** Last positionMs sent successfully per profile folder, title and episode. */
        val sentPositions = ConcurrentHashMap<String, Long>()
    }
}

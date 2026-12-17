package com.glassplayer.tv.hub.data

/**
 * Pure (Android-free) Watch Next logic so profile isolation is JVM-testable.
 *
 * Provider IDs embed the profile id, so two profiles never share a row, and a full
 * reconcile against the rows that currently exist removes every row that does not
 * belong to the active profile's desired set (including legacy un-prefixed ids and
 * the "history is empty" case).
 */
object WatchNextPlan {

    const val MAX_ENTRIES = 8
    private const val PREFIX = "profile:"

    /** Profile-scoped internal provider id, e.g. `profile:abc:movie:101`. */
    fun providerId(profileId: String, mediaType: String, tmdbId: Int): String =
        "$PREFIX$profileId:${mediaType.lowercase()}:$tmdbId"

    /** Entries eligible for Watch Next: unfinished, started, newest first, capped. */
    fun select(entries: List<WatchProgressEntry>): List<WatchProgressEntry> =
        entries
            .filter { !it.isCompleted && it.positionMs > 0L }
            .sortedByDescending { it.updatedAtMs }
            .take(MAX_ENTRIES)

    data class Reconcile(
        /** Existing provider ids to delete (other profiles, legacy ids, stale rows). */
        val remove: Set<String>,
        /** Provider ids to insert or update for the active profile. */
        val upsert: List<String>
    )

    /**
     * @param desired provider ids (already profile-scoped) the active profile should show
     * @param existing provider ids currently present for this app
     */
    fun reconcile(desired: List<String>, existing: Collection<String>): Reconcile {
        val want = desired.toSet()
        return Reconcile(
            remove = existing.filter { it !in want }.toSet(),
            upsert = desired.distinct()
        )
    }
}

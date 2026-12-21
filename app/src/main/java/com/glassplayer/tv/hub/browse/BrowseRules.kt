package com.glassplayer.tv.hub.browse

import com.glassplayer.tv.hub.data.BrowseQuery
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.policy.ViewerGate
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.joinMeta
import java.time.LocalDate
import java.util.Locale

/** Rated below 5.0 by at least 50 people: not worth a tile. Titles with few votes are left alone. */
fun isPoorlyRated(item: MediaItemMeta): Boolean = item.voteCount >= 50 && item.rating < 5.0

/** Same shape as the view model's watched keys. */
private fun titleKey(mediaType: String, tmdbId: Int) = "${mediaType.lowercase()}:$tmdbId"

/** Titles a quick pick must never offer: watched (movies at 90% or more, finished shows) and Continue Watching. */
fun excludedFromPicks(
    entries: List<WatchProgressEntry>,
    continueWatching: List<WatchProgressEntry>,
    watchedKeys: Set<String>
): Set<String> = buildSet {
    addAll(watchedKeys)
    entries.filter { it.isCompleted && !it.mediaType.equals("tv", ignoreCase = true) }
        .forEach { add(titleKey(it.mediaType, it.tmdbId)) }
    continueWatching.forEach { add(titleKey(it.mediaType, it.tmdbId)) }
}

fun eligiblePicks(items: List<MediaItemMeta>, excluded: Set<String>, kidsOnly: Boolean): List<MediaItemMeta> =
    items.filter { item ->
        titleKey(item.mediaType, item.tmdbId) !in excluded &&
            !isPoorlyRated(item) &&
            (!kidsOnly || ViewerGate.isAllowedForKids(item))
    }.distinctBy { titleKey(it.mediaType, it.tmdbId) }

/** The quick-pick strip. Exactly one action is the filled primary. */
enum class QuickAction(val filled: Boolean) { JUST_PLAY(true), HELP_PICK(false) }

enum class PickTime(private val minRuntime: Int?, private val maxRuntime: Int?) {
    UNDER_90(40, 89), // the floor keeps shorts out
    ABOUT_2H(90, 150),
    ANY(null, null);

    fun accepts(runtimeMin: Int?): Boolean = when {
        minRuntime == null && maxRuntime == null -> true
        runtimeMin == null -> false
        else -> runtimeMin >= (minRuntime ?: 0) && runtimeMin <= (maxRuntime ?: Int.MAX_VALUE)
    }

    internal fun queryParams(): Map<String, String> = buildMap {
        minRuntime?.let { put("with_runtime.gte", it.toString()) }
        maxRuntime?.let { put("with_runtime.lte", it.toString()) }
    }
}

enum class PickWho { ME, FAMILY, KIDS }

enum class PickStep { MOOD, TIME, WHO, DONE }

/** "Help me pick tonight": the answers so far. A Kids profile is never asked who is watching. */
data class PickAnswers(val mood: BrowseTile? = null, val time: PickTime? = null, val who: PickWho? = null) {
    val step: PickStep
        get() = when {
            mood == null -> PickStep.MOOD
            time == null -> PickStep.TIME
            who == null -> PickStep.WHO
            else -> PickStep.DONE
        }

    fun withTime(answer: PickTime, kidsViewer: Boolean): PickAnswers =
        copy(time = answer, who = if (kidsViewer) PickWho.KIDS else null)

    /** One question back; null when Back should leave the screen. */
    fun back(kidsViewer: Boolean): PickAnswers? = when (step) {
        PickStep.MOOD -> null
        PickStep.TIME -> PickAnswers()
        PickStep.WHO -> copy(time = null)
        PickStep.DONE -> if (kidsViewer) copy(time = null, who = null) else copy(who = null)
    }
}

/** Kids get genre "moods"; adults get the discovery moods except the runtime one, which is its own question. */
fun pickMoodOptions(kidsViewer: Boolean): List<BrowseTile> =
    if (kidsViewer) {
        BrowseCatalog.KIDS_GENRE_IDS.filter { it != BrowseCatalog.KIDS_TV_GENRE }.map { BrowseTile.Genre(it) }
    } else {
        BrowseCatalog.rows(kids = false).first { it.kind == BrowseRowKind.MOODS }.tiles
            .filter { it is BrowseTile.Mood && it.vibe.maxRuntimeMin == null }
    }

/** Movie discover query for finished answers; null when unfinished, or when a Kids viewer's answers are not kid-safe. */
fun pickQuery(answers: PickAnswers, page: Int, today: LocalDate, kidsViewer: Boolean): BrowseQuery? {
    val mood = answers.mood ?: return null
    val time = answers.time ?: return null
    val who = answers.who ?: return null
    if (kidsViewer && (who != PickWho.KIDS || !BrowseCatalog.allows(mood, kids = true))) return null
    val vibe = (mood as? BrowseTile.Mood)?.vibe
    val genre = (mood as? BrowseTile.Genre)?.genreId?.toString()
    val params = linkedMapOf("page" to page.coerceAtLeast(1).toString(), "sort_by" to (vibe?.sortBy ?: "popularity.desc"))
    params.putAll(time.queryParams())
    if (vibe != null) {
        params["vote_average.gte"] = vibe.minRating.toString()
        params["vote_count.gte"] = vibe.minVotes.toString()
        vibe.maxVotes?.let { params["vote_count.lte"] = it.toString() }
    }
    // An adult mood's genres are dropped for a Kids audience: only its quality bar carries over.
    if (who == PickWho.KIDS) return BrowseQuery("movie", params, kidsGenres = genre ?: "10751|16")
    params["include_adult"] = "false"
    params["release_date.lte"] = today.toString()
    (vibe?.movieGenres ?: genre)?.let { params["with_genres"] = it }
    if (who == PickWho.FAMILY) {
        params["certification_country"] = "US"
        params["certification.lte"] = "PG-13"
    }
    return BrowseQuery("movie", params)
}

/** "Feel-Good · 1 h 42 m · ★ 7.8 · 2019", leaving out whatever the title does not have. */
fun pickReason(
    item: MediaItemMeta,
    moodLabel: String?,
    runtimeLabel: (hours: Int, minutes: Int) -> String,
    lang: LabelLang = LabelLang.EN
): String =
    joinMeta(
        listOfNotNull(
            moodLabel?.takeIf { it.isNotBlank() },
            item.runtimeMin?.takeIf { it > 0 }?.let { runtimeLabel(it / 60, it % 60) },
            item.rating.takeIf { it > 0.0 }?.let { String.format(Locale.US, "★ %.1f", it) },
            item.year?.toString()
        ),
        lang
    )

/** Where focus lands on the Browse tab: [row] -1 is the quick-pick strip. */
data class BrowseFocusTarget(val row: Int, val item: Int)

/** The element [savedId] was, so Back returns to it; the primary action when there is nothing to return to. */
fun browseRestoreTarget(rows: List<BrowseRow>, savedId: String?): BrowseFocusTarget {
    QuickAction.entries.firstOrNull { it.name == savedId }?.let { return BrowseFocusTarget(-1, it.ordinal) }
    rows.forEachIndexed { rowIndex, row ->
        val item = row.tiles.indexOfFirst { it.id == savedId }
        if (item >= 0) return BrowseFocusTarget(rowIndex, item)
    }
    return BrowseFocusTarget(-1, QuickAction.JUST_PLAY.ordinal)
}

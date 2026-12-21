package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.versions.VersionLabels.ltr
import com.glassplayer.tv.hub.versions.VersionLabels.t

/** What the shared versions panel knows about the viewer's TV and language. */
data class VersionsEnv(
    val caps: VersionDisplayCaps,
    val lang: LabelLang
)

/** Plain-language lines for the shared versions panel (EN + AR). No release jargon outside [VersionLabels.details]. */
object VersionsText {
    fun title(lang: LabelLang) = t(lang, "Available versions", "النسخ المتاحة")

    /**
     * "12 versions · 8 ready to play". Derived from the same [Availability] every row uses, so the header can
     * never say "Instant" while a row says it needs a download.
     */
    fun headerSummary(items: List<VersionItem>, lang: LabelLang): String {
        if (items.isEmpty()) return ""
        val ready = items.count { it.availability == Availability.READY }
        val n = items.size
        // Arabic counted nouns change form (1, 2, 3-10, 11+): reuse the one plural rule.
        val total = t(lang, if (n == 1) "1 version" else "$n versions", VersionLabels.copiesLabel(n, LabelLang.AR))
        if (ready == 0) return total
        return joinMeta(listOf(total, t(lang, "$ready ready to play", "${ltr("$ready")} جاهزة للتشغيل")), lang)
    }

    fun seeAllLabel(n: Int, lang: LabelLang) = t(lang, "See all versions ($n)", "عرض كل النسخ (${ltr("$n")})")

    fun backToSimpleLabel(lang: LabelLang) = t(lang, "Simple view", "العرض المبسّط")

    /**
     * Point toward "more" (the reading direction's end) and back toward its start. U+203A/U+2039 are Bidi_Mirrored
     * in Unicode, but verified on the emulator: Compose Text does NOT mirror them when they prefix a string, so
     * "‹" renders the same (pointing left) in Arabic. Anything that must point at the reading start in Arabic
     * therefore picks the glyph by language ([backChevron]) instead of relying on bidi mirroring.
     */
    const val FORWARD_CHEVRON = "›"

    const val BACK_CHEVRON = "‹"

    /**
     * The glyph that prefixes the "Simple view" chip. EN keeps [BACK_CHEVRON] ("‹"); Arabic uses "›" (U+203A) so it
     * points right, toward the start of the line, like the search header's mirrored Back arrow.
     */
    fun backChevron(lang: LabelLang): String = if (lang == LabelLang.AR) FORWARD_CHEVRON else BACK_CHEVRON

    /** Suffix of "See all versions": EN "›"; Arabic "‹" so it points left, toward the end of the line (no auto-mirroring). */
    fun forwardChevron(lang: LabelLang): String = if (lang == LabelLang.AR) BACK_CHEVRON else FORWARD_CHEVRON

    /** Header of the in-player Switch Version sheet. */
    fun switchVersionTitle(lang: LabelLang) = t(lang, "Switch Version", "تبديل النسخة")

    fun switchVersionSubtitle(lang: LabelLang) =
        t(lang, "Pick a faster, sharper or steadier version", "اختر نسخة أسرع أو أوضح أو أكثر استقرارًا")

    fun detailsLabel(open: Boolean, lang: LabelLang) =
        if (open) t(lang, "Hide details", "إخفاء التفاصيل") else t(lang, "Details", "التفاصيل")

    fun playingNowLabel(lang: LabelLang) = t(lang, "Playing now", "قيد التشغيل")

    fun noMatchLabel(lang: LabelLang) = t(lang, "No versions match these filters", "لا توجد نسخ بهذه التصفية")

    fun orderLabel(lang: LabelLang): String = VersionLabels.availabilityLabel(Availability.NEEDS_DOWNLOAD, lang).orEmpty()

    /** Expand/collapse hint at the end of a group header: "Show all 12" / "Show less" / nothing. */
    fun headerAction(group: VersionGroup, lang: LabelLang): String? = when {
        group.showAllCount != null -> VersionLabels.showAllLabel(group.showAllCount!!, lang)
        group.expanded && group.items.size > VersionGrouping.COLLAPSED_COUNT -> VersionLabels.showLessLabel(lang)
        else -> null
    }

    /** "4K · Dolby Vision · Cinema surround" (resolution, HDR, sound; the size sits at the row's end). */
    fun rowTitle(item: VersionItem, lang: LabelLang): String =
        joinMeta(
            listOfNotNull(
                VersionLabels.resolutionLabel(item.resolution, lang),
                VersionLabels.hdrLabel(item.hdr, lang),
                VersionLabels.audioLabel(item.audio, lang)
            ),
            lang
        ).ifEmpty { VersionLabels.sourceLabel(item.source, lang) }

    fun sizeText(item: VersionItem, lang: LabelLang): String? =
        item.sizeBytes?.takeIf { it > 0L }?.let { VersionLabels.formatSize(it) }?.let { if (lang == LabelLang.AR) ltr(it) else it }

    /** Pick-card plain line: resolution · HDR · size · sound. */
    fun pickLine(item: VersionItem, lang: LabelLang): String =
        joinMeta(
            listOfNotNull(
                VersionLabels.resolutionLabel(item.resolution, lang),
                VersionLabels.hdrLabel(item.hdr, lang),
                sizeText(item, lang),
                VersionLabels.audioLabel(item.audio, lang)
            ),
            lang
        )

    /** Dim second line of a compact row: scores, availability, "+N similar", why it looks different on this TV. */
    fun rowMeta(item: VersionItem, env: VersionsEnv, playing: Boolean): String =
        joinMeta(
            listOfNotNull(
                if (playing) playingNowLabel(env.lang) else null,
                VersionLabels.scoreLine(item, env.lang),
                VersionLabels.availabilityLabel(item.availability, env.lang)?.takeIf { item.availability == Availability.READY },
                item.similarCount.takeIf { it > 0 }?.let { VersionLabels.similarLabel(it, env.lang) },
                VersionLabels.displayNote(item, env.caps, env.lang)
            ),
            env.lang
        )
}

/** One filter/sort chip. [key] is stable so focus survives a chip toggling. */
data class VersionChip(val key: String, val label: String, val selected: Boolean, val kind: Kind) {
    enum class Kind { SORT, QUALITY, HDR, SIZE, AUDIO, ARABIC, RESET }
}

object VersionsChips {
    private const val SORT = "sort"
    private const val ARABIC = "ar"
    private const val RESET = "reset"

    private val SORT_ORDER = VersionSort.entries

    internal fun sizeLabel(b: SizeBucket, lang: LabelLang): String = when (b) {
        SizeBucket.UNDER_10 -> t(lang, "Under 10 GB", "أقل من ${ltr("10")} جيجابايت")
        SizeBucket.FROM_10_TO_30 -> t(lang, "10–30 GB", "${ltr("10–30")} جيجابايت")
        SizeBucket.FROM_30_TO_60 -> t(lang, "30–60 GB", "${ltr("30–60")} جيجابايت")
        SizeBucket.OVER_60 -> t(lang, "Over 60 GB", "أكثر من ${ltr("60")} جيجابايت")
    }

    private fun hdrChipLabel(h: HdrType, lang: LabelLang): String = when (h) {
        HdrType.SDR -> t(lang, "Standard colour", "ألوان عادية")
        HdrType.HDR10_PLUS -> t(lang, "Bright colour+", "ألوان زاهية+")
        else -> VersionLabels.hdrLabel(h, lang).orEmpty()
    }

    private val QUALITIES = listOf(ResolutionTier.UHD_4K, ResolutionTier.FHD, ResolutionTier.HD)
    private val AUDIOS = listOf(AudioClass.CINEMA, AudioClass.SURROUND, AudioClass.STEREO)

    /** Sort cycle chip, then quality, colour (only what this TV can show), size, sound, Arabic, and Reset when filtered. */
    fun build(filters: VersionFilterState, caps: VersionDisplayCaps, lang: LabelLang): List<VersionChip> {
        val out = ArrayList<VersionChip>()
        val sortWord = t(lang, "Sort", "ترتيب")
        out += VersionChip(SORT, "$sortWord: ${VersionLabels.sortLabel(filters.sort, lang)}", false, VersionChip.Kind.SORT)
        for (q in QUALITIES) {
            out += VersionChip("q:${q.name}", VersionLabels.resolutionLabel(q, lang).orEmpty(), q in filters.qualities, VersionChip.Kind.QUALITY)
        }
        for (h in VersionFilterState.offeredHdrTypes(caps)) {
            out += VersionChip("h:${h.name}", hdrChipLabel(h, lang), h in filters.hdrTypes, VersionChip.Kind.HDR)
        }
        for (s in SizeBucket.entries) {
            out += VersionChip("s:${s.name}", sizeLabel(s, lang), s in filters.sizes, VersionChip.Kind.SIZE)
        }
        for (a in AUDIOS) {
            out += VersionChip("a:${a.name}", VersionLabels.audioLabel(a, lang), a in filters.audio, VersionChip.Kind.AUDIO)
        }
        out += VersionChip(ARABIC, t(lang, "Arabic", "عربي"), filters.arabicOnly, VersionChip.Kind.ARABIC)
        if (!filters.isDefault) out += VersionChip(RESET, t(lang, "Reset", "إعادة ضبط"), false, VersionChip.Kind.RESET)
        return out
    }

    private fun <E> Set<E>.toggled(e: E): Set<E> = if (e in this) this - e else this + e

    /** The filter state after the viewer pressed the chip with [chipKey]; unknown keys change nothing. */
    fun toggle(filters: VersionFilterState, chipKey: String): VersionFilterState {
        val (kind, name) = chipKey.substringBefore(':') to chipKey.substringAfter(':', "")
        return when {
            chipKey == SORT -> filters.copy(sort = SORT_ORDER[(filters.sort.ordinal + 1) % SORT_ORDER.size])
            chipKey == ARABIC -> filters.copy(arabicOnly = !filters.arabicOnly)
            chipKey == RESET -> VersionFilterState.DEFAULT
            kind == "q" -> ResolutionTier.entries.firstOrNull { it.name == name }?.let { filters.copy(qualities = filters.qualities.toggled(it)) } ?: filters
            kind == "h" -> HdrType.entries.firstOrNull { it.name == name }?.let { filters.copy(hdrTypes = filters.hdrTypes.toggled(it)) } ?: filters
            kind == "s" -> SizeBucket.entries.firstOrNull { it.name == name }?.let { filters.copy(sizes = filters.sizes.toggled(it)) } ?: filters
            kind == "a" -> AudioClass.entries.firstOrNull { it.name == name }?.let { filters.copy(audio = filters.audio.toggled(it)) } ?: filters
            else -> filters
        }
    }
}

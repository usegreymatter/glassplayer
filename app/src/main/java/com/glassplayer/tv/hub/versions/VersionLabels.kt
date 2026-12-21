package com.glassplayer.tv.hub.versions

import java.util.Locale

enum class LabelLang {
    EN, AR;

    companion object {
        fun of(languageTag: String?): LabelLang =
            if (languageTag?.trim()?.lowercase(Locale.ROOT)?.startsWith("ar") == true) AR else EN
    }
}

/**
 * Separator between the parts of a one-line summary ("12 versions · 8 ready"). The one place every meta line gets
 * its separator, so a language can change it without touching call sites.
 *
 * English keeps " · " (U+00B7), byte for byte. Arabic uses the Arabic comma U+060C between two spaces (" ، "):
 * Arabic-Indic digits sit next to the separator ("كوميديا · أفلام · ٢٤ عنوانًا") and a middle dot beside them reads
 * as a zero ("٢٤٠"). The Arabic comma is a punctuation mark that cannot be mistaken for a digit (unlike a dot, a
 * bullet or a vertical bar, which reads as the digit one), and is the ordinary list separator in Arabic. The spaces
 * on both sides are kept so the parts never run together (the separator is a visual divider, not a sentence comma).
 *
 * [wide] is the double-spaced form ("  ·  " / "  ،  ") some hero strips use between a title and its details.
 */
internal fun listSeparator(lang: LabelLang, wide: Boolean = false): String {
    val pad = if (wide) "  " else " "
    val mark = if (lang == LabelLang.AR) "\u060C" else "\u00B7"
    return pad + mark + pad
}

/** [parts] joined with [listSeparator]. */
internal fun joinMeta(parts: Iterable<String>, lang: LabelLang, wide: Boolean = false): String =
    parts.joinToString(listSeparator(lang, wide))

enum class PickKind { BEST_PICTURE, QUICK_START, DATA_SAVER }

/** Second line of a card: technical jargon for people who want it, plus the dim raw filename. */
data class VersionDetails(val technical: String, val filename: String)

/**
 * Plain-language labels (EN + AR) for the version screens. Everything here is pure text: the default labels
 * never contain release jargon (REMUX, WEB-DL, HDR10, Atmos, 5.1 ...); jargon lives only in [details].
 * Latin/number fragments inside Arabic text are wrapped in LTR isolates so they never reorder under RTL.
 */
object VersionLabels {
    private const val LRI = "\u2066"
    private const val PDI = "\u2069"

    internal fun ltr(s: String) = LRI + s + PDI
    internal fun t(lang: LabelLang, en: String, ar: String) = if (lang == LabelLang.AR) ar else en

    fun sourceLabel(source: SourceType, lang: LabelLang): String = when (source) {
        SourceType.REMUX -> t(lang, "Original disc quality", "جودة القرص الأصلية")
        SourceType.WEB -> t(lang, "Streaming quality", "جودة البث")
        SourceType.OTHER -> t(lang, "Standard copy", "نسخة قياسية")
    }

    fun hdrLabel(hdr: HdrType, lang: LabelLang): String? = when (hdr) {
        HdrType.SDR -> null
        HdrType.DV -> if (lang == LabelLang.AR) ltr("Dolby Vision") else "Dolby Vision"
        HdrType.HDR10, HdrType.HDR10_PLUS -> t(lang, "Bright colour (HDR)", "ألوان زاهية (${ltr("HDR")})")
    }

    fun audioLabel(audio: AudioClass, lang: LabelLang): String = when (audio) {
        AudioClass.CINEMA -> t(lang, "Cinema surround", "صوت سينمائي محيطي")
        AudioClass.SURROUND -> t(lang, "Surround", "صوت محيطي")
        AudioClass.STEREO -> t(lang, "Stereo", "ستيريو")
    }

    fun resolutionLabel(res: ResolutionTier, lang: LabelLang): String? = when (res) {
        ResolutionTier.UHD_4K -> if (lang == LabelLang.AR) ltr("4K") else "4K"
        ResolutionTier.FHD -> if (lang == LabelLang.AR) ltr("Full HD") else "Full HD"
        ResolutionTier.HD -> if (lang == LabelLang.AR) ltr("HD") else "HD"
        ResolutionTier.SD -> t(lang, "Standard", "عادية")
        ResolutionTier.UNKNOWN -> null
    }

    /** "4K · Original disc quality · Dolby Vision · Cinema surround" */
    fun plainSummary(item: VersionItem, lang: LabelLang): String = joinMeta(
        listOfNotNull(
            resolutionLabel(item.resolution, lang),
            sourceLabel(item.source, lang),
            hdrLabel(item.hdr, lang),
            audioLabel(item.audio, lang)
        ),
        lang
    )

    fun scoreLine(item: VersionItem, lang: LabelLang): String = when (lang) {
        LabelLang.EN -> "Picture ${item.pictureScore}/10${listSeparator(lang)}Sound ${item.soundScore}/10"
        LabelLang.AR ->
            "الصورة ${ltr("${item.pictureScore}/10")}${listSeparator(lang)}الصوت ${ltr("${item.soundScore}/10")}"
    }

    /** null for UNKNOWN: we know nothing, so we claim nothing (and offer no Order action). */
    fun availabilityLabel(a: Availability, lang: LabelLang): String? = when (a) {
        Availability.READY -> t(lang, "Ready to play", "جاهز للتشغيل")
        Availability.NEEDS_DOWNLOAD -> t(
            lang, "Get this copy (ready in a few minutes)", "احصل على هذه النسخة (جاهزة خلال دقائق)"
        )
        Availability.UNKNOWN -> null
    }

    fun groupTitle(key: GroupKey, lang: LabelLang): String {
        val ar = lang == LabelLang.AR
        val sep = listSeparator(lang)
        return when (key) {
            GroupKey.UHD_REMUX -> "${if (ar) ltr("4K") else "4K"}$sep${sourceLabel(SourceType.REMUX, lang)}"
            GroupKey.UHD_ENCODE -> "${if (ar) ltr("4K") else "4K"}$sep${sourceLabel(SourceType.WEB, lang)}"
            GroupKey.FHD_REMUX -> "${if (ar) ltr("Full HD") else "Full HD"}$sep${sourceLabel(SourceType.REMUX, lang)}"
            GroupKey.FHD_ENCODE -> "${if (ar) ltr("Full HD") else "Full HD"}$sep${sourceLabel(SourceType.WEB, lang)}"
            GroupKey.HD_AND_LOWER -> if (ar) "${ltr("HD")} وما دونها" else "HD and lower"
            GroupKey.NOT_READY -> t(lang, "Not ready yet", "غير جاهزة بعد")
        }
    }

    fun copiesLabel(n: Int, lang: LabelLang): String = when (lang) {
        LabelLang.EN -> if (n == 1) "1 copy" else "$n copies"
        LabelLang.AR -> when {
            n == 1 -> "نسخة واحدة"
            n == 2 -> "نسختان"
            n in 3..10 -> "${ltr("$n")} نسخ"
            else -> "${ltr("$n")} نسخة"
        }
    }

    /**
     * A count shown on the detail/versions surface. The rule: UI counts there are Western digits (never Arabic-Indic),
     * LRI-isolated in Arabic so they keep their place in RTL text; sizes/GB, resolutions and technical values are
     * Western too. The pill "Versions (12)" and the panel's [copiesLabel] must show the same digits, which a `%d`
     * resource does not guarantee (it renders Arabic-Indic digits under the `ar` locale), so counts go through a `%s`.
     */
    fun countText(n: Int, lang: LabelLang): String = if (lang == LabelLang.AR) ltr("$n") else "$n"

    fun formatSize(bytes: Long): String {
        val gb = bytes / VersionItem.BYTES_PER_GB
        return if (gb >= 10.0) String.format(Locale.US, "%.0f GB", gb) else String.format(Locale.US, "%.1f GB", gb)
    }

    fun sizeRangeLabel(min: Long?, max: Long?, lang: LabelLang): String? {
        if (min == null || max == null) return null
        val text = if (formatSize(min) == formatSize(max)) formatSize(max) else {
            val lo = formatSize(min).removeSuffix(" GB")
            "$lo–${formatSize(max)}"
        }
        return if (lang == LabelLang.AR) ltr(text) else text
    }

    /** "4K · Original disc quality · 6 copies · 14–86 GB" */
    fun groupHeader(group: VersionGroup, lang: LabelLang): String = joinMeta(
        listOfNotNull(
            groupTitle(group.key, lang),
            copiesLabel(group.copyCount, lang),
            sizeRangeLabel(group.minSizeBytes, group.maxSizeBytes, lang)
        ),
        lang
    )

    fun showAllLabel(n: Int, lang: LabelLang): String =
        t(lang, "Show all $n", "عرض الكل (${ltr("$n")})")

    fun showLessLabel(lang: LabelLang): String = t(lang, "Show less", "عرض أقل")

    fun similarLabel(n: Int, lang: LabelLang): String = t(lang, "+$n similar", "${ltr("+$n")} مشابهة")

    fun pickTitle(kind: PickKind, lang: LabelLang): String = when (kind) {
        PickKind.BEST_PICTURE -> t(lang, "Best picture", "أفضل صورة")
        PickKind.QUICK_START -> t(lang, "Quick start", "بدء سريع")
        PickKind.DATA_SAVER -> t(lang, "Data saver", "توفير البيانات")
    }

    fun sortLabel(sort: VersionSort, lang: LabelLang): String = when (sort) {
        VersionSort.BEST -> t(lang, "Best", "الأفضل")
        VersionSort.SMALLEST -> t(lang, "Smallest", "الأصغر")
        VersionSort.LARGEST -> t(lang, "Largest", "الأكبر")
        VersionSort.MOST_SOURCES -> t(lang, "Most sources", "الأكثر مصادر")
    }

    /** Why a copy looks different on THIS TV; null when it fits. */
    fun displayNote(item: VersionItem, caps: VersionDisplayCaps, lang: LabelLang): String? = when {
        item.fit.brokenColour ->
            t(lang, "Colours may look wrong on your TV", "قد تظهر الألوان بشكل خاطئ على تلفزيونك")
        item.fit.resolutionCapped -> {
            val res = resolutionLabel(caps.maxResolution, lang).orEmpty()
            t(lang, "Your TV shows this in $res", "يعرضها تلفزيونك بدقة $res")
        }
        item.fit.hdrUnsupported && item.fit.effectiveHdr == HdrType.SDR ->
            t(lang, "Your TV can't show its bright colour", "تلفزيونك لا يعرض ألوانها الزاهية")
        else -> null
    }

    // ---- device badge ("Best for this TV") ----

    /**
     * "Best for this TV" only for a dynamic-HDR copy (Dolby Vision or HDR10+) that this display really plays
     * natively and uncapped. Derived from caps alone.
     */
    fun deviceBadge(item: VersionItem, caps: VersionDisplayCaps, lang: LabelLang): String? {
        val dynamic = item.hdr == HdrType.DV || item.hdr == HdrType.HDR10_PLUS
        val native = item.fit.effectiveHdr == item.hdr && caps.supports(item.hdr) && !item.fit.resolutionCapped
        if (!dynamic || !native) return null
        return t(lang, "Best for this TV", "الأنسب لهذا التلفزيون")
    }

    // ---- details line (jargon allowed here) ----

    private val AUDIO_JARGON = listOf(
        Regex("(?i)(?<![a-z])atmos(?![a-z])") to "Atmos",
        Regex("(?i)(?<![a-z])truehd(?![a-z])") to "TrueHD",
        Regex("(?i)dts[.\\s_-]?hd[.\\s_-]?ma") to "DTS-HD MA",
        Regex("(?i)dts[:.\\s_-]?x(?![a-z])") to "DTS:X",
        Regex("(?i)(?:dd\\+|(?<![a-z])ddp|e-?ac-?3)") to "DD+",
        Regex("(?i)(?<![a-z])dts(?![a-z])") to "DTS",
        Regex("(?i)(?<![a-z])ac-?3(?![a-z0-9])") to "AC3",
        Regex("(?i)(?<![a-z])aac(?![a-z])") to "AAC"
    )
    private val CHANNELS = listOf(
        Regex("(?<![0-9])7\\.1(?![0-9])") to "7.1",
        Regex("(?<![0-9])5\\.1(?![0-9])") to "5.1",
        Regex("(?<![0-9])2\\.0(?![0-9])") to "2.0"
    )

    fun details(item: VersionItem, lang: LabelLang): VersionDetails {
        val name = item.rawFilename
        val audio = AUDIO_JARGON.firstOrNull { it.first.containsMatchIn(name) }?.second
        val channels = CHANNELS.firstOrNull { it.first.containsMatchIn(name) }?.second
        val tokens = listOfNotNull(
            when (item.resolution) {
                ResolutionTier.UHD_4K -> "2160p"
                ResolutionTier.FHD -> "1080p"
                ResolutionTier.HD -> "720p"
                ResolutionTier.SD -> "480p"
                ResolutionTier.UNKNOWN -> null
            },
            when (item.source) {
                SourceType.REMUX -> "REMUX"
                SourceType.WEB -> "WEB-DL"
                SourceType.OTHER -> null
            },
            when (item.hdr) {
                HdrType.DV -> if (item.hdr10Fallback) "Dolby Vision + HDR10" else "Dolby Vision"
                HdrType.HDR10_PLUS -> "HDR10+"
                HdrType.HDR10 -> "HDR10"
                HdrType.SDR -> null
            },
            audio,
            channels,
            if (audio == null && channels == null && item.lossless) t(lang, "Lossless", "بدون فقدان") else null,
            item.sizeBytes?.let { formatSize(it) }
        )
        val technical = joinMeta(tokens, lang)
        return VersionDetails(if (lang == LabelLang.AR) ltr(technical) else technical, name)
    }
}

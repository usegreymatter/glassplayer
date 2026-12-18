package com.glassplayer.tv.hub.versions

import java.util.Locale

enum class LabelLang {
    EN, AR;

    companion object {
        fun of(languageTag: String?): LabelLang =
            if (languageTag?.trim()?.lowercase(Locale.ROOT)?.startsWith("ar") == true) AR else EN
    }
}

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
        HdrType.HDR10, HdrType.HDR10_PLUS -> t(lang, "Bright colour (HDR)", "ألوان زاهية (HDR)")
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
    fun plainSummary(item: VersionItem, lang: LabelLang): String = listOfNotNull(
        resolutionLabel(item.resolution, lang),
        sourceLabel(item.source, lang),
        hdrLabel(item.hdr, lang),
        audioLabel(item.audio, lang)
    ).joinToString(" · ")

    fun scoreLine(item: VersionItem, lang: LabelLang): String = when (lang) {
        LabelLang.EN -> "Picture ${item.pictureScore}/10 · Sound ${item.soundScore}/10"
        LabelLang.AR -> "الصورة ${ltr("${item.pictureScore}/10")} · الصوت ${ltr("${item.soundScore}/10")}"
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
        return when (key) {
            GroupKey.UHD_REMUX -> "${if (ar) ltr("4K") else "4K"} · ${sourceLabel(SourceType.REMUX, lang)}"
            GroupKey.UHD_ENCODE -> "${if (ar) ltr("4K") else "4K"} · ${sourceLabel(SourceType.WEB, lang)}"
            GroupKey.FHD_REMUX -> "${if (ar) ltr("Full HD") else "Full HD"} · ${sourceLabel(SourceType.REMUX, lang)}"
            GroupKey.FHD_ENCODE -> "${if (ar) ltr("Full HD") else "Full HD"} · ${sourceLabel(SourceType.WEB, lang)}"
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
    fun groupHeader(group: VersionGroup, lang: LabelLang): String = listOfNotNull(
        groupTitle(group.key, lang),
        copiesLabel(group.copyCount, lang),
        sizeRangeLabel(group.minSizeBytes, group.maxSizeBytes, lang)
    ).joinToString(" · ")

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

    // ---- device badge ("Best for Samsung") ----

    private data class Brand(val key: String, val label: String, val native: HdrType)

    private val BRANDS = listOf(
        Brand("samsung", "Samsung", HdrType.HDR10_PLUS),
        Brand("lg", "LG", HdrType.DV),
        Brand("sony", "Sony", HdrType.DV),
        Brand("tcl", "TCL", HdrType.DV),
        Brand("hisense", "Hisense", HdrType.DV),
        Brand("philips", "Philips", HdrType.DV)
    )

    /**
     * "Best for <brand>" only when THIS device's manufacturer matches the brand AND the copy is in the
     * format that brand's TVs are built around AND it really plays that way here (not capped, shown natively).
     */
    fun deviceBadge(item: VersionItem, caps: VersionDisplayCaps, device: DeviceInfo, lang: LabelLang): String? {
        val maker = device.manufacturer.trim().lowercase(Locale.ROOT)
        if (maker.isEmpty()) return null
        val brand = BRANDS.firstOrNull { maker.startsWith(it.key) } ?: return null
        val matches = item.hdr == brand.native && item.fit.effectiveHdr == brand.native &&
            caps.supports(brand.native) && !item.fit.resolutionCapped
        if (!matches) return null
        return t(lang, "Best for ${brand.label}", "الأنسب لجهاز ${ltr(brand.label)}")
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
            if (audio == null && channels == null && item.lossless) "Lossless" else null,
            item.sizeBytes?.let { formatSize(it) }
        )
        val technical = tokens.joinToString(" · ")
        return VersionDetails(if (lang == LabelLang.AR) ltr(technical) else technical, name)
    }
}

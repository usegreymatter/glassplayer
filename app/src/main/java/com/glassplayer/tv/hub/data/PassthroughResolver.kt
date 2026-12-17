package com.glassplayer.tv.hub.data

/** User choice for bitstreaming (passthrough) audio. AUTO is the default. */
enum class PassthroughMode(val label: String) {
    AUTO("Auto"), ON("On"), OFF("Off");

    fun next(): PassthroughMode = values()[(ordinal + 1) % values().size]

    companion object {
        fun parse(raw: String?): PassthroughMode? = values().firstOrNull { it.name == raw }

        /**
         * One-time migration from the legacy boolean `audioPassthrough` pref.
         * Only an explicit stored `true` is provably a user choice (default was false, so a stored
         * `false` is indistinguishable from "never touched" or "toggled back off"): it maps to ON.
         * Absent or `false` -> AUTO.
         */
        fun migrateLegacy(legacyPresent: Boolean, legacyValue: Boolean): PassthroughMode =
            if (legacyPresent && legacyValue) ON else AUTO
    }
}

/**
 * The single decision for which audio formats to bitstream. Media3 and MPV both consume this set.
 * An empty set means decode to PCM.
 */
object PassthroughResolver {
    /** Settings.Global "encoded_surround_output": 1 = NEVER. */
    const val ENCODED_SURROUND_NEVER = 1

    /** Formats AUTO will bitstream; Atmos (JOC) rides on an E-AC-3 stream. */
    val AUTO_FORMATS: Set<String> = setOf("ac3", "eac3", "eac3-joc")

    fun resolve(
        mode: PassthroughMode,
        sinkFormats: Set<String>,
        lateNight: Boolean,
        dialogueBoost: Boolean,
        encodedSurroundOutput: Int
    ): Set<String> {
        if (mode == PassthroughMode.OFF) return emptySet()
        if (encodedSurroundOutput == ENCODED_SURROUND_NEVER) return emptySet()
        return when (mode) {
            // Explicit ON keeps the old behaviour: bitstream whatever the sink reports.
            PassthroughMode.ON -> sinkFormats
            // AUTO: Late-Night and Dialogue Boost need PCM processing, so they win.
            PassthroughMode.AUTO ->
                if (lateNight || dialogueBoost) emptySet() else sinkFormats.filterTo(LinkedHashSet()) { it in AUTO_FORMATS }
            PassthroughMode.OFF -> emptySet()
        }
    }
}

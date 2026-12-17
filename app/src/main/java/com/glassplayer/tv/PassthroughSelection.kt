package com.glassplayer.tv

import android.content.Context
import android.provider.Settings
import com.glassplayer.tv.hub.data.PassthroughResolver
import com.glassplayer.tv.hub.data.TvProfile

/**
 * Single call site shared by Media3Engine and MpvEngine: formats to bitstream (empty = PCM).
 * [lateNight]/[dialogueBoost] let callers ask "what would the sink be if this toggled?".
 */
fun resolvePassthroughFormats(
    context: Context,
    prefs: PlayerPrefs,
    lateNight: Boolean = prefs.nightMode,
    dialogueBoost: Boolean = prefs.dialogueBoost
): Set<String> {
    val eso = runCatching {
        Settings.Global.getInt(context.applicationContext.contentResolver, "encoded_surround_output", 0)
    }.getOrDefault(0)
    return PassthroughResolver.resolve(
        mode = prefs.passthroughMode,
        sinkFormats = TvProfile.readAcceptedPassthrough(context),
        lateNight = lateNight,
        dialogueBoost = dialogueBoost,
        encodedSurroundOutput = eso
    )
}

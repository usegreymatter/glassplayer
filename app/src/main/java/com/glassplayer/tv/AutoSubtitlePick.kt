package com.glassplayer.tv

/** The subtitle track to switch on automatically: [match], unless one was already picked for this video. */
internal fun <T : Any> autoSubtitlePick(match: T?, alreadyPicked: Boolean): T? = match.takeUnless { alreadyPicked }

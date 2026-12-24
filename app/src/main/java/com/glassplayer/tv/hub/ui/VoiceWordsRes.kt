package com.glassplayer.tv.hub.ui

import android.content.Context
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.voice.VoiceWords

/** Resource-backed wording for the voice controller. */
internal fun voiceWords(context: Context): VoiceWords = VoiceWords(
    noCandidates = context.getString(R.string.voice_no_candidates),
    badChoice = context.getString(R.string.voice_bad_choice),
    heardNothing = context.getString(R.string.voice_heard_nothing),
    controlHint = context.getString(R.string.voice_control_hint),
    requestFailed = { context.errorText(it, R.string.voice_request_failed) },
    notFound = { context.getString(R.string.voice_not_found, it) },
    whatToPlay = context.getString(R.string.voice_what_to_play),
    whichOne = { context.getString(R.string.voice_which_one, it) },
    sceneNeedsMovie = context.getString(R.string.voice_scene_needs_movie),
    recapWhich = context.getString(R.string.voice_recap_which),
    recapFailed = { context.getString(R.string.voice_recap_failed, it) },
    askNeedsMovie = context.getString(R.string.voice_ask_needs_movie),
    answerFailed = { context.getString(R.string.voice_answer_failed, it) },
    replayNeedsVideo = context.getString(R.string.voice_replay_needs_video),
    animated = context.getString(R.string.voice_animated),
    multipleMatches = { query, labels ->
        context.getString(R.string.voice_multiple_matches, query, labels.joinToString(context.getString(R.string.voice_or)) { "\u2068$it\u2069" })
    },
    playThis = { context.getString(R.string.voice_play_this, it) }
)

/** Card label for the next episode, e.g. "Up Next · S1E2 Title". Null when this viewer may not be offered it. */
internal fun HubPlaybackSession.upNextLabel(context: Context): String? =
    nextEpisode?.takeIf { nextGate.allows(this) }
        ?.let { context.getString(R.string.up_next_episode_label, it.seasonNumber, it.episodeNumber, it.title) }

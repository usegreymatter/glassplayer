package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.voice.LocalVoiceCommand
import com.glassplayer.tv.hub.voice.LocalVoiceCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class V49VoiceAndBrowseTest {

    @Test
    fun parse_playbackControls_onlyTriggerWhenInPlayer() {
        assertEquals(
            LocalVoiceCommand.Pause,
            LocalVoiceCommandParser.parse("pause", isInPlayer = true, hasOpenAiKey = true)
        )
        assertEquals(
            LocalVoiceCommand.Resume,
            LocalVoiceCommandParser.parse("resume", isInPlayer = true, hasOpenAiKey = true)
        )
        assertEquals(
            LocalVoiceCommand.SeekRelative(-30),
            LocalVoiceCommandParser.parse("rewind 30 seconds", isInPlayer = true, hasOpenAiKey = true)
        )
        assertEquals(
            LocalVoiceCommand.SeekRelative(120),
            LocalVoiceCommandParser.parse("skip forward 2 minutes", isInPlayer = true, hasOpenAiKey = true)
        )
        assertEquals(
            LocalVoiceCommand.SetSubtitles(true),
            LocalVoiceCommandParser.parse("turn on subtitles", isInPlayer = true, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.SetSubtitles(false),
            LocalVoiceCommandParser.parse("subtitles off", isInPlayer = true, hasOpenAiKey = true)
        )
        assertEquals(
            LocalVoiceCommand.WhatDidTheySay,
            LocalVoiceCommandParser.parse("what did they say", isInPlayer = true, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.SetNightMode(true),
            LocalVoiceCommandParser.parse("night mode on", isInPlayer = true, hasOpenAiKey = false)
        )
        // Outside player with OpenAI key, "pause" should not misfire playback control
        assertNull(
            LocalVoiceCommandParser.parse("pause", isInPlayer = false, hasOpenAiKey = true)
        )
    }

    @Test
    fun parse_navigationCommands_workEverywhere() {
        assertEquals(
            LocalVoiceCommand.OpenHome,
            LocalVoiceCommandParser.parse("go home", isInPlayer = false, hasOpenAiKey = true)
        )
        assertEquals(
            LocalVoiceCommand.OpenLibrary,
            LocalVoiceCommandParser.parse("open library", isInPlayer = false, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.OpenSettings,
            LocalVoiceCommandParser.parse("open settings", isInPlayer = true, hasOpenAiKey = true)
        )
        assertEquals(
            LocalVoiceCommand.OpenSearch,
            LocalVoiceCommandParser.parse("open search", isInPlayer = false, hasOpenAiKey = true)
        )
    }

    @Test
    fun parse_freeTierWithoutOpenAiKey_routesPlayAndSearchDirectly() {
        assertEquals(
            LocalVoiceCommand.PlayTitle("Interstellar"),
            LocalVoiceCommandParser.parse("play Interstellar", isInPlayer = false, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.PlayTitle("Avengers Doomsday"),
            LocalVoiceCommandParser.parse("watch Avengers Doomsday", isInPlayer = false, hasOpenAiKey = false)
        )
        assertEquals(
            LocalVoiceCommand.SearchQuery("Dune Part Two"),
            LocalVoiceCommandParser.parse("Dune Part Two", isInPlayer = false, hasOpenAiKey = false)
        )
    }

    @Test
    fun parse_smartTierWithOpenAiKey_passesRichQueriesToAi() {
        assertNull(
            LocalVoiceCommandParser.parse(
                "mind-bending sci-fi movies like Inception under 2 hours",
                isInPlayer = false,
                hasOpenAiKey = true
            )
        )
        assertNull(
            LocalVoiceCommandParser.parse(
                "jump to the docking scene",
                isInPlayer = true,
                hasOpenAiKey = true
            )
        )
        assertNull(LocalVoiceCommandParser.parse("   ", isInPlayer = false, hasOpenAiKey = false))
    }
}

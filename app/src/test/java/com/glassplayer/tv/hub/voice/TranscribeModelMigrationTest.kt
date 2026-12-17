package com.glassplayer.tv.hub.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscribeModelMigrationTest {
    @Test
    fun defaultIsGptTranscribe() {
        assertEquals("gpt-transcribe", OpenAiVoiceClient.DEFAULT_TRANSCRIBE_MODEL)
    }

    @Test
    fun legacyModelMigratesToDefault() {
        assertEquals("gpt-transcribe", OpenAiVoiceClient.migrateTranscribeModel("gpt-4o-mini-transcribe"))
        assertEquals("gpt-transcribe", OpenAiVoiceClient.migrateTranscribeModel(" gpt-4o-mini-transcribe "))
    }

    @Test
    fun otherModelsPassThrough() {
        assertEquals("whisper-1", OpenAiVoiceClient.migrateTranscribeModel("whisper-1"))
        assertEquals("gpt-transcribe", OpenAiVoiceClient.migrateTranscribeModel("gpt-transcribe"))
    }
}

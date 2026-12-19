package com.glassplayer.tv

import com.glassplayer.tv.hub.data.PassthroughMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** [playerSettingValue]: the value text and "on" check mark of each "More options" row. */
class PlayerSettingValueTest {
    private val labels = PlayerSettingValueLabels(
        on = "On", off = "Off", autoBitstream = "Auto (Bitstream)", autoPcm = "Auto (PCM)",
        onAutomatic = "On (Automatic)", offShowButton = "Off (Show Button)",
        offPassthroughOn = "Off (Passthrough On)", speedTemplate = "%sx"
    )
    private val base = PlayerUiState()

    private fun value(setting: PlayerSetting, state: PlayerUiState = base, sleep: SleepTimerMode = SleepTimerMode.OFF) =
        playerSettingValue(state, setting, sleep, labels)

    @Test fun nightMode_andSleepTimer_onlyReportTheCheckMark() {
        assertEquals("" to false, value(PlayerSetting.NIGHT_MODE))
        assertEquals("" to true, value(PlayerSetting.NIGHT_MODE, base.copy(nightMode = true)))
        assertEquals("" to false, value(PlayerSetting.SLEEP_TIMER))
        assertEquals("" to true, value(PlayerSetting.SLEEP_TIMER, sleep = SleepTimerMode.MIN_30))
    }

    @Test fun engine_usesPlainEngineLabel() {
        assertEquals("Fast" to false, value(PlayerSetting.ENGINE, base.copy(engineName = ENGINE_MEDIA3)))
        assertEquals("Compatibility" to false, value(PlayerSetting.ENGINE, base.copy(engineName = ENGINE_MPV)))
    }

    @Test fun languageFilter_showsAllOrFullNames() {
        assertEquals("All Languages" to false, value(PlayerSetting.LANGUAGE_FILTER))
        assertEquals("English · Arabic" to false, value(PlayerSetting.LANGUAGE_FILTER, base.copy(preferredLanguages = setOf("ar", "en"))))
    }

    @Test fun subtitleStyleAndDelay() {
        assertEquals(base.subSize to false, value(PlayerSetting.SUB_SIZE))
        assertEquals(base.subBrightness to false, value(PlayerSetting.SUB_BRIGHTNESS))
        assertEquals("+0.5s" to false, value(PlayerSetting.SUB_DELAY, base.copy(subDelaySec = 0.5)))
        assertEquals("-1.0s" to false, value(PlayerSetting.SUB_DELAY, base.copy(subDelaySec = -1.0)))
    }

    @Test fun speed_usesResourceTemplate() {
        assertEquals(String.format(labels.speedTemplate, 1.25) to false, value(PlayerSetting.SPEED, base.copy(playbackSpeed = 1.25)))
    }

    @Test fun plainPassThroughRows() {
        assertEquals("Fill" to false, value(PlayerSetting.ASPECT, base.copy(aspectMode = "Fill")))
        assertEquals(base.frameRateOverride.label to false, value(PlayerSetting.FRAME_RATE_OVERRIDE))
        assertEquals(base.hwdecMode to false, value(PlayerSetting.HWDEC))
    }

    @Test fun audioPassthrough_autoShowsBitstreamOrPcm_otherModesShowTheirLabel() {
        val auto = base.copy(passthroughMode = PassthroughMode.AUTO)
        assertEquals("Auto (Bitstream)" to true, value(PlayerSetting.AUDIO_PASSTHROUGH, auto.copy(audioPassthrough = true)))
        assertEquals("Auto (PCM)" to false, value(PlayerSetting.AUDIO_PASSTHROUGH, auto.copy(audioPassthrough = false)))
        assertEquals("On" to true, value(PlayerSetting.AUDIO_PASSTHROUGH, base.copy(passthroughMode = PassthroughMode.ON, audioPassthrough = true)))
        assertEquals("Off" to false, value(PlayerSetting.AUDIO_PASSTHROUGH, base.copy(passthroughMode = PassthroughMode.OFF)))
    }

    @Test fun autoSkipIntro_followsFlag() {
        assertEquals("On (Automatic)" to true, value(PlayerSetting.AUTO_SKIP_INTRO, base.copy(autoSkipIntro = true)))
        assertEquals("Off (Show Button)" to false, value(PlayerSetting.AUTO_SKIP_INTRO, base.copy(autoSkipIntro = false)))
    }

    @Test fun dialogueBoost_explainsWhenPassthroughOnBlocksIt() {
        val blocked = base.copy(passthroughMode = PassthroughMode.ON, audioPassthrough = true, dialogueBoost = true)
        assertEquals("Off (Passthrough On)" to false, value(PlayerSetting.DIALOGUE_BOOST, blocked))
        val autoMode = base.copy(passthroughMode = PassthroughMode.AUTO, audioPassthrough = true, dialogueBoost = true)
        assertEquals("On" to true, value(PlayerSetting.DIALOGUE_BOOST, autoMode))
        assertEquals("Off" to false, value(PlayerSetting.DIALOGUE_BOOST, base.copy(dialogueBoost = false)))
    }

    @Test fun stats_followsFlag() {
        assertEquals("On" to true, value(PlayerSetting.STATS, base.copy(showStats = true)))
        assertEquals("Off" to false, value(PlayerSetting.STATS))
    }

    @Test fun everySettingHasAValue_noneThrows() {
        PlayerSetting.entries.forEach { value(it) }
    }
}

package com.glassplayer.tv.hub.voice

import android.media.AudioDeviceInfo
import com.glassplayer.tv.hub.voice.VoiceAudioCapture.CaptureResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicCaptureLoopTest {

    /** 16 samples per fake millisecond; a sample's level depends on when it was recorded. */
    private class Fake(
        val switchAtMs: Long?,
        val errorAtMs: Long? = null,
        val level: (Long) -> Int
    ) : MicSource, CaptureClock {
        var now = 0L
        private var readUpTo = 0L
        private var errored = false
        var released = false
        override fun nowMs() = now
        override fun sleep(ms: Long) { now += ms }
        override fun routedDeviceType() =
            if (switchAtMs != null && now >= switchAtMs) AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            else AudioDeviceInfo.TYPE_BUILTIN_MIC
        override fun read(buf: ShortArray): Int {
            if (errorAtMs != null && !errored && now >= errorAtMs) {
                errored = true
                return -6
            }
            val n = minOf((now - readUpTo) * 16, buf.size.toLong()).toInt()
            for (i in 0 until n) buf[i] = level(readUpTo + i / 16).toShort()
            readUpTo += n / 16
            return n
        }
        override fun release() { released = true }
        override fun recreate(): Boolean {
            readUpTo = now
            return true
        }
    }

    private var liveCalls = 0
    private var liveAtMs = -1L

    private fun run(fake: Fake, isTv: Boolean = true, stopAtMs: Long = Long.MAX_VALUE): CaptureResult =
        MicCaptureLoop(fake, fake, isTv, 450.0, 1_350L, 14_000L, 1_800L).run(
            { true }, { fake.now >= stopAtMs }, null, { liveCalls++; liveAtMs = fake.now }
        )

    private fun samples(r: CaptureResult): List<Int> {
        val wav = (r as CaptureResult.AudioWav).wavBytes
        return (44 until wav.size step 2).map { (wav[it].toInt() and 0xFF) or (wav[it + 1].toInt() shl 8) }
    }

    private fun assertSwitchesAt(switch: Long, errorAtMs: Long? = null) {
        val fake = Fake(switch, errorAtMs) { t ->
            if (t < switch) 1028 else if (t in (switch + 1_500)..(switch + 2_500)) 3000 else 20
        }
        val wav = samples(run(fake))
        assertFalse(wav.contains(1028))
        assertTrue(wav.count { it == 3000 } >= 16 * 900)
        assertEquals(1, liveCalls)
        assertTrue(liveAtMs >= switch)
    }

    @Test fun builtInSignalThenRemoteKeepsOnlyPostSwitchAudio() = assertSwitchesAt(2_200)

    @Test fun earlySwitchKeepsOnlyPostSwitchAudio() = assertSwitchesAt(400)

    @Test fun readErrorWhileConnectingRecovers() = assertSwitchesAt(2_200, errorAtMs = 2_000)

    @Test fun noSwitchConstantSignalIsNoSpeech() {
        val fake = Fake(null) { 1028 }
        assertTrue(run(fake) is CaptureResult.Failed)
        assertEquals(1, liveCalls)
        assertTrue(fake.now < 8_200)
    }

    @Test fun noSwitchLoudVoiceProducesWav() {
        val result = run(Fake(null) { if (it in 3_500L..4_500L) 3000 else 1028 })
        assertTrue(samples(result).contains(3000))
    }

    @Test fun noSwitchOneLoudClickDoesNotHideSpeech() {
        val result = run(Fake(null) { if (it in 1_000L until 1_040L) 30_000 else if (it in 3_500L..4_500L) 3000 else 100 })
        assertTrue(samples(result).contains(3000))
    }

    @Test fun noSwitchEarlySpeechDoesNotHideLaterSpeech() {
        val result = run(Fake(null) { if (it in 500L until 1_700L || it in 3_500L..4_500L) 3000 else 100 })
        assertTrue(samples(result).contains(3000))
    }

    @Test fun remoteDroppingToBuiltInBeforeSpeechFallsBackEarly() {
        val fake = Fake(0) { 100 }
        val source = object : MicSource by fake {
            override fun routedDeviceType() =
                if (fake.now >= 1_000) AudioDeviceInfo.TYPE_BUILTIN_MIC else AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
        val result = MicCaptureLoop(source, fake, true, 450.0, 1_350L, 14_000L, 1_800L).run({ true }, { false }, null, null)
        assertTrue(result is CaptureResult.FallbackToSpeechRecognizer)
        assertTrue(fake.now < 4_000)
    }

    @Test fun lateRemoteBeforeSpeechDropsBuiltInAudio() {
        val result = run(Fake(3_500) { if (it < 3_500) 1028 else if (it in 4_000L..5_000L) 700 else 20 })
        assertFalse(samples(result).contains(1028))
        assertEquals(1, liveCalls)
    }

    @Test fun recreatedRecorderOnBuiltInIsNotHeard() {
        val fake = Fake(0) { if (it in 1_000L until 2_000L) 1028 else if (it in 2_500L..3_000L) 3000 else 20 }
        var errored = false
        val source = object : MicSource by fake {
            override fun read(buf: ShortArray): Int =
                if (!errored && fake.now >= 1_000) (-6).also { errored = true } else fake.read(buf)
            override fun routedDeviceType() =
                if (errored && fake.now < 2_000) AudioDeviceInfo.TYPE_BUILTIN_MIC else AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
        val result = MicCaptureLoop(source, fake, true, 450.0, 1_350L, 14_000L, 1_800L).run({ true }, { false }, null, null)
        val wav = samples(result)
        assertTrue(errored)
        assertFalse(wav.contains(1028))
        assertTrue(wav.contains(3000))
    }

    @Test fun nonTvIsLiveAtOnce() {
        val result = run(Fake(null) { if (it < 1_000) 3000 else 20 }, isTv = false)
        assertEquals(0L, liveAtMs)
        assertTrue(samples(result).contains(3000))
    }

    @Test fun unknownRouteDoesNotGoLiveBeforeRemote() {
        val fake = Fake(0) { if (it < 1_000) 1028 else if (it in 2_500L..3_500L) 3000 else 20 }
        val source = object : MicSource by fake {
            override fun routedDeviceType() =
                if (fake.now >= 1_000) AudioDeviceInfo.TYPE_BLUETOOTH_SCO else AudioDeviceInfo.TYPE_UNKNOWN
        }
        val result = MicCaptureLoop(source, fake, true, 450.0, 1_350L, 14_000L, 1_800L)
            .run({ true }, { false }, null, { liveCalls++; liveAtMs = fake.now })
        assertEquals(1, liveCalls)
        assertTrue(liveAtMs >= 1_000)
        assertFalse(samples(result).contains(1028))
    }

    /** Fails a read while connecting, runs [onRetrySleep] in the retry sleep; returns result and recreate count. */
    private fun endDuringRetrySleep(
        isActive: () -> Boolean,
        stopRequested: () -> Boolean,
        onRetrySleep: () -> Unit
    ): Pair<CaptureResult, Int> {
        val fake = Fake(2_200, errorAtMs = 500) { 1028 }
        var recreates = 0
        val source = object : MicSource by fake {
            override fun recreate(): Boolean {
                recreates++
                return fake.recreate()
            }
        }
        val clock = object : CaptureClock by fake {
            override fun sleep(ms: Long) {
                fake.sleep(ms)
                if (ms == 120L) onRetrySleep()
            }
        }
        val result = MicCaptureLoop(source, clock, true, 450.0, 1_350L, 14_000L, 1_800L)
            .run(isActive, stopRequested, null, null)
        return result to recreates
    }

    @Test fun stopDuringRetrySleepDoesNotRecreate() {
        var stopped = false
        val (result, recreates) = endDuringRetrySleep({ true }, { stopped }) { stopped = true }
        assertEquals(0, recreates)
        assertEquals(CaptureResult.StoppedBeforeAudio, result)
    }

    @Test fun cancelDuringRetrySleepDoesNotRecreate() {
        var active = true
        val (_, recreates) = endDuringRetrySleep({ active }, { false }) { active = false }
        assertEquals(0, recreates)
    }

    @Test fun repeatedReleaseReleasesOnceAndReplacementIsStillReleasedOnce() {
        val releases = mutableListOf<String>()
        val owned = ReleaseOnce("first") { releases.add(it) }
        owned.release()
        owned.release()
        assertEquals(listOf("first"), releases)
        owned.replace("second")
        assertEquals("second", owned.current)
        owned.release()
        owned.release()
        assertEquals(listOf("first", "second"), releases)
    }

    @Test fun stopWhileConnectingIsStoppedBeforeAudio() {
        val fake = Fake(null) { 1028 }
        assertEquals(CaptureResult.StoppedBeforeAudio, run(fake, stopAtMs = 500))
        assertEquals(0, liveCalls)
        assertTrue(fake.now < 600)
    }
}

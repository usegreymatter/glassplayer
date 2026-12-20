package com.glassplayer.tv.hub.voice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D2 review MAJORs (source-scan gates):
 * 1. Backgrounding for Google's recognizer screen must not clear [openAiSttFailed] / reset the controller.
 * 2. Overlapping OPENAI_CAPTURE attempts must not share one stop flag or open two AudioRecords at once.
 */
class VoiceOverlapD2Test {

    private fun source(rel: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/hub/$rel"), File("app/src/main/java/com/glassplayer/tv/hub/$rel"))
            .first { it.isFile }.readText()

    private fun body(src: String, header: String): String {
        val start = src.indexOf(header)
        assertTrue("missing $header", start >= 0)
        val open = src.indexOf('{', start)
        var depth = 0
        for (i in open until src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return src.substring(open, i + 1)
            }
        }
        error("unbalanced braces after $header")
    }

    @Test
    fun dismissVoiceImplReturnsEarlyForKeptSystemScreenBeforeClearingSttFailure() {
        val fn = body(source("ui/HubViewModelVoiceAndAi.kt"), "fun HubViewModel.dismissVoiceImpl(")
        val guard = fn.indexOf("screenShown == true")
        val clear = fn.indexOf("openAiSttFailed = false")
        val reset = fn.indexOf("voiceController.reset()")
        assertTrue("dismissVoiceImpl must check screenShown", guard >= 0)
        assertTrue("openAiSttFailed = false must remain for the normal path", clear >= 0)
        assertTrue("screenShown guard must precede openAiSttFailed = false", guard < clear)
        assertTrue("screenShown guard must precede controller reset", guard < reset)
        val guardLine = fn.substring(guard, fn.indexOf('\n', guard))
        assertTrue("guard must return early: $guardLine", guardLine.contains("return"))
        assertTrue("guard only applies when backgrounded", fn.lastIndexOf("if (backgrounded)", guard) >= 0)
    }

    @Test
    fun openAiCaptureStartCreatesFreshVoiceAudioCapturePerAttempt() {
        val fn = body(source("ui/HubViewModelVoiceAndAi.kt"), "fun HubViewModel.startVoiceCapture(")
        val create = fn.indexOf("val capture = VoiceAudioCapture()")
        val open = fn.indexOf("voiceAttempts.open(attempt)")
        assertTrue("startVoiceCapture must construct VoiceAudioCapture() per attempt", create >= 0)
        assertTrue("fresh capture must exist before the mic is opened", create < open)
        assertTrue("CaptureMic must wrap the per-attempt capture", fn.contains("CaptureMic(capture)"))
        assertTrue("capture() must run on the per-attempt instance", fn.contains("capture.capture {"))
        assertFalse("must not capture on the shared field", fn.contains("voiceAudioCapture.capture"))
        assertFalse("must not hand the shared field to CaptureMic", fn.contains("CaptureMic(voiceAudioCapture)"))
        assertTrue("current instance is published for stop() callers", fn.contains("voiceAudioCapture = capture"))
    }

    @Test
    fun hubViewModelNoLongerHoldsOneImmutableSharedCapture() {
        val vm = source("ui/HubViewModel.kt")
        assertFalse("shared single val capture is the overlap bug", vm.contains("val voiceAudioCapture"))
        assertTrue(vm.contains("var voiceAudioCapture"))
    }

    @Test
    fun voiceAudioCaptureSerializesRecorderLifetimeWithProcessWideMutex() {
        val src = source("voice/VoiceAudioCapture.kt")
        val companion = src.substring(src.indexOf("companion object"))
        assertTrue("process-wide Mutex must live in the companion", companion.contains("Mutex()"))
        assertTrue("capture must run under the lock", src.contains(".withLock"))
        // capture() is an expression body (no braces), so slice it between its header and captureLocked's.
        val captureStart = src.indexOf("suspend fun capture(")
        val captureEnd = src.indexOf("private suspend fun captureLocked")
        assertTrue("missing suspend fun capture(", captureStart >= 0)
        assertTrue("capture() must delegate to captureLocked", captureEnd > captureStart)
        val captureFn = src.substring(captureStart, captureEnd)
        assertTrue("capture() must take the lock", captureFn.contains("recorderLock.withLock"))
        assertEquals("exactly one lock site", 1, Regex("withLock").findAll(src).count() - 1) // import line
    }

    @Test
    fun stopArrivingWhileWaitingForRecorderLockNeverOpensRecorderOrFallsBack() {
        val src = source("voice/VoiceAudioCapture.kt")
        val captureFn = src.substring(src.indexOf("suspend fun capture("), src.indexOf("private suspend fun captureLocked"))
        val lock = captureFn.indexOf("recorderLock.withLock")
        val check = captureFn.indexOf("stopRequested.get()")
        val enter = captureFn.indexOf("captureLocked(")
        assertTrue("stopRequested must be checked inside the lock", lock >= 0 && check > lock)
        assertTrue("check must precede captureLocked (getMinBufferSize/createRecorder/startRecording)", check < enter)
        assertTrue(captureFn.contains("CaptureResult.StoppedBeforeAudio"))
        assertTrue("user stop with no audio must not be a fallback", src.contains("object StoppedBeforeAudio"))

        val vm = body(source("ui/HubViewModelVoiceAndAi.kt"), "fun HubViewModel.startVoiceCapture(")
        val branch = vm.indexOf("CaptureResult.StoppedBeforeAudio ->")
        assertTrue("caller must handle StoppedBeforeAudio", branch >= 0)
        val stopped = vm.substring(branch, vm.indexOf("CaptureResult.Failed ->"))
        assertFalse("must not launch headless fallback", stopped.contains("launchHeadlessSpeechFallback"))
        assertTrue("must end the attempt through the owner", stopped.contains("voiceAttempts.finish(attempt"))
    }

    @Test
    fun captureDoesNotEraseStopRequestOfItsOwnInstanceOnEntry() {
        val src = source("voice/VoiceAudioCapture.kt")
        assertFalse(
            "capture() resetting stopRequested erases a stop that arrived before it ran",
            src.contains("stopRequested.set(false)")
        )
    }
}

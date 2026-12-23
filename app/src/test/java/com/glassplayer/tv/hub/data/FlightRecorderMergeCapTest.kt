package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FlightRecorderMergeCapTest {

    @Test fun mergingTheOldLogKeepsTheCrashAndCapsSmoothnessLines() {
        val file = File.createTempFile("flight", ".log")
        try {
            FlightRecorder.resetForTesting()
            file.writeText(
                "1\tCRASH\tERROR\tuncaught_exception\t\n" +
                    "2\tSYSTEM\tINFO\tscreen_frames\t\n".repeat(FlightRecorder.MAX_PERF_ENTRIES) +
                    "3\tSYSTEM\tINFO\tother\t\n".repeat(150)
            )
            repeat(FlightRecorder.MAX_PERF_ENTRIES) { FlightRecorder.system("screen_open") }
            FlightRecorder.init(file, installCrashHandler = false)

            val events = FlightRecorder.snapshot().map { it.event }
            assertEquals("uncaught_exception", events.first())
            assertEquals(
                FlightRecorder.MAX_PERF_ENTRIES,
                events.count { it == "screen_frames" || it == "screen_open" }
            )
        } finally {
            FlightRecorder.resetForTesting()
            file.delete()
        }
    }
}

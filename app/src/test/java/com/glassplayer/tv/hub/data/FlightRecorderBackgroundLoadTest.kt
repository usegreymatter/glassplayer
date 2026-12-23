package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FlightRecorderBackgroundLoadTest {

    @Test fun linesLoggedBeforeTheOldLogLoadsFollowIt() {
        val file = File.createTempFile("flight", ".log")
        try {
            FlightRecorder.resetForTesting()
            file.writeText("1\tSYSTEM\tINFO\told_line\t\n")
            FlightRecorder.init(file, installCrashHandler = false, loadInBackground = true)
            FlightRecorder.system("new_line")
            FlightRecorder.flushBlocking()

            assertEquals(listOf("old_line", "new_line"), FlightRecorder.snapshot().map { it.event })
            assertEquals(2, file.readLines().size)
        } finally {
            FlightRecorder.resetForTesting()
            file.delete()
        }
    }
}

package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.DeviceSettingGate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class KidsDeviceGateTest {

    private val gate = DeviceSettingGate()

    @Test fun anAdultAttemptCommits() {
        val epoch = gate.admit { true }!!

        assertEquals("done", gate.commit(epoch, { true }) { "done" })
    }

    @Test fun aRefusedViewerIsNotAdmittedAndCommitsNothing() {
        assertNull(gate.admit { false })
        assertNull(gate.commit(gate.admit { true }!!, { false }) { fail("must not run") })
    }

    @Test fun kidsComingInEndsEarlierAttemptsForGood() {
        val before = gate.admit { true }!!
        gate.enteredKids()

        assertNull(gate.commit(before, { true }) { fail("must not run") })
        assertNotNull(gate.commit(gate.admit { true }!!, { true }) { "new attempt" })
    }

    @Test fun aCommitThatWaitedForTheLockSeesKids() {
        val epoch = gate.admit { true }!!
        val started = CountDownLatch(1)
        var result: String? = "not run"
        lateinit var waiting: Thread
        gate.locked {
            waiting = thread {
                started.countDown()
                result = gate.commit(epoch, { true }) { "saved" }
            }
            started.await(10, TimeUnit.SECONDS)
            gate.enteredKids()
        }
        waiting.join(10_000)

        assertNull(result)
    }
}

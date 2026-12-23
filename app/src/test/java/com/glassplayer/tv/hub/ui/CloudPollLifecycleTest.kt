package com.glassplayer.tv.hub.ui

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CloudPollLifecycleTest {

    @Test fun backgroundStopsThePollAndResumeRestartsItOnlyForPendingWork() {
        val vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.startCloudPollingIfNeeded()
        val first = vm.cloudOrderPollJob!!

        vm.onAppBackground()
        assertTrue(first.isCancelled)

        vm.onAppResumed()
        assertFalse("nothing pending", vm.cloudOrderPollJob?.isActive == true)

        vm.trackedOrderingIds.add("order-1")
        vm.onAppResumed()
        assertTrue(vm.cloudOrderPollJob?.isActive == true)
        vm.close()
    }
}

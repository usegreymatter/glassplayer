package com.glassplayer.tv

import android.content.ComponentName
import androidx.activity.ComponentActivity
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Registers [ComponentActivity] in Robolectric's [org.robolectric.shadows.ShadowPackageManager]
 * before `createComposeRule()` launches it. Needed under `testReleaseUnitTest`, where
 * `androidx.compose.ui:ui-test-manifest` (`debugImplementation`) is not merged into the manifest.
 */
class ComposeHostActivityRule : ExternalResource() {
    override fun before() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).addActivityIfNotPresent(
            ComponentName(app.packageName, ComponentActivity::class.java.name)
        )
    }
}

package com.glassplayer.tv.hub.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.TweenSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HubMotionTest {

    @Test
    fun enabled_isOneGentleDecelerateTween() {
        val spec: FiniteAnimationSpec<Float> = HubMotion.specFor(true)
        assertTrue(spec is TweenSpec<*>)
        spec as TweenSpec<Float>
        assertEquals(HubMotion.DurationMs, spec.durationMillis)
        assertEquals(HubMotion.Easing, spec.easing)
        assertEquals(HubMotion.DurationMs, HubMotion.durationFor(true))
        assertTrue(HubMotion.DurationMs in 160..220)
    }

    @Test
    fun removeAnimations_collapsesToSnap() {
        val spec: FiniteAnimationSpec<Float> = HubMotion.specFor(false)
        assertTrue(spec is SnapSpec<*>)
        assertEquals(0, HubMotion.durationFor(false))
    }
}

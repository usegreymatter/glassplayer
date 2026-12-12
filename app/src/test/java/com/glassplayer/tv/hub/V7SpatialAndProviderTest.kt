package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.ui.HubHomeLayout
import com.glassplayer.tv.hub.ui.resolveEffectiveHomeLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V7SpatialAndProviderTest {

    @Test
    fun homeLayout_supportsSpatialStageKeyAndAliases() {
        assertEquals(HubHomeLayout.SPATIAL_STAGE, HubHomeLayout.fromKey("spatial_stage"))
        assertEquals(HubHomeLayout.SPATIAL_STAGE, HubHomeLayout.fromKey("SPATIAL_STAGE"))
        assertEquals(HubHomeLayout.SPATIAL_STAGE, HubHomeLayout.fromKey("spatial"))
        assertEquals("spatial_stage", HubHomeLayout.SPATIAL_STAGE.key)
        assertEquals("Spatial Stage", HubHomeLayout.SPATIAL_STAGE.label)
    }

    @Test
    fun resolveEffectiveHomeLayout_preservesSpatialStageOnTvAndFallsBackOnCompactPhone() {
        assertEquals(
            HubHomeLayout.SPATIAL_STAGE,
            resolveEffectiveHomeLayout(HubHomeLayout.SPATIAL_STAGE, screenWidthDp = 960)
        )
        assertEquals(
            HubHomeLayout.SPATIAL_STAGE,
            resolveEffectiveHomeLayout(HubHomeLayout.SPATIAL_STAGE, screenWidthDp = 600)
        )
        assertEquals(
            HubHomeLayout.TOP_BAR,
            resolveEffectiveHomeLayout(HubHomeLayout.SPATIAL_STAGE, screenWidthDp = 360)
        )
    }

    @Test
    fun streamingProviders_includeCoreServicesWithValidTmdbIds() {
        val expectedServices = listOf(
            StreamingProvider.NETFLIX to "Netflix",
            StreamingProvider.APPLE_TV to "Apple TV+",
            StreamingProvider.DISNEY_PLUS to "Disney+",
            StreamingProvider.MAX to "Max",
            StreamingProvider.PRIME_VIDEO to "Prime Video",
            StreamingProvider.HULU to "Hulu",
            StreamingProvider.PARAMOUNT_PLUS to "Paramount+"
        )

        val allEntries = StreamingProvider.entries
        expectedServices.forEach { (provider, expectedLabel) ->
            assertTrue("Expected $provider in StreamingProvider.entries", provider in allEntries)
            assertEquals(expectedLabel, provider.displayName)
            val providerId = provider.tmdbProviderId
            assertNotNull("Expected non-null TMDB provider ID for $provider", providerId)
            assertTrue("Expected TMDB provider ID > 0 for $provider", (providerId ?: 0) > 0)
        }
    }
}

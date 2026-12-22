package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A cancelled library check is not a failed one: it must not be read as "nothing in the cloud". */
class CuratedCloudCheckCancellationTest {

    private val films = listOf(MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "A"))

    @Test fun cancellationIsRethrownWhenOnlyInCloud() = runBlocking {
        var marked = false
        var cancelled = false
        try {
            curatedTitles(this, true, { films }, { throw CancellationException("stop") }, { _, _ -> marked = true })
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertFalse(marked)
    }

    @Test fun cancellationIsRethrownInTheBackgroundCheck() = runBlocking {
        var marked = false
        // Returns once the background check has ended
        coroutineScope {
            curatedTitles(this, false, { films }, { throw CancellationException("stop") }, { _, _ -> marked = true })
        }
        assertFalse(marked)
    }
}

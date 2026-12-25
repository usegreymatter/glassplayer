package com.glassplayer.tv.hub.ui

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarGatherTest {

    private data class Title(val id: Int, val name: String)

    private fun voiceSource(): String =
        listOf(
            File("src/main/java/com/glassplayer/tv/hub/ui/HubViewModelVoiceAndAi.kt"),
            File("app/src/main/java/com/glassplayer/tv/hub/ui/HubViewModelVoiceAndAi.kt")
        ).first { it.isFile }.readText()

    private suspend fun gather(
        reference: suspend () -> Pair<List<Title>, List<Title>>?,
        curated: List<String> = emptyList(),
        lookup: suspend (String) -> Title? = { null }
    ): List<Title> = gatherSimilar(reference, curated, lookup) { it.id }

    @Test
    fun recommendationsComeFirstThenUnseenSimilarThenUnseenCurated() = runBlocking {
        val result = gather(
            reference = {
                listOf(Title(1, "rec-old"), Title(2, "rec"), Title(1, "rec-new")) to
                    listOf(Title(2, "similar-dup"), Title(3, "similar"))
            },
            curated = listOf("a", "b", "c"),
            lookup = {
                when (it) {
                    "a" -> Title(3, "curated-dup")
                    "b" -> Title(4, "curated-b")
                    else -> Title(5, "curated-c")
                }
            }
        )
        assertEquals(
            listOf(Title(1, "rec-new"), Title(2, "rec"), Title(3, "similar"), Title(4, "curated-b"), Title(5, "curated-c")),
            result
        )
    }

    @Test
    fun curatedHitsKeepTitleOrderWhateverOrderTheyFinishIn() = runBlocking {
        val secondDone = CompletableDeferred<Unit>()
        val result = gather(
            reference = { null },
            curated = listOf("first", "second"),
            lookup = {
                if (it == "first") {
                    secondDone.await()
                    Title(1, it)
                } else {
                    secondDone.complete(Unit)
                    Title(2, it)
                }
            }
        )
        assertEquals(listOf(Title(1, "first"), Title(2, "second")), result)
    }

    @Test
    fun onlyTheFirstEightCuratedTitlesAreLookedUp() = runBlocking {
        val result = gather(
            reference = { null },
            curated = (1..12).map { "$it" },
            lookup = { Title(it.toInt(), it) }
        )
        assertEquals((1..8).toList(), result.map { it.id })
    }

    @Test
    fun aFailingCuratedTitleIsSkipped() = runBlocking {
        val result = gather(
            reference = { null },
            curated = listOf("1", "boom", "3"),
            lookup = { if (it == "boom") error("lookup failed") else Title(it.toInt(), it) }
        )
        assertEquals(listOf(1, 3), result.map { it.id })
    }

    @Test
    fun aFailingReferenceLeavesTheCuratedHits() = runBlocking {
        val result = gather(
            reference = { error("reference failed") },
            curated = listOf("7"),
            lookup = { Title(it.toInt(), it) }
        )
        assertEquals(listOf(7), result.map { it.id })
    }

    @Test
    fun cancellationFromTheReferencePropagates() = runBlocking {
        val thrown = runCatching {
            gather(reference = { throw CancellationException("superseded") })
        }.exceptionOrNull()
        assertEquals(CancellationException::class.java, thrown?.javaClass)
    }

    @Test
    fun cancellationFromACuratedLookupPropagates() = runBlocking {
        val thrown = runCatching {
            gather(
                reference = { null },
                curated = listOf("a"),
                lookup = { throw CancellationException("superseded") }
            )
        }.exceptionOrNull()
        assertNotNull("cancellation was swallowed", thrown)
        assertEquals(CancellationException::class.java, thrown?.javaClass)
    }

    @Test
    fun curatedLookupsStartWithoutWaitingForTheReference() = runBlocking {
        val curatedStarted = CompletableDeferred<Unit>()
        var referenceSawCuratedLookup = false
        gather(
            reference = {
                referenceSawCuratedLookup = withTimeoutOrNull(2_000) { curatedStarted.await() } != null
                null
            },
            curated = listOf("a"),
            lookup = {
                curatedStarted.complete(Unit)
                null
            }
        )
        assertEquals("curated lookup did not start while the reference was pending", true, referenceSawCuratedLookup)
    }

    @Test
    fun findSimilarPassesKidsModeToBothSearches() {
        val fn = voiceSource()
            .substringAfter("override suspend fun findSimilar(")
            .substringBefore("override suspend fun resolveCuratedList(")
        assertTrue(
            "findSimilar must capture the active profile's kids mode",
            fn.contains("val isKids = _activeProfile.value.isKids")
        )
        assertEquals(
            "findSimilar must call searchMulti for both the reference and curated lookups",
            2,
            Regex("""searchMulti\(""").findAll(fn).count()
        )
        assertEquals(
            "both searchMulti calls must receive kidsMode = isKids",
            2,
            Regex("""searchMulti\([^)]*kidsMode\s*=\s*isKids""").findAll(fn).count()
        )
    }

    @Test
    fun findSimilarRunsReferenceLookupAndWatchRegionOnIo() {
        val reference = voiceSource()
            .substringAfter("override suspend fun findSimilar(")
            .substringBefore("curatedTitles = curatedTitles")
        val io = reference.indexOf("withContext(Dispatchers.IO)")
        val search = reference.indexOf("searchMulti(referenceTitle")
        val region = reference.indexOf("keyStore.getWatchRegion()")
        assertTrue("reference lookup must be wrapped in withContext(Dispatchers.IO)", io >= 0)
        assertTrue("reference searchMulti must run inside the IO block", search > io)
        assertTrue("watch region must be read inside the IO block", region > io)
    }

    @Test
    fun resolveCuratedListReadsDebridCredentialsOnIo() {
        val fn = voiceSource()
            .substringAfter("override suspend fun resolveCuratedList(")
            .substringBefore("override suspend fun discoverByProvider(")
        val cloud = fn.substringAfter("val cloudKeyLookup").substringBefore("val markCloudTiles")
        val io = cloud.indexOf("withContext(Dispatchers.IO)")
        val credentials = cloud.indexOf("keyStore.getCredentials().hasAnyDebridAuth")
        assertTrue("cloud lookup must use withContext(Dispatchers.IO)", io >= 0)
        assertTrue("Debrid credential check must run inside the IO block", credentials > io)
    }
}

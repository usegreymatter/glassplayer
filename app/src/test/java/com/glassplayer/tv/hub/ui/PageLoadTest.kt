package com.glassplayer.tv.hub.ui

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PageLoadTest {

    private val notice = PageFailureNotice()
    private val applied = mutableListOf<String>()
    private var failures = 0
    private var notices = 0

    private fun load(key: String, fetch: suspend () -> String): Throwable? = runBlocking {
        runCatching {
            loadNextPage(
                key = key,
                notice = notice,
                fetch = fetch,
                apply = { applied += it },
                failed = { failures++ },
                notify = { notices++ }
            )
        }.exceptionOrNull()
    }

    private fun fail(key: String) = load(key) { throw IOException("offline") }

    @Test
    fun successAppliesThePageWithoutFailingOrNotifying() {
        load("a") { "page2" }
        assertEquals(listOf("page2"), applied)
        assertEquals(0, failures)
        assertEquals(0, notices)
    }

    @Test
    fun firstFailureCallsFailedAndNotifies() {
        fail("a")
        assertEquals(1, failures)
        assertEquals(1, notices)
    }

    @Test
    fun consecutiveFailuresOfAKeyNotifyOnlyOnce() {
        repeat(3) { fail("a") }
        assertEquals(3, failures)
        assertEquals(1, notices)
    }

    @Test
    fun aFailureForADifferentKeyNotifiesAgain() {
        fail("a")
        fail("b")
        assertEquals(2, failures)
        assertEquals(2, notices)
    }

    @Test
    fun aSuccessfulLoadLetsTheNextFailureNotifyAgain() {
        fail("a")
        load("a") { "page2" }
        fail("a")
        assertEquals(2, failures)
        assertEquals(2, notices)
    }

    @Test
    fun anotherKeysSuccessDoesNotResetAFailedKeysNotice() {
        fail("a")
        load("b") { "page2" }
        fail("a")
        assertEquals(2, failures)
        assertEquals(1, notices)
    }

    @Test
    fun aKeysOwnSuccessLetsItsNextFailureNotifyAgain() {
        fail("a")
        load("a") { "page2" }
        fail("a")
        assertEquals(2, failures)
        assertEquals(2, notices)
    }

    @Test
    fun cancellationIsRethrownWithoutFailingOrNotifying() {
        val thrown = load("a") { throw CancellationException("superseded") }
        assertEquals(CancellationException::class.java, thrown?.javaClass)
        assertEquals(0, failures)
        assertEquals(0, notices)
    }

    private fun page(strict: Boolean, fetch: suspend () -> List<Int>): Result<List<Int>> =
        runBlocking { runCatching { providerPage(strict, fetch) } }

    @Test
    fun providerPageReturnsTheFetchedListInBothModes() {
        assertEquals(listOf(1, 2), page(strict = false) { listOf(1, 2) }.getOrNull())
        assertEquals(listOf(1, 2), page(strict = true) { listOf(1, 2) }.getOrNull())
    }

    @Test
    fun lenientProviderPageReadsAFailureAsEmpty() {
        assertEquals(emptyList<Int>(), page(strict = false) { throw IOException("offline") }.getOrNull())
    }

    @Test
    fun strictProviderPagePropagatesAFailure() {
        val result = page(strict = true) { throw IOException("offline") }
        assertEquals(IOException::class.java, result.exceptionOrNull()?.javaClass)
    }

    @Test
    fun lenientProviderPagePropagatesCancellation() {
        val result = page(strict = false) { throw CancellationException("superseded") }
        assertEquals(CancellationException::class.java, result.exceptionOrNull()?.javaClass)
    }

    @Test
    fun strictProviderPagePropagatesCancellation() {
        val result = page(strict = true) { throw CancellationException("superseded") }
        assertEquals(CancellationException::class.java, result.exceptionOrNull()?.javaClass)
    }
}

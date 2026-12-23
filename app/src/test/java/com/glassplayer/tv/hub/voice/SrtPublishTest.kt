package com.glassplayer.tv.hub.voice

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SrtPublishTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val newText = "1\n00:00:01,000 --> 00:00:02,000\nمرحبا\n"
    private val oldBytes = "1\n00:00:01,000 --> 00:00:02,000\nold subtitle\n".toByteArray()

    private fun target(): File = File(folder.root, "movie.ar.srt")
    private fun existingTarget(): File = target().apply { writeBytes(oldBytes) }

    /** Names of everything in [dir], sorted: a leftover temp file of any name shows up here. */
    private fun contentsOf(dir: File): List<String> = dir.listFiles().orEmpty().map { it.name }.sorted()

    private fun replace(source: File, target: File) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun thrownBy(block: () -> Unit): Throwable? = runCatching(block).exceptionOrNull()

    @Test
    fun successfulPublishWritesTheTextAndLeavesNoTmpFile() {
        val out = File(folder.root, "new/dir/movie.ar.srt")
        publishSrt(newText, out)
        assertEquals(newText, out.readText())
        assertEquals(listOf("movie.ar.srt"), contentsOf(out.parentFile))
    }

    @Test
    fun successfulPublishReplacesAnExistingFile() {
        val out = existingTarget()
        publishSrt(newText, out)
        assertEquals(newText, out.readText())
        assertEquals(listOf("movie.ar.srt"), contentsOf(folder.root))
    }

    @Test
    fun unsupportedAtomicMoveIsRetriedExactlyOnceWithoutAtomic() {
        val out = existingTarget()
        val attempts = mutableListOf<Boolean>()
        publishSrt(newText, out) { source, dest, atomic ->
            attempts += atomic
            if (atomic) throw AtomicMoveNotSupportedException(source.path, dest.path, "unsupported")
            replace(source, dest)
        }
        assertEquals(listOf(true, false), attempts)
        assertEquals(newText, out.readText())
        assertEquals(listOf("movie.ar.srt"), contentsOf(folder.root))
    }

    @Test
    fun failedAtomicMovePropagatesAndKeepsTheExistingFile() {
        val out = existingTarget()
        val failure = IOException("disk error")
        var attempts = 0
        val thrown = thrownBy { publishSrt(newText, out) { _, _, _ -> attempts++; throw failure } }
        assertSame(failure, thrown)
        assertEquals("only an unsupported atomic move is retried", 1, attempts)
        assertArrayEquals(oldBytes, out.readBytes())
        assertEquals(listOf("movie.ar.srt"), contentsOf(folder.root))
    }

    @Test
    fun failedMoveWithNoPreviousFileLeavesNothingBehind() {
        val out = target()
        val failure = IOException("disk error")
        val thrown = thrownBy { publishSrt(newText, out) { _, _, _ -> throw failure } }
        assertSame(failure, thrown)
        assertEquals(emptyList<String>(), contentsOf(folder.root))
    }

    @Test
    fun failedNonAtomicRetryPropagatesAndKeepsTheExistingFile() {
        val out = existingTarget()
        val failure = IOException("retry failed")
        val thrown = thrownBy {
            publishSrt(newText, out) { source, dest, atomic ->
                if (atomic) throw AtomicMoveNotSupportedException(source.path, dest.path, "unsupported")
                throw failure
            }
        }
        assertSame(failure, thrown)
        assertArrayEquals(oldBytes, out.readBytes())
        assertEquals(listOf("movie.ar.srt"), contentsOf(folder.root))
    }

    @Test
    fun nonIoMoveFailurePropagatesAndRemovesTheTmpFile() {
        val out = existingTarget()
        val failure = SecurityException("denied")
        val thrown = thrownBy { publishSrt(newText, out) { _, _, _ -> throw failure } }
        assertSame(failure, thrown)
        assertArrayEquals(oldBytes, out.readBytes())
        assertEquals(listOf("movie.ar.srt"), contentsOf(folder.root))
    }

    @Test
    fun cancelledMovePropagatesAsItselfAndRemovesTheTmpFile() {
        val out = existingTarget()
        val cancel = CancellationException("superseded")
        val thrown = thrownBy { publishSrt(newText, out) { _, _, _ -> throw cancel } }
        assertSame(cancel, thrown)
        assertArrayEquals(oldBytes, out.readBytes())
        assertEquals(listOf("movie.ar.srt"), contentsOf(folder.root))
    }
}

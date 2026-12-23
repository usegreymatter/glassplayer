package com.glassplayer.tv.hub.voice

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Publishes [text] to [outputFile] through its own temp sibling handed to [move]. */
internal fun publishSrt(
    text: String,
    outputFile: File,
    move: (source: File, target: File, atomic: Boolean) -> Unit = ::moveSrt
) {
    publishFile(outputFile, move) { tmpFile ->
        tmpFile.writeText(text, StandardCharsets.UTF_8)
    }
}

/** Writes to a unique sibling temp file via [write] and moves it onto [outputFile]. */
internal fun publishFile(
    outputFile: File,
    move: (source: File, target: File, atomic: Boolean) -> Unit = ::moveSrt,
    write: (tmpFile: File) -> Unit
) {
    val parent = outputFile.absoluteFile.parentFile
    if (parent != null && !parent.exists()) parent.mkdirs()
    // Unique per call, so two publishes of one target never share a file.
    val tmpFile = File.createTempFile("srt-", ".tmp", parent)
    try {
        write(tmpFile)
        try {
            move(tmpFile, outputFile, true)
        } catch (_: AtomicMoveNotSupportedException) {
            move(tmpFile, outputFile, false)
        }
    } finally {
        if (tmpFile.exists()) tmpFile.delete()
    }
}

/** Renames [source] onto [target], atomically when [atomic] is set. */
internal fun moveSrt(source: File, target: File, atomic: Boolean) {
    val options = if (atomic) {
        arrayOf(StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } else {
        arrayOf(StandardCopyOption.REPLACE_EXISTING)
    }
    Files.move(source.toPath(), target.toPath(), *options)
}

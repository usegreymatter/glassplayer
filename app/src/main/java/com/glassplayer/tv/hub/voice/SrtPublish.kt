package com.glassplayer.tv.hub.voice

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Publishes [text] to [outputFile] through a `<name>.tmp` sibling handed to [move]. */
internal fun publishSrt(
    text: String,
    outputFile: File,
    move: (source: File, target: File, atomic: Boolean) -> Unit = ::moveSrt
) {
    outputFile.parentFile?.let { parent ->
        if (!parent.exists()) parent.mkdirs()
    }
    val tmpFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
    try {
        tmpFile.writeText(text, StandardCharsets.UTF_8)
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
